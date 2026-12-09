package space.hackspace.points.web;

import java.time.Instant;

import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;

import space.hackspace.points.domain.Task;
import space.hackspace.points.season.Season;
import space.hackspace.points.season.SeasonService;
import space.hackspace.points.service.TaskService;

/**
 * Partial HTML for htmx polling (hx-trigger="every 20s"). Each one renders the very same th:fragment the full
 * page includes, so the markup can't drift. They are read-only and contain no edit/claim controls; access rules
 * match the pages they belong to (public when public-read is on, see SecurityConfig).
 */
@Controller
@RequestMapping("/fragments")
public class FragmentController {

    private final TaskService service;
    private final SeasonService seasons;

    public FragmentController(TaskService service, SeasonService seasons) {
        this.service = service;
        this.seasons = seasons;
    }

    /** The task list on the front page. */
    @GetMapping("/tasks")
    String tasks(Model model, Authentication auth) {
        Instant now = service.now();
        model.addAttribute("tasks", service.listByPoints().stream().map(t -> TaskView.of(t, now, seasons.zone())).toList());
        model.addAttribute("canCreate", service.canCreate(auth));
        return "index :: taskList";
    }

    /** Leaderboards and recent activity on the front page. */
    @GetMapping("/leaderboards")
    String leaderboards(Model model) {
        Season season = seasons.current();
        model.addAttribute("season", season);
        model.addAttribute("seasonBoard", seasons.leaderboard(season, 25));
        model.addAttribute("allTime", service.leaderboard(null));
        model.addAttribute("recent", service.recent(15));
        return "index :: leaderboards";
    }

    /** The points / progress / status block of a task page. */
    @GetMapping("/task/{slug}/points")
    String taskPoints(@PathVariable String slug, Model model) {
        Task t = service.get(slug); // 404 for unknown or archived tasks
        Instant now = service.now();
        model.addAttribute("now", now);
        model.addAttribute("task", TaskView.of(t, now, seasons.zone()));
        // enough rows to fold the latest joint claim (one row per participant) into a single "last done by"
        java.util.List<space.hackspace.points.domain.Completion> raw = service.history(t, 20);
        model.addAttribute("history", raw);
        model.addAttribute("rows", HistoryRow.of(raw, c -> service.extraDataLines(t, c), 1));
        model.addAttribute("createdAgo", TaskView.ago(t.getCreatedAt(), now));
        return "task :: points";
    }
}
