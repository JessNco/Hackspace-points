package space.hackspace.points.spi;

/** What a sink can ask the app for. */
public interface SinkContext {

    /**
     * A configuration value by its full property name (e.g. {@code hackspace.events.matrix.room}), resolved from
     * {@code application.yml}, system properties or environment variables ({@code HACKSPACE_EVENTS_MATRIX_ROOM}).
     *
     * @return the value, or null if unset
     */
    String property(String key);

    default String property(String key, String defaultValue) {
        String v = property(key);
        return v == null || v.isBlank() ? defaultValue : v;
    }

    /** Identifies this app instance (unique per process), e.g. for MQTT client ids. */
    String instanceId();

    /** Public base URL of the app (e.g. {@code https://points.example.org}), or null if not configured. */
    String publicBaseUrl();
}
