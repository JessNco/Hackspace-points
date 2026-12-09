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
@SpringBootTest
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
            mine.add(tasks.save(new Task("alert-" + i + "-" + System.nanoTime(), "Alert " + i, "",
                    Duration.ofHours(1), 10, 3, clock.instant(), "seed")));
        }
        drain();

        race(6); // first sighting: rows recorded, nothing announced
        assertThat(drain()).isEmpty();

        clock.advance(Duration.ofMinutes(2));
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

    private static java.util.Map<String, Long> count(List<String> events) {
        return events.stream().map(s -> s.substring(0, s.indexOf(' ')))
                .collect(Collectors.groupingBy(Function.identity(), Collectors.counting()));
    }
}
