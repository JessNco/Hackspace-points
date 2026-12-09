package space.hackspace.points.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrlPattern;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import space.hackspace.points.domain.Task;
import space.hackspace.points.domain.TaskRepository;
import space.hackspace.points.qr.QrDecode;

/** With public-read off, the stream D pages need a login like everything else; public-base-url drives QR links. */
@SpringBootTest(properties = {
        "hackspace.security.public-read=false",
        "hackspace.public-base-url=https://points.example.org/"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PrivateReadIntegrationTest {

    @Autowired MockMvc mvc;
    @Autowired TaskRepository tasks;

    private Task task() {
        String slug = "private-" + UUID.randomUUID().toString().substring(0, 8);
        return tasks.save(new Task(slug, "Private task", "", Duration.ofDays(1), 10, 3, Instant.now(), "seed"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/", "/kiosk", "/leaderboard", "/qr", "/calendar.ics", "/t/SLUG", "/t/SLUG/qr.svg"})
    void anonymousIsSentToLogin(String path) throws Exception {
        mvc.perform(get(path.replace("SLUG", task().getSlug())))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrlPattern("**/oauth2/authorization/oidc"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/kiosk", "/leaderboard", "/qr", "/calendar.ics", "/t/SLUG/qr.svg"})
    void loggedInMemberCanView(String path) throws Exception {
        mvc.perform(get(path.replace("SLUG", task().getSlug()))
                        .with(oidcLogin().idToken(t -> t.subject("dave-sub").claim("preferred_username", "dave"))))
                .andExpect(status().isOk());
    }

    /** Logged-in responses must never be cached: no shared cache may hand them to anonymous users. */
    @ParameterizedTest
    @ValueSource(strings = {"/calendar.ics", "/t/SLUG/qr.svg"})
    void loggedInResponsesAreNotStored(String path) throws Exception {
        mvc.perform(get(path.replace("SLUG", task().getSlug()))
                        .with(oidcLogin().idToken(t -> t.subject("dave-sub").claim("preferred_username", "dave"))))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.allOf(
                        org.hamcrest.Matchers.containsString("no-store"),
                        org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("max-age=3")))));
    }

    @Test
    void configuredPublicBaseUrlWinsOverTheRequest() throws Exception {
        Task t = task();
        String svg = mvc.perform(get("/t/" + t.getSlug() + "/qr.svg").header("X-Forwarded-Host", "elsewhere.example")
                        .with(oidcLogin().idToken(i -> i.subject("dave-sub"))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(QrDecode.decode(svg)).isEqualTo("https://points.example.org/t/" + t.getSlug());
    }

    // ---------------------------------------------------------------- live updates (SSE)

    @Test
    void eventStreamsNeedAuthenticationWithoutPublicRead() throws Exception {
        // an EventSource can't follow a login redirect: 401, and no session is created for it
        mvc.perform(get("/events").accept("text/event-stream"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().doesNotExist("Set-Cookie"));
        mvc.perform(get("/api/v1/events").accept("text/event-stream")).andExpect(status().isUnauthorized());
    }

    @Test
    void loggedInMemberAndBearerTokenMaySubscribe() throws Exception {
        mvc.perform(get("/events").accept("text/event-stream")
                        .with(oidcLogin().idToken(t -> t.subject("dave-sub").claim("preferred_username", "dave"))))
                .andExpect(status().isOk()).andExpect(request().asyncStarted());
        mvc.perform(get("/api/v1/events").accept("text/event-stream")
                        .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt()))
                .andExpect(status().isOk()).andExpect(request().asyncStarted());
    }
}
