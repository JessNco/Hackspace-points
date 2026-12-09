package space.hackspace.points.events;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;

import space.hackspace.points.spi.EventSink;
import space.hackspace.points.spi.PointsEvent;
import space.hackspace.points.spi.SinkContext;

/**
 * Finds the sinks (Spring beans + {@link ServiceLoader}, including jars in {@code hackspace.events.plugin-dir}) and
 * delivers each {@link PointsEvent} to every sink <b>after the publishing transaction commits</b>.
 * <p>
 * Each sink has its own single-thread executor with a bounded queue, so delivery is ordered per sink, a slow or
 * failing sink never blocks a request or the other sinks, and a sink that throws only loses that event.
 * Delivery is at most once: events still queued when the process dies are lost. See README "Events".
 */
@Component
public class EventDispatcher implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(EventDispatcher.class);

    private record Running(EventSink sink, ThreadPoolExecutor executor) {
    }

    private final ObjectProvider<EventSink> beans;
    private final EventsProperties props;
    private final SinkContext context;
    private final MeterRegistry meters;
    private volatile List<Running> running = List.of();
    private URLClassLoader pluginLoader;

    public EventDispatcher(ObjectProvider<EventSink> beans, EventsProperties props, Environment env,
                           ObjectProvider<MeterRegistry> meters) {
        this.beans = beans;
        this.props = props;
        this.meters = meters.getIfAvailable(() -> Metrics.globalRegistry);
        String instance = InstanceId.get();
        String base = env.getProperty("hackspace.public-base-url", "");
        this.context = new SinkContext() {
            @Override
            public String property(String key) {
                return env.getProperty(key);
            }

            @Override
            public String instanceId() {
                return instance;
            }

            @Override
            public String publicBaseUrl() {
                return base.isBlank() ? null : base.replaceAll("/+$", "");
            }
        };
    }

    /** Start sinks once the app is up, so a sink can never stop the app from booting. */
    @EventListener(ApplicationReadyEvent.class)
    public synchronized void start() {
        if (!running.isEmpty()) {
            return;
        }
        List<Running> started = new ArrayList<>();
        Set<Class<?>> seen = new HashSet<>();
        for (EventSink sink : discover()) {
            if (!seen.add(sink.getClass())) {
                continue;
            }
            try {
                sink.start(context);
            } catch (Exception e) {
                log.error("Event sink '{}' ({}) failed to start and is disabled: {}", sink.name(),
                        sink.getClass().getName(), e.toString());
                continue;
            }
            var executor = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
                    new ArrayBlockingQueue<>(Math.max(1, props.queueSize())), r -> {
                        Thread t = new Thread(r, "event-sink-" + sink.name());
                        t.setDaemon(true);
                        return t;
                    });
            started.add(new Running(sink, executor));
            log.info("Event sink '{}' started ({})", sink.name(), sink.getClass().getName());
        }
        running = List.copyOf(started);
    }

    private List<EventSink> discover() {
        List<EventSink> out = new ArrayList<>(beans.orderedStream().toList());
        load(ServiceLoader.load(EventSink.class, EventDispatcher.class.getClassLoader()), out);
        if (props.pluginDir() != null && !props.pluginDir().isBlank()) {
            Path dir = Path.of(props.pluginDir());
            try (Stream<Path> files = Files.list(dir)) {
                URL[] jars = files.filter(f -> f.toString().endsWith(".jar")).sorted().map(EventDispatcher::url)
                        .toArray(URL[]::new);
                log.info("Loading event sink plugins from {} ({} jars)", dir.toAbsolutePath(), jars.length);
                pluginLoader = new URLClassLoader(jars, EventDispatcher.class.getClassLoader());
                load(ServiceLoader.load(EventSink.class, pluginLoader), out);
            } catch (IOException e) {
                log.error("Cannot read plugin directory {}: {}", dir.toAbsolutePath(), e.toString());
            }
        }
        return out;
    }

    private static void load(ServiceLoader<EventSink> loader, List<EventSink> out) {
        var it = loader.iterator();
        while (true) {
            try {
                if (!it.hasNext()) {
                    return;
                }
                out.add(it.next());
            } catch (ServiceConfigurationError e) {
                log.error("Skipping broken event sink plugin: {}", e.toString());
            }
        }
    }

    private static URL url(Path p) {
        try {
            return p.toUri().toURL();
        } catch (IOException e) {
            throw new IllegalArgumentException(e);
        }
    }

    /**
     * Runs after the publishing transaction commits; with no transaction (fallbackExecution) right away.
     * Only enqueues, so the caller's thread is never held up by a sink.
     */
    @TransactionalEventListener(fallbackExecution = true)
    public void on(PointsEvent event) {
        for (Running r : running) {
            try {
                r.executor().execute(() -> deliver(r.sink(), event));
            } catch (RejectedExecutionException e) {
                count(r.sink(), "dropped");
                log.warn("Event sink '{}' queue full; dropping {} for {}", r.sink().name(), event.type(),
                        event.task().slug());
            }
        }
    }

    private void deliver(EventSink sink, PointsEvent event) {
        try {
            sink.deliver(event);
            count(sink, "ok");
        } catch (Throwable e) {
            count(sink, "failed");
            log.warn("Event sink '{}' failed on {} for {}: {}", sink.name(), event.type(), event.task().slug(),
                    e.toString());
        }
    }

    private void count(EventSink sink, String result) {
        Counter.builder("hackspace.events.delivered").description("Events handed to sinks, by outcome")
                .tag("sink", sink.name()).tag("result", result).register(meters).increment();
    }

    /** Names of the started sinks. */
    public List<String> sinks() {
        return running.stream().map(r -> r.sink().name()).toList();
    }

    /** Waits until every sink has drained its queue (tests). */
    public void awaitIdle(long timeoutMillis) throws InterruptedException {
        long end = System.currentTimeMillis() + timeoutMillis;
        for (Running r : running) {
            while ((r.executor().getQueue().size() > 0 || r.executor().getActiveCount() > 0)
                    && System.currentTimeMillis() < end) {
                Thread.sleep(10);
            }
        }
    }

    @Override
    public void destroy() throws Exception {
        for (Running r : running) {
            r.executor().shutdown();
        }
        for (Running r : running) {
            r.executor().awaitTermination(5, TimeUnit.SECONDS);
            try {
                r.sink().stop();
            } catch (RuntimeException e) {
                log.warn("Event sink '{}' failed to stop: {}", r.sink().name(), e.toString());
            }
        }
        running = List.of();
        if (pluginLoader != null) {
            pluginLoader.close();
        }
    }
}
