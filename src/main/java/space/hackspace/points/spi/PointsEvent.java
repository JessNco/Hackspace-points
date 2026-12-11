package space.hackspace.points.spi;

import java.time.Instant;
import java.util.List;

/**
 * One event. Immutable snapshot taken inside the transaction that caused it.
 *
 * @param id           unique event id (UUID), e.g. for de-duplication downstream
 * @param type         one of the {@code TASK_*} constants, e.g. {@code task.claimed}
 * @param occurredAt   when it happened
 * @param task         the task's state right after the event
 * @param participants who claimed it ({@code task.claimed} only, otherwise empty). Joint claims list everyone.
 * @param points       points awarded in total ({@code task.claimed}), otherwise null
 * @param json         the whole event as JSON (the payload the MQTT and generic webhook sinks send)
 */
public record PointsEvent(String id, String type, Instant occurredAt, TaskSnapshot task,
                          List<Participant> participants, Integer points, String json) {

    public static final String TASK_CREATED = "task.created";
    public static final String TASK_UPDATED = "task.updated";
    public static final String TASK_ARCHIVED = "task.archived";
    public static final String TASK_CLAIMED = "task.claimed";
    /** Dead time is over: the task can be claimed again. */
    public static final String TASK_CLAIMABLE = "task.claimable";
    /** The task's interval has elapsed (points reached the base value). */
    public static final String TASK_DUE = "task.due";
    /** Points reached the cap. */
    public static final String TASK_MAXED = "task.maxed";

    /**
     * Long-running task picked up: {@code participants} is the holder, {@code points} what they'll get when they
     * mark it done (locked in now). It's then claimed as usual with {@code task.claimed}.
     */
    public static final String TASK_STARTED = "task.started";
    /** A picked-up task was given back unfinished ({@code participants}: who had it, with 0 points). */
    public static final String TASK_RELEASED = "task.released";

    /** A one-off that had been claimed was made available again by a task manager. */
    public static final String TASK_RENEWED = "task.renewed";

    public static final List<String> TYPES = List.of(TASK_CREATED, TASK_UPDATED, TASK_ARCHIVED, TASK_CLAIMED,
            TASK_CLAIMABLE, TASK_DUE, TASK_MAXED, TASK_STARTED, TASK_RELEASED, TASK_RENEWED);

    /** {@code task.claimed} → {@code claimed}. */
    public String shortType() {
        return type.startsWith("task.") ? type.substring(5) : type;
    }

    /**
     * @param url public task URL, or null when no public base URL is configured
     */
    public record TaskSnapshot(String slug, String name, String url, int points, int basePoints, int maxPoints,
                               double dueRatio, boolean claimable, Instant claimableAt, Instant lastDoneAt,
                               long intervalSeconds, boolean archived) {
    }

    /**
     * @param sub    stable user id from the identity provider
     * @param name   display name
     * @param points points this participant received
     */
    public record Participant(String sub, String name, int points) {
    }
}
