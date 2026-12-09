package space.hackspace.points.web;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

import space.hackspace.points.security.CurrentUser;

/** Puts the logged-in user in every page's model, including Spring Boot's error page, so the header works there. */
@ControllerAdvice
public class GlobalModel {

    private final boolean liveUpdates;

    public GlobalModel(space.hackspace.points.events.EventsProperties events) {
        this.liveUpdates = events.sse().enabled();
    }

    /** Pages connect to /events (htmx SSE extension) only when the stream is enabled. */
    @ModelAttribute("liveUpdates")
    boolean liveUpdates() {
        return liveUpdates;
    }

    @ModelAttribute("user")
    CurrentUser user() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return CurrentUser.of(auth);
    }
}
