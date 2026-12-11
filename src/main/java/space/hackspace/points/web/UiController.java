package space.hackspace.points.web;

import java.time.Duration;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import space.hackspace.points.domain.Task;
import space.hackspace.points.security.CurrentUser;
import space.hackspace.points.security.Perm;
import space.hackspace.points.season.Season;
import space.hackspace.points.season.SeasonService;
import space.hackspace.points.service.ClaimRequest;
import space.hackspace.points.service.LocalZone;
import space.hackspace.points.service.NotClaimableException;
import space.hackspace.points.service.TaskForm;
import space.hackspace.points.service.TaskService;

@Controller
public class UiController {

    private final TaskService service;
    private final SeasonService seasons;
    private final LocalZone zone;

    public UiController(TaskService service, SeasonService seasons, LocalZone zone) {
        this.service = service;
        this.seasons = seasons;
        this.zone = zone;
    }

    @ModelAttribute("curves")
    space.hackspace.points.domain.Curve[] curves() {
        return space.hackspace.points.domain.Curve.values();
    }

    @ModelAttribute("deadUnits")
    TaskForm.DeadUnit[] deadUnits() {
        return TaskForm.DeadUnit.values();
    }

    @ModelAttribute("units")
    TaskForm.Unit[] units() {
        return TaskForm.Unit.values();
    }

    @GetMapping("/")
    String index(Model model, Authentication auth) {
        Instant now = service.now();
        model.addAttribute("now", now);
        model.addAttribute("tasks", service.listByPoints().stream().map(t -> TaskView.of(t, now, zone.get())).toList());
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
        model.addAttribute("task", TaskView.of(t, now, zone.get()));
        Duration locked = Duration.between(t.getLastDoneAt(), t.claimableAt());
        // picked up: the points stopped moving at the pick-up, so mark that point with what's locked in
        model.addAttribute("curve", t.isHeld(now)
                ? CurveSvg.of(t.ramp(), t.getBasePoints(), locked, Duration.between(t.getLastDoneAt(), t.getHeldAt()),
                        "locked in: " + t.getHeldPoints())
                : CurveSvg.of(t.ramp(), t.getBasePoints(), locked, Duration.between(t.getLastDoneAt(), now)));
        model.addAttribute("formCurve", CurveFragmentController.preview((TaskForm) model.getAttribute("form")));
        java.util.List<space.hackspace.points.domain.Completion> raw = service.history(t, 60);
        model.addAttribute("history", raw);
        model.addAttribute("rows", HistoryRow.of(raw, c -> service.extraDataLines(t, c), 20));
        model.addAttribute("coClaimerOptions", service.coClaimerOptions(auth));
        model.addAttribute("extraFields", t.getExtraFields());
        model.addAttribute("tomorrow", now.atZone(zone.get()).toLocalDate().plusDays(1).toString());
        model.addAttribute("createdAgo", TaskView.ago(t.getCreatedAt(), now));
        model.addAttribute("canClaim", perms.contains(Perm.CLAIM));
        model.addAttribute("canManage", perms.contains(Perm.MANAGE));
        model.addAttribute("canDelete", perms.contains(Perm.DELETE));
        model.addAttribute("canCreate", service.canCreate(auth));
        CurrentUser me = CurrentUser.of(auth);
        boolean heldByMe = me != null && t.isHeldBy(me.sub(), now);
        model.addAttribute("heldByMe", heldByMe);
        model.addAttribute("canRelease", t.isHeld(now)
                && (heldByMe || perms.contains(Perm.MANAGE) || perms.contains(Perm.DELETE)));
        return "task";
    }

    /** Task managers: one-offs that have been claimed, to review and renew. */
    @GetMapping("/one-offs")
    String oneOffs(Model model, Authentication auth) {
        service.canCreateOrThrow(auth);
        Instant now = service.now();
        record Done(TaskView task, String doneBy, String doneAgo) {
        }
        model.addAttribute("done", service.spentOneOffs().stream().map(t -> {
            var last = service.history(t, 1);
            return new Done(TaskView.of(t, now, zone.get()), last.isEmpty() ? "?" : last.get(0).getUserName(),
                    TaskView.ago(t.getLastDoneAt(), now));
        }).toList());
        model.addAttribute("canCreate", true);
        return "one-offs";
    }

    /** Task managers: make a claimed one-off available again. */
    @PostMapping("/t/{slug}/renew")
    String renew(@PathVariable String slug, @RequestParam(required = false) String back, Authentication auth,
                 RedirectAttributes flash) {
        try {
            Task t = service.renew(auth, slug);
            flash.addFlashAttribute("flash", "“" + t.getName() + "” is up for grabs again (" + t.getBasePoints()
                    + " points).");
        } catch (ResponseStatusException e) {
            if (e.getStatusCode().value() != 400 && e.getStatusCode().value() != 409) {
                throw e;
            }
            flash.addFlashAttribute("flash", e.getReason());
        }
        return "one-offs".equals(back) ? "redirect:/one-offs" : "redirect:/t/" + slug;
    }

    /** Long-running tasks: pick it up (locks it for you and locks in its points). */
    @PostMapping("/t/{slug}/pick-up")
    String pickUp(@PathVariable String slug, Authentication auth, RedirectAttributes flash) {
        try {
            Task t = service.pickUp(auth, slug);
            flash.addFlashAttribute("flash", "It's yours: nobody else can claim it now. Mark it done when you've "
                    + "finished (within " + TaskView.human(t.getHoldTime()) + ") to get " + t.getHeldPoints()
                    + " points.");
        } catch (NotClaimableException e) {
            Instant now = service.now();
            flash.addFlashAttribute("claimMessage", "Too soon: this can't be picked up yet. Try again in "
                    + TaskView.humanUp(Duration.between(now, e.getClaimableAt())) + " (at "
                    + TaskView.clockTime(e.getClaimableAt(), now, zone.get()) + ").");
        } catch (ResponseStatusException e) {
            if (e.getStatusCode().value() != 400 && e.getStatusCode().value() != 409) {
                throw e;
            }
            flash.addFlashAttribute("claimMessage", "Couldn't pick it up: " + e.getReason());
        }
        return "redirect:/t/" + slug;
    }

    /** Give a picked-up task back unfinished: its holder, task managers and admins. */
    @PostMapping("/t/{slug}/release")
    String release(@PathVariable String slug, Authentication auth, RedirectAttributes flash) {
        try {
            service.release(auth, slug);
            flash.addFlashAttribute("flash", "Released: anyone can pick it up again.");
        } catch (ResponseStatusException e) {
            if (e.getStatusCode().value() != 409) {
                throw e;
            }
            flash.addFlashAttribute("claimMessage", e.getReason());
        }
        return "redirect:/t/" + slug;
    }

    /** Anonymous visitors get a link here; it requires login and then bounces back to the task. */
    @GetMapping("/t/{slug}/login")
    String loginThenTask(@PathVariable String slug) {
        return "redirect:/t/" + service.get(slug).getSlug();
    }

    @PostMapping("/t/{slug}/done")
    String claim(@PathVariable String slug,
                 @RequestParam(name = "coClaimers", required = false) java.util.List<String> coClaimers,
                 @RequestParam java.util.Map<String, String> params,
                 Authentication auth, RedirectAttributes flash) {
        // extra field inputs are named "data.<key>"
        java.util.Map<String, String> data = new java.util.LinkedHashMap<>();
        params.forEach((k, v) -> {
            if (k.startsWith("data.")) {
                data.put(k.substring(5), v);
            }
        });
        TaskService.ClaimResult r;
        try {
            r = service.claim(auth, slug, new ClaimRequest(coClaimers, data));
        } catch (NotClaimableException e) {
            Instant now = service.now();
            flash.addFlashAttribute("claimMessage", "Too soon: this can't be claimed yet. Try again in "
                    + TaskView.humanUp(Duration.between(now, e.getClaimableAt())) + " (at "
                    + TaskView.clockTime(e.getClaimableAt(), now, zone.get()) + ").");
            return "redirect:/t/" + slug;
        } catch (ResponseStatusException e) {
            if (e.getStatusCode().value() != 400 && e.getStatusCode().value() != 409) {
                throw e;
            }
            flash.addFlashAttribute("claimMessage", "Couldn't claim: " + e.getReason());
            return "redirect:/t/" + slug;
        }
        // POST-redirect-GET to the celebration page, which is rebuilt from the DB (reloadable, no session state)
        return "redirect:/t/" + r.task().getSlug() + "/done/" + r.completion().getId();
    }

    @GetMapping("/new")
    String newTask(Model model, Authentication auth) {
        service.canCreateOrThrow(auth);
        TaskForm form = new TaskForm();
        model.addAttribute("form", form);
        model.addAttribute("formCurve", CurveFragmentController.preview(form));
        model.addAttribute("canCreate", true); // header links for task managers
        return "new";
    }

    @PostMapping("/new")
    String create(@Valid @ModelAttribute("form") TaskForm form, BindingResult errors, Authentication auth,
                  Model model, RedirectAttributes flash) {
        if (errors.hasErrors()) {
            service.canCreateOrThrow(auth);
            model.addAttribute("formCurve", CurveFragmentController.preview(form));
            model.addAttribute("canCreate", true);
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
        model.addAttribute("task", TaskView.of(service.get(slug), service.now(), zone.get()));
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
