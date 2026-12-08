package space.hackspace.points.domain;

import java.time.Instant;

import jakarta.persistence.Column;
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
        @Index(name = "completion_user_done", columnList = "userSub, doneAt")})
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

    protected Completion() {
    }

    public Completion(Task task, String userSub, String userName, int points, Instant doneAt) {
        this.task = task;
        this.userSub = userSub;
        this.userName = userName;
        this.points = points;
        this.doneAt = doneAt;
    }

    public Long getId() { return id; }
    public Task getTask() { return task; }
    public String getUserSub() { return userSub; }
    public String getUserName() { return userName; }
    public int getPoints() { return points; }
    public Instant getDoneAt() { return doneAt; }
}
