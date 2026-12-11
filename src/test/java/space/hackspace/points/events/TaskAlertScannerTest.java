package space.hackspace.points.events;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.test.context.ActiveProfiles;

import space.hackspace.points.MutableClock;
import space.hackspace.points.domain.Task;
import space.hackspace.points.domain.TaskRepository;
import space.hackspace.points.service.TaskService;
import space.hackspace.points.spi.EventSink;
import space.hackspace.points.spi.PointsEvent;

/**
 * Time-based events: each transition is emitted exactly once even when several "instances" (here: threads sharing
 * one database, each with its own transactions) scan at the same moment. A claim starts a new cycle.
 */
// six concurrent scanners, each needing a second connection (REQUIRES_NEW) at a task's first sighting: the test
// profile's small pool would starve them
@SpringBootTest(properties = "spring.datasource.hikari.maximum-pool-size=16")
@ActiveProfiles("test")
class TaskAlertScannerTest {

    static class Recorder implements EventSink {
        final List<PointsEvent> events = new CopyOnWriteArrayList<>();

        @Override
        public String name() {
            return "alerts";
        }

        @Override
        public void deliver(PointsEvent event) {
            if (event.task().slug().startsWith("alert-")) {
                events.add(event);
            }
        }
    }

    @TestConfiguration
    static class Config {
        @Bean
        @Primary
        MutableClock testClock() {
            return new MutableClock(Instant.parse("2026-07-01T12:00:00Z"));
        }

        @Bean
        Recorder alertRecorder() {
            return new Recorder();
        }
    }

    @Autowired TaskAlertScanner scanner;
    @Autowired TaskRepository tasks;
    @Autowired TaskService service;
    @Autowired MutableClock clock;
    @Autowired Recorder recorder;
    @Autowired EventDispatcher dispatcher;

    private List<String> drain() throws Exception {
        dispatcher.awaitIdle(5000);
        List<String> out = recorder.events.stream().map(e -> e.type() + " " + e.task().slug()).toList();
        recorder.events.clear();
        return out;
    }

    /** n concurrent scans; returns total events emitted. */
    private int race(int n) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(n);
        try {
            CountDownLatch go = new CountDownLatch(1);
            List<Future<Integer>> fs = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                fs.add(pool.submit(() -> {
                    go.await();
                    return scanner.scan();
                }));
            }
            go.countDown();
            int total = 0;
            for (Future<Integer> f : fs) {
                total += f.get();
            }
            return total;
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void eachTransitionIsEmittedOnceAcrossConcurrentScanners() throws Exception {
        tasks.findByArchivedFalse().forEach(t -> { }); // other tests' tasks may exist; we filter on slug prefix
        List<Task> mine = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            mine.add(tasks.save(task("alert-" + i + "-" + System.nanoTime(), Duration.ofMinutes(1))));
        }
        drain();

        race(6); // first sighting: rows recorded, nothing announced
        assertThat(drain()).isEmpty();

        clock.advance(Duration.ofMinutes(3)); // linear, 1 hour, base 10: the first point comes at 3 minutes
        int emitted = race(6);
        List<String> got = drain();
        assertThat(got).hasSize(8).allMatch(s -> s.startsWith("task.claimable "));
        assertThat(got.stream().distinct()).hasSize(8);
        assertThat(emitted).isGreaterThanOrEqualTo(8);

        clock.advance(Duration.ofMinutes(60));
        race(6);
        assertThat(count(drain())).containsOnlyKeys("task.due").containsValue(8L);

        clock.advance(Duration.ofHours(2));
        race(6);
        assertThat(count(drain())).containsOnlyKeys("task.maxed").containsValue(8L);

        race(6); // nothing new
        assertThat(drain()).isEmpty();

        // a claim starts a new cycle; jumping straight past due emits claimable + due once each, in order
        Task first = mine.get(0);
        service.claim(new TestingAuthenticationToken("alice", "x", "PERM_CLAIM"), first.getSlug());
        drain();
        clock.advance(Duration.ofMinutes(61));
        race(6);
        List<String> after = drain().stream().filter(s -> s.endsWith(first.getSlug())).toList();
        assertThat(after).containsExactly("task.claimable " + first.getSlug(), "task.due " + first.getSlug());
    }

    /** Archive, so the whole-table scans of the other test don't see it. */
    private void retire(Task t) throws Exception {
        Task fresh = tasks.findById(t.getId()).orElseThrow();
        fresh.archive();
        tasks.save(fresh);
        drain();
    }

    private Task task(String slug, Duration deadTime) {
        Task t = new Task(slug, slug, "", Duration.ofHours(1), 10, 3, clock.instant(), "seed");
        t.configureRamp(space.hackspace.points.domain.Curve.LINEAR, deadTime, 6, 1);
        return t;
    }

    /** A long-running task's pick-up runs out of time: cleared and announced as task.released, exactly once. */
    @Test
    void aLapsedPickUpIsReleasedAndAnnouncedOnceAcrossConcurrentScanners() throws Exception {
        Task held = task("alert-hold-" + System.nanoTime(), Duration.ZERO);
        held.setHoldTime(Duration.ofHours(2));
        held.pickUp("alice-sub", "alice", 10, clock.instant());
        Task t = tasks.save(held);
        String released = "task.released " + t.getSlug();
        try {
            race(6);
            assertThat(drain()).doesNotContain(released);

            clock.advance(Duration.ofHours(2));
            race(6);
            assertThat(drain().stream().filter(released::equals)).hasSize(1);
            Task fresh = tasks.findById(t.getId()).orElseThrow();
            assertThat(fresh.getHeldBySub()).isNull();
            assertThat(fresh.getHeldByName()).isNull();
            assertThat(fresh.getHeldAt()).isNull();
            assertThat(fresh.getHeldPoints()).isNull();

            race(6); // already released: nothing more
            assertThat(drain()).doesNotContain(released);
        } finally {
            retire(t);
        }
    }

    /** A pick-up that is still running, or a task nobody holds, is never released by the scanner. */
    @Test
    void aRunningPickUpIsLeftAlone() throws Exception {
        Task held = task("alert-holding-" + System.nanoTime(), Duration.ZERO);
        held.setHoldTime(Duration.ofDays(7));
        held.pickUp("bob-sub", "bob", 10, clock.instant());
        Task t = tasks.save(held);
        try {
            race(6);
            clock.advance(Duration.ofDays(6));
            race(6);
            assertThat(drain()).doesNotContain("task.released " + t.getSlug());
            assertThat(tasks.findById(t.getId()).orElseThrow().getHeldBySub()).isEqualTo("bob-sub");
        } finally {
            retire(t);
        }
    }

    /** No configured dead time: no task.claimable a minute after every claim (the 1-minute floor isn't news). */
    @Test
    void noClaimableEventWithoutConfiguredDeadTime() throws Exception {
        Task t = tasks.save(task("alert-nodead-" + System.nanoTime(), Duration.ZERO));
        try {
            noClaimableEventWithoutConfiguredDeadTime(t);
        } finally {
            retire(t);
        }
    }

    private void noClaimableEventWithoutConfiguredDeadTime(Task t) throws Exception {
        String slug = t.getSlug();
        drain();
        scanner.scanTask(t.getId(), clock.instant()); // first sighting
        clock.advance(Duration.ofMinutes(5));
        scanner.scanTask(t.getId(), clock.instant());
        assertThat(drain()).isEmpty();
        clock.advance(Duration.ofMinutes(60));
        scanner.scanTask(t.getId(), clock.instant());
        assertThat(drain()).containsExactly("task.due " + slug);

        service.claim(new TestingAuthenticationToken("alice", "x", "PERM_CLAIM"), slug);
        drain();
        clock.advance(Duration.ofMinutes(2));
        scanner.scanTask(t.getId(), clock.instant());
        assertThat(drain()).isEmpty();
    }

    /**
     * A claim that commits after the scanner read the task but before its compare-and-set UPDATE must not let the
     * scanner announce the old cycle's levels (task.due/maxed for a task that was just done).
     */
    @Test
    void claimBetweenReadAndUpdateSuppressesStaleEvents() throws Exception {
        Task t = tasks.save(task("alert-race-" + System.nanoTime(), Duration.ofMinutes(1)));
        try {
            claimBetweenReadAndUpdateSuppressesStaleEvents(t);
        } finally {
            retire(t);
        }
    }

    private void claimBetweenReadAndUpdateSuppressesStaleEvents(Task t) throws Exception {
        String slug = t.getSlug();
        drain();
        scanner.scanTask(t.getId(), clock.instant()); // first sighting
        clock.advance(Duration.ofHours(4)); // past due and past the cap

        scanner.beforeCompareAndSet = id -> {
            if (id != t.getId()) {
                return;
            }
            Thread other = new Thread(() -> service.claim(new TestingAuthenticationToken("bob", "x", "PERM_CLAIM"),
                    slug)); // another instance's claim, in its own transaction, commits now
            other.start();
            try {
                other.join(10000);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        };
        int emitted;
        try {
            emitted = scanner.scanTask(t.getId(), clock.instant());
        } finally {
            scanner.beforeCompareAndSet = id -> { };
        }
        assertThat(emitted).isZero();
        assertThat(tasks.findById(t.getId()).orElseThrow().getLastDoneAt()).isEqualTo(clock.instant());
        assertThat(drain()).noneMatch(s -> s.startsWith("task.due") || s.startsWith("task.maxed")
                || s.startsWith("task.claimable"));

        // the next scan sees the new cycle: still in dead time, nothing to announce
        scanner.scanTask(t.getId(), clock.instant());
        assertThat(drain()).isEmpty();
    }

    private static java.util.Map<String, Long> count(List<String> events) {
        return events.stream().map(s -> s.substring(0, s.indexOf(' ')))
                .collect(Collectors.groupingBy(Function.identity(), Collectors.counting()));
    }
}
