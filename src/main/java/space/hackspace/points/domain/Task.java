package space.hackspace.points.domain;

import java.time.Duration;
import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

@Entity
@Table(name = "task")
public class Task {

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

    public int currentPoints(Instant now) {
        return Points.current(basePoints, Duration.ofSeconds(intervalSeconds), lastDoneAt, now, cap);
    }

    public double dueRatio(Instant now) {
        return Points.ratio(Duration.ofSeconds(intervalSeconds), lastDoneAt, now);
    }

    public int maxPoints() {
        return (int) Math.round(basePoints * cap);
    }

    // Placeholder for the A/C contract (end of dead time); stream A's real dead-time version replaces these.
    public Instant claimableAt() {
        return lastDoneAt.plus(Duration.ofMinutes(1));
    }

    public boolean isClaimable(Instant now) {
        return !now.isBefore(claimableAt());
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
    public String getUmaResourceId() { return umaResourceId; }
    public void setUmaResourceId(String umaResourceId) { this.umaResourceId = umaResourceId; }
}
