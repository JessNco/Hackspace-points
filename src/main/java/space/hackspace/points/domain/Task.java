package space.hackspace.points.domain;

import java.time.Duration;
import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

@Entity
@Table(name = "task")
public class Task {

    /** Server-side floor on dead time, whatever the task says: guards against double presses. */
    public static final Duration MIN_DEAD_TIME = Duration.ofMinutes(1);

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** Permanent URL key. Never changes after creation so printed links / QR codes keep working. */
    @Column(nullable = false, unique = true, updatable = false, length = 64)
    private String slug;

    @Column(nullable = false, length = 80)
    private String name;

    @Column(nullable = false, length = 1000)
    private String description = "";

    @Column(nullable = false)
    private long intervalSeconds;

    @Column(nullable = false)
    private int basePoints;

    @Column(nullable = false)
    private double cap = 3.0;

    @Column(nullable = false)
    private Instant lastDoneAt;

    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    @Column(nullable = false, length = 255)
    private String createdBy;

    @Column(nullable = false)
    private boolean archived;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Curve curve = Curve.LINEAR;

    /** No points and no claims for this long after a claim (at least {@link #MIN_DEAD_TIME} is always enforced). */
    @Column(nullable = false)
    private long deadTimeSeconds;

    /** Logistic steepness k. */
    @Column(nullable = false)
    private double steepness = Points.DEFAULT_STEEPNESS;

    /** Exponential: multiplier right when dead time ends. */
    @Column(nullable = false)
    private double startMultiplier = Points.DEFAULT_START_MULTIPLIER;

    /** Keycloak UMA resource id, when running in UMA mode. */
    @Column(length = 64)
    private String umaResourceId;

    @Version
    private long version;

    protected Task() {
    }

    public Task(String slug, String name, String description, Duration interval, int basePoints, double cap,
                Instant now, String createdBy) {
        this.slug = slug;
        this.createdAt = now;
        this.lastDoneAt = now; // new tasks start at 0 points and ramp
        this.createdBy = createdBy;
        update(name, description, interval, basePoints, cap);
    }

    public void update(String name, String description, Duration interval, int basePoints, double cap) {
        this.name = name;
        this.description = description == null ? "" : description;
        this.intervalSeconds = interval.toSeconds();
        this.basePoints = basePoints;
        this.cap = cap;
    }

    /** Curve shape and dead time. The constructor leaves a task LINEAR with no dead time. */
    public void configureRamp(Curve curve, Duration deadTime, double steepness, double startMultiplier) {
        this.curve = curve;
        this.deadTimeSeconds = Math.max(0, deadTime.toSeconds());
        this.steepness = steepness;
        this.startMultiplier = startMultiplier;
    }

    public Points.Ramp ramp() {
        return new Points.Ramp(curve, getInterval(), getDeadTime(), cap, steepness, startMultiplier);
    }

    /** End of dead time: the earliest instant the task can be claimed again. */
    public Instant claimableAt() {
        Duration gate = getDeadTime().compareTo(MIN_DEAD_TIME) < 0 ? MIN_DEAD_TIME : getDeadTime();
        return lastDoneAt.plus(gate);
    }

    public boolean isClaimable(Instant now) {
        return !now.isBefore(claimableAt());
    }

    /** When the task is due (worth exactly its base points on the standard curves). */
    public Instant dueAt() {
        return lastDoneAt.plus(getInterval());
    }

    public int currentPoints(Instant now) {
        return isClaimable(now) ? ramp().points(basePoints, Duration.between(lastDoneAt, now)) : 0;
    }

    public double dueRatio(Instant now) {
        return Points.ratio(Duration.ofSeconds(intervalSeconds), lastDoneAt, now);
    }

    public int maxPoints() {
        return (int) Math.round(basePoints * cap);
    }

    public void markDone(Instant now) {
        this.lastDoneAt = now;
    }

    public void archive() {
        this.archived = true;
    }

    public Long getId() { return id; }
    public String getSlug() { return slug; }
    public String getName() { return name; }
    public String getDescription() { return description; }
    public Duration getInterval() { return Duration.ofSeconds(intervalSeconds); }
    public int getBasePoints() { return basePoints; }
    public double getCap() { return cap; }
    public Instant getLastDoneAt() { return lastDoneAt; }
    public Instant getCreatedAt() { return createdAt; }
    public String getCreatedBy() { return createdBy; }
    public boolean isArchived() { return archived; }
    public Curve getCurve() { return curve; }
    public Duration getDeadTime() { return Duration.ofSeconds(deadTimeSeconds); }
    public double getSteepness() { return steepness; }
    public double getStartMultiplier() { return startMultiplier; }
    public String getUmaResourceId() { return umaResourceId; }
    public void setUmaResourceId(String umaResourceId) { this.umaResourceId = umaResourceId; }
}
