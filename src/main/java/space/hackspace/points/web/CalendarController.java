package space.hackspace.points.web;

import java.net.URI;
import java.time.Duration;
import java.util.List;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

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
        List<TaskCalendar.Entry> entries = service.listByPoints().stream()
                .map(t -> new TaskCalendar.Entry(t.getSlug(), t.getName(), t.getDescription(), t.getInterval(),
                        TaskView.every(t.getInterval()), t.getBasePoints(), t.maxPoints(), t.getLastDoneAt(),
                        base + "/t/" + t.getSlug()))
                .toList();
        String body = TaskCalendar.render("Hackspace chores", host == null ? "hackspace-points" : host, entries,
                service.now());
        return ResponseEntity.ok()
                .contentType(TEXT_CALENDAR)
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"hackspace-points.ics\"")
                .cacheControl(PublicUrls.cacheControl(security, Duration.ofMinutes(5)))
                .body(body);
    }
}
