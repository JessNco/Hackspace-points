package space.hackspace.points.events.sinks;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import org.eclipse.paho.client.mqttv3.IMqttActionListener;
import org.eclipse.paho.client.mqttv3.IMqttToken;
import org.eclipse.paho.client.mqttv3.MqttAsyncClient;
import org.eclipse.paho.client.mqttv3.MqttConnectOptions;
import org.eclipse.paho.client.mqttv3.MqttException;
import org.eclipse.paho.client.mqttv3.MqttMessage;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.fasterxml.jackson.databind.ObjectMapper;

import space.hackspace.points.events.EventsProperties;
import space.hackspace.points.spi.EventSink;
import space.hackspace.points.spi.PointsEvent;
import space.hackspace.points.spi.SinkContext;

/**
 * Publishes each event as JSON to {@code <prefix>/<event>/<slug>} (e.g. {@code hackspace/points/claimed/bins}), not
 * retained. With {@code retain-state}, also publishes the task's current state, retained, to
 * {@code <prefix>/state/<slug>} (cleared when the task is archived), so a dashboard that connects later sees it.
 * <p>
 * Connects in the background and reconnects automatically: a missing broker never blocks startup or requests;
 * an event that arrives while disconnected fails and is retried by the outbox.
 */
public class MqttSink implements EventSink {

    private static final Logger log = LoggerFactory.getLogger(MqttSink.class);

    private final EventsProperties.Mqtt cfg;
    private final ObjectMapper json;
    private MqttAsyncClient client;
    private MqttConnectOptions options;
    private ScheduledExecutorService connector;

    public MqttSink(EventsProperties.Mqtt cfg, ObjectMapper json) {
        this.cfg = cfg;
        this.json = json;
    }

    @Override
    public String name() {
        return "mqtt";
    }

    @Override
    public void start(SinkContext context) throws MqttException {
        String clientId = cfg.clientId() == null || cfg.clientId().isBlank()
                ? "hackspace-points-" + context.instanceId() : cfg.clientId();
        client = new MqttAsyncClient(cfg.serverUri(), clientId, new MemoryPersistence());
        options = new MqttConnectOptions();
        options.setAutomaticReconnect(true);
        options.setCleanSession(true);
        options.setConnectionTimeout(10);
        if (cfg.username() != null && !cfg.username().isBlank()) {
            options.setUserName(cfg.username());
            options.setPassword(cfg.password() == null ? new char[0] : cfg.password().toCharArray());
        }
        connector = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "mqtt-connect");
            t.setDaemon(true);
            return t;
        });
        log.info("MQTT sink: {} as {}, topics {}/<event>/<slug>{}", cfg.serverUri(), clientId, cfg.topicPrefix(),
                cfg.retainState() ? " + retained " + cfg.topicPrefix() + "/state/<slug>" : "");
        connector.execute(this::connect);
    }

    /** Paho only auto-reconnects after a first successful connect, so retry the first one ourselves. */
    private void connect() {
        try {
            client.connect(options, null, new IMqttActionListener() {
                @Override
                public void onSuccess(IMqttToken token) {
                    log.info("MQTT connected to {}", cfg.serverUri());
                }

                @Override
                public void onFailure(IMqttToken token, Throwable e) {
                    log.warn("MQTT connect to {} failed ({}); retrying in 10s", cfg.serverUri(), e.toString());
                    connector.schedule(MqttSink.this::connect, 10, TimeUnit.SECONDS);
                }
            });
        } catch (MqttException e) {
            log.warn("MQTT connect to {} failed ({}); retrying in 10s", cfg.serverUri(), e.toString());
            connector.schedule(this::connect, 10, TimeUnit.SECONDS);
        }
    }

    @Override
    public void deliver(PointsEvent event) throws Exception {
        if (!client.isConnected()) {
            throw new IllegalStateException("not connected to " + cfg.serverUri());
        }
        String slug = event.task().slug();
        publish(eventTopic(event), event.json().getBytes(StandardCharsets.UTF_8), false);
        if (cfg.retainState()) {
            byte[] state = PointsEvent.TASK_ARCHIVED.equals(event.type()) ? new byte[0] : stateJson(event);
            publish(cfg.topicPrefix() + "/state/" + slug, state, true);
        }
    }

    String eventTopic(PointsEvent event) {
        return cfg.topicPrefix() + "/" + event.shortType() + "/" + event.task().slug();
    }

    byte[] stateJson(PointsEvent event) throws Exception {
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("task", event.task());
        state.put("lastEvent", event.type());
        state.put("updatedAt", event.occurredAt());
        return json.writeValueAsBytes(state);
    }

    private void publish(String topic, byte[] payload, boolean retained) throws MqttException {
        MqttMessage msg = new MqttMessage(payload);
        msg.setQos(cfg.qos());
        msg.setRetained(retained);
        client.publish(topic, msg).waitForCompletion(5000);
    }

    @Override
    public void stop() {
        if (connector != null) {
            connector.shutdownNow();
        }
        try {
            if (client != null && client.isConnected()) {
                client.disconnect().waitForCompletion(2000);
            }
            if (client != null) {
                client.close();
            }
        } catch (MqttException e) {
            log.debug("MQTT close: {}", e.toString());
        }
    }
}
