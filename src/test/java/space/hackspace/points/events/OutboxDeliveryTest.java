package space.hackspace.points.events;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

import io.micrometer.core.instrument.MeterRegistry;

import space.hackspace.points.MutableClock;
import space.hackspace.points.domain.Task;
import space.hackspace.points.domain.TaskRepository;
import space.hackspace.points.service.TaskService;
import space.hackspace.points.spi.EventSink;
import space.hackspace.points.spi.PointsEvent;

/**
 * The transactional outbox: retries per sink (at least once), no duplicates for healthy sinks, bounded attempts,
 * and nothing at all for a rolled-back claim. (application-test.yml: 50 ms polls, 100-400 ms backoff, 8 attempts.)
 */
@SpringBootTest(properties = "hackspace.events.delivery.max-attempts=4")
@ActiveProfiles("test")
class OutboxDeliveryTest {

    /** Records every delivery. */
    static class Healthy implements EventSink {
        final List<PointsEvent> got = new CopyOnWriteArrayList<>();

        @Override
        public String name() {
            return "healthy";
        }

        @Override
        public void deliver(PointsEvent event) {
            got.add(event);
        }
    }

    /** Fails the first {@code failures} attempts for each event (by id), then succeeds. */
    static class Flaky implements EventSink {
        final List<String> attempts = new CopyOnWriteArrayList<>();
        final List<PointsEvent> got = new CopyOnWriteArrayList<>();
        volatile int failures = 2;

        @Override
        public String name() {
            return "flaky";
        }

        @Override
        public void deliver(PointsEvent event) {
            attempts.add(event.id());
            if (attempts.stream().filter(event.id()::equals).count() <= failures) {
                throw new IllegalStateException("flaky failure");
            }
            got.add(event);
        }
    }

    /** Fails everything for events of tasks whose slug starts with "doomed". */
    static class Doomed implements EventSink {
        final AtomicInteger attempts = new AtomicInteger();

        @Override
        public String name() {
            return "doomed";
        }

        @Override
        public void deliver(PointsEvent event) {
            if (event.task().slug().startsWith("doomed")) {
                attempts.incrementAndGet();
                throw new IllegalStateException("always fails");
            }
        }
    }

    /** Takes 3 s for tasks whose slug starts with "slow" (holds its poll transaction and row lock meanwhile). */
    static class Slow implements EventSink {
        final java.util.concurrent.CountDownLatch inside = new java.util.concurrent.CountDownLatch(1);

        @Override
        public String name() {
            return "slow";
        }

        @Override
        public void deliver(PointsEvent event) throws InterruptedException {
            if (event.task().slug().startsWith("slow")) {
                inside.countDown();
                Thread.sleep(3000);
            }
        }
    }

    @TestConfiguration
    static class Config {
        @Bean
        Slow slow() {
            return new Slow();
        }

        @Bean
        @Primary
        MutableClock testClock() {
            return new MutableClock(Instant.parse("2026-06-01T12:00:00Z"));
        }

        @Bean
        Healthy healthy() {
            return new Healthy();
        }

        @Bean
        Flaky flaky() {
            return new Flaky();
        }

        @Bean
        Doomed doomed() {
            return new Doomed();
        }
    }

    @Autowired TaskService service;
    @Autowired TaskRepository tasks;
    @Autowired MutableClock clock;
    @Autowired Healthy healthy;
    @Autowired Flaky flaky;
    @Autowired Doomed doomed;
    @Autowired Slow slow;
    @Autowired EventDispatcher dispatcher;
    @Autowired TaskEvents events;
    @Autowired TransactionTemplate tx;
    @Autowired JdbcTemplate jdbc;
    @Autowired EventsProperties props;
    @Autowired MeterRegistry meters;

    final TestingAuthenticationToken bob = new TestingAuthenticationToken("bob", "x", "PERM_CLAIM", "PERM_MANAGE");

    @BeforeEach
    void idle() throws Exception {
        dispatcher.awaitIdle(10_000);
        healthy.got.clear();
        flaky.got.clear();
        flaky.attempts.clear();
    }

    private Task task(String prefix) {
        return tasks.save(new Task(prefix + "-" + System.nanoTime(), "Outbox", "", Duration.ofDays(1), 10, 3,
                clock.instant().minus(Duration.ofDays(2)), "seed"));
    }

    private int rows() {
        return jdbc.queryForObject("select count(*) from INT_CHANNEL_MESSAGE where REGION = ?", Integer.class,
                props.region());
    }

    private double count(String sink, String result) {
        var c = meters.find("hackspace.events.delivered").tag("sink", sink).tag("result", result).counter();
        return c == null ? 0 : c.count();
    }

    @Test
    void aFailingSinkIsRetriedUntilItSucceedsAndTheOthersGetTheEventOnce() throws Exception {
        double retries = count("flaky", "retry");
        Task t = task("retry");
        service.claim(bob, t.getSlug());
        dispatcher.awaitIdle(10_000);

        assertThat(flaky.got).extracting(PointsEvent::type).containsExactly(PointsEvent.TASK_CLAIMED);
        String id = flaky.got.get(0).id();
        assertThat(flaky.attempts).containsExactly(id, id, id); // 2 failures, then success
        assertThat(count("flaky", "retry") - retries).isEqualTo(2);
        // the healthy sink got it exactly once although the flaky one failed twice
        assertThat(healthy.got).extracting(PointsEvent::id).containsExactly(id);
        assertThat(healthy.got.get(0).participants()).singleElement()
                .satisfies(p -> assertThat(p.sub()).isEqualTo("bob"));
        assertThat(rows()).isZero();
    }

    @Test
    void aSinkThatKeepsFailingGivesUpAfterMaxAttemptsWithoutBlockingTheOthers() throws Exception {
        double failed = count("doomed", "failed");
        int before = doomed.attempts.get();
        Task bad = task("doomed");
        Task good = task("fine");
        tx.executeWithoutResult(s -> events.updated(bad));
        tx.executeWithoutResult(s -> events.updated(good));
        dispatcher.awaitIdle(15_000);

        assertThat(doomed.attempts.get() - before).isEqualTo(4); // max-attempts=4
        assertThat(count("doomed", "failed") - failed).isEqualTo(1);
        assertThat(healthy.got).extracting(e -> e.task().slug()).containsExactly(bad.getSlug(), good.getSlug());
        assertThat(rows()).isZero();
    }

    @Test
    void nothingIsQueuedOrDeliveredWhenTheClaimRollsBack() throws Exception {
        Task t = task("rolled-back");
        tx.executeWithoutResult(s -> {
            service.claim(bob, t.getSlug()); // writes the outbox row in this transaction ...
            assertThat(rows()).isEqualTo(1); // ... visible inside it
            s.setRollbackOnly();
        });
        assertThat(rows()).isZero();
        Thread.sleep(300); // several poll intervals
        dispatcher.awaitIdle(5_000);
        assertThat(healthy.got).isEmpty();
        assertThat(flaky.attempts).isEmpty();
        assertThat(tasks.findById(t.getId()).orElseThrow().getLastDoneAt()).isBefore(clock.instant());
    }

    /** A sink in the middle of a slow delivery must not hold up claims (their outbox inserts), on any database. */
    @Test
    void aSlowSinkDoesNotDelayClaims() throws Exception {
        Task slowTask = task("slow");
        Task other = task("other");
        tx.executeWithoutResult(s -> events.updated(slowTask));
        assertThat(slow.inside.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        long t0 = System.nanoTime();
        service.claim(bob, other.getSlug());
        long ms = (System.nanoTime() - t0) / 1_000_000;
        assertThat(ms).as("claim while a sink delivers").isLessThan(1500);
        dispatcher.awaitIdle(10_000);
        assertThat(healthy.got).extracting(e -> e.task().slug()).contains(other.getSlug());
    }
}
