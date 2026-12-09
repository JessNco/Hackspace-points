package space.hackspace.points.events.sinks;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;

import space.hackspace.points.events.EventsProperties.Format;
import space.hackspace.points.events.EventsProperties.Mqtt;
import space.hackspace.points.events.EventsProperties.Webhook;
import space.hackspace.points.spi.PointsEvent;
import space.hackspace.points.spi.PointsEvent.Participant;
import space.hackspace.points.spi.PointsEvent.TaskSnapshot;

class WebhookSinkTest {

    final ObjectMapper json = new ObjectMapper();
    final List<String> received = new CopyOnWriteArrayList<>();
    HttpServer server;
    String base;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/ok", ex -> {
            received.add(ex.getRequestURI().getPath() + " " + new String(ex.getRequestBody().readAllBytes(),
                    StandardCharsets.UTF_8));
            ex.sendResponseHeaders(204, -1);
            ex.close();
        });
        server.createContext("/fail", ex -> {
            ex.sendResponseHeaders(500, -1);
            ex.close();
        });
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    static PointsEvent claimed() {
        var task = new TaskSnapshot("bins", "Empty the bins", "https://points.example/t/bins", 0, 15, 45, 0, false,
                Instant.EPOCH, Instant.EPOCH, 360, false);
        return new PointsEvent("id-1", PointsEvent.TASK_CLAIMED, Instant.EPOCH, task,
                List.of(new Participant("a-sub", "alice", 15)), 15, "{\"type\":\"task.claimed\"}");
    }

    @Test
    void formatsAndFilters() throws Exception {
        var sink = new WebhookSink(List.of(
                new Webhook(base + "/ok/generic", Format.GENERIC, List.of()),
                new Webhook(base + "/ok/discord", Format.DISCORD, List.of("task.claimed")),
                new Webhook(base + "/ok/slack", Format.SLACK, List.of()),
                new Webhook(base + "/ok/filtered", Format.GENERIC, List.of("task.maxed"))), json);
        sink.deliver(claimed());
        assertThat(received).hasSize(3);
        assertThat(received).contains("/ok/generic {\"type\":\"task.claimed\"}");
        String discord = received.stream().filter(s -> s.startsWith("/ok/discord")).findFirst().orElseThrow();
        @SuppressWarnings("unchecked")
        Map<String, Object> d = json.readValue(discord.substring(discord.indexOf(' ') + 1), Map.class);
        assertThat(d.get("content")).isEqualTo("alice did **Empty the bins** for 15 points https://points.example/t/bins");
        String slack = received.stream().filter(s -> s.startsWith("/ok/slack")).findFirst().orElseThrow();
        assertThat(slack).contains("\"text\":\"alice did *Empty the bins* for 15 points <https://points.example/t/bins|open>\"");
    }

    @Test
    void oneFailingWebhookDoesNotStopTheOthers() {
        var sink = new WebhookSink(List.of(new Webhook(base + "/fail", Format.GENERIC, List.of()),
                new Webhook(base + "/ok/after", Format.GENERIC, List.of())), json);
        assertThatThrownBy(() -> sink.deliver(claimed())).hasMessageContaining("1 webhook(s) failed");
        assertThat(received).singleElement().asString().startsWith("/ok/after");
    }

    @Test
    void malformedUrlsAreSkippedAndTheirTokensNeverLogged() throws Exception {
        var logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(WebhookSink.class);
        var appender = new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();
        appender.start();
        logger.addAppender(appender);
        try {
            var sink = new WebhookSink(List.of(
                    new Webhook("https://discord.com/api/webhooks/123/SECRET-TOKEN with space", Format.DISCORD, List.of()),
                    new Webhook("https://user:PASSWORD@hooks.example/x/%zz-SECRET2", Format.SLACK, List.of()),
                    new Webhook("ftp://files.example/SECRET3", Format.GENERIC, List.of()),
                    new Webhook(base + "/ok/valid", Format.GENERIC, List.of())), json);
            sink.start(null); // used to throw IllegalArgumentException carrying the whole URL
            sink.deliver(claimed());
            assertThat(received).singleElement().asString().startsWith("/ok/valid");
        } finally {
            logger.detachAppender(appender);
        }
        List<String> lines = appender.list.stream().map(e -> e.getFormattedMessage()
                + (e.getThrowableProxy() == null ? "" : e.getThrowableProxy().getMessage())).toList();
        assertThat(lines).anySatisfy(l -> assertThat(l).contains("https://discord.com/…").contains("ignored"));
        assertThat(lines).anySatisfy(l -> assertThat(l).contains("https://hooks.example/…"));
        assertThat(String.join("\n", lines)).doesNotContain("SECRET").doesNotContain("PASSWORD")
                .doesNotContain("webhooks/123");
        assertThat(WebhookSink.redact("not a url at all")).isEqualTo("(unparseable URL)");
    }

    @Test
    void mqttTopics() {
        var sink = new MqttSink(new Mqtt(true, "tcp://x:1883", null, null, null, "hackspace/points", 1, true), json);
        assertThat(sink.eventTopic(claimed())).isEqualTo("hackspace/points/claimed/bins");
    }
}
