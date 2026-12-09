package space.hackspace.points.events;

import java.time.Duration;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** {@code hackspace.events.*}: event delivery and the built-in sinks (all off by default). */
@ConfigurationProperties("hackspace.events")
public record EventsProperties(
        /** Directory with drop-in EventSink plugin jars (ServiceLoader). Empty = none. */
        String pluginDir,
        /**
         * REGION of this app's rows in INT_CHANNEL_MESSAGE. Instances sharing a database must use the same one
         * (tests use a random one per application context so they don't take each other's messages).
         */
        @DefaultValue("hackspace-points") String region,
        @DefaultValue Delivery delivery,
        @DefaultValue Broadcast broadcast,
        @DefaultValue Sse sse,
        @DefaultValue Scheduler scheduler,
        @DefaultValue Log log,
        @DefaultValue Mqtt mqtt,
        List<Webhook> webhooks) {

    public List<Webhook> webhooks() {
        return webhooks == null ? List.of() : webhooks;
    }

    /**
     * Transactional outbox: events are written to INT_CHANNEL_MESSAGE in the transaction that causes them, then
     * fanned out to one queue per sink and delivered by whichever instance polls first (at least once).
     *
     * @param pollInterval   how often each instance polls the outbox and each sink's queue
     * @param maxAttempts    deliveries per event and sink before it is given up (logged, counted)
     * @param initialBackoff pause of a sink on this instance after a failure; doubles per consecutive failure
     * @param maxBackoff     cap of that pause
     * @param retention      queued messages older than this are deleted (e.g. for a sink that was removed)
     */
    public record Delivery(@DefaultValue("1s") Duration pollInterval,
                           @DefaultValue("8") int maxAttempts,
                           @DefaultValue("5s") Duration initialBackoff,
                           @DefaultValue("5m") Duration maxBackoff,
                           @DefaultValue("7d") Duration retention) {
    }

    public enum Transport { LOCAL, JDBC, POSTGRES }

    /**
     * Live updates for the browser (SSE): every instance gets every event.
     *
     * @param transport    local = in memory (one instance); jdbc = rows in INT_CHANNEL_MESSAGE polled by every
     *                     instance (any database); postgres = the same rows, read at once on LISTEN/NOTIFY
     * @param pollInterval jdbc: how often each instance reads new rows; postgres: fallback re-read
     * @param lookback     rows created this long before the last read are read again (dedupe by id), so rows
     *                     committed out of order or by an instance whose clock lags are still seen
     * @param retention    rows are deleted after this long
     */
    public record Broadcast(@DefaultValue("local") Transport transport,
                            @DefaultValue("1s") Duration pollInterval,
                            @DefaultValue("10s") Duration lookback,
                            @DefaultValue("5m") Duration retention) {
    }

    /**
     * Server-sent events endpoints ({@code /events}, {@code /api/v1/events}).
     *
     * @param maxClients concurrent streams per instance; more get 503
     * @param timeout    a stream is closed after this long (clients reconnect by themselves)
     * @param heartbeat  comment line sent this often, so proxies keep idle streams open
     */
    public record Sse(@DefaultValue("true") boolean enabled,
                      @DefaultValue("500") int maxClients,
                      @DefaultValue("30m") Duration timeout,
                      @DefaultValue("25s") Duration heartbeat) {
    }

    /** Emits the time-based events (claimable/due/maxed). Safe to run on every instance. */
    public record Scheduler(@DefaultValue("true") boolean enabled,
                            @DefaultValue("30s") Duration interval) {
    }

    public record Log(@DefaultValue("false") boolean enabled) {
    }

    public record Mqtt(
            @DefaultValue("false") boolean enabled,
            @DefaultValue("tcp://localhost:1883") String serverUri,
            /** Default: hackspace-points-&lt;instance id&gt; (must be unique per instance). */
            String clientId,
            String username,
            String password,
            @DefaultValue("hackspace/points") String topicPrefix,
            @DefaultValue("1") int qos,
            /** Also publish each task's current state, retained, to &lt;prefix&gt;/state/&lt;slug&gt;. */
            @DefaultValue("false") boolean retainState) {
    }

    public enum Format { GENERIC, DISCORD, SLACK }

    /**
     * @param events event types to send (e.g. task.claimed, task.maxed); empty = all
     */
    public record Webhook(String url, @DefaultValue("generic") Format format, List<String> events) {
        public List<String> events() {
            return events == null ? List.of() : events;
        }
    }
}
