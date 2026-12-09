package space.hackspace.points.web;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import space.hackspace.points.celebration.CelebrationService;
import space.hackspace.points.celebration.CelebrationStyle;
import space.hackspace.points.celebration.CelebrationStyles;
import space.hackspace.points.security.CurrentUser;
import space.hackspace.points.service.LocalZone;
import space.hackspace.points.service.MemberService;
import space.hackspace.points.service.TaskService;

/** The page after a claim, and the member settings page that picks its style. */
@Controller
public class CelebrationController {

    private final CelebrationService celebrations;
    private final CelebrationStyles styles;
    private final MemberService members;
    private final TaskService tasks;
    private final LocalZone zone;

    public CelebrationController(CelebrationService celebrations, CelebrationStyles styles, MemberService members,
                                 TaskService tasks, LocalZone zone) {
        this.zone = zone;
        this.celebrations = celebrations;
        this.styles = styles;
        this.members = members;
        this.tasks = tasks;
    }

    @GetMapping("/t/{slug}/done/{id}")
    String done(@PathVariable String slug, @PathVariable long id, @RequestParam(required = false) String style,
                Model model, Authentication auth) {
        CurrentUser viewer = CurrentUser.of(auth);
        model.addAttribute("c", celebrations.build(slug, id, viewer == null ? null : viewer.sub()));
        // ?style= previews a style without saving it (used by the settings page)
        CelebrationStyle chosen = style != null && styles.exists(style) ? styles.get(style) : styleFor(viewer);
        model.addAttribute("style", chosen);
        model.addAttribute("canCreate", tasks.canCreate(auth));
        return "done";
    }

    @GetMapping("/me/settings")
    String settings(Model model, Authentication auth) {
        CurrentUser me = requireUser(auth);
        model.addAttribute("styles", styles.all());
        model.addAttribute("current", styleFor(me).id());
        model.addAttribute("memberSince", members.find(me.sub())
                .map(m -> java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy", java.util.Locale.ENGLISH)
                        .format(m.getFirstSeen().atZone(zone.get())))
                .orElse(null));
        model.addAttribute("canCreate", tasks.canCreate(auth));
        return "settings";
    }

    @PostMapping("/me/settings")
    String saveSettings(@RequestParam String celebration, Authentication auth, RedirectAttributes flash) {
        CurrentUser me = requireUser(auth);
        if (!styles.exists(celebration)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown celebration style");
        }
        members.setPreference(me, CelebrationStyles.PREFERENCE, celebration);
        flash.addFlashAttribute("flash", "Saved. Your next claim will be celebrated with " + styles.get(celebration).label() + ".");
        return "redirect:/me/settings";
    }

    private CelebrationStyle styleFor(CurrentUser user) {
        if (user == null) {
            return styles.defaultStyle();
        }
        return styles.get(members.find(user.sub()).map(m -> m.preference(CelebrationStyles.PREFERENCE)).orElse(null));
    }

    private static CurrentUser requireUser(Authentication auth) {
        CurrentUser me = CurrentUser.of(auth);
        if (me == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
        return me;
    }

}
