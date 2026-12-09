package space.hackspace.points.domain;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

@Entity
@Table(name = "completion", indexes = {
        @Index(name = "completion_task_done", columnList = "task_id, doneAt"),
        @Index(name = "completion_user_done", columnList = "userSub, doneAt"),
        @Index(name = "completion_claim_group", columnList = "claimGroupId")})
public class Completion {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "task_id")
    private Task task;

    /** Stable identity from the IdP ("sub" claim). The leaderboard groups by this. */
    @Column(nullable = false, length = 255)
    private String userSub;

    /** Display name at the time of the claim. */
    @Column(nullable = false, length = 255)
    private String userName;

    @Column(nullable = false)
    private int points;

    @Column(nullable = false)
    private Instant doneAt;

    /** Shared by all participants' rows of one claim (joint claims). Null on rows from before joint claims. */
    @Column(length = 36)
    private String claimGroupId;

    /** Who pressed the button. Equal to {@link #userSub} on the claimer's own row. */
    @Column(nullable = false, length = 255)
    private String claimerSub;

    /** Values of the task's extra fields at claim time, by field key (claimer's row only). */
    @Convert(converter = JsonMapConverter.class)
    @Column(nullable = false, length = 4000)
    private Map<String, String> data = new LinkedHashMap<>();

    protected Completion() {
    }

    public Completion(Task task, String userSub, String userName, int points, Instant doneAt) {
        this(task, userSub, userName, points, doneAt, null, userSub);
    }

    public Completion(Task task, String userSub, String userName, int points, Instant doneAt, String claimGroupId,
                      String claimerSub) {
        this.task = task;
        this.userSub = userSub;
        this.userName = userName;
        this.points = points;
        this.doneAt = doneAt;
        this.claimGroupId = claimGroupId;
        this.claimerSub = claimerSub;
    }

    /** True on the row of the member who made the claim (as opposed to a co-claimer's row). */
    public boolean isClaimer() {
        return userSub.equals(claimerSub);
    }

    public Long getId() { return id; }
    public Task getTask() { return task; }
    public String getUserSub() { return userSub; }
    public String getUserName() { return userName; }
    public int getPoints() { return points; }
    public Instant getDoneAt() { return doneAt; }
    public String getClaimGroupId() { return claimGroupId; }
    public String getClaimerSub() { return claimerSub; }
    public Map<String, String> getData() { return Map.copyOf(data); }
    public void setData(Map<String, String> data) { this.data = new LinkedHashMap<>(data); }
}
