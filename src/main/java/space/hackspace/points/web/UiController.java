package space.hackspace.points.web;

import java.time.Instant;
import java.util.Set;

import jakarta.validation.Valid;

import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import space.hackspace.points.domain.Task;
import space.hackspace.points.security.CurrentUser;
import space.hackspace.points.security.Perm;
import space.hackspace.points.season.Season;
import space.hackspace.points.season.SeasonService;
import space.hackspace.points.service.TaskForm;
import space.hackspace.points.service.TaskService;

@Controller
public class UiController {

    private final TaskService service;
    private final SeasonService seasons;

    public UiController(TaskService service, SeasonService seasons) {
        this.service = service;
        this.seasons = seasons;
    }

    @ModelAttribute("units")
    TaskForm.Unit[] units() {
        return TaskForm.Unit.values();
    }

    @GetMapping("/")
    String index(Model model, Authentication auth) {
        Instant now = service.now();
        model.addAttribute("now", now);
        model.addAttribute("tasks", service.listByPoints().stream().map(t -> TaskView.of(t, now)).toList());
        Season season = seasons.current();
        model.addAttribute("season", season);
        model.addAttribute("seasonBoard", seasons.leaderboard(season, 25));
        model.addAttribute("allTime", service.leaderboard(null));
        model.addAttribute("recent", service.recent(15));
        model.addAttribute("canCreate", service.canCreate(auth));
        return "index";
    }

    @GetMapping("/t/{slug}")
    String task(@PathVariable String slug, Model model, Authentication auth) {
        Task t = service.get(slug);
        if (!model.containsAttribute("form")) {
            model.addAttribute("form", TaskForm.from(t));
        }
        return taskPage(t, model, auth);
    }

    private String taskPage(Task t, Model model, Authentication auth) {
        Instant now = service.now();
        Set<Perm> perms = CurrentUser.of(auth) == null ? Set.of() : service.permissionsOn(auth, t);
        model.addAttribute("now", now);
        model.addAttribute("task", TaskView.of(t, now));
        model.addAttribute("history", service.history(t, 20));
        model.addAttribute("createdAgo", TaskView.ago(t.getCreatedAt(), now));
        model.addAttribute("canClaim", perms.contains(Perm.CLAIM));
        model.addAttribute("canManage", perms.contains(Perm.MANAGE));
        model.addAttribute("canDelete", perms.contains(Perm.DELETE));
        model.addAttribute("canCreate", service.canCreate(auth));
        return "task";
    }

    /** Anonymous visitors get a link here; it requires login and then bounces back to the task. */
    @GetMapping("/t/{slug}/login")
    String loginThenTask(@PathVariable String slug) {
        return "redirect:/t/" + service.get(slug).getSlug();
    }

    @PostMapping("/t/{slug}/done")
    String claim(@PathVariable String slug, Authentication auth, RedirectAttributes flash) {
        TaskService.ClaimResult r = service.claim(auth, slug);
        flash.addFlashAttribute("flash",
                "Nice one " + r.who() + "! +" + r.points() + (r.points() == 1 ? " point." : " points."));
        return "redirect:/t/" + r.task().getSlug();
    }

    @GetMapping("/new")
    String newTask(Model model, Authentication auth) {
        service.canCreateOrThrow(auth);
        model.addAttribute("form", new TaskForm());
        return "new";
    }

    @PostMapping("/new")
    String create(@Valid @ModelAttribute("form") TaskForm form, BindingResult errors, Authentication auth,
                  RedirectAttributes flash) {
        if (errors.hasErrors()) {
            service.canCreateOrThrow(auth);
            return "new";
        }
        Task t = service.create(auth, form);
        flash.addFlashAttribute("flash", "Task created. Its permanent link is shown below.");
        return "redirect:/t/" + t.getSlug();
    }

    @PostMapping("/t/{slug}/edit")
    String edit(@PathVariable String slug, @Valid @ModelAttribute("form") TaskForm form, BindingResult errors,
                Authentication auth, Model model, RedirectAttributes flash) {
        if (errors.hasErrors()) {
            service.require(auth, slug, Perm.MANAGE);
            Task t = service.get(slug);
            model.addAttribute("editOpen", true);
            return taskPage(t, model, auth);
        }
        service.update(auth, slug, form);
        flash.addFlashAttribute("flash", "Saved.");
        return "redirect:/t/" + slug;
    }

    /** No-JS delete confirmation (with JS, hx-confirm asks instead). Only the form on this page POSTs. */
    @GetMapping("/t/{slug}/delete")
    String confirmDelete(@PathVariable String slug, Model model, Authentication auth) {
        service.require(auth, slug, Perm.DELETE);
        model.addAttribute("task", TaskView.of(service.get(slug), service.now()));
        model.addAttribute("canCreate", service.canCreate(auth));
        return "delete";
    }

    @PostMapping("/t/{slug}/delete")
    String delete(@PathVariable String slug, Authentication auth, RedirectAttributes flash) {
        service.archive(auth, slug);
        flash.addFlashAttribute("flash", "Task removed. Points already earned are kept.");
        return "redirect:/";
    }
}
