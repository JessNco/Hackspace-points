package space.hackspace.points.celebration;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.TextStyle;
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
import space.hackspace.points.domain.LeaderboardEntry;
import space.hackspace.points.domain.UserTotal;
import space.hackspace.points.season.Season;
import space.hackspace.points.season.SeasonService;
import space.hackspace.points.service.LocalZone;
import space.hackspace.points.service.TaskService;
import space.hackspace.points.web.TaskView;

/**
 * Builds the {@link Celebration} for a completion. "Season" is the leaderboard season ({@link SeasonService},
 * {@code hackspace.season}) containing the claim, so the totals and ranks agree with the index sidebar and
 * {@code /leaderboard}.
 */
@Service
public class CelebrationService {

    /** Enough to hold every member of a hackspace's season board. */
    static final int BOARD_LIMIT = 100_000;

    private final CompletionRepository completions;
    private final TaskService tasks;
    private final LocalZone zone;
    private final SeasonService seasons;

    public CelebrationService(CompletionRepository completions, TaskService tasks, LocalZone zone,
                              SeasonService seasons) {
        this.completions = completions;
        this.tasks = tasks;
        this.zone = zone;
        this.seasons = seasons;
    }

    /** Friendly season name: "Q4 2026", "December 2026" or "2026". */
    public static String seasonName(Season s) {
        LocalDate d = s.firstDay();
        return switch (s.length()) {
            case QUARTER -> "Q" + ((d.getMonthValue() - 1) / 3 + 1) + " " + d.getYear();
            case MONTH -> d.getMonth().getDisplayName(TextStyle.FULL, Locale.UK) + " " + d.getYear();
            case YEAR -> String.valueOf(d.getYear());
        };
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

        // season standings now (the same query as the leaderboards), and as they were without this claim
        Season season = Season.containing(c.getDoneAt(), seasons.length(), seasons.zone());
        Map<String, Long> after = new HashMap<>();
        Map<String, Long> counts = new HashMap<>();
        for (LeaderboardEntry e : seasons.leaderboard(season, BOARD_LIMIT)) {
            after.put(e.userSub(), e.total());
            counts.put(e.userSub(), e.count());
        }
        Map<String, Long> before = new HashMap<>(after);
        for (Completion g : group) { // the whole group shares one doneAt, so one season
            before.merge(g.getUserSub(), (long) -g.getPoints(), Long::sum);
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
        long claims = counts.getOrDefault(me, 0L);
        long allTime = completions.totalsSince(Instant.EPOCH).stream().filter(t -> t.userSub().equals(me))
                .mapToLong(UserTotal::total).findFirst().orElse(0);

        int pot = group.stream().mapToInt(Completion::getPoints).sum();
        int max = task.maxPoints();
        Instant previous = tasks.previousDoneAt(task, c, group);
        Duration waited = Duration.between(previous, c.getDoneAt());
        double ratio = (double) waited.toMillis() / task.getInterval().toMillis();

        List<Celebration.Participant> participants = group.stream()
                .map(g -> new Celebration.Participant(g.getUserName(), g.getPoints(),
                        g.isClaimer(), g.getId().equals(c.getId())))
                .toList();

        return new Celebration(c.getId(), TaskView.of(task, now, z), c.getUserName(), c.getPoints(), pot, max,
                max == 0 ? 0 : (int) Math.round(100.0 * pot / max), participants,
                seasonName(season), myTotal, claims, allTime, rank, after.size(), rankBefore, gained,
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
