package space.hackspace.points.web;

import java.time.Duration;
import java.time.Instant;

import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;

import space.hackspace.points.domain.Task;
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

    public FragmentController(TaskService service) {
        this.service = service;
    }

    /** The task list on the front page. */
    @GetMapping("/tasks")
    String tasks(Model model, Authentication auth) {
        Instant now = service.now();
        model.addAttribute("tasks", service.listByPoints().stream().map(t -> TaskView.of(t, now)).toList());
        model.addAttribute("canCreate", service.canCreate(auth));
        return "index :: taskList";
    }

    /** Leaderboards and recent activity on the front page. */
    @GetMapping("/leaderboards")
    String leaderboards(Model model) {
        model.addAttribute("month", service.leaderboard(Duration.ofDays(30)));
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
        model.addAttribute("task", TaskView.of(t, now));
        model.addAttribute("history", service.history(t, 1));
        model.addAttribute("createdAgo", TaskView.ago(t.getCreatedAt(), now));
        return "task :: points";
    }
}
