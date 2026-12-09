package space.hackspace.points.events.sinks;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import space.hackspace.points.events.EventsProperties.Format;
import space.hackspace.points.events.EventsProperties.Webhook;
import space.hackspace.points.spi.EventSink;
import space.hackspace.points.spi.PointsEvent;

/**
 * POSTs events to the configured webhooks: {@code generic} = the event JSON, {@code discord} = {"content": text},
 * {@code slack} = {"text": text}. A failing webhook is logged and doesn't affect the others.
 */
public class WebhookSink implements EventSink {

    private static final Logger log = LoggerFactory.getLogger(WebhookSink.class);

    private final List<Webhook> hooks;
    private final ObjectMapper json;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    public WebhookSink(List<Webhook> hooks, ObjectMapper json) {
        this.hooks = hooks.stream().filter(h -> h.url() != null && !h.url().isBlank()).toList();
        this.json = json;
    }

    @Override
    public String name() {
        return "webhook";
    }

    @Override
    public void start(space.hackspace.points.spi.SinkContext context) {
        for (Webhook h : hooks) {
            URI uri = URI.create(h.url());
            log.info("Webhook {} ({}) for {}", redact(uri), h.format(),
                    h.events().isEmpty() ? "all events" : h.events());
        }
    }

    @Override
    public void deliver(PointsEvent event) throws Exception {
        int failed = 0;
        for (Webhook h : hooks) {
            if (!h.events().isEmpty() && !h.events().contains(event.type())) {
                continue;
            }
            try {
                try {
                    post(h, event);
                } catch (HttpStatusException | java.net.http.HttpTimeoutException e) {
                    throw e; // the server answered (or is slow): don't retry
                } catch (IOException e) {
                    // one retry for connection-level failures, typically a pooled keep-alive connection the
                    // server had already closed
                    post(h, event);
                }
            } catch (IOException | RuntimeException e) {
                failed++;
                log.warn("Webhook {} failed for {}: {}", redact(URI.create(h.url())), event.type(), e.toString());
            }
        }
        if (failed > 0) {
            throw new IOException(failed + " webhook(s) failed");
        }
    }

    private void post(Webhook h, PointsEvent event) throws IOException, InterruptedException {
        HttpRequest req = HttpRequest.newBuilder(URI.create(h.url())).timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .header("User-Agent", "hackspace-points")
                .POST(HttpRequest.BodyPublishers.ofString(body(h.format(), event))).build();
        HttpResponse<Void> res = http.send(req, HttpResponse.BodyHandlers.discarding());
        if (res.statusCode() / 100 != 2) {
            throw new HttpStatusException(res.statusCode());
        }
    }

    String body(Format format, PointsEvent event) throws JsonProcessingException {
        return switch (format) {
            case GENERIC -> event.json();
            case DISCORD -> json.writeValueAsString(Map.of("content", EventText.describe(event, false),
                    "allowed_mentions", Map.of("parse", List.of())));
            case SLACK -> json.writeValueAsString(Map.of("text", EventText.describe(event, true)));
        };
    }

    static final class HttpStatusException extends IOException {
        HttpStatusException(int status) {
            super("HTTP " + status);
        }
    }

    /** Discord/Slack webhook URLs contain secrets in the path: log only scheme and host. */
    private static String redact(URI uri) {
        return uri.getScheme() + "://" + uri.getHost() + (uri.getPort() > 0 ? ":" + uri.getPort() : "") + "/…";
    }
}
