package space.hackspace.points.events;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import space.hackspace.points.domain.Task;
import space.hackspace.points.domain.TaskRepository;
import space.hackspace.points.spi.PointsEvent;

/**
 * Emits the time-based events: {@code task.claimable} (dead time over), {@code task.due} (interval elapsed),
 * {@code task.maxed} (points at the cap) and {@code task.released} (a long-running task's pick-up ran out of
 * time; see {@link #releaseIfLapsed}).
 * <p>
 * Safe with any number of instances: the state lives in {@code task_alert}, and each transition is claimed with a
 * compare-and-set {@code UPDATE ... WHERE task_id = ? AND cycle_start = <old> AND level = <old>}, which also requires
 * the task's {@code last_done_at} to still be the one the level was computed from (a claim committed between the
 * read and the UPDATE makes it fail, so no stale due/maxed). Only the instance whose UPDATE changes the row emits;
 * the event is published in the same transaction, so it goes out only if the claim commits.
 * <p>
 * {@code task.claimable} is only announced for tasks with a configured dead time: the one-minute double-press
 * floor alone is not worth a notification after every claim.
 * <p>
 * Tasks are tracked from the first scan that sees them: levels already reached at that point are recorded without
 * announcing them (no flood of alerts when this is first deployed).
 */
@Component
public class TaskAlertScanner {

    private static final Logger log = LoggerFactory.getLogger(TaskAlertScanner.class);

    static final int NONE = 0, CLAIMABLE = 1, DUE = 2, MAXED = 3;
    private static final String[] TYPES = {null, PointsEvent.TASK_CLAIMABLE, PointsEvent.TASK_DUE,
            PointsEvent.TASK_MAXED};

    private record State(OffsetDateTime cycleStart, int level) {
    }

    private final TaskRepository tasks;
    private final JdbcTemplate jdbc;
    private final TaskEvents events;
    private final Clock clock;
    private final TransactionTemplate tx;
    private final TransactionTemplate newTx;
    /** Test seam: runs between reading the state and the compare-and-set UPDATE. */
    volatile java.util.function.LongConsumer beforeCompareAndSet = id -> { };

    public TaskAlertScanner(TaskRepository tasks, JdbcTemplate jdbc, TaskEvents events, Clock clock,
                            PlatformTransactionManager txm) {
        this.tasks = tasks;
        this.jdbc = jdbc;
        this.events = events;
        this.clock = clock;
        this.tx = new TransactionTemplate(txm);
        this.newTx = new TransactionTemplate(txm);
        this.newTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    static int level(Task t, Instant now) {
        if (t.isOneOff()) {
            return NONE; // fixed points, no schedule: never "claimable again", due or maxed
        }
        if (t.getCap() > 0 && t.dueRatio(now) >= t.getCap()) {
            return MAXED;
        }
        if (t.dueRatio(now) >= 1) {
            return DUE;
        }
        return announcesClaimable(t) && t.isClaimable(now) ? CLAIMABLE : NONE;
    }

    /** Only a configured dead time (not the one-minute floor every task has) makes "claimable again" news. */
    static boolean announcesClaimable(Task t) {
        return t.getDeadTime().isPositive();
    }

    /** One pass over all active tasks. Returns the number of events this instance emitted. */
    public int scan() {
        Instant now = clock.instant();
        List<Long> ids = tx.execute(s -> tasks.findByArchivedFalse().stream().map(Task::getId).toList());
        int emitted = 0;
        for (Long id : ids) {
            try {
                emitted += scanTask(id, now);
            } catch (RuntimeException e) {
                log.warn("Alert scan failed for task {}: {}", id, e.toString());
            }
        }
        return emitted;
    }

    int scanTask(long taskId, Instant now) {
        Integer n = tx.execute(s -> {
            Task t = tasks.findById(taskId).orElse(null);
            if (t == null || t.isArchived()) {
                return 0;
            }
            int released = releaseIfLapsed(t, now);
            OffsetDateTime cycle = OffsetDateTime.ofInstant(t.getLastDoneAt(), ZoneOffset.UTC);
            int target = level(t, now);
            State old = read(taskId);
            if (old == null) {
                insert(taskId, cycle, target);
                return released;
            }
            boolean sameCycle = old.cycleStart().toInstant().equals(t.getLastDoneAt());
            int from = sameCycle ? old.level() : NONE;
            if (sameCycle && target == old.level()) {
                return released;
            }
            beforeCompareAndSet.accept(taskId);
            int changed = jdbc.update("update task_alert set cycle_start = ?, level = ? "
                            + "where task_id = ? and cycle_start = ? and level = ? "
                            + "and exists (select 1 from task where id = ? and last_done_at = ?)",
                    cycle, target, taskId, old.cycleStart(), old.level(), taskId, cycle);
            if (changed != 1) {
                return released; // another instance claimed this transition, or the task was claimed meanwhile
            }
            int count = released;
            for (int lvl = from + 1; lvl <= target; lvl++) {
                if (lvl == CLAIMABLE && !announcesClaimable(t)) {
                    continue;
                }
                events.publish(TYPES[lvl], t, List.of(), null);
                count++;
            }
            return count;
        });
        return n == null ? 0 : n;
    }

    /**
     * A long-running task's pick-up whose hold time has passed: clear it and announce {@code task.released}.
     * The task already counts as free once the time is up; this makes it official and tells everyone. The clear is
     * a compare-and-set on the exact pick-up (holder and time), so of several instances exactly one emits, and a
     * pick-up made, released or completed meanwhile is left alone. It bumps the JPA version so a request still
     * holding the old row can't write it back. The managed entity is left untouched (it would fail its version
     * check); it already reports the task as free.
     */
    private int releaseIfLapsed(Task t, Instant now) {
        if (t.getHeldBySub() == null || t.getHeldAt() == null || t.isHeld(now)) {
            return 0;
        }
        int changed = jdbc.update("update task set held_by_sub = null, held_by_name = null, held_at = null, "
                        + "held_points = null, version = version + 1 where id = ? and held_by_sub = ? and held_at = ?",
                t.getId(), t.getHeldBySub(), OffsetDateTime.ofInstant(t.getHeldAt(), ZoneOffset.UTC));
        if (changed != 1) {
            return 0;
        }
        events.publish(PointsEvent.TASK_RELEASED, t,
                List.of(new PointsEvent.Participant(t.getHeldBySub(), t.getHeldByName(), 0)), null);
        return 1;
    }

    private State read(long taskId) {
        List<State> rows = jdbc.query("select cycle_start, level from task_alert where task_id = ?",
                (rs, i) -> new State(rs.getObject(1, OffsetDateTime.class), rs.getInt(2)), taskId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /** First sighting. Own transaction: on Postgres a duplicate-key error would poison the outer one. */
    private void insert(long taskId, OffsetDateTime cycle, int level) {
        try {
            newTx.executeWithoutResult(s -> jdbc.update(
                    "insert into task_alert (task_id, cycle_start, level) values (?, ?, ?)", taskId, cycle, level));
        } catch (DataIntegrityViolationException e) {
            log.debug("task_alert row for {} inserted by another instance", taskId);
        }
    }
}
