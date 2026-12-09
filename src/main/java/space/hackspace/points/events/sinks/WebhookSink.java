package space.hackspace.points.events.sinks;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import space.hackspace.points.events.EventDispatcher;
import space.hackspace.points.events.EventsProperties.Format;
import space.hackspace.points.events.EventsProperties.Webhook;
import space.hackspace.points.spi.EventSink;
import space.hackspace.points.spi.PointsEvent;

/**
 * POSTs events to the configured webhooks: {@code generic} = the event JSON, {@code discord} = {"content": text},
 * {@code slack} = {"text": text}. A failing webhook is logged and doesn't affect the others.
 * <p>
 * The app registers one sink per configured webhook ({@link #perHook}, named {@code webhook-<8 hex of the URL's
 * SHA-256>}), so each webhook has its own delivery queue and retries: one that fails is retried on its own and
 * the others never receive an event twice because of it.
 */
public class WebhookSink implements EventSink {

    private static final Logger log = LoggerFactory.getLogger(WebhookSink.class);

    /** A configured webhook with its parsed URL and the form of it that may be logged. */
    private record Target(Webhook hook, URI uri, String redacted) {
    }

    private static final Pattern SCHEME_HOST = Pattern.compile("^([a-zA-Z][a-zA-Z0-9+.-]*)://(?:[^/?#@]*@)?([^/?#:]*)");

    private final List<Target> hooks;
    private final ObjectMapper json;
    private final String name;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    public WebhookSink(List<Webhook> hooks, ObjectMapper json) {
        this(hooks, json, "webhook");
    }

    WebhookSink(List<Webhook> hooks, ObjectMapper json, String name) {
        this.name = name;
        List<Target> ok = new ArrayList<>();
        for (Webhook h : hooks) {
            if (h.url() == null || h.url().isBlank()) {
                continue;
            }
            // URI.create's exception message contains the whole URL, token included: never log it
            String redacted = redact(h.url());
            try {
                URI uri = new URI(h.url().trim());
                String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
                if (!scheme.equals("http") && !scheme.equals("https") || uri.getHost() == null) {
                    log.warn("Webhook {} ignored: not an absolute http(s) URL", redacted);
                    continue;
                }
                ok.add(new Target(h, uri, redacted));
            } catch (URISyntaxException e) {
                log.warn("Webhook {} ignored: malformed URL", redacted);
            }
        }
        this.hooks = List.copyOf(ok);
        this.json = json;
    }

    @Override
    public String name() {
        return name;
    }

    /** One sink per usable webhook (see the class comment). */
    public static EventDispatcher.SinkGroup perHook(List<Webhook> hooks, ObjectMapper json) {
        List<EventSink> sinks = new ArrayList<>();
        for (Webhook h : hooks) {
            if (h.url() == null || h.url().isBlank()) {
                continue;
            }
            WebhookSink one = new WebhookSink(List.of(h), json, "webhook-" + shortHash(h.url().trim()));
            if (!one.hooks.isEmpty()) {
                sinks.add(one);
            }
        }
        List<EventSink> all = List.copyOf(sinks);
        return new EventDispatcher.SinkGroup() {
            @Override
            public String name() {
                return "webhooks";
            }

            @Override
            public List<EventSink> sinks() {
                return all;
            }
        };
    }

    static String shortHash(String url) {
        try {
            byte[] d = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(url.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(d, 0, 4);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public void start(space.hackspace.points.spi.SinkContext context) {
        for (Target t : hooks) {
            log.info("Webhook {} ({}) as sink '{}' for {}", t.redacted(), t.hook().format(), name,
                    t.hook().events().isEmpty() ? "all events" : t.hook().events());
        }
    }

    @Override
    public void deliver(PointsEvent event) throws Exception {
        int failed = 0;
        for (Target h : hooks) {
            if (!h.hook().events().isEmpty() && !h.hook().events().contains(event.type())) {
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
                log.warn("Webhook {} failed for {}: {}", h.redacted(), event.type(), scrub(e.toString(), h));
            }
        }
        if (failed > 0) {
            throw new IOException(failed + " webhook(s) failed");
        }
    }

    private void post(Target h, PointsEvent event) throws IOException, InterruptedException {
        HttpRequest req = HttpRequest.newBuilder(h.uri()).timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .header("User-Agent", "hackspace-points")
                .POST(HttpRequest.BodyPublishers.ofString(body(h.hook().format(), event))).build();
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

    /**
     * Discord/Slack webhook URLs contain secrets in the path (and maybe user info): log only scheme, host and port.
     * Never throws, also for malformed URLs.
     */
    static String redact(String url) {
        String u = url == null ? "" : url.trim();
        try {
            URI uri = new URI(u);
            if (uri.getScheme() != null && uri.getHost() != null) {
                return uri.getScheme() + "://" + uri.getHost() + (uri.getPort() > 0 ? ":" + uri.getPort() : "")
                        + "/…";
            }
        } catch (URISyntaxException e) {
            // fall through
        }
        Matcher m = SCHEME_HOST.matcher(u);
        if (m.find() && !m.group(2).isEmpty()) {
            return m.group(1) + "://" + m.group(2) + "/…";
        }
        return "(unparseable URL)";
    }

    /** Exception texts may echo the URL; replace it (and its path) with the redacted form. */
    private static String scrub(String text, Target t) {
        String out = text.replace(t.hook().url(), t.redacted());
        String path = t.uri().getRawPath();
        if (path != null && path.length() > 1) {
            out = out.replace(path, "/…");
        }
        return out;
    }
}
