package space.hackspace.points.events;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.jdbc.DataSourceProperties;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.integration.channel.PublishSubscribeChannel;
import org.springframework.integration.jdbc.store.JdbcChannelMessageStore;
import org.springframework.integration.support.MessageBuilder;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.messaging.Message;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The event channels on the configured database. The broadcast test runs everywhere; the competing-consumer and
 * LISTEN/NOTIFY tests only against an external database (SPRING_DATASOURCE_URL, see ExternalDatabaseTest).
 */
@SpringBootTest
@ActiveProfiles("test")
class EventChannelsDatabaseTest {

    @Autowired JdbcChannelMessageStore store;
    @Autowired DataSource dataSource;
    @Autowired EventsProperties props;
    @Autowired DataSourceProperties dsProps;

    private EventsProperties withRegion(String region, EventsProperties.Broadcast b) {
        return new EventsProperties(null, region, props.delivery(), b, props.sse(), props.scheduler(), props.log(),
                props.mqtt(), List.of());
    }

    private JdbcChannelMessageStore storeFor(String region) {
        JdbcChannelMessageStore s = new JdbcChannelMessageStore(dataSource);
        s.setRegion(region);
        s.setChannelMessageStoreQueryProvider(EventChannelsConfig.queryProvider(dataSource));
        s.addAllowedPatterns("java.lang.*", "java.util.*", "org.springframework.messaging.support.GenericMessage",
                "org.springframework.messaging.MessageHeaders");
        s.afterPropertiesSet();
        return s;
    }

    private static PublishSubscribeChannel recordingChannel(List<Object> into) {
        PublishSubscribeChannel c = new PublishSubscribeChannel();
        c.subscribe(m -> into.add(m.getPayload()));
        return c;
    }

    @Test
    void everyInstanceReadsEveryBroadcastRowOnceAndCleanupRemovesOldRows() {
        String region = "bc-" + UUID.randomUUID();
        var b = new EventsProperties.Broadcast(EventsProperties.Transport.JDBC, Duration.ofHours(1),
                Duration.ofSeconds(10), Duration.ofMillis(1));
        EventsProperties p = withRegion(region, b);
        List<Object> gotA = new CopyOnWriteArrayList<>(), gotB = new CopyOnWriteArrayList<>();
        JdbcBroadcast a = new JdbcBroadcast(storeFor(region), recordingChannel(gotA), dataSource, p, null);
        JdbcBroadcast bb = new JdbcBroadcast(storeFor(region), recordingChannel(gotB), dataSource, p, null);
        a.start();
        bb.start();
        try {
            a.publish(MessageBuilder.withPayload("one").build());
            bb.publish(MessageBuilder.withPayload("two").build());
            a.poll();
            bb.poll();
            a.poll(); // re-reading the look-back window must not repeat anything
            assertThat(gotA).containsExactly("one", "two");
            assertThat(gotB).containsExactly("one", "two");
            assertThat(a.cleanup()).isEqualTo(2); // retention 1 ms
        } finally {
            a.stop();
            bb.stop();
        }
    }

    /**
     * Two consumers poll the same queue at once: the second must skip the row the first has locked and take the
     * next one at once (FOR UPDATE SKIP LOCKED), not wait for it and not get it too.
     */
    @Test
    @EnabledIfEnvironmentVariable(named = "SPRING_DATASOURCE_URL", matches = "jdbc:(postgresql|mysql|mariadb):.*")
    void competingConsumersSkipLockedRows() throws Exception {
        String region = "cc-" + UUID.randomUUID();
        JdbcChannelMessageStore s = storeFor(region);
        s.addMessageToGroup("q", MessageBuilder.withPayload("first").build());
        Thread.sleep(5);
        s.addMessageToGroup("q", MessageBuilder.withPayload("second").build());

        DataSourceTransactionManager txm = new DataSourceTransactionManager(dataSource);
        TransactionTemplate tx = new TransactionTemplate(txm);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        CountDownLatch firstHolds = new CountDownLatch(1), release = new CountDownLatch(1);
        ExecutorService ex = Executors.newFixedThreadPool(2);
        try {
            Future<Object> a = ex.submit(() -> tx.execute(st -> {
                Message<?> m = s.pollMessageFromGroup("q");
                firstHolds.countDown();
                try {
                    release.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return m.getPayload();
            }));
            assertThat(firstHolds.await(5, TimeUnit.SECONDS)).isTrue();
            long t0 = System.nanoTime();
            Future<Object> b = ex.submit(() -> tx.execute(st -> {
                Message<?> m = s.pollMessageFromGroup("q");
                return m == null ? null : m.getPayload();
            }));
            Object second = b.get(5, TimeUnit.SECONDS);
            long ms = (System.nanoTime() - t0) / 1_000_000;
            release.countDown();
            assertThat(a.get(5, TimeUnit.SECONDS)).isEqualTo("first");
            assertThat(second).isEqualTo("second");
            assertThat(ms).as("second consumer must not wait for the first one's lock").isLessThan(2000);
            assertThat(s.messageGroupSize("q")).isZero();
        } finally {
            release.countDown();
            ex.shutdownNow();
        }
    }

    /** postgres transport: a committed insert reaches a LISTENing instance at once, without any polling. */
    @Test
    @EnabledIfEnvironmentVariable(named = "SPRING_DATASOURCE_URL", matches = "jdbc:postgresql:.*")
    void postgresListenNotifyDeliversWithoutPolling() throws Exception {
        String region = "pg-" + UUID.randomUUID();
        var b = new EventsProperties.Broadcast(EventsProperties.Transport.POSTGRES, Duration.ofHours(1),
                Duration.ofSeconds(10), Duration.ofMinutes(5));
        EventsProperties p = withRegion(region, b);
        List<Object> got = new CopyOnWriteArrayList<>();
        JdbcBroadcast listener = new JdbcBroadcast(storeFor(region), recordingChannel(got), dataSource, p,
                new JdbcBroadcast.ListenSettings(dsProps.determineUrl(), dsProps.determineUsername(),
                        dsProps.determinePassword()));
        listener.start();
        try {
            Thread.sleep(300); // LISTEN registered
            long t0 = System.nanoTime();
            new TransactionTemplate(new DataSourceTransactionManager(dataSource)).executeWithoutResult(
                    st -> storeFor(region).addMessageToGroup(EventChannelsConfig.BROADCAST_GROUP,
                            MessageBuilder.withPayload("ping").build()));
            long end = System.currentTimeMillis() + 3000;
            while (got.isEmpty() && System.currentTimeMillis() < end) {
                Thread.sleep(5);
            }
            long ms = (System.nanoTime() - t0) / 1_000_000;
            assertThat(got).containsExactly("ping");
            assertThat(ms).isLessThan(1000);
        } finally {
            listener.stop();
        }
    }
}
