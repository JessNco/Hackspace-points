package space.hackspace.points.web;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;

import io.swagger.v3.oas.annotations.media.Schema;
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

import space.hackspace.points.domain.Curve;
import space.hackspace.points.domain.ExtraField;
import space.hackspace.points.domain.LeaderboardEntry;
import space.hackspace.points.domain.Task;
import space.hackspace.points.security.CurrentUser;
import space.hackspace.points.security.Perm;
import space.hackspace.points.season.SeasonService;
import space.hackspace.points.service.ClaimRequest;
import space.hackspace.points.service.NotClaimableException;
import space.hackspace.points.service.TaskForm;
import space.hackspace.points.service.TaskService;

/** JSON API for bots, door panels and scripts. Authenticate with a bearer token from the same IdP. */
@RestController
@RequestMapping("/api/v1")
public class ApiController {

    public record TaskDto(String slug, String name, String description, long intervalSeconds, int basePoints,
                          double cap, int currentPoints, int maxPoints, Instant lastDoneAt, String url,
                          @Schema(description = "Ramp shape") Curve curve,
                          @Schema(description = "Configured dead time after each claim (no points, no claims); "
                                  + "at least 60 s is always enforced") long deadTimeSeconds,
                          @Schema(description = "Logistic steepness k") double steepness,
                          @Schema(description = "Exponential multiplier when dead time ends") double startMultiplier,
                          @Schema(description = "When dead time is over and the task is worth at least 1 point: claims before this get 409") Instant claimableAt,
                          boolean claimable,
                          @Schema(description = "When the task is due (worth its base points)") Instant dueAt,
                          @Schema(description = "Data asked for when claiming") List<ExtraField> extraFields,
                          @Schema(description = "Long-running: picked up first (POST .../pick-up), claimed when done")
                          boolean longRunning,
                          @Schema(description = "How long a pick-up lasts before it's released automatically; 0 = "
                                  + "a normal task") long holdSeconds,
                          @Schema(description = "Who has it picked up (null if nobody)") HeldDto heldBy,
                          @Schema(description = "One-off: worth basePoints exactly (no ramp), gone once claimed until "
                                  + "renewed") boolean oneOff,
                          @Schema(description = "A one-off that has been claimed; renew it with POST .../renew")
                          boolean spent) {
        static TaskDto of(Task t, Instant now) {
            HeldDto held = t.isHeld(now)
                    ? new HeldDto(t.getHeldBySub(), t.getHeldByName(), t.getHeldAt(), t.heldUntil(), t.getHeldPoints())
                    : null;
            return new TaskDto(t.getSlug(), t.getName(), t.getDescription(), t.getInterval().toSeconds(),
                    t.getBasePoints(), t.getCap(), t.currentPoints(now), t.maxPoints(), t.getLastDoneAt(),
                    "/t/" + t.getSlug(), t.getCurve(), t.getDeadTime().toSeconds(), t.getSteepness(),
                    t.getStartMultiplier(), t.claimableAt(), t.isClaimable(now), t.isOneOff() ? null : t.dueAt(),
                    t.getExtraFields(), t.isLongRunning(), t.getHoldTime().toSeconds(), held, t.isOneOff(),
                    t.isSpent());
        }
    }

    public record HeldDto(String sub, String name, Instant since,
                          @Schema(description = "Released automatically at this time unless claimed first") Instant until,
                          @Schema(description = "Points locked in at pick-up, paid when it's claimed") Integer points) {
    }

    public record ClaimDto(String slug, String who,
                           @Schema(description = "Points you got (your share of a joint claim)") int points,
                           @Schema(description = "Id of your completion; the celebration page is "
                                   + "/t/{slug}/done/{completionId}") long completionId,
                           @Schema(description = "Whole pot, before splitting") int potTotal,
                           @Schema(description = "Everyone credited, claimer first") List<ParticipantDto> participants,
                           @Schema(description = "When the task can be claimed again") Instant claimableAt,
                           @Schema(description = "Extra field values recorded, normalised") Map<String, String> data) {
        static ClaimDto of(TaskService.ClaimResult r) {
            return new ClaimDto(r.task().getSlug(), r.who(), r.points(), r.completion().getId(), r.pot(),
                    r.participants().stream().map(c -> new ParticipantDto(c.getUserSub(), c.getUserName(),
                            c.getPoints(), c.isClaimer())).toList(),
                    r.task().claimableAt(), r.completion().getData());
        }
    }

    public record ParticipantDto(String sub, String name, int points, boolean claimer) {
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

    /** Tasks people can do. {@code ?spent=true}: instead, the one-offs that were claimed and wait to be renewed. */
    @GetMapping("/tasks")
    List<TaskDto> tasks(@RequestParam(defaultValue = "false") boolean spent) {
        Instant now = service.now();
        return (spent ? service.spentOneOffs() : service.listByPoints()).stream().map(t -> TaskDto.of(t, now)).toList();
    }

    /** Make a claimed one-off available again (manage). 409 if it already is, 400 if it isn't a one-off. */
    @PostMapping("/tasks/{slug}/renew")
    TaskDto renew(@PathVariable String slug, Authentication auth) {
        return TaskDto.of(service.renew(auth, slug), service.now());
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

    /** Body is optional: {@code {"coClaimers":["bob"],"data":{"use-by":"2026-12-12"}}}. 409 during dead time. */
    @PostMapping("/tasks/{slug}/claim")
    ClaimDto claim(@PathVariable String slug, @RequestBody(required = false) ClaimRequest body, Authentication auth) {
        return ClaimDto.of(service.claim(auth, slug, body == null ? ClaimRequest.NONE : body));
    }

    /**
     * Long-running tasks: pick it up (claim permission). Locks the task for you and locks in its points; claim it
     * when done. 409 if someone else has it or it's not claimable yet.
     */
    @PostMapping("/tasks/{slug}/pick-up")
    TaskDto pickUp(@PathVariable String slug, Authentication auth) {
        return TaskDto.of(service.pickUp(auth, slug), service.now());
    }

    /** Give a picked-up task back unfinished: the holder, task managers and admins. 409 if nobody has it. */
    @PostMapping("/tasks/{slug}/release")
    TaskDto release(@PathVariable String slug, Authentication auth) {
        return TaskDto.of(service.release(auth, slug), service.now());
    }

    /** Claim during dead time: 409 with the time it becomes claimable. */
    @ExceptionHandler(NotClaimableException.class)
    ProblemDetail notClaimable(NotClaimableException e) {
        ProblemDetail p = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getReason());
        p.setTitle("Not claimable yet");
        p.setProperty("claimableAt", e.getClaimableAt());
        return p;
    }

    /** Other refusals from the service (400 bad co-claimer / extra data, 404, ...) with their reason. */
    @ExceptionHandler(org.springframework.web.server.ResponseStatusException.class)
    org.springframework.http.ResponseEntity<ProblemDetail> refused(org.springframework.web.server.ResponseStatusException e) {
        return org.springframework.http.ResponseEntity.status(e.getStatusCode())
                .body(ProblemDetail.forStatusAndDetail(e.getStatusCode(), e.getReason()));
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
