package space.hackspace.points.events;

import java.sql.DatabaseMetaData;
import java.util.Locale;

import javax.sql.DataSource;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.integration.channel.PublishSubscribeChannel;
import org.springframework.integration.channel.QueueChannel;
import org.springframework.integration.jdbc.store.JdbcChannelMessageStore;
import org.springframework.integration.jdbc.store.channel.ChannelMessageStoreQueryProvider;
import org.springframework.integration.jdbc.store.channel.H2ChannelMessageStoreQueryProvider;
import org.springframework.integration.jdbc.store.channel.MySqlChannelMessageStoreQueryProvider;
import org.springframework.integration.jdbc.store.channel.PostgresChannelMessageStoreQueryProvider;
import org.springframework.integration.store.MessageGroupQueue;
import org.springframework.jdbc.support.JdbcUtils;
import org.springframework.jdbc.support.MetaDataAccessException;

/**
 * The named channels all event traffic goes through:
 * <ul>
 *   <li>{@value #DELIVERY}: JDBC-backed queue (the transactional outbox). Written in the transaction that causes
 *       the event; any instance polls it and fans each event out to one JDBC queue per sink,
 *       {@value #SINK_PREFIX}&lt;name&gt; (see {@link EventDispatcher}).</li>
 *   <li>{@value #BROADCAST}: in-memory publish-subscribe channel on every instance, fed by the configured
 *       {@link BroadcastTransport}; the SSE endpoints subscribe to it.</li>
 * </ul>
 * All queues live in Spring Integration's INT_CHANNEL_MESSAGE table (Flyway V22). Polling uses
 * {@code SELECT ... FOR UPDATE SKIP LOCKED} on PostgreSQL, MySQL 8 and MariaDB 10.6+, so instances compete for
 * messages without blocking each other; H2 (single instance only) polls without row locks.
 */
@Configuration
public class EventChannelsConfig {

    private static final Logger log = LoggerFactory.getLogger(EventChannelsConfig.class);

    public static final String DELIVERY = "events.delivery";
    public static final String SINK_PREFIX = "events.sink.";
    public static final String BROADCAST = "events.broadcast";
    /** Message group (in INT_CHANNEL_MESSAGE) of the jdbc/postgres broadcast log. */
    public static final String BROADCAST_GROUP = "events.broadcast";

    @Bean
    JdbcChannelMessageStore eventMessageStore(DataSource dataSource, EventsProperties props) {
        JdbcChannelMessageStore store = new JdbcChannelMessageStore(dataSource);
        store.setRegion(props.region());
        store.setChannelMessageStoreQueryProvider(queryProvider(dataSource));
        // payloads are JSON strings; headers are strings, numbers and the id/timestamp
        store.addAllowedPatterns("java.lang.*", "java.util.*", "org.springframework.messaging.support.GenericMessage",
                "org.springframework.messaging.MessageHeaders");
        return store;
    }

    static ChannelMessageStoreQueryProvider queryProvider(DataSource dataSource) {
        String product;
        try {
            product = JdbcUtils.extractDatabaseMetaData(dataSource, DatabaseMetaData::getDatabaseProductName);
        } catch (MetaDataAccessException e) {
            throw new IllegalStateException("Cannot determine the database type", e);
        }
        String p = product == null ? "" : product.toLowerCase(Locale.ROOT);
        ChannelMessageStoreQueryProvider provider;
        if (p.contains("postgres")) {
            provider = new PostgresChannelMessageStoreQueryProvider();
        } else if (p.contains("mysql") || p.contains("mariadb")) {
            // ... LIMIT 1 FOR UPDATE SKIP LOCKED: MySQL 8.0+ and MariaDB 10.6+
            provider = new MySqlChannelMessageStoreQueryProvider();
        } else if (p.contains("h2")) {
            provider = new H2ChannelMessageStoreQueryProvider();
        } else {
            throw new IllegalStateException("Unsupported database for the event channels: " + product);
        }
        log.debug("Event channels on {}: {}", product, provider.getClass().getSimpleName());
        return provider;
    }

    /** The outbox. Sending to it inserts a row on the caller's connection, i.e. inside its transaction. */
    @Bean(DELIVERY)
    QueueChannel deliveryChannel(JdbcChannelMessageStore store) {
        return new QueueChannel(new MessageGroupQueue(store, DELIVERY));
    }

    /** {@code hackspace.events.broadcast.transport}: local (default), jdbc or postgres. */
    @Bean
    BroadcastTransport broadcastTransport(EventsProperties props, JdbcChannelMessageStore store,
                                          @org.springframework.beans.factory.annotation.Qualifier(BROADCAST)
                                          PublishSubscribeChannel broadcast, DataSource dataSource,
                                          org.springframework.beans.factory.ObjectProvider<
                                                  org.springframework.boot.autoconfigure.jdbc.DataSourceProperties> ds) {
        return switch (props.broadcast().transport()) {
            case LOCAL -> new BroadcastTransport() {
                @Override
                public boolean transactional() {
                    return false;
                }

                @Override
                public void publish(org.springframework.messaging.Message<String> event) {
                    broadcast.send(event);
                }
            };
            case JDBC -> new JdbcBroadcast(store, broadcast, dataSource, props, null);
            case POSTGRES -> {
                if (!(queryProvider(dataSource) instanceof PostgresChannelMessageStoreQueryProvider)) {
                    throw new IllegalStateException(
                            "hackspace.events.broadcast.transport=postgres needs a PostgreSQL database; use jdbc");
                }
                var d = ds.getObject();
                yield new JdbcBroadcast(store, broadcast, dataSource, props,
                        new JdbcBroadcast.ListenSettings(d.determineUrl(), d.determineUsername(), d.determinePassword()));
            }
        };
    }

    @Bean(BROADCAST)
    PublishSubscribeChannel broadcastChannel() {
        PublishSubscribeChannel channel = new PublishSubscribeChannel();
        channel.setIgnoreFailures(true); // one broken subscriber must not starve the others
        return channel;
    }
}
