package space.hackspace.points.celebration;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import space.hackspace.points.domain.Completion;
import space.hackspace.points.domain.CompletionRepository;
import space.hackspace.points.domain.Task;
import space.hackspace.points.domain.UserTotal;
import space.hackspace.points.service.LocalZone;
import space.hackspace.points.service.TaskService;
import space.hackspace.points.web.TaskView;

/** Builds the {@link Celebration} for a completion. Seasons are calendar quarters for now (stream D refines this). */
@Service
public class CelebrationService {

    private final CompletionRepository completions;
    private final TaskService tasks;
    private final LocalZone zone;

    public CelebrationService(CompletionRepository completions, TaskService tasks, LocalZone zone) {
        this.completions = completions;
        this.tasks = tasks;
        this.zone = zone;
    }

    /** First instant of the calendar quarter containing {@code at}, in the hackspace's zone. */
    public static Instant quarterStart(Instant at, ZoneId zone) {
        LocalDate d = at.atZone(zone).toLocalDate();
        int firstMonth = (d.getMonthValue() - 1) / 3 * 3 + 1;
        return LocalDate.of(d.getYear(), firstMonth, 1).atStartOfDay(zone).toInstant();
    }

    public static String quarterName(Instant at, ZoneId zone) {
        LocalDate d = at.atZone(zone).toLocalDate();
        return "Q" + ((d.getMonthValue() - 1) / 3 + 1) + " " + d.getYear();
    }

    @Transactional(readOnly = true)
    public Celebration build(String slug, long completionId, String viewerSub) {
        Task task = tasks.get(slug);
        Completion c = completions.findById(completionId)
                .filter(x -> x.getTask().getId().equals(task.getId()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No such claim"));
        Instant now = tasks.now();
        ZoneId z = zone.get();
        List<Completion> group = tasks.claimGroup(c);

        // season standings now, and as they were without this claim
        Instant since = quarterStart(c.getDoneAt(), z);
        Map<String, Long> after = new HashMap<>();
        for (UserTotal t : completions.totalsSince(since)) {
            after.put(t.userSub(), t.total());
        }
        Map<String, Long> before = new HashMap<>(after);
        if (!c.getDoneAt().isBefore(since)) {
            for (Completion g : group) {
                before.merge(g.getUserSub(), (long) -g.getPoints(), Long::sum);
            }
        }
        String me = c.getUserSub();
        long myTotal = after.getOrDefault(me, 0L);
        long myBefore = before.getOrDefault(me, 0L);
        int rank = rank(after, myTotal);
        Integer rankBefore = myBefore > 0 ? rank(before, myBefore) : null;
        int gained = rankBefore == null ? 0 : rankBefore - rank;
        String change;
        if (rankBefore == null) {
            change = "New on the board!";
        } else if (gained > 0) {
            change = "Up " + gained + (gained == 1 ? " place" : " places") + " (was #" + rankBefore + ")";
        } else if (rank == 1) {
            change = "Still top of the board";
        } else {
            change = "Holding #" + rank;
        }
        long claims = completions.countByUserSubAndDoneAtGreaterThanEqual(me, since);
        long allTime = completions.totalsSince(Instant.EPOCH).stream().filter(t -> t.userSub().equals(me))
                .mapToLong(UserTotal::total).findFirst().orElse(0);

        int pot = group.stream().mapToInt(Completion::getPoints).sum();
        int max = task.maxPoints();
        Instant previous = tasks.previousDoneAt(task, c, group);
        Duration waited = Duration.between(previous, c.getDoneAt());
        double ratio = (double) waited.toMillis() / task.getInterval().toMillis();

        List<Celebration.Participant> participants = group.stream()
                .map(g -> new Celebration.Participant(g.getUserName(), g.getPoints(),
                        g.getId().equals(c.getId()), g.getId().equals(c.getId())))
                .toList();

        return new Celebration(c.getId(), TaskView.of(task, now, z), c.getUserName(), c.getPoints(), pot, max,
                max == 0 ? 0 : (int) Math.round(100.0 * pot / max), participants,
                quarterName(c.getDoneAt(), z), myTotal, claims, allTime, rank, after.size(), rankBefore, gained,
                change, TaskView.human(waited), String.format(Locale.ROOT, "%.2f×", ratio),
                task.isClaimable(now), TaskView.humanUp(Duration.between(now, task.claimableAt())),
                TaskView.clockTime(task.claimableAt(), now, z), TaskView.ago(c.getDoneAt(), now),
                tasks.extraDataLines(task, c));
    }

    /** Standard competition ranking: 1 + the number of members strictly ahead. */
    static int rank(Map<String, Long> totals, long mine) {
        return 1 + (int) totals.values().stream().filter(v -> v > mine).count();
    }
}
