package space.hackspace.points.web;

import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Live updates as server-sent events (see {@link SseHub}). {@code /events} is for the pages (htmx SSE extension;
 * same access rule as the pages: public under public-read, otherwise a login session); {@code /api/v1/events} is
 * the same stream for API clients (public under public-read, otherwise a bearer token).
 */
@RestController
public class EventStreamController {

    private final SseHub hub;

    public EventStreamController(SseHub hub) {
        this.hub = hub;
    }

    @GetMapping(path = "/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    SseEmitter events(HttpServletResponse response) {
        return open(response);
    }

    @Operation(summary = "Live event stream (server-sent events)", description = """
            One SSE message per event: `id` = event id, `event` = type (task.created, task.updated, task.archived,
            task.claimed, task.claimable, task.due, task.maxed), `data` = the event JSON as documented for webhooks,
            except that participants carry only `name` and `points`. Comment lines (`: hb`) are heartbeats.
            Delivery is best effort: after a reconnect, re-read `/api/v1/tasks` to resync. Public when public-read is
            on, otherwise needs a bearer token. 503 when the instance has too many open streams.""",
            responses = @ApiResponse(responseCode = "200", content = @Content(mediaType = "text/event-stream",
                    schema = @Schema(type = "string"))))
    @GetMapping(path = "/api/v1/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    SseEmitter apiEvents(HttpServletResponse response) {
        return open(response);
    }

    private SseEmitter open(HttpServletResponse response) {
        SseEmitter emitter = hub.open();
        response.setHeader("Cache-Control", "no-cache, no-transform");
        response.setHeader("X-Accel-Buffering", "no"); // nginx: don't buffer the stream
        return emitter;
    }
}
