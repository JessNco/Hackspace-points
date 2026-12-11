package space.hackspace.points.web;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import space.hackspace.points.domain.Task;
import space.hackspace.points.ical.TaskCalendar;
import space.hackspace.points.security.HackspaceSecurityProperties;
import space.hackspace.points.service.TaskService;

/** Subscribable iCal feed: when each task is next due. */
@RestController
public class CalendarController {

    static final MediaType TEXT_CALENDAR = new MediaType("text", "calendar", java.nio.charset.StandardCharsets.UTF_8);

    private final TaskService service;
    private final PublicUrls urls;
    private final HackspaceSecurityProperties security;

    public CalendarController(TaskService service, PublicUrls urls, HackspaceSecurityProperties security) {
        this.service = service;
        this.urls = urls;
        this.security = security;
    }

    @GetMapping("/calendar.ics")
    ResponseEntity<String> calendar(HttpServletRequest request) {
        String base = urls.base(request);
        String host = URI.create(base).getHost();
        Instant now = service.now();
        List<TaskCalendar.Entry> entries = service.listByPoints().stream()
                .filter(t -> !t.isOneOff()) // no schedule, so nothing to put in a calendar
                .map(t -> new TaskCalendar.Entry(t.getSlug(), t.getName(), t.getDescription(),
                        TaskView.every(t.getInterval()), t.getBasePoints(), t.maxPoints(), t.getLastDoneAt(),
                        t.dueAt(), claimableFrom(t, now), base + "/t/" + t.getSlug()))
                .toList();
        String body = TaskCalendar.render("Hackspace chores", host == null ? "hackspace-points" : host, entries,
                now);
        return ResponseEntity.ok()
                .contentType(TEXT_CALENDAR)
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"hackspace-points.ics\"")
                .cacheControl(PublicUrls.cacheControl(security, Duration.ofMinutes(5)))
                .body(body);
    }

    /** Only tasks with a configured dead time (not just the 1-minute floor) that is still running. */
    static Instant claimableFrom(Task t, Instant now) {
        return t.getDeadTime().isPositive() && t.claimableAt().isAfter(now) ? t.claimableAt() : null;
    }
}
