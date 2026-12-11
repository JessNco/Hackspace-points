package space.hackspace.points.service;

import java.text.Normalizer;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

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
import space.hackspace.points.domain.ExtraField;
import space.hackspace.points.domain.LeaderboardEntry;
import space.hackspace.points.domain.Member;
import space.hackspace.points.domain.MemberRepository;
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

    /**
     * @param points       what the claimer got (their share, for a joint claim)
     * @param completion   the claimer's own row
     * @param participants every row of this claim, claimer first
     */
    public record ClaimResult(Task task, int points, String who, Completion completion,
                              List<Completion> participants) {
        public int pot() {
            return participants.stream().mapToInt(Completion::getPoints).sum();
        }
    }

    /** Most co-claimers on one claim. */
    public static final int MAX_CO_CLAIMERS = 10;

    private final TaskRepository tasks;
    private final CompletionRepository completions;
    private final TaskAuthz authz;
    private final TaskResourceRegistry registry;
    private final Clock clock;
    private final EntityManager em;
    @org.springframework.beans.factory.annotation.Autowired private space.hackspace.points.events.TaskEvents events;
    private final MemberRepository members;
    private final LocalZone zone;

    public TaskService(TaskRepository tasks, CompletionRepository completions, TaskAuthz authz,
                       TaskResourceRegistry registry, Clock clock, EntityManager em, MemberRepository members,
                       LocalZone zone) {
        this.em = em;
        this.zone = zone;
        this.members = members;
        this.tasks = tasks;
        this.completions = completions;
        this.authz = authz;
        this.registry = registry;
        this.clock = clock;
    }

    public Instant now() {
        return clock.instant();
    }

    /** Every task people can do: excludes one-offs that have been claimed (spent) until they're renewed. */
    @Transactional(readOnly = true)
    public List<Task> listByPoints() {
        Instant now = now();
        return tasks.findByArchivedFalse().stream()
                .filter(t -> !t.isSpent())
                .sorted(Comparator.comparingInt((Task t) -> -t.currentPoints(now))
                        .thenComparing(t -> t.getName().toLowerCase(Locale.ROOT)))
                .toList();
    }

    /** One-offs that have been claimed and are waiting for a task manager to renew them, most recently done first. */
    @Transactional(readOnly = true)
    public List<Task> spentOneOffs() {
        return tasks.findByArchivedFalse().stream()
                .filter(Task::isSpent)
                .sorted(Comparator.comparing(Task::getLastDoneAt).reversed())
                .toList();
    }

    /**
     * Make a claimed one-off available again, for its fixed points (edit it first to change them). Task managers
     * only. 409 if it's already available.
     */
    @Transactional
    public Task renew(Authentication auth, String slug) {
        Task t = get(slug);
        authz.require(auth, t, Perm.MANAGE);
        em.refresh(t, LockModeType.PESSIMISTIC_WRITE);
        if (!t.isOneOff()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Only one-off tasks can be renewed");
        }
        if (!t.isSpent()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This one-off is already up for grabs");
        }
        t.renew();
        events.publish(space.hackspace.points.spi.PointsEvent.TASK_RENEWED, t, List.of(), null);
        return t;
    }

    @Transactional(readOnly = true)
    public Task get(String slug) {
        return tasks.findBySlugAndArchivedFalse(slug)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No such task"));
    }

    @Transactional(readOnly = true)
    public List<Completion> history(Task task, int limit) {
        return completions.findByTaskOrderByDoneAtDescIdAsc(task, PageRequest.of(0, limit));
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
        Instant now = now();
        Task t = new Task(uniqueSlug(form.getName()), form.getName(), form.getDescription(), form.interval(),
                form.getBasePoints(), form.getCap(), now, CurrentUser.of(auth).sub());
        if (Boolean.TRUE.equals(form.getStartDue())) {
            t.startAsDue(now);
        }
        if (form.holdTime() != null) {
            t.setHoldTime(form.holdTime());
        }
        if (form.getOneOff() != null) {
            t.setOneOff(form.getOneOff());
        }
        // new tasks: logistic with some dead time unless the form says otherwise
        t.configureRamp(
                form.getCurve() == null ? Curve.LOGISTIC : form.getCurve(),
                form.deadTime() == null ? Points.defaultDeadTime(form.interval()) : form.deadTime(),
                form.getSteepness() == null ? Points.DEFAULT_STEEPNESS : form.getSteepness(),
                form.getStartMultiplier() == null ? Points.DEFAULT_START_MULTIPLIER : form.getStartMultiplier());
        List<ExtraField> fields = extraFields(form);
        if (fields != null) {
            t.setExtraFields(fields);
        }
        tasks.save(t);
        registry.created(t);
        events.created(t);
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
        List<ExtraField> fields = extraFields(form);
        if (fields != null) {
            t.setExtraFields(fields);
        }
        // left out = unchanged. Turning a held task into a normal one ends the pick-up (nothing to finish any more).
        if (form.holdTime() != null) {
            t.setHoldTime(form.holdTime());
            if (!t.isLongRunning()) {
                t.release();
            }
        }
        // left out = unchanged; switching between one-off and recurring leaves the task available
        if (form.getOneOff() != null) {
            t.setOneOff(form.getOneOff());
        }
        events.updated(t);
        return t;
    }

    /**
     * Long-running tasks: lock the task for this user and lock in what it's worth now; they get that when they
     * mark it done. Needs the claim permission, and the task must be claimable (unlocked and not held).
     */
    @Transactional
    public Task pickUp(Authentication auth, String slug) {
        Task t = get(slug);
        authz.require(auth, t, Perm.CLAIM);
        CurrentUser who = CurrentUser.of(auth);
        em.refresh(t, LockModeType.PESSIMISTIC_WRITE); // two people pressing at once: exactly one gets it
        if (t.isArchived()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No such task");
        }
        if (!t.isLongRunning()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "This task is claimed in one step: just claim it");
        }
        Instant now = now();
        requireNotSpent(t);
        if (t.isHeld(now)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, heldMessage(t));
        }
        if (!t.isClaimable(now)) {
            throw new NotClaimableException(t.getSlug(), t.claimableAt());
        }
        int points = t.currentPoints(now);
        t.pickUp(who.sub(), who.displayName(), points, now);
        events.publish(space.hackspace.points.spi.PointsEvent.TASK_STARTED, t,
                List.of(new space.hackspace.points.spi.PointsEvent.Participant(who.sub(), who.displayName(), points)),
                points);
        return t;
    }

    /**
     * Give a picked-up task back before it's done. Allowed for whoever holds it, and for task managers and
     * admins. The points timer is untouched: the task carries on from when it was last actually done.
     */
    @Transactional
    public Task release(Authentication auth, String slug) {
        Task t = get(slug);
        CurrentUser who = CurrentUser.of(auth);
        if (who == null) {
            throw new org.springframework.security.access.AccessDeniedException("Log in to release a task");
        }
        em.refresh(t, LockModeType.PESSIMISTIC_WRITE);
        Instant now = now();
        if (!t.isHeld(now)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Nobody has this task picked up");
        }
        if (!t.isHeldBy(who.sub(), now)) {
            Set<Perm> perms = authz.permissionsOn(auth, t);
            if (!perms.contains(Perm.MANAGE) && !perms.contains(Perm.DELETE)) {
                throw new org.springframework.security.access.AccessDeniedException(
                        "Only the person who picked it up, task managers and admins can release it");
            }
        }
        var holder = new space.hackspace.points.spi.PointsEvent.Participant(t.getHeldBySub(), t.getHeldByName(), 0);
        t.release();
        events.publish(space.hackspace.points.spi.PointsEvent.TASK_RELEASED, t, List.of(holder), null);
        return t;
    }

    private static void requireNotSpent(Task t) {
        if (t.isSpent()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "This one-off has already been done; a task manager can renew it");
        }
    }

    private static String heldMessage(Task t) {
        return t.getHeldByName() + " has already picked this up";
    }

    @Transactional
    public void archive(Authentication auth, String slug) {
        Task t = get(slug);
        authz.require(auth, t, Perm.DELETE);
        t.archive();
        registry.archived(t);
        events.archived(t);
    }

    /**
     * Award whatever has built up and reset the timer. The permission check happens before taking the row lock
     * (it may be a network call in UMA mode); points are computed under the lock so concurrent claims can't
     * both take the pot.
     */
    @Transactional
    public ClaimResult claim(Authentication auth, String slug) {
        return claim(auth, slug, ClaimRequest.NONE);
    }

    /**
     * Claim, optionally jointly. Co-claimers are checked against the member table (they must have made a claim
     * of their own; their permission can't be checked live since there is no token for them). The pot is split
     * equally, the remainder going to the claimer; each participant gets their own Completion row.
     */
    @Transactional
    public ClaimResult claim(Authentication auth, String slug, ClaimRequest request) {
        Task t = get(slug);
        authz.require(auth, t, Perm.CLAIM);
        CurrentUser who = CurrentUser.of(auth);
        List<Member> co = resolveCoClaimers(who, request.coClaimers());
        Map<String, String> data = checkData(t, request.data());
        checkDueDate(t, data);
        // Re-read under a row lock: the copy loaded above may be stale if someone else claimed meanwhile.
        em.refresh(t, LockModeType.PESSIMISTIC_WRITE);
        if (t.isArchived()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No such task");
        }
        Instant now = now();
        requireNotSpent(t);
        int pot;
        if (t.isLongRunning()) {
            // marking a picked-up task done: only its holder, for the points locked in at pick-up
            if (!t.isHeldBy(who.sub(), now)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, t.isHeld(now) ? heldMessage(t)
                        : "Pick this task up first; you can mark it done once you've finished");
            }
            pot = t.getHeldPoints() == null ? 0 : t.getHeldPoints();
        } else {
            if (!t.isClaimable(now)) {
                // checked under the lock: of two simultaneous presses exactly one wins, the other lands here
                throw new NotClaimableException(t.getSlug(), t.claimableAt());
            }
            pot = t.currentPoints(now);
        }
        int share = pot / (co.size() + 1);
        int mine = pot - share * co.size();
        String group = UUID.randomUUID().toString();
        List<Completion> rows = new ArrayList<>();
        Completion own = new Completion(t, who.sub(), who.displayName(), mine, now, group, who.sub());
        own.setData(data);
        rows.add(completions.save(own));
        for (Member m : co) {
            rows.add(completions.save(new Completion(t, m.getSub(), m.getDisplayName(), share, now, group, who.sub())));
        }
        t.markDone(now, nextDue(t, data));
        events.claimed(t, pot, rows.stream()
                .map(c -> new space.hackspace.points.spi.PointsEvent.Participant(c.getUserSub(), c.getUserName(), c.getPoints()))
                .toList());
        return new ClaimResult(t, mine, who.displayName(), rows.get(0), List.copyOf(rows));
    }

    /** Members the user may name as co-claimers: everyone who has claimed something themselves, except the user. */
    @Transactional(readOnly = true)
    public List<Member> coClaimerOptions(Authentication auth) {
        CurrentUser who = CurrentUser.of(auth);
        if (who == null) {
            return List.of();
        }
        return members.claimers().stream().filter(m -> !m.getSub().equals(who.sub())).toList();
    }

    private List<Member> resolveCoClaimers(CurrentUser who, List<String> ids) {
        Map<String, Member> eligible = new LinkedHashMap<>();
        for (Member m : members.claimers()) {
            eligible.put(m.getSub(), m);
        }
        Map<String, Member> chosen = new LinkedHashMap<>();
        for (String raw : ids) {
            String id = raw == null ? "" : raw.strip();
            if (id.isEmpty() || id.equals(who.sub()) || id.equals(who.displayName())) {
                continue; // naming yourself is harmless; just ignore it
            }
            Member m = eligible.get(id);
            if (m == null) {
                List<Member> byName = eligible.values().stream().filter(x -> x.getDisplayName().equals(id)).toList();
                if (byName.size() > 1) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                            "Co-claimer name " + id + " is ambiguous; use their sub");
                }
                m = byName.isEmpty() ? null : byName.get(0);
            }
            if (m == null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "Unknown co-claimer " + id + ": co-claimers must have made a claim of their own before");
            }
            if (!m.getSub().equals(who.sub())) {
                chosen.put(m.getSub(), m);
            }
        }
        if (chosen.size() > MAX_CO_CLAIMERS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "At most " + MAX_CO_CLAIMERS + " co-claimers");
        }
        return List.copyOf(chosen.values());
    }

    /** All completions recorded by the same button press (just this one for a solo claim). */
    @Transactional(readOnly = true)
    public List<Completion> claimGroup(Completion c) {
        if (c.getClaimGroupId() == null) {
            return List.of(c);
        }
        // claimer's row first, then co-claimers in insertion order
        return completions.findByClaimGroupIdOrderByIdAsc(c.getClaimGroupId()).stream()
                .sorted(Comparator.comparing((Completion x) -> !x.isClaimer())).toList();
    }

    /** When the task was last done before this claim (or created, if never). */
    @Transactional(readOnly = true)
    public Instant previousDoneAt(Task task, Completion c, List<Completion> group) {
        // rows of the same claim share doneAt, so "strictly before" skips them
        Completion prev = completions.findFirstByTaskAndDoneAtBeforeOrderByDoneAtDesc(task, c.getDoneAt());
        return prev == null ? task.getCreatedAt() : prev.getDoneAt();
    }

    /** Extra data recorded with a claim, as display lines ("Use by: 12 Dec"), in the task's field order. */
    public List<String> extraDataLines(Task task, Completion c) {
        Map<String, String> data = c.getData();
        if (data.isEmpty()) {
            return List.of();
        }
        List<String> lines = new ArrayList<>();
        Set<String> shown = new java.util.HashSet<>();
        for (ExtraField f : task.getExtraFields()) {
            String v = data.get(f.key());
            if (v != null) {
                lines.add(f.label() + ": " + display(f.type(), v));
                shown.add(f.key());
            }
        }
        data.forEach((k, v) -> { // fields since removed from the task
            if (!shown.contains(k)) {
                lines.add(k + ": " + v);
            }
        });
        return lines;
    }

    private String display(ExtraField.Type type, String v) {
        if (type != ExtraField.Type.DATE) {
            return v;
        }
        try {
            java.time.LocalDate d = java.time.LocalDate.parse(v);
            boolean thisYear = d.getYear() == now().atZone(zone.get()).getYear();
            return java.time.format.DateTimeFormatter.ofPattern(thisYear ? "d MMM" : "d MMM yyyy", Locale.ENGLISH)
                    .format(d);
        } catch (java.time.format.DateTimeParseException e) {
            return v;
        }
    }

    /** Validates and normalises claim data against the task's fields; 400 with a friendly reason if wrong. */
    private static Map<String, String> checkData(Task t, Map<String, String> given) {
        Map<String, String> out = new LinkedHashMap<>();
        for (ExtraField f : t.getExtraFields()) {
            try {
                String v = f.normalise(given.get(f.key()));
                if (v != null) {
                    out.put(f.key(), v);
                }
            } catch (IllegalArgumentException e) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
            }
        }
        for (String k : given.keySet()) {
            if (t.getExtraFields().stream().noneMatch(f -> f.key().equals(k))) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Task has no field “" + k + "”");
            }
        }
        return out;
    }

    /** A "drives due" date is for the new item (the milk just bought), so it must be after today. */
    private void checkDueDate(Task t, Map<String, String> data) {
        java.time.LocalDate today = now().atZone(zone.get()).toLocalDate();
        for (ExtraField f : t.getExtraFields()) {
            String v = data.get(f.key());
            if (f.drivesDue() && v != null && !java.time.LocalDate.parse(v).isAfter(today)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, f.label() + " must be after today");
            }
        }
    }

    /** Start of the day given in a "drives due" date field, if the claim filled it in. */
    private Instant nextDue(Task t, Map<String, String> data) {
        return t.getExtraFields().stream().filter(ExtraField::drivesDue).map(f -> data.get(f.key()))
                .filter(java.util.Objects::nonNull).findFirst()
                .map(d -> java.time.LocalDate.parse(d).atStartOfDay(zone.get()).toInstant())
                .orElse(null);
    }

    private static List<ExtraField> extraFields(TaskForm form) {
        try {
            return form.extraFieldsOrNull();
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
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
