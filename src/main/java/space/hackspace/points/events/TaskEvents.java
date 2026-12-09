package space.hackspace.points.events;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.ObjectMapper;

import space.hackspace.points.domain.Task;
import space.hackspace.points.security.CurrentUser;
import space.hackspace.points.spi.PointsEvent;
import space.hackspace.points.spi.PointsEvent.Participant;
import space.hackspace.points.spi.PointsEvent.TaskSnapshot;

/**
 * Publish calls for the domain. Call inside the transaction that makes the change: the event snapshot is taken
 * now, and {@link EventDispatcher} hands it to the sinks only after that transaction commits (nothing is sent for
 * rolled-back changes). Never throws.
 */
@Component
public class TaskEvents {

    private static final Logger log = LoggerFactory.getLogger(TaskEvents.class);

    private final ApplicationEventPublisher publisher;
    private final ObjectMapper json;
    private final Clock clock;
    private final String baseUrl;

    public TaskEvents(ApplicationEventPublisher publisher, ObjectMapper json, Clock clock, Environment env) {
        this.publisher = publisher;
        this.json = json;
        this.clock = clock;
        String url = env.getProperty("hackspace.public-base-url", "");
        this.baseUrl = url.isBlank() ? null : url.replaceAll("/+$", "");
    }

    public void created(Task t) {
        publish(PointsEvent.TASK_CREATED, t, List.of(), null);
    }

    public void updated(Task t) {
        publish(PointsEvent.TASK_UPDATED, t, List.of(), null);
    }

    public void archived(Task t) {
        publish(PointsEvent.TASK_ARCHIVED, t, List.of(), null);
    }

    /** Single claimer (until joint claims arrive). */
    public void claimed(Task t, int points, CurrentUser who) {
        claimed(t, points, List.of(new Participant(who.sub(), who.displayName(), points)));
    }

    public void claimed(Task t, int totalPoints, List<Participant> participants) {
        publish(PointsEvent.TASK_CLAIMED, t, participants, totalPoints);
    }

    public void publish(String type, Task t, List<Participant> participants, Integer points) {
        try {
            publisher.publishEvent(build(type, t, participants, points, clock.instant()));
        } catch (RuntimeException | com.fasterxml.jackson.core.JsonProcessingException e) {
            log.warn("Could not publish {} for task {}: {}", type, t.getSlug(), e.toString());
        }
    }

    PointsEvent build(String type, Task t, List<Participant> participants, Integer points, Instant now)
            throws com.fasterxml.jackson.core.JsonProcessingException {
        var task = new TaskSnapshot(t.getSlug(), t.getName(), baseUrl == null ? null : baseUrl + "/t/" + t.getSlug(),
                t.currentPoints(now), t.getBasePoints(), t.maxPoints(), round(t.dueRatio(now)),
                t.isClaimable(now), t.claimableAt(), t.getLastDoneAt(), t.getInterval().toSeconds(), t.isArchived());
        String id = UUID.randomUUID().toString();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("id", id);
        body.put("type", type);
        body.put("occurredAt", now);
        body.put("task", task);
        if (!participants.isEmpty()) {
            body.put("participants", participants);
        }
        if (points != null) {
            body.put("points", points);
        }
        return new PointsEvent(id, type, now, task, List.copyOf(participants), points,
                json.writeValueAsString(body));
    }

    private static double round(double v) {
        return Math.round(v * 1000) / 1000.0;
    }
}
