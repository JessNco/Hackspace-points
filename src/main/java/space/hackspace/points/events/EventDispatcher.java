package space.hackspace.points.events;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import javax.sql.DataSource;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.integration.channel.QueueChannel;
import org.springframework.integration.dsl.IntegrationFlow;
import org.springframework.integration.dsl.Pollers;
import org.springframework.integration.dsl.context.IntegrationFlowContext;
import org.springframework.integration.jdbc.store.JdbcChannelMessageStore;
import org.springframework.integration.store.MessageGroupQueue;
import org.springframework.integration.support.MessageBuilder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageHandler;
import org.springframework.scheduling.Trigger;
import org.springframework.scheduling.TriggerContext;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.integration.transaction.TransactionInterceptorBuilder;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;

import space.hackspace.points.spi.EventSink;
import space.hackspace.points.spi.PointsEvent;
import space.hackspace.points.spi.SinkContext;

/**
 * Finds the sinks (Spring beans + {@link ServiceLoader}, including jars in {@code hackspace.events.plugin-dir}) and
 * delivers the events from the transactional outbox to them, <b>at least once</b>, across all instances.
 * <ol>
 *   <li>{@link TaskEvents} writes each event to the {@value EventChannelsConfig#DELIVERY} queue (a row in
 *       INT_CHANNEL_MESSAGE) inside the transaction that causes it: nothing is written for a rollback, and nothing
 *       committed is lost.</li>
 *   <li>Fan-out: any instance polls that queue and, in one transaction, copies the event into one queue per sink
 *       ({@value EventChannelsConfig#SINK_PREFIX}&lt;name&gt;).</li>
 *   <li>Delivery: each instance polls every sink's queue on a thread of its own. The message is removed in the
 *       same transaction that calls {@link EventSink#deliver}, so a crash mid-delivery puts it back (another
 *       instance or a restart delivers it again). Row locks with SKIP LOCKED make the instances compete: each
 *       event goes to each sink once, unless a delivery fails or an instance dies mid-delivery.</li>
 * </ol>
 * <b>Failures are per sink.</b> If a sink throws, only that sink's copy is re-queued (at the back, attempt + 1) and
 * the sink pauses on this instance with exponential backoff; the other sinks are not affected and never get the
 * event twice because of it. After {@code max-attempts} the event is given up for that sink (WARN, metric).
 * Ordering per sink is best effort (FIFO per instance; retries and several instances can reorder).
 */
@Component
public class EventDispatcher implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(EventDispatcher.class);

    /** Thrown inside a poll to roll it back (message stays where it was) while the sink is pausing. */
    static final class SinkPaused extends RuntimeException {
        SinkPaused() {
            super("sink paused", null, false, false);
        }
    }

    /** Poll trigger that honours a pause after failures. */
    static final class BackoffTrigger implements Trigger {
        private final Duration interval;
        private volatile Instant pausedUntil = Instant.MIN;

        BackoffTrigger(Duration interval) {
            this.interval = interval;
        }

        @Override
        public Instant nextExecution(TriggerContext ctx) {
            Instant last = ctx.lastCompletion();
            Instant next = last == null ? Instant.now() : last.plus(interval);
            Instant paused = pausedUntil;
            return paused.isAfter(next) ? paused : next;
        }

        boolean paused() {
            return Instant.now().isBefore(pausedUntil);
        }
    }

    final class Running {
        final EventSink sink;
        final String channelName;
        final QueueChannel channel;
        final BackoffTrigger trigger;
        final AtomicInteger consecutiveFailures = new AtomicInteger();
        ThreadPoolTaskScheduler scheduler;

        Running(EventSink sink) {
            this.sink = sink;
            this.channelName = EventChannelsConfig.SINK_PREFIX + sink.name();
            this.channel = new QueueChannel(new MessageGroupQueue(store, channelName));
            this.trigger = new BackoffTrigger(props.delivery().pollInterval());
        }

        void failed() {
            int n = consecutiveFailures.incrementAndGet();
            long initial = props.delivery().initialBackoff().toMillis();
            long pause = Math.min(props.delivery().maxBackoff().toMillis(), initial << Math.min(n - 1, 20));
            trigger.pausedUntil = Instant.now().plusMillis(pause);
        }

        void succeeded() {
            consecutiveFailures.set(0);
            trigger.pausedUntil = Instant.MIN;
        }
    }

    private final ObjectProvider<EventSink> beans;
    private final EventsProperties props;
    private final SinkContext context;
    private final MeterRegistry meters;
    private final JdbcChannelMessageStore store;
    private final QueueChannel delivery;
    private final IntegrationFlowContext flows;
    private final EventCodec codec;
    private final JdbcTemplate jdbc;
    private final TransactionInterceptor pollTx;
    private final List<ThreadPoolTaskScheduler> schedulers = new ArrayList<>();
    private final List<String> flowIds = new ArrayList<>();
    private volatile List<Running> running = List.of();
    private volatile boolean started;
    private URLClassLoader pluginLoader;

    public EventDispatcher(ObjectProvider<EventSink> beans, EventsProperties props, Environment env,
                           ObjectProvider<MeterRegistry> meters, JdbcChannelMessageStore store,
                           @org.springframework.beans.factory.annotation.Qualifier(EventChannelsConfig.DELIVERY)
                           QueueChannel delivery, IntegrationFlowContext flows, EventCodec codec,
                           DataSource dataSource) {
        this.beans = beans;
        this.props = props;
        this.meters = meters.getIfAvailable(() -> Metrics.globalRegistry);
        this.store = store;
        this.delivery = delivery;
        this.flows = flows;
        this.codec = codec;
        this.jdbc = new JdbcTemplate(dataSource);
        // Poll transactions only touch INT_CHANNEL_MESSAGE through JDBC: a plain DataSource transaction (not a bean,
        // so the app's JPA transaction manager stays the only one). READ COMMITTED: on MySQL/MariaDB the default
        // REPEATABLE READ would take gap locks that can make a claim's outbox insert wait for a slow sink.
        DataSourceTransactionManager txm = new DataSourceTransactionManager(dataSource);
        txm.afterPropertiesSet();
        this.pollTx = new TransactionInterceptorBuilder().transactionManager(txm)
                .isolation(Isolation.READ_COMMITTED).build();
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

    /**
     * Start sinks once the app is up, so a sink can never stop the app from booting; then start polling (never
     * before: an event fanned out before the sinks are known would go to no sink).
     */
    @EventListener(ApplicationReadyEvent.class)
    public synchronized void start() {
        if (started) {
            return;
        }
        started = true;
        List<Running> ok = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (EventSink sink : discover()) {
            // the name is the sink's identity (its queue): the same sink from a bean and from ServiceLoader is one
            if (!seen.add(sink.name())) {
                log.debug("Event sink '{}' ({}) already registered; skipped", sink.name(), sink.getClass().getName());
                continue;
            }
            try {
                sink.start(context);
            } catch (Exception e) {
                log.error("Event sink '{}' ({}) failed to start and is disabled: {}", sink.name(),
                        sink.getClass().getName(), e.toString());
                continue;
            }
            ok.add(new Running(sink));
            log.info("Event sink '{}' started ({})", sink.name(), sink.getClass().getName());
        }
        running = List.copyOf(ok);
        for (Running r : running) {
            r.scheduler = scheduler("event-sink-" + r.sink.name());
            String id = r.channelName;
            flows.registration(IntegrationFlow.from(r.channel)
                            .handle((MessageHandler) m -> deliver(r, m), e -> e
                                    .poller(Pollers.trigger(r.trigger).maxMessagesPerPoll(100).receiveTimeout(0)
                                            .transactional(pollTx).errorHandler(t -> pollError(r, t)))
                                    .taskScheduler(r.scheduler))
                            .get())
                    .id(id + ".flow").addBean(id, r.channel).register();
            flowIds.add(id + ".flow");
        }
        ThreadPoolTaskScheduler fanOutScheduler = scheduler("event-fanout");
        flows.registration(IntegrationFlow.from(delivery)
                        .handle((MessageHandler) this::fanOut, e -> e
                                .poller(Pollers.fixedDelay(props.delivery().pollInterval()).maxMessagesPerPoll(100)
                                        .receiveTimeout(0).transactional(pollTx)
                                        .errorHandler(t -> log.warn("Event fan-out poll failed: {}", t.toString())))
                                .taskScheduler(fanOutScheduler))
                        .get())
                .id(EventChannelsConfig.DELIVERY + ".fanout").register();
        flowIds.add(EventChannelsConfig.DELIVERY + ".fanout");
    }

    private ThreadPoolTaskScheduler scheduler(String name) {
        ThreadPoolTaskScheduler s = new ThreadPoolTaskScheduler();
        s.setPoolSize(1);
        s.setThreadNamePrefix(name + "-");
        s.setDaemon(true);
        s.initialize();
        schedulers.add(s);
        return s;
    }

    /** One copy per sink, in the poll's transaction (all or none). */
    private void fanOut(Message<?> event) {
        for (Running r : running) {
            r.channel.send(MessageBuilder.fromMessage(event).setHeader(EventCodec.ATTEMPT, 1).build());
        }
    }

    private void deliver(Running r, Message<?> m) {
        if (r.trigger.paused()) {
            throw new SinkPaused(); // an earlier message of this poll failed: roll back, keep this one queued
        }
        int attempt = m.getHeaders().get(EventCodec.ATTEMPT, Integer.class) == null ? 1
                : m.getHeaders().get(EventCodec.ATTEMPT, Integer.class);
        String type = String.valueOf(m.getHeaders().get(EventCodec.TYPE));
        PointsEvent event;
        try {
            event = codec.decode((String) m.getPayload());
        } catch (Exception e) {
            count(r.sink, "failed");
            log.warn("Event for sink '{}' is unreadable and dropped: {}", r.sink.name(), e.toString());
            return;
        }
        try {
            r.sink.deliver(event);
            r.succeeded();
            count(r.sink, "ok");
        } catch (Throwable e) {
            r.failed();
            if (attempt >= props.delivery().maxAttempts()) {
                count(r.sink, "failed");
                log.warn("Event sink '{}' failed on {} for {} (attempt {}), giving up: {}", r.sink.name(), type,
                        event.task().slug(), attempt, e.toString());
            } else {
                // re-queue at the back, committed together with the removal of this copy
                r.channel.send(MessageBuilder.fromMessage(m).setHeader(EventCodec.ATTEMPT, attempt + 1).build());
                count(r.sink, "retry");
                log.warn("Event sink '{}' failed on {} for {} (attempt {}), will retry: {}", r.sink.name(), type,
                        event.task().slug(), attempt, e.toString());
            }
        }
    }

    private void pollError(Running r, Throwable t) {
        Throwable cause = t;
        while (cause != null && !(cause instanceof SinkPaused)) {
            cause = cause.getCause();
        }
        if (cause != null) {
            return;
        }
        r.failed(); // e.g. the database is unreachable: don't spin
        log.warn("Event delivery poll for sink '{}' failed: {}", r.sink.name(), t.toString());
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
        // a bean may stand for several sinks (one per configured webhook)
        List<EventSink> expanded = new ArrayList<>();
        for (EventSink s : out) {
            if (s instanceof SinkGroup g) {
                expanded.addAll(g.sinks());
            } else {
                expanded.add(s);
            }
        }
        return expanded;
    }

    /** A bean that contributes several sinks. */
    public interface SinkGroup extends EventSink {
        List<EventSink> sinks();

        @Override
        default void deliver(PointsEvent event) {
            throw new UnsupportedOperationException();
        }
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

    private void count(EventSink sink, String result) {
        Counter.builder("hackspace.events.delivered")
                .description("Event deliveries to sinks, by outcome: ok, retry (failed, re-queued), failed (given up)")
                .tag("sink", sink.name()).tag("result", result).register(meters).increment();
    }

    /** Names of the started sinks. */
    public List<String> sinks() {
        return running.stream().map(r -> r.sink.name()).toList();
    }

    /** Messages waiting in this region's outbox and sink queues (including ones being delivered right now). */
    public int pending(String... sinkNames) {
        int n = store.messageGroupSize(EventChannelsConfig.DELIVERY);
        for (Running r : running) {
            if (sinkNames.length == 0 || List.of(sinkNames).contains(r.sink.name())) {
                n += store.messageGroupSize(r.channelName);
            }
        }
        return n;
    }

    /**
     * Waits until the outbox and the given sinks' queues (all sinks if none given) are empty, i.e. every event
     * published so far is delivered or given up (tests).
     */
    public void awaitIdle(long timeoutMillis, String... sinkNames) throws InterruptedException {
        long end = System.currentTimeMillis() + timeoutMillis;
        while (pending(sinkNames) > 0 && System.currentTimeMillis() < end) {
            Thread.sleep(20);
        }
    }

    /** Deletes queued messages of this region older than the retention (e.g. for a sink no instance has any more). */
    public int purgeExpired() {
        long before = System.currentTimeMillis() - props.delivery().retention().toMillis();
        return jdbc.update("delete from INT_CHANNEL_MESSAGE where REGION = ? and CREATED_DATE < ? and GROUP_KEY <> ?",
                props.region(), before, groupKey(EventChannelsConfig.BROADCAST_GROUP));
    }

    static String groupKey(String group) {
        return org.springframework.integration.util.UUIDConverter.getUUID(group).toString();
    }

    @Override
    public void destroy() throws Exception {
        for (String id : flowIds) {
            try {
                flows.remove(id);
            } catch (RuntimeException e) {
                log.debug("Removing flow {}: {}", id, e.toString());
            }
        }
        for (ThreadPoolTaskScheduler s : schedulers) {
            s.shutdown();
        }
        for (Running r : running) {
            try {
                r.sink.stop();
            } catch (RuntimeException e) {
                log.warn("Event sink '{}' failed to stop: {}", r.sink.name(), e.toString());
            }
        }
        running = List.of();
        if (pluginLoader != null) {
            pluginLoader.close();
        }
    }
}
