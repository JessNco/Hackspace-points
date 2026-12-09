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
        /** Max queued events per sink before new ones are dropped (logged). */
        @DefaultValue("1000") int queueSize,
        @DefaultValue Scheduler scheduler,
        @DefaultValue Log log,
        @DefaultValue Mqtt mqtt,
        List<Webhook> webhooks) {

    public List<Webhook> webhooks() {
        return webhooks == null ? List.of() : webhooks;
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
