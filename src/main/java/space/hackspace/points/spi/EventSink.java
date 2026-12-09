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
 * Events come from a transactional outbox: an event is stored in the database in the same transaction as the change
 * that caused it, and {@link #deliver} is called only for committed changes, on a thread dedicated to the sink,
 * inside a database transaction that removes the event from this sink's queue when {@code deliver} returns.
 * <p>
 * Delivery is <b>at least once</b>: if {@code deliver} throws (or the app dies during it), the event is delivered
 * again later, with growing pauses, up to a configured number of attempts (then it is logged and dropped). So the
 * same event can arrive more than once: de-duplicate on {@link PointsEvent#id()} where that matters. Retries of one
 * sink never cause duplicates at other sinks. Order is best effort (retries and several instances can reorder).
 * <p>
 * With several app instances, whichever instance polls first delivers an event; configure the same sinks on every
 * instance. Keep {@code deliver} quick (seconds) and use timeouts for network calls: it holds a pooled database
 * connection while it runs, and blocks further deliveries to this sink on this instance.
 */
public interface EventSink {

    /**
     * Short name for logs, metrics and per-sink properties, e.g. {@code "matrix"}. It also names the sink's delivery
     * queue, so keep it stable (events queued for a renamed sink are not delivered to it) and unique.
     */
    String name();

    /**
     * Called once before the first event. Read your configuration from {@link SinkContext#property}, e.g.
     * {@code hackspace.events.matrix.room}. Throwing here disables the sink (logged), the app still starts.
     */
    default void start(SinkContext context) throws Exception {
    }

    /** Handle one event. Throwing logs the error and schedules a retry (see the class comment). */
    void deliver(PointsEvent event) throws Exception;

    /** Called on shutdown. */
    default void stop() {
    }
}
