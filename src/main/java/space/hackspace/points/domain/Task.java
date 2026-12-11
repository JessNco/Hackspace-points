package space.hackspace.points.domain;

import java.time.Duration;
import java.time.Instant;

import java.util.ArrayList;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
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

    /** Optional data asked for at claim time. */
    @Convert(converter = ExtraFieldsConverter.class)
    @Column(nullable = false, length = 4000)
    private List<ExtraField> extraFields = new ArrayList<>();

    /** Next due time set by a "drives due" date field at the last claim; replaces lastDoneAt + interval. */
    private Instant dueOverrideAt;

    /**
     * Long-running tasks: how long a pick-up lasts before it is released automatically. 0 = an ordinary task,
     * claimed in one step. Above 0, someone picks the task up (locking in its points) and marks it done later.
     */
    @Column(nullable = false)
    private long holdSeconds;

    /** One-off: fixed points, gone once claimed ({@link #spent}) until a task manager renews it. */
    @Column(nullable = false)
    private boolean oneOff;
    @Column(nullable = false)
    private boolean spent;

    /** The current pick-up, if any (it has lapsed once {@link #heldUntil()} has passed). */
    @Column(length = 255)
    private String heldBySub;
    @Column(length = 255)
    private String heldByName;
    private Instant heldAt;
    /** Points locked in at pick-up, paid when it's marked done. */
    private Integer heldPoints;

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
        return new Points.Ramp(curve, effectiveInterval(), getDeadTime(), cap, steepness, startMultiplier);
    }

    /**
     * The interval for the current cycle: normally the configured one; when a date field set the next due time
     * (milk use-by), the time from the last claim to that date, so the curve reaches base points on that day.
     * Never shorter than the dead-time gate, so an early date can't be used to farm points.
     */
    public Duration effectiveInterval() {
        if (dueOverrideAt == null) {
            return getInterval();
        }
        Duration d = Duration.between(lastDoneAt, dueOverrideAt);
        Duration floor = gate();
        return d.compareTo(floor) < 0 ? floor : d;
    }

    /** Dead time as enforced: the configured one, at least {@link #MIN_DEAD_TIME}. */
    private Duration gate() {
        return getDeadTime().compareTo(MIN_DEAD_TIME) < 0 ? MIN_DEAD_TIME : getDeadTime();
    }

    /**
     * The earliest instant the task can be claimed again: dead time is over and it's worth at least one point
     * (see {@link Points.Ramp#lockedFor}).
     */
    public Instant claimableAt() {
        if (oneOff) {
            return lastDoneAt; // no ramp and no dead time: available whenever it isn't spent
        }
        return lastDoneAt.plus(ramp().lockedFor(basePoints, gate()));
    }

    /** Free for the taking (or, for a long-running task, for picking up): unlocked and not held by anyone. */
    public boolean isClaimable(Instant now) {
        return !spent && !isHeld(now) && !now.isBefore(claimableAt());
    }

    // ---------------------------------------------------------------- one-off tasks

    /** One-off: worth a fixed {@link #getBasePoints()} (no ramping) and gone once claimed, until renewed. */
    public boolean isOneOff() {
        return oneOff;
    }

    /** Switching between one-off and recurring always leaves the task available. */
    public void setOneOff(boolean oneOff) {
        if (this.oneOff != oneOff) {
            this.spent = false;
        }
        this.oneOff = oneOff;
    }

    /** A one-off that has been claimed: hidden from the lists until a task manager renews it. */
    public boolean isSpent() {
        return spent;
    }

    /** Make a spent one-off claimable again, for the same fixed points. */
    public void renew() {
        this.spent = false;
        release();
    }

    // ---------------------------------------------------------------- long-running tasks

    /** Long-running: picked up first, marked done later. */
    public boolean isLongRunning() {
        return holdSeconds > 0;
    }

    /** How long a pick-up lasts before it's released automatically. */
    public Duration getHoldTime() {
        return Duration.ofSeconds(holdSeconds);
    }

    public void setHoldTime(Duration hold) {
        this.holdSeconds = Math.max(0, hold.toSeconds());
    }

    /** Someone has picked it up and the pick-up hasn't lapsed. */
    public boolean isHeld(Instant now) {
        return isLongRunning() && heldBySub != null && heldAt != null && now.isBefore(heldUntil());
    }

    public boolean isHeldBy(String sub, Instant now) {
        return isHeld(now) && heldBySub.equals(sub);
    }

    /** When the current pick-up is released automatically (null if never picked up). */
    public Instant heldUntil() {
        return heldAt == null ? null : heldAt.plus(getHoldTime());
    }

    /** Lock the task for one person and lock in its points; they're paid when it's marked done. */
    public void pickUp(String sub, String name, int points, Instant now) {
        this.heldBySub = sub;
        this.heldByName = name;
        this.heldAt = now;
        this.heldPoints = points;
    }

    /** Back to the pool as it was: points carry on from when it was last actually done. */
    public void release() {
        this.heldBySub = null;
        this.heldByName = null;
        this.heldAt = null;
        this.heldPoints = null;
    }

    /** When the task is due (worth exactly its base points on the standard curves). */
    public Instant dueAt() {
        return lastDoneAt.plus(effectiveInterval());
    }

    public int currentPoints(Instant now) {
        if (!isClaimable(now)) {
            return 0;
        }
        return oneOff ? basePoints : ramp().points(basePoints, Duration.between(lastDoneAt, now));
    }

    /** Time since last done ÷ interval. 0 for one-offs: they never fall due or go overdue. */
    public double dueRatio(Instant now) {
        return oneOff ? 0 : Points.ratio(effectiveInterval(), lastDoneAt, now);
    }

    public int maxPoints() {
        return oneOff ? basePoints : (int) Math.round(basePoints * cap);
    }

    public void markDone(Instant now) {
        markDone(now, null);
    }

    /** Reset the timer; {@code nextDue} (from a "drives due" date field) overrides the next due time if given. */
    public void markDone(Instant now, Instant nextDue) {
        this.lastDoneAt = now;
        this.dueOverrideAt = oneOff ? null : nextDue;
        this.spent = oneOff;
        release();
    }

    /**
     * For a new task that has never been done: start the ramp one interval ago, so it's due now (worth its base
     * points) and can be claimed straight away, instead of starting at 0 as if just done.
     */
    public void startAsDue(Instant now) {
        this.lastDoneAt = now.minus(getInterval());
        this.dueOverrideAt = null;
    }

    public void setExtraFields(List<ExtraField> fields) {
        this.extraFields = new ArrayList<>(ExtraField.validate(fields));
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
    public List<ExtraField> getExtraFields() { return List.copyOf(extraFields); }
    public Instant getDueOverrideAt() { return dueOverrideAt; }
    public String getHeldBySub() { return heldBySub; }
    public String getHeldByName() { return heldByName; }
    public Instant getHeldAt() { return heldAt; }
    public Integer getHeldPoints() { return heldPoints; }
    public String getUmaResourceId() { return umaResourceId; }
    public void setUmaResourceId(String umaResourceId) { this.umaResourceId = umaResourceId; }
}
