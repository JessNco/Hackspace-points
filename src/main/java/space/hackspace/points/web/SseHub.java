package space.hackspace.points.web;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.SmartLifecycle;
import org.springframework.http.HttpStatus;
import org.springframework.integration.channel.PublishSubscribeChannel;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageHandler;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import com.fasterxml.jackson.databind.ObjectMapper;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;

import space.hackspace.points.events.EventChannelsConfig;
import space.hackspace.points.events.EventCodec;
import space.hackspace.points.events.EventsProperties;
import space.hackspace.points.spi.PointsEvent;

/**
 * Server-sent event streams ({@code /events}, {@code /api/v1/events}): subscribes to the
 * {@value EventChannelsConfig#BROADCAST} channel and forwards every event to every open stream.
 * <p>
 * Each event is sent as {@code id: <event id>}, {@code event: <type>} (e.g. {@code task.claimed}) and a JSON
 * {@code data} line. The JSON is the event without the participants' {@code sub} (IdP user ids, which the pages
 * never show): only what the task pages, front page and leaderboards already show to the same reader.
 * <p>
 * Each stream has a small queue drained by its own virtual thread, so a slow client never holds up the others; a
 * client that falls more than {@value #QUEUE} events behind is disconnected (its browser reconnects and resyncs).
 * Streams get a heartbeat comment, end after {@code hackspace.events.sse.timeout} (browsers reconnect), are
 * capped at {@code max-clients} (then 503), and are all closed early on shutdown so they don't hold it up.
 */
@Component
public class SseHub implements MessageHandler, SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(SseHub.class);
    static final int QUEUE = 64;

    final class Client {
        final SseEmitter emitter;
        final BlockingQueue<SseEmitter.SseEventBuilder> queue = new ArrayBlockingQueue<>(QUEUE);
        final AtomicBoolean draining = new AtomicBoolean();
        volatile boolean closed;

        Client(SseEmitter emitter) {
            this.emitter = emitter;
        }

        void offer(SseEmitter.SseEventBuilder event) {
            if (closed) {
                return;
            }
            if (!queue.offer(event)) {
                log.debug("SSE client too slow; disconnecting it");
                close();
                return;
            }
            if (draining.compareAndSet(false, true)) {
                senders.execute(this::drain);
            }
        }

        private void drain() {
            try {
                SseEmitter.SseEventBuilder e;
                while (!closed && (e = queue.poll()) != null) {
                    emitter.send(e);
                }
            } catch (IOException | IllegalStateException e) {
                // client went away (the container completes the async request itself)
                remove(this);
            } finally {
                draining.set(false);
                if (!closed && !queue.isEmpty() && draining.compareAndSet(false, true)) {
                    senders.execute(this::drain);
                }
            }
        }

        void close() {
            if (!closed) {
                closed = true;
                remove(this);
                try {
                    emitter.complete();
                } catch (RuntimeException e) {
                    log.debug("SSE complete: {}", e.toString());
                }
            }
        }
    }

    private final Set<Client> clients = ConcurrentHashMap.newKeySet();
    private final EventsProperties.Sse cfg;
    private final EventCodec codec;
    private final ObjectMapper json;
    private final PublishSubscribeChannel broadcast;
    private final ExecutorService senders = Executors.newVirtualThreadPerTaskExecutor();
    private ScheduledExecutorService heartbeat;
    private volatile boolean running;

    public SseHub(EventsProperties props, EventCodec codec, ObjectMapper json,
                  @Qualifier(EventChannelsConfig.BROADCAST) PublishSubscribeChannel broadcast, MeterRegistry meters) {
        this.cfg = props.sse();
        this.codec = codec;
        this.json = json;
        this.broadcast = broadcast;
        Gauge.builder("hackspace.sse.clients", clients, Set::size)
                .description("Open server-sent event streams on this instance").register(meters);
    }

    /** Opens a stream, or 503 when the cap is reached or the app is stopping. */
    public SseEmitter open() {
        if (!running || !cfg.enabled()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Live updates unavailable");
        }
        SseEmitter emitter = new SseEmitter(cfg.timeout().toMillis());
        Client c = new Client(emitter);
        synchronized (clients) {
            if (clients.size() >= cfg.maxClients()) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Too many live update streams");
            }
            clients.add(c);
        }
        emitter.onCompletion(() -> remove(c));
        emitter.onTimeout(c::close);
        emitter.onError(e -> remove(c));
        // flushes the headers at once (EventSource "open"); retry: browsers wait 5 s before reconnecting
        c.offer(SseEmitter.event().reconnectTime(5000).comment("connected"));
        return emitter;
    }

    private void remove(Client c) {
        c.closed = true;
        clients.remove(c);
    }

    public int clientCount() {
        return clients.size();
    }

    @Override
    public void handleMessage(Message<?> message) {
        if (clients.isEmpty()) {
            return;
        }
        String data;
        PointsEvent event;
        try {
            event = codec.decode((String) message.getPayload());
            data = json.writeValueAsString(publicView(event));
        } catch (Exception e) {
            log.debug("Live update not decodable: {}", e.toString());
            return;
        }
        for (Client c : clients) {
            c.offer(SseEmitter.event().id(event.id()).name(event.type()).data(data));
        }
    }

    /** The event as the stream shows it: everything but the participants' IdP subject ids. */
    static Map<String, Object> publicView(PointsEvent e) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("id", e.id());
        body.put("type", e.type());
        body.put("occurredAt", e.occurredAt());
        body.put("task", e.task());
        if (!e.participants().isEmpty()) {
            List<Map<String, Object>> ps = new ArrayList<>();
            for (PointsEvent.Participant p : e.participants()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("name", p.name());
                m.put("points", p.points());
                ps.add(m);
            }
            body.put("participants", ps);
        }
        if (e.points() != null) {
            body.put("points", e.points());
        }
        return body;
    }

    @Override
    public void start() {
        broadcast.subscribe(this);
        heartbeat = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "sse-heartbeat");
            t.setDaemon(true);
            return t;
        });
        long every = cfg.heartbeat().toMillis();
        heartbeat.scheduleWithFixedDelay(() -> {
            for (Client c : clients) {
                c.offer(SseEmitter.event().comment("hb"));
            }
        }, every, every, TimeUnit.MILLISECONDS);
        running = true;
    }

    /** Runs early in shutdown (highest phase): open streams would otherwise hold up graceful shutdown. */
    @Override
    public void stop() {
        running = false;
        broadcast.unsubscribe(this);
        if (heartbeat != null) {
            heartbeat.shutdownNow();
        }
        for (Client c : List.copyOf(clients)) {
            c.close();
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }
}
