package space.hackspace.points.events;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

import com.fasterxml.jackson.databind.ObjectMapper;

import space.hackspace.points.MutableClock;
import space.hackspace.points.domain.Task;
import space.hackspace.points.domain.TaskRepository;
import space.hackspace.points.service.TaskForm;
import space.hackspace.points.service.TaskService;
import space.hackspace.points.spi.EventSink;
import space.hackspace.points.spi.PointsEvent;

/** Events reach Spring-bean and ServiceLoader sinks after commit; a failing sink never breaks a request. */
@SpringBootTest
@ActiveProfiles("test")
class EventsTest {

    /** Spring-bean sink. */
    static class Recorder implements EventSink {
        final List<PointsEvent> events = new CopyOnWriteArrayList<>();

        @Override
        public String name() {
            return "recorder";
        }

        @Override
        public void deliver(PointsEvent event) {
            events.add(event);
        }
    }

    /** Spring-bean sink that always fails. */
    static class Exploding implements EventSink {
        @Override
        public String name() {
            return "exploding";
        }

        @Override
        public void deliver(PointsEvent event) {
            throw new IllegalStateException("boom");
        }
    }

    @TestConfiguration
    static class Config {
        @Bean
        @Primary
        MutableClock testClock() {
            return new MutableClock(Instant.parse("2026-06-01T12:00:00Z"));
        }

        @Bean
        Exploding exploding() {
            return new Exploding();
        }

        @Bean
        Recorder recorder() {
            return new Recorder();
        }
    }

    @Autowired TaskService service;
    @Autowired TaskRepository tasks;
    @Autowired MutableClock clock;
    @Autowired Recorder recorder;
    @Autowired EventDispatcher dispatcher;
    @Autowired TaskEvents taskEvents;
    @Autowired TransactionTemplate tx;
    @Autowired ObjectMapper json;

    final TestingAuthenticationToken bob = new TestingAuthenticationToken("bob", "x", "PERM_CLAIM", "PERM_MANAGE",
            "PERM_DELETE");

    @BeforeEach
    void reset() throws Exception {
        dispatcher.awaitIdle(5000, "recorder", "service-loaded");
        recorder.events.clear();
        ServiceLoadedSink.EVENTS.clear();
    }

    private List<PointsEvent> drain() throws Exception {
        dispatcher.awaitIdle(5000, "recorder", "service-loaded");
        return List.copyOf(recorder.events);
    }

    @Test
    void sinksFromBeansAndServiceLoaderAreStarted() {
        assertThat(dispatcher.sinks()).contains("recorder", "exploding", "service-loaded");
        assertThat(ServiceLoadedSink.started).isTrue();
    }

    @Test
    void lifecycleEventsAreDeliveredDespiteAFailingSink() throws Exception {
        TaskForm form = new TaskForm();
        form.setName("Events lifecycle");
        form.setAmount(1.0);
        form.setUnit(TaskForm.Unit.DAYS);
        form.setBasePoints(10);
        form.setCap(3.0);
        Task t = service.create(bob, form);
        clock.advance(Duration.ofDays(1));
        var result = service.claim(bob, t.getSlug());   // the exploding sink must not break this
        assertThat(result.points()).isEqualTo(10);
        form.setName("Events lifecycle renamed");
        service.update(bob, t.getSlug(), form);
        service.archive(bob, t.getSlug());

        List<PointsEvent> got = drain();
        assertThat(got).extracting(PointsEvent::type).containsExactly(
                PointsEvent.TASK_CREATED, PointsEvent.TASK_CLAIMED, PointsEvent.TASK_UPDATED,
                PointsEvent.TASK_ARCHIVED);
        PointsEvent claimed = got.get(1);
        assertThat(claimed.points()).isEqualTo(10);
        assertThat(claimed.participants()).singleElement()
                .satisfies(p -> assertThat(p.name()).isEqualTo("bob"));
        assertThat(claimed.task().slug()).isEqualTo(t.getSlug());
        assertThat(claimed.task().points()).isZero(); // state right after the claim

        @SuppressWarnings("unchecked")
        Map<String, Object> body = json.readValue(claimed.json(), Map.class);
        assertThat(body).containsEntry("type", "task.claimed").containsEntry("points", 10).containsKey("task");
        assertThat(ServiceLoadedSink.EVENTS).extracting(PointsEvent::type).contains(PointsEvent.TASK_CLAIMED);
    }

    @Test
    void nothingIsDeliveredForARolledBackTransaction() throws Exception {
        Task t = tasks.save(new Task("rollback-" + System.nanoTime(), "Rollback", "", Duration.ofDays(1), 10, 3,
                clock.instant(), "seed"));
        tx.executeWithoutResult(s -> {
            taskEvents.updated(t);
            s.setRollbackOnly();
        });
        tx.executeWithoutResult(s -> taskEvents.archived(t));
        assertThat(drain()).extracting(PointsEvent::type).containsExactly(PointsEvent.TASK_ARCHIVED);
    }
}
