package space.hackspace.points.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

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

/** Double-clicks / two people at once: exactly one gets the pot, the other is refused (dead time, 409). */
@SpringBootTest
@ActiveProfiles("test")
class ConcurrentClaimTest {

    @TestConfiguration
    static class ClockConfig {
        @Bean
        @Primary
        MutableClock testClock() {
            return new MutableClock(Instant.parse("2026-06-01T12:00:00Z"));
        }
    }

    @Autowired TaskService service;
    @Autowired TaskRepository tasks;
    @Autowired MutableClock clock;

    @Test
    void simultaneousClaimsAwardThePotOnce() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int round = 0; round < 15; round++) {
                Task t = tasks.save(new Task("race-" + round, "Race " + round, "", Duration.ofDays(1), 10, 3,
                        clock.instant(), "seed"));
                clock.advance(Duration.ofDays(1));
                CountDownLatch go = new CountDownLatch(1);
                List<Future<Integer>> results = new ArrayList<>();
                for (String who : List.of("alice", "bob")) {
                    results.add(pool.submit(() -> {
                        go.await();
                        var auth = new TestingAuthenticationToken(who, "x", "PERM_CLAIM");
                        return service.claim(auth, t.getSlug()).points();
                    }));
                }
                go.countDown();
                List<Integer> points = new ArrayList<>();
                int refused = 0;
                for (Future<Integer> f : results) {
                    try {
                        points.add(f.get());
                    } catch (ExecutionException e) {
                        assertThat(e.getCause()).isInstanceOf(NotClaimableException.class);
                        refused++;
                    }
                }
                assertThat(points).containsExactly(10);
                assertThat(refused).isEqualTo(1);
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
