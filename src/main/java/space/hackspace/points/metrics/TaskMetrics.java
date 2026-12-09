package space.hackspace.points.metrics;

import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.ToDoubleFunction;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import io.micrometer.core.instrument.FunctionCounter;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.MultiGauge;
import io.micrometer.core.instrument.Tags;
import io.micrometer.prometheusmetrics.PrometheusConfig;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;

import space.hackspace.points.domain.Task;
import space.hackspace.points.domain.TaskRepository;

/**
 * Task-level metrics, registered in two places:
 * <ul>
 *   <li>Boot's registry: served with all JVM/app metrics on the management port ({@code /actuator/prometheus}).</li>
 *   <li>A private {@link PrometheusMeterRegistry} (deliberately not a bean, or Boot's Prometheus auto-config would
 *       back off) holding <b>only</b> these meters: served publicly at {@code GET /metrics}.</li>
 * </ul>
 * All values come from the database (refreshed every few seconds), so every instance reports the same global
 * numbers and nothing resets on restart. With several instances, don't sum them: use {@code max}.
 */
@Component
public class TaskMetrics {

    private static final Logger log = LoggerFactory.getLogger(TaskMetrics.class);

    record TaskRow(String slug, int points, double dueRatio, boolean claimable, long claims, long pointsAwarded) {
    }

    private final PrometheusMeterRegistry publicRegistry = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
    private final List<MeterRegistry> registries;
    private final TaskRepository tasks;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final Clock clock;

    private final List<Gauges> gauges;
    private final AtomicReference<Map<String, TaskRow>> rows = new AtomicReference<>(Map.of());
    private volatile long totalAwarded;
    private final Map<String, List<Meter>> perTaskCounters = new ConcurrentHashMap<>();
    private volatile long lastRefresh;

    public TaskMetrics(MeterRegistry bootRegistry, TaskRepository tasks, JdbcTemplate jdbc, TransactionTemplate tx,
                       Clock clock) {
        this.registries = List.of(bootRegistry, publicRegistry);
        this.tasks = tasks;
        this.jdbc = jdbc;
        this.tx = tx;
        this.clock = clock;
        this.gauges = List.of(
                gauge("hackspace.task.points", "Points a claim would earn right now", null),
                gauge("hackspace.task.due.ratio", "Time since last done / interval (1 = due)", null),
                gauge("hackspace.task.claimable", "1 if the task can be claimed now", null));
        for (MeterRegistry r : registries) {
            FunctionCounter.builder("hackspace.points.awarded", this, m -> m.totalAwarded)
                    .description("Points awarded by all claims, all tasks (incl. removed ones)")
                    .register(r);
        }
    }

    /** The same rows are bound to a MultiGauge in each registry. */
    private record Gauges(MultiGauge boot, MultiGauge pub) {
    }

    private Gauges gauge(String name, String description, String unit) {
        return new Gauges(
                MultiGauge.builder(name).description(description).baseUnit(unit).register(registries.get(0)),
                MultiGauge.builder(name).description(description).baseUnit(unit).register(publicRegistry));
    }

    /** Re-reads the database and updates every meter in both registries. */
    @Scheduled(initialDelay = 0, fixedDelayString = "${hackspace.metrics.refresh-interval:15s}")
    public synchronized void refresh() {
        try {
            Instant now = clock.instant();
            Map<String, long[]> claims = new HashMap<>();
            // a joint claim is one row per participant sharing claim_group_id: count it once (rows from before
            // joint claims have no group and count one each); points still sum over every row
            jdbc.query("select t.slug, count(distinct c.claim_group_id) "
                            + "+ count(case when c.claim_group_id is null then c.id end), "
                            + "coalesce(sum(c.points), 0) from task t "
                            + "left join completion c on c.task_id = t.id where t.archived = false group by t.slug",
                    rs -> {
                        claims.put(rs.getString(1), new long[] {rs.getLong(2), rs.getLong(3)});
                    });
            Long total = jdbc.queryForObject("select coalesce(sum(points), 0) from completion", Long.class);
            Map<String, TaskRow> next = new HashMap<>();
            List<Task> active = tx.execute(s -> tasks.findByArchivedFalse());
            for (Task t : active) {
                long[] c = claims.getOrDefault(t.getSlug(), new long[2]);
                next.put(t.getSlug(), new TaskRow(t.getSlug(), t.currentPoints(now), t.dueRatio(now),
                        t.isClaimable(now), c[0], c[1]));
            }
            rows.set(Map.copyOf(next));
            totalAwarded = total == null ? 0 : total;
            bind(gauges.get(0), TaskRow::points);
            bind(gauges.get(1), TaskRow::dueRatio);
            bind(gauges.get(2), r -> r.claimable() ? 1 : 0);
            syncCounters(next.keySet());
            lastRefresh = System.currentTimeMillis();
        } catch (RuntimeException e) {
            log.warn("Task metrics refresh failed: {}", e.toString());
        }
    }

    private void bind(Gauges g, ToDoubleFunction<TaskRow> value) {
        List<MultiGauge.Row<?>> list = rows.get().values().stream()
                .<MultiGauge.Row<?>>map(r -> MultiGauge.Row.of(Tags.of("task", r.slug()), () -> value.applyAsDouble(
                        rows.get().getOrDefault(r.slug(), r))))
                .toList();
        g.boot().register(list, true);
        g.pub().register(list, true);
    }

    /** Per-task counters (claims, points awarded): add new tasks, remove archived ones, in both registries. */
    private void syncCounters(Set<String> active) {
        for (String slug : active) {
            perTaskCounters.computeIfAbsent(slug, s -> registries.stream().<Meter>mapMulti((r, out) -> {
                out.accept(FunctionCounter.builder("hackspace.claims", this, m -> m.row(s, TaskRow::claims))
                        .description("Claims of this task").tag("task", s).register(r));
                out.accept(FunctionCounter.builder("hackspace.task.points.awarded", this,
                                m -> m.row(s, TaskRow::pointsAwarded))
                        .description("Points awarded for this task").tag("task", s).register(r));
            }).toList());
        }
        for (String slug : Set.copyOf(perTaskCounters.keySet())) {
            if (!active.contains(slug)) {
                for (Meter m : perTaskCounters.remove(slug)) {
                    registries.forEach(r -> r.remove(m));
                }
            }
        }
    }

    private double row(String slug, ToDoubleFunction<TaskRow> f) {
        TaskRow r = rows.get().get(slug);
        return r == null ? 0 : f.applyAsDouble(r);
    }

    /** Prometheus text exposition of the task metrics only (refreshed if older than 5s). */
    public String scrapePublic(String contentType) {
        if (System.currentTimeMillis() - lastRefresh > 5000) {
            refresh();
        }
        return publicRegistry.scrape(contentType);
    }
}
