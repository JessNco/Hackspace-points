package space.hackspace.points.spi;

/**
 * Receives Hackspace Points events (notifications SPI).
 * <p>
 * Implementations are found two ways:
 * <ul>
 *   <li>{@link java.util.ServiceLoader}: put a jar containing the class and a
 *       {@code META-INF/services/space.hackspace.points.spi.EventSink} file (one class name per line) into the
 *       plugin directory ({@code HACKSPACE_PLUGIN_DIR}). The class needs a public no-arg constructor.</li>
 *   <li>Spring beans: any bean implementing this interface (that's how the built-in MQTT, webhook and log sinks
 *       are registered).</li>
 * </ul>
 * Events are delivered <b>after the database transaction commits</b>, on a background thread dedicated to the sink,
 * in order. Delivery is best effort (at most once): if {@link #deliver} throws, the error is logged and the event is
 * dropped for this sink. A slow or failing sink never blocks or breaks a request, and never affects other sinks.
 * Keep {@code deliver} reasonably quick and use timeouts for network calls; the per-sink queue is bounded.
 * <p>
 * With several app instances, every instance delivers the events caused by the requests it served, plus the
 * time-based events ({@code task.claimable}/{@code task.due}/{@code task.maxed}) it won in the database. Each event is
 * therefore delivered by exactly one instance.
 */
public interface EventSink {

    /** Short name for logs and per-sink properties, e.g. {@code "matrix"}. */
    String name();

    /**
     * Called once before the first event. Read your configuration from {@link SinkContext#property}, e.g.
     * {@code hackspace.events.matrix.room}. Throwing here disables the sink (logged), the app still starts.
     */
    default void start(SinkContext context) throws Exception {
    }

    /** Handle one event. Throwing logs the error; the event is not retried. */
    void deliver(PointsEvent event) throws Exception;

    /** Called on shutdown. */
    default void stop() {
    }
}
