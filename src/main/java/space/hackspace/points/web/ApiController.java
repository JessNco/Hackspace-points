package space.hackspace.points.web;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import space.hackspace.points.domain.LeaderboardEntry;
import space.hackspace.points.domain.Task;
import space.hackspace.points.security.CurrentUser;
import space.hackspace.points.security.Perm;
import space.hackspace.points.season.SeasonService;
import space.hackspace.points.service.TaskForm;
import space.hackspace.points.service.TaskService;

/** JSON API for bots, door panels and scripts. Authenticate with a bearer token from the same IdP. */
@RestController
@RequestMapping("/api/v1")
public class ApiController {

    public record TaskDto(String slug, String name, String description, long intervalSeconds, int basePoints,
                          double cap, int currentPoints, int maxPoints, Instant lastDoneAt, String url) {
        static TaskDto of(Task t, Instant now) {
            return new TaskDto(t.getSlug(), t.getName(), t.getDescription(), t.getInterval().toSeconds(),
                    t.getBasePoints(), t.getCap(), t.currentPoints(now), t.maxPoints(), t.getLastDoneAt(),
                    "/t/" + t.getSlug());
        }
    }

    public record ClaimDto(String slug, String who, int points) {
    }

    public record MeDto(String sub, String name, Set<String> authorities, Set<Perm> permissions,
                        boolean canCreate) {
    }

    private final TaskService service;
    private final SeasonService seasons;

    public ApiController(TaskService service, SeasonService seasons) {
        this.service = service;
        this.seasons = seasons;
    }

    @GetMapping("/tasks")
    List<TaskDto> tasks() {
        Instant now = service.now();
        return service.listByPoints().stream().map(t -> TaskDto.of(t, now)).toList();
    }

    @GetMapping("/tasks/{slug}")
    TaskDto task(@PathVariable String slug) {
        return TaskDto.of(service.get(slug), service.now());
    }

    @PostMapping("/tasks")
    @ResponseStatus(HttpStatus.CREATED)
    TaskDto create(@Valid @RequestBody TaskForm form, Authentication auth) {
        return TaskDto.of(service.create(auth, form), service.now());
    }

    @PutMapping("/tasks/{slug}")
    TaskDto update(@PathVariable String slug, @Valid @RequestBody TaskForm form, Authentication auth) {
        return TaskDto.of(service.update(auth, slug, form), service.now());
    }

    @DeleteMapping("/tasks/{slug}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@PathVariable String slug, Authentication auth) {
        service.archive(auth, slug);
    }

    @PostMapping("/tasks/{slug}/claim")
    ClaimDto claim(@PathVariable String slug, Authentication auth) {
        TaskService.ClaimResult r = service.claim(auth, slug);
        return new ClaimDto(r.task().getSlug(), r.who(), r.points());
    }

    @GetMapping("/leaderboard")
    List<LeaderboardEntry> leaderboard(@RequestParam(required = false) Integer days,
                                       @RequestParam(required = false) String season) {
        // season: a label like 2026-Q4 (matching hackspace.season) or "current". Takes precedence over days.
        if (season != null) {
            return seasons.leaderboard(seasons.parseOrCurrent(season), 25);
        }
        return service.leaderboard(days == null ? null : Duration.ofDays(days));
    }

    /** Debug helper: what the app thinks your token lets you do. */
    @GetMapping("/me")
    MeDto me(Authentication auth, @RequestParam(required = false) String task) {
        CurrentUser u = CurrentUser.of(auth);
        Set<String> authorities = new TreeSet<>();
        for (GrantedAuthority a : auth.getAuthorities()) {
            authorities.add(a.getAuthority());
        }
        Set<Perm> perms = task == null ? Set.of() : service.permissionsOn(auth, service.get(task));
        return new MeDto(u.sub(), u.displayName(), authorities, perms, service.canCreate(auth));
    }
}
