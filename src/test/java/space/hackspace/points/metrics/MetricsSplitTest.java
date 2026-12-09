package space.hackspace.points.metrics;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.test.context.ActiveProfiles;

import space.hackspace.points.domain.Task;
import space.hackspace.points.domain.TaskRepository;
import space.hackspace.points.service.TaskService;

/**
 * Metrics split (C2): the management port serves everything (JVM, HTTP, app and task metrics) without hitting the
 * browser login; the public {@code /metrics} on the main port serves task metrics only.
 */
@AutoConfigureObservability // Boot tests disable metrics export (and so /actuator/prometheus) without this
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = "management.server.port=0")
@ActiveProfiles("test")
class MetricsSplitTest {

    @LocalServerPort int port;
    @LocalManagementPort int managementPort;
    @Autowired TaskRepository tasks;
    @Autowired TaskService service;
    @Autowired TaskMetrics metrics;
    @Autowired space.hackspace.points.domain.MemberRepository members;

    final HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();

    HttpResponse<String> get(int p, String path) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + p + path)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void publicEndpointHasTaskMetricsOnly() throws Exception {
        Task t = tasks.save(new Task("metrics-bins", "Bins", "", Duration.ofDays(1), 10, 3,
                Instant.now().minus(Duration.ofDays(2)), "seed"));
        service.claim(new TestingAuthenticationToken("alice", "x", "PERM_CLAIM"), t.getSlug());
        metrics.refresh();

        var res = get(port, "/metrics");
        assertThat(res.statusCode()).isEqualTo(200);
        assertThat(res.headers().firstValue("Content-Type").orElse("")).startsWith("text/plain");
        String body = res.body();
        assertThat(body).contains("hackspace_task_points{task=\"metrics-bins\"} 0.0",
                "hackspace_task_due_ratio{task=\"metrics-bins\"}",
                "hackspace_task_claimable{task=\"metrics-bins\"} 0.0",
                "hackspace_claims_total{task=\"metrics-bins\"} 1.0",
                "hackspace_task_points_awarded_total{task=\"metrics-bins\"} 20.0",
                "hackspace_points_awarded_total ");
        // nothing but hackspace_* task metrics
        body.lines().filter(l -> !l.startsWith("#") && !l.isBlank())
                .forEach(l -> assertThat(l).startsWith("hackspace_"));
        assertThat(body).doesNotContain("jvm_", "process_", "http_server_", "hikaricp_", "hackspace_events");
    }

    /** A joint claim is one completion row per participant, but one claim. Points still add up over all rows. */
    @Test
    void jointClaimCountsOnce() throws Exception {
        Instant twoDaysAgo = Instant.now().minus(Duration.ofDays(2));
        Task warmup = tasks.save(new Task("metrics-warmup", "Warmup", "", Duration.ofDays(1), 10, 3, twoDaysAgo,
                "seed"));
        Task joint = tasks.save(new Task("metrics-joint", "Joint", "", Duration.ofDays(1), 10, 3, twoDaysAgo,
                "seed"));
        // co-claimers must have claimed something themselves first
        members.save(new space.hackspace.points.domain.Member("metrics-bob", "metrics-bob", Instant.now()));
        service.claim(new TestingAuthenticationToken("metrics-bob", "x", "PERM_CLAIM"), warmup.getSlug());
        var r = service.claim(new TestingAuthenticationToken("metrics-alice", "x", "PERM_CLAIM"), joint.getSlug(),
                new space.hackspace.points.service.ClaimRequest(java.util.List.of("metrics-bob"), java.util.Map.of()));
        assertThat(r.participants()).hasSize(2); // two completion rows, one claim
        metrics.refresh();

        String body = get(port, "/metrics").body();
        assertThat(body).contains("hackspace_claims_total{task=\"metrics-joint\"} 1.0",
                "hackspace_task_points_awarded_total{task=\"metrics-joint\"} 20.0");
    }

    @Test
    void managementPortHasEverythingWithoutLogin() throws Exception {
        metrics.refresh();
        get(port, "/metrics"); // produce an HTTP server metric
        var res = get(managementPort, "/actuator/prometheus");
        assertThat(res.statusCode()).isEqualTo(200);
        assertThat(res.body()).contains("jvm_memory_used_bytes", "process_cpu_usage", "http_server_requests",
                "hackspace_task_points{", "hackspace_points_awarded_total");
        assertThat(get(managementPort, "/actuator/health").statusCode()).isEqualTo(200);
        assertThat(get(managementPort, "/actuator/metrics").statusCode()).isEqualTo(200);
        assertThat(get(managementPort, "/actuator/info").statusCode()).isEqualTo(200);
    }

    @Test
    void actuatorIsNotOnTheMainPortButHealthzIs() throws Exception {
        assertThat(get(port, "/actuator/prometheus").statusCode()).isNotEqualTo(200);
        assertThat(get(port, "/actuator/metrics").statusCode()).isNotEqualTo(200);
        assertThat(get(port, "/actuator/health").statusCode()).isNotEqualTo(200);
        var health = get(port, "/healthz");
        assertThat(health.statusCode()).isEqualTo(200);
        assertThat(health.body()).contains("\"status\":\"UP\"").doesNotContain("components");
    }
}
