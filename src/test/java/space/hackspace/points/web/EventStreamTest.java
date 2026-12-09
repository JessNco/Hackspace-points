package space.hackspace.points.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

import io.micrometer.core.instrument.MeterRegistry;

import space.hackspace.points.domain.Task;
import space.hackspace.points.domain.TaskRepository;
import space.hackspace.points.events.TaskEvents;
import space.hackspace.points.metrics.TaskMetrics;
import space.hackspace.points.spi.PointsEvent.Participant;

/** The SSE stream on a real server (async dispatch through the security chains, disconnects, the cap). */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "hackspace.events.sse.max-clients=2", "hackspace.events.sse.heartbeat=200ms",
        "management.server.port=-1"})
@ActiveProfiles("test")
class EventStreamTest {

    @LocalServerPort int port;
    @Autowired SseHub hub;
    @Autowired TaskEvents events;
    @Autowired TaskRepository tasks;
    @Autowired TransactionTemplate tx;
    @Autowired MeterRegistry meters;
    @Autowired TaskMetrics taskMetrics;

    final HttpClient http = HttpClient.newHttpClient();

    private HttpResponse<InputStream> open(String path) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Accept", "text/event-stream").build(), HttpResponse.BodyHandlers.ofInputStream());
    }

    private static void awaitTrue(java.util.function.BooleanSupplier c, long ms) throws InterruptedException {
        long end = System.currentTimeMillis() + ms;
        while (!c.getAsBoolean() && System.currentTimeMillis() < end) {
            Thread.sleep(20);
        }
    }

    /** Reads lines until one starts with "data:" after an "event: type" line; returns the event block. */
    private static CompletableFuture<List<String>> readEvent(BufferedReader in, String type) {
        return CompletableFuture.supplyAsync(() -> {
            List<String> block = new ArrayList<>();
            try {
                String line;
                boolean ours = false;
                while ((line = in.readLine()) != null) {
                    if (line.isEmpty()) {
                        if (ours) {
                            return block;
                        }
                        block.clear();
                        continue;
                    }
                    block.add(line);
                    ours |= line.equals("event:" + type);
                }
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
            return block;
        });
    }

    @Test
    void streamsEventsWithoutSubsAndCleansUpDisconnectedClients() throws Exception {
        Task t = tasks.save(new Task("sse-" + System.nanoTime(), "SSE task", "", Duration.ofDays(1), 10, 3,
                Instant.now(), "seed"));
        HttpResponse<InputStream> res = open("/events");
        assertThat(res.statusCode()).isEqualTo(200);
        assertThat(res.headers().firstValue("Content-Type").orElse("")).startsWith("text/event-stream");
        assertThat(res.headers().firstValue("Set-Cookie")).isEmpty();
        BufferedReader in = new BufferedReader(new InputStreamReader(res.body(), StandardCharsets.UTF_8));
        awaitTrue(() -> hub.clientCount() == 1, 5000);
        assertThat(hub.clientCount()).isEqualTo(1);
        assertThat(meters.get("hackspace.sse.clients").gauge().value()).isEqualTo(1.0);

        var got = readEvent(in, "task.claimed");
        tx.executeWithoutResult(s -> events.claimed(t, 10, List.of(new Participant("secret-sub", "Alice", 10))));
        List<String> block = got.get(5, TimeUnit.SECONDS);
        String data = block.stream().filter(l -> l.startsWith("data:")).findFirst().orElseThrow();
        assertThat(data).contains("\"slug\":\"" + t.getSlug() + "\"").contains("\"name\":\"Alice\"")
                .doesNotContain("secret-sub").doesNotContain("\"sub\"");
        assertThat(block).anyMatch(l -> l.startsWith("id:"));

        // the gauge is on the management registry only, never on the public /metrics
        taskMetrics.refresh();
        assertThat(taskMetrics.scrapePublic("text/plain; version=0.0.4; charset=utf-8")).doesNotContain("hackspace_sse")
                .doesNotContain("events_delivered");

        // client goes away: the next heartbeat fails and the stream is removed
        res.body().close();
        awaitTrue(() -> hub.clientCount() == 0, 5000);
        assertThat(hub.clientCount()).isZero();
    }

    @Test
    void capIsEnforcedAndTheApiStreamWorksToo() throws Exception {
        HttpResponse<InputStream> a = open("/events");
        HttpResponse<InputStream> b = open("/api/v1/events");
        awaitTrue(() -> hub.clientCount() == 2, 5000);
        assertThat(a.statusCode()).isEqualTo(200);
        assertThat(b.statusCode()).isEqualTo(200);
        HttpResponse<InputStream> c = open("/events");
        assertThat(c.statusCode()).isEqualTo(503);
        c.body().close();
        a.body().close();
        b.body().close();
        awaitTrue(() -> hub.clientCount() == 0, 5000);
        assertThat(hub.clientCount()).isZero();
    }
}
