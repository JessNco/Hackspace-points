package space.hackspace.points.events;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.sql.DataSource;

import org.postgresql.jdbc.PgConnection;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.integration.jdbc.channel.PostgresChannelMessageTableSubscriber;
import org.springframework.integration.jdbc.store.JdbcChannelMessageStore;
import org.springframework.integration.support.converter.AllowListDeserializingConverter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;

/**
 * The {@code jdbc} and {@code postgres} broadcast transports. Publishing inserts a row into INT_CHANNEL_MESSAGE
 * (group {@value EventChannelsConfig#BROADCAST_GROUP}) inside the publishing transaction. Every instance reads the
 * rows it hasn't seen yet with a non-destructive query (its own cursor: the time of its last read minus a
 * look-back, de-duplicated by message id) and sends them to its local {@value EventChannelsConfig#BROADCAST}
 * channel. Old rows are deleted after the retention period by whichever instance gets there first.
 * <p>
 * {@code jdbc} polls (works on every database). {@code postgres} additionally LISTENs for the NOTIFY the V22
 * trigger sends on every insert and reads at once, polling only as a fallback. LISTEN needs a connection of its
 * own for as long as the app runs: it is opened with {@link DriverManager} from the datasource settings, outside
 * the connection pool (a pooled connection would be returned, reset or closed under the listener), and is
 * re-opened by Spring Integration's {@link PostgresChannelMessageTableSubscriber} if it breaks.
 */
public class JdbcBroadcast implements BroadcastTransport, SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(JdbcBroadcast.class);

    /** How the LISTEN connection is opened. */
    public record ListenSettings(String url, String username, String password) {
    }

    private final JdbcChannelMessageStore store;
    private final MessageChannel broadcast;
    private final JdbcTemplate jdbc;
    private final EventsProperties props;
    private final ListenSettings listen;
    private final String groupKey;
    private final AllowListDeserializingConverter deserializer = new AllowListDeserializingConverter();
    /** message id → created date, for de-duplication within the look-back window. */
    private final Map<String, Long> seen = new LinkedHashMap<>();
    private final AtomicBoolean pollQueued = new AtomicBoolean();
    private volatile long cursor;
    /** Rows created before this instance started reading are never broadcast by it. */
    private volatile long floor;
    private ScheduledExecutorService executor;
    private PostgresChannelMessageTableSubscriber subscriber;
    private volatile boolean running;

    public JdbcBroadcast(JdbcChannelMessageStore store, MessageChannel broadcast, DataSource dataSource,
                         EventsProperties props, ListenSettings listen) {
        this.store = store;
        this.broadcast = broadcast;
        this.jdbc = new JdbcTemplate(dataSource);
        this.props = props;
        this.listen = listen;
        this.groupKey = EventDispatcher.groupKey(EventChannelsConfig.BROADCAST_GROUP);
        deserializer.addAllowedPatterns("java.lang.*", "java.util.*",
                "org.springframework.messaging.support.GenericMessage", "org.springframework.messaging.MessageHeaders");
    }

    @Override
    public boolean transactional() {
        return true;
    }

    @Override
    public void publish(Message<String> event) {
        store.addMessageToGroup(EventChannelsConfig.BROADCAST_GROUP, event);
    }

    /** Reads rows not seen yet and broadcasts them locally. */
    synchronized int poll() {
        long now = System.currentTimeMillis();
        long since = Math.max(floor, cursor - props.broadcast().lookback().toMillis());
        List<Object[]> rows = jdbc.query("select MESSAGE_ID, CREATED_DATE, MESSAGE_BYTES from INT_CHANNEL_MESSAGE "
                        + "where REGION = ? and GROUP_KEY = ? and CREATED_DATE >= ? order by CREATED_DATE, MESSAGE_SEQUENCE",
                (rs, i) -> new Object[] {rs.getString(1), rs.getLong(2), rs.getBytes(3)},
                props.region(), groupKey, since);
        int sent = 0;
        for (Object[] row : rows) {
            String id = ((String) row[0]).trim();
            if (seen.putIfAbsent(id, (Long) row[1]) != null) {
                continue;
            }
            try {
                Message<?> m = (Message<?>) deserializer.convert((byte[]) row[2]);
                broadcast.send(m);
                sent++;
            } catch (RuntimeException e) {
                log.debug("Broadcast row {} skipped: {}", id, e.toString());
            }
        }
        cursor = now;
        // forget ids that have left the window
        long horizon = since - props.broadcast().lookback().toMillis();
        for (Iterator<Long> it = seen.values().iterator(); it.hasNext(); ) {
            if (it.next() < horizon) {
                it.remove();
            }
        }
        return sent;
    }

    /** Deletes rows past the retention. Every instance does it; deleting twice is harmless. */
    int cleanup() {
        return jdbc.update("delete from INT_CHANNEL_MESSAGE where REGION = ? and GROUP_KEY = ? and CREATED_DATE < ?",
                props.region(), groupKey, System.currentTimeMillis() - props.broadcast().retention().toMillis());
    }

    private void safePoll() {
        pollQueued.set(false);
        try {
            poll();
        } catch (RuntimeException e) {
            log.warn("Reading live updates failed: {}", e.toString());
        }
    }

    /** Wake-up from NOTIFY: coalesced, so a burst of notifications causes one read. */
    private void wakeUp() {
        if (running && pollQueued.compareAndSet(false, true)) {
            executor.execute(this::safePoll);
        }
    }

    @Override
    public synchronized void start() {
        if (running) {
            return;
        }
        // start reading from now: don't replay what was broadcast before this instance started
        floor = System.currentTimeMillis();
        cursor = floor;
        executor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "event-broadcast");
            t.setDaemon(true);
            return t;
        });
        running = true;
        Duration every = props.broadcast().pollInterval();
        if (listen != null) {
            every = every.multipliedBy(5); // NOTIFY does the work; polling only covers a broken LISTEN connection
            startListening();
        }
        executor.scheduleWithFixedDelay(this::safePoll, every.toMillis(), every.toMillis(), TimeUnit.MILLISECONDS);
        executor.scheduleWithFixedDelay(() -> {
            try {
                cleanup();
            } catch (RuntimeException e) {
                log.debug("Broadcast cleanup failed: {}", e.toString());
            }
        }, 60, 60, TimeUnit.SECONDS);
        log.info("Live updates: {} transport{}", listen != null ? "postgres (LISTEN/NOTIFY)" : "jdbc",
                listen != null ? "" : ", polling every " + every.toMillis() + " ms");
    }

    private void startListening() {
        AtomicBoolean failedBefore = new AtomicBoolean();
        subscriber = new PostgresChannelMessageTableSubscriber(() -> {
            if (failedBefore.get()) {
                sleepQuietly(5000); // the subscriber retries at once: don't hammer a database that is down
            }
            try {
                Connection c = DriverManager.getConnection(listen.url(), listen.username(), listen.password());
                failedBefore.set(false);
                return c.unwrap(PgConnection.class);
            } catch (SQLException e) {
                failedBefore.set(true);
                throw e;
            }
        });
        subscriber.subscribe(new PostgresChannelMessageTableSubscriber.Subscription() {
            @Override
            public void notifyUpdate() {
                wakeUp();
            }

            @Override
            public String getRegion() {
                return props.region();
            }

            @Override
            public Object getGroupId() {
                return EventChannelsConfig.BROADCAST_GROUP;
            }
        });
        try {
            subscriber.start();
        } catch (RuntimeException e) {
            log.warn("LISTEN for live updates failed ({}); polling every {} ms meanwhile", e.toString(),
                    props.broadcast().pollInterval().multipliedBy(5).toMillis());
        }
    }

    private static void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public synchronized void stop() {
        running = false;
        if (subscriber != null) {
            try {
                subscriber.stop();
            } catch (RuntimeException e) {
                log.debug("Stopping LISTEN: {}", e.toString());
            }
        }
        if (executor != null) {
            executor.shutdownNow();
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }
}
