package space.hackspace.points.service;

import java.text.Normalizer;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;

import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import space.hackspace.points.domain.Completion;
import space.hackspace.points.domain.CompletionRepository;
import space.hackspace.points.domain.Curve;
import space.hackspace.points.domain.LeaderboardEntry;
import space.hackspace.points.domain.Points;
import space.hackspace.points.domain.Task;
import space.hackspace.points.domain.TaskRepository;
import space.hackspace.points.security.CurrentUser;
import space.hackspace.points.security.Perm;
import space.hackspace.points.security.TaskAuthz;
import space.hackspace.points.security.TaskResourceRegistry;

/** All mutations go through here, and every one checks {@link TaskAuthz} first. */
@Service
public class TaskService {

    public record ClaimResult(Task task, int points, String who, Completion completion) {
    }

    private final TaskRepository tasks;
    private final CompletionRepository completions;
    private final TaskAuthz authz;
    private final TaskResourceRegistry registry;
    private final Clock clock;
    private final EntityManager em;

    public TaskService(TaskRepository tasks, CompletionRepository completions, TaskAuthz authz,
                       TaskResourceRegistry registry, Clock clock, EntityManager em) {
        this.em = em;
        this.tasks = tasks;
        this.completions = completions;
        this.authz = authz;
        this.registry = registry;
        this.clock = clock;
    }

    public Instant now() {
        return clock.instant();
    }

    @Transactional(readOnly = true)
    public List<Task> listByPoints() {
        Instant now = now();
        return tasks.findByArchivedFalse().stream()
                .sorted(Comparator.comparingInt((Task t) -> -t.currentPoints(now))
                        .thenComparing(t -> t.getName().toLowerCase(Locale.ROOT)))
                .toList();
    }

    @Transactional(readOnly = true)
    public Task get(String slug) {
        return tasks.findBySlugAndArchivedFalse(slug)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No such task"));
    }

    @Transactional(readOnly = true)
    public List<Completion> history(Task task, int limit) {
        return completions.findByTaskOrderByDoneAtDesc(task, PageRequest.of(0, limit));
    }

    @Transactional(readOnly = true)
    public List<Completion> recent(int limit) {
        return completions.recent(PageRequest.of(0, limit));
    }

    @Transactional(readOnly = true)
    public List<LeaderboardEntry> leaderboard(Duration window) {
        Instant since = window == null ? Instant.EPOCH : now().minus(window);
        return completions.leaderboard(since, PageRequest.of(0, 25));
    }

    public Set<Perm> permissionsOn(Authentication auth, Task task) {
        return authz.permissionsOn(auth, task);
    }

    public boolean canCreate(Authentication auth) {
        return CurrentUser.of(auth) != null && authz.canCreate(auth);
    }

    public void canCreateOrThrow(Authentication auth) {
        authz.requireCreate(auth);
    }

    public void require(Authentication auth, String slug, Perm perm) {
        authz.require(auth, get(slug), perm);
    }

    @Transactional
    public Task create(Authentication auth, TaskForm form) {
        authz.requireCreate(auth);
        checkInterval(form);
        Task t = new Task(uniqueSlug(form.getName()), form.getName(), form.getDescription(), form.interval(),
                form.getBasePoints(), form.getCap(), now(), CurrentUser.of(auth).sub());
        // new tasks: logistic with some dead time unless the form says otherwise
        t.configureRamp(
                form.getCurve() == null ? Curve.LOGISTIC : form.getCurve(),
                form.deadTime() == null ? Points.defaultDeadTime(form.interval()) : form.deadTime(),
                form.getSteepness() == null ? Points.DEFAULT_STEEPNESS : form.getSteepness(),
                form.getStartMultiplier() == null ? Points.DEFAULT_START_MULTIPLIER : form.getStartMultiplier());
        tasks.save(t);
        registry.created(t);
        return t;
    }

    @Transactional
    public Task update(Authentication auth, String slug, TaskForm form) {
        Task t = get(slug);
        authz.require(auth, t, Perm.MANAGE);
        checkInterval(form);
        // the slug is never touched: printed URLs stay valid after renames
        t.update(form.getName(), form.getDescription(), form.interval(), form.getBasePoints(), form.getCap());
        // curve fields left out of the request stay as they were
        t.configureRamp(
                form.getCurve() == null ? t.getCurve() : form.getCurve(),
                form.deadTime() != null ? form.deadTime()
                        : t.getDeadTime().compareTo(form.interval()) > 0 ? form.interval() : t.getDeadTime(),
                form.getSteepness() == null ? t.getSteepness() : form.getSteepness(),
                form.getStartMultiplier() == null ? t.getStartMultiplier() : form.getStartMultiplier());
        return t;
    }

    @Transactional
    public void archive(Authentication auth, String slug) {
        Task t = get(slug);
        authz.require(auth, t, Perm.DELETE);
        t.archive();
        registry.archived(t);
    }

    /**
     * Award whatever has built up and reset the timer. The permission check happens before taking the row lock
     * (it may be a network call in UMA mode); points are computed under the lock so concurrent claims can't
     * both take the pot.
     */
    @Transactional
    public ClaimResult claim(Authentication auth, String slug) {
        Task t = get(slug);
        authz.require(auth, t, Perm.CLAIM);
        CurrentUser who = CurrentUser.of(auth);
        // Re-read under a row lock: the copy loaded above may be stale if someone else claimed meanwhile.
        em.refresh(t, LockModeType.PESSIMISTIC_WRITE);
        if (t.isArchived()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No such task");
        }
        Instant now = now();
        if (!t.isClaimable(now)) {
            // checked under the lock: of two simultaneous presses exactly one wins, the other lands here
            throw new NotClaimableException(t.getSlug(), t.claimableAt());
        }
        int points = t.currentPoints(now);
        Completion c = completions.save(new Completion(t, who.sub(), who.displayName(), points, now));
        t.markDone(now);
        return new ClaimResult(t, points, who.displayName(), c);
    }

    /** All completions recorded by the same button press (just this one for a solo claim). */
    @Transactional(readOnly = true)
    public List<Completion> claimGroup(Completion c) {
        return List.of(c);
    }

    /** When the task was last done before this claim (or created, if never). */
    @Transactional(readOnly = true)
    public Instant previousDoneAt(Task task, Completion c, List<Completion> group) {
        Completion prev = completions.findFirstByTaskAndDoneAtBeforeOrderByDoneAtDesc(task, c.getDoneAt());
        return prev == null ? task.getCreatedAt() : prev.getDoneAt();
    }

    /** Extra data recorded with a claim, as display lines ("Use by: 12 Dec"). */
    public List<String> extraDataLines(Task task, Completion c) {
        return List.of();
    }

    private static void checkInterval(TaskForm form) {
        if (form.interval().compareTo(Duration.ofMinutes(1)) < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Interval must be at least a minute");
        }
        if (!form.isDeadTimeValid()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Dead time can't be longer than the interval");
        }
    }

    String uniqueSlug(String name) {
        String base = Normalizer.normalize(name, Normalizer.Form.NFKD)
                .toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", "-")
                .replaceAll("^-+|-+$", "");
        if (base.length() > 48) {
            base = base.substring(0, 48).replaceAll("-+$", "");
        }
        if (base.isEmpty() || base.equals("new")) {
            base = "task";
        }
        String slug = base;
        for (int n = 2; tasks.existsBySlug(slug); n++) {
            slug = base + "-" + n;
        }
        return slug;
    }
}
