package space.hackspace.points.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrlPattern;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.OidcLoginRequestPostProcessor;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import space.hackspace.points.MutableClock;
import space.hackspace.points.domain.CompletionRepository;
import space.hackspace.points.domain.Task;
import space.hackspace.points.domain.TaskRepository;
import space.hackspace.points.security.Perm;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class SecurityIntegrationTest {

    @TestConfiguration
    static class ClockConfig {
        @Bean
        @Primary
        MutableClock testClock() {
            return new MutableClock(Instant.parse("2026-06-01T12:00:00Z"));
        }
    }

    @Autowired MockMvc mvc;
    @Autowired TaskRepository tasks;
    @Autowired CompletionRepository completions;
    @Autowired MutableClock clock;

    private Task task(String name) {
        String slug = name.toLowerCase().replaceAll("[^a-z0-9]+", "-") + "-" + UUID.randomUUID().toString().substring(0, 6);
        return tasks.save(new Task(slug, name, "", Duration.ofDays(1), 10, 3, clock.instant(), "seed"));
    }

    private static java.util.Collection<org.springframework.security.core.GrantedAuthority> grants(Perm... perms) {
        return Arrays.stream(perms)
                .<org.springframework.security.core.GrantedAuthority>map(p -> new SimpleGrantedAuthority(p.authority()))
                .toList();
    }

    private static OidcLoginRequestPostProcessor browser(String user, Perm... perms) {
        return oidcLogin()
                .idToken(t -> t.subject(user + "-sub").claim("preferred_username", user))
                .authorities(grants(perms));
    }

    private static JwtRequestPostProcessor bearer(String user, Perm... perms) {
        return jwt().jwt(j -> j.subject(user + "-sub").claim("preferred_username", user))
                .authorities(grants(perms));
    }

    // ---------------------------------------------------------------- browser chain

    @Test
    void anonymousCanBrowseButMustLogInToClaim() throws Exception {
        Task t = task("Empty the bins");
        mvc.perform(get("/")).andExpect(status().isOk()).andExpect(content().string(containsString("Empty the bins")));
        mvc.perform(get("/t/" + t.getSlug())).andExpect(status().isOk())
                .andExpect(content().string(containsString("Log in to claim")))
                .andExpect(content().string(not(containsString("I did it"))));
        mvc.perform(post("/t/" + t.getSlug() + "/done").with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrlPattern("**/oauth2/authorization/oidc"));
        mvc.perform(get("/t/" + t.getSlug() + "/login"))
                .andExpect(redirectedUrlPattern("**/oauth2/authorization/oidc"));
    }

    @Test
    void loginLinkBouncesBackToTask() throws Exception {
        Task t = task("Bounce");
        mvc.perform(get("/t/" + t.getSlug() + "/login").with(browser("alice")))
                .andExpect(redirectedUrl("/t/" + t.getSlug()));
    }

    @Test
    void claimNeedsPermissionAndCsrf() throws Exception {
        Task t = task("Sweep");
        clock.advance(Duration.ofDays(1));

        mvc.perform(post("/t/" + t.getSlug() + "/done").with(browser("dave")).with(csrf()))
                .andExpect(status().isForbidden());
        mvc.perform(post("/t/" + t.getSlug() + "/done").with(browser("alice", Perm.CLAIM)))
                .andExpect(status().isForbidden()); // no CSRF token
        mvc.perform(post("/t/" + t.getSlug() + "/done").with(browser("alice", Perm.CLAIM)).with(csrf()))
                .andExpect(redirectedUrlPattern("/t/" + t.getSlug() + "/done/*"));

        var done = completions.findAll().stream().filter(c -> c.getTask().getId().equals(t.getId())).toList();
        assertThat(done).hasSize(1);
        assertThat(done.get(0).getUserSub()).isEqualTo("alice-sub");
        assertThat(done.get(0).getPoints()).isEqualTo(10);

        // immediately claiming again is refused (dead time) with a friendly message, and earns nothing
        mvc.perform(post("/t/" + t.getSlug() + "/done").with(browser("bob", Perm.CLAIM)).with(csrf()))
                .andExpect(redirectedUrl("/t/" + t.getSlug()))
                .andExpect(flash().attribute("claimMessage", containsString("Too soon")));
        assertThat(completions.findAll().stream().filter(c -> c.getTask().getId().equals(t.getId()))
                .mapToInt(c -> c.getPoints()).sum()).isEqualTo(10);
    }

    @Test
    void taskPageShowsOnlyAllowedControls() throws Exception {
        Task t = task("Controls");
        mvc.perform(get("/t/" + t.getSlug()).with(browser("dave")))
                .andExpect(content().string(containsString("have permission to claim")))
                .andExpect(content().string(not(containsString("Edit / remove"))));
        mvc.perform(get("/t/" + t.getSlug()).with(browser("bob", Perm.CLAIM, Perm.MANAGE)))
                .andExpect(content().string(containsString("I did it")))
                .andExpect(content().string(containsString("Save changes")))
                .andExpect(content().string(not(containsString("Remove task"))));
    }

    @Test
    void createEditDeleteNeedTheirPermissions() throws Exception {
        mvc.perform(get("/new").with(browser("alice", Perm.CLAIM))).andExpect(status().isForbidden());
        mvc.perform(post("/new").with(browser("alice", Perm.CLAIM)).with(csrf())
                .param("name", "Nope").param("amount", "1").param("unit", "DAYS")
                .param("basePoints", "5").param("cap", "3"))
                .andExpect(status().isForbidden());

        mvc.perform(post("/new").with(browser("bob", Perm.MANAGE)).with(csrf())
                        .param("name", "Clean the laser bed").param("amount", "2").param("unit", "WEEKS")
                        .param("basePoints", "40").param("cap", "2"))
                .andExpect(redirectedUrlPattern("/t/clean-the-laser-bed*"));
        Task t = tasks.findAll().stream().filter(x -> x.getName().equals("Clean the laser bed")).findFirst().orElseThrow();
        assertThat(t.getInterval()).isEqualTo(Duration.ofDays(14));
        assertThat(t.getCreatedBy()).isEqualTo("bob-sub");

        mvc.perform(post("/t/" + t.getSlug() + "/edit").with(browser("bob", Perm.MANAGE)).with(csrf())
                        .param("name", "Clean the laser bed & lens").param("amount", "1").param("unit", "WEEKS")
                        .param("basePoints", "40").param("cap", "2"))
                .andExpect(redirectedUrl("/t/" + t.getSlug()));
        assertThat(tasks.findById(t.getId()).orElseThrow().getSlug()).isEqualTo(t.getSlug()); // slug stable

        mvc.perform(post("/t/" + t.getSlug() + "/delete").with(browser("bob", Perm.MANAGE)).with(csrf()))
                .andExpect(status().isForbidden());
        mvc.perform(post("/t/" + t.getSlug() + "/delete").with(browser("carol", Perm.DELETE)).with(csrf()))
                .andExpect(redirectedUrl("/"));
        mvc.perform(get("/t/" + t.getSlug())).andExpect(status().isNotFound());
    }

    @Test
    void invalidFormIsRejectedWithErrors() throws Exception {
        mvc.perform(post("/new").with(browser("bob", Perm.MANAGE)).with(csrf())
                        .param("name", "").param("amount", "-1").param("unit", "DAYS")
                        .param("basePoints", "0").param("cap", "3"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("class=\"err\"")));
    }

    @Test
    void userTextIsEscaped() throws Exception {
        Task t = task("<script>alert(1)</script>");
        mvc.perform(get("/t/" + t.getSlug()))
                .andExpect(content().string(not(containsString("<script>alert"))))
                .andExpect(content().string(containsString("&lt;script&gt;alert(1)&lt;/script&gt;")));
    }

    // ---------------------------------------------------------------- API chain

    @Test
    void apiReadIsPublicWritesNeedBearer() throws Exception {
        Task t = task("Api task");
        mvc.perform(get("/api/v1/tasks")).andExpect(status().isOk());
        mvc.perform(get("/api/v1/tasks/" + t.getSlug())).andExpect(status().isOk())
                .andExpect(jsonPath("$.url").value("/t/" + t.getSlug()));
        mvc.perform(post("/api/v1/tasks/" + t.getSlug() + "/claim")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/me")).andExpect(status().isUnauthorized());
    }

    @Test
    void apiClaimAndCreateEnforcePermissions() throws Exception {
        Task t = task("Api claim");
        clock.advance(Duration.ofHours(12));
        mvc.perform(post("/api/v1/tasks/" + t.getSlug() + "/claim").with(bearer("dave")))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/tasks/" + t.getSlug() + "/claim").with(bearer("alice", Perm.CLAIM)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.who").value("alice"))
                .andExpect(jsonPath("$.points").value(5));

        String body = """
                {"name":"Restock tea","amount":3,"unit":"DAYS","basePoints":15,"cap":2}""";
        mvc.perform(post("/api/v1/tasks").with(bearer("alice", Perm.CLAIM))
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/tasks").with(bearer("bob", Perm.MANAGE))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.slug").value(containsString("restock-tea")))
                .andExpect(jsonPath("$.intervalSeconds").value(3 * 86400));
        mvc.perform(post("/api/v1/tasks").with(bearer("bob", Perm.MANAGE))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"\",\"amount\":0}"))
                .andExpect(status().isBadRequest());

        mvc.perform(delete("/api/v1/tasks/" + t.getSlug()).with(bearer("bob", Perm.MANAGE)))
                .andExpect(status().isForbidden());
        mvc.perform(delete("/api/v1/tasks/" + t.getSlug()).with(bearer("carol", Perm.DELETE)))
                .andExpect(status().isNoContent());
    }

    @Test
    void openApiIsPublicAndOnlyDescribesV1() throws Exception {
        mvc.perform(get("/api/v1/openapi.json")).andExpect(status().isOk())
                .andExpect(jsonPath("$.info.version").value("v1"))
                .andExpect(jsonPath("$.paths['/api/v1/tasks/{slug}/claim'].post").exists())
                .andExpect(jsonPath("$.paths['/t/{slug}']").doesNotExist())
                .andExpect(jsonPath("$.components.securitySchemes.bearer.scheme").value("bearer"));
        String ui = mvc.perform(get("/api/docs")).andExpect(status().is3xxRedirection())
                .andReturn().getResponse().getRedirectedUrl();
        mvc.perform(get(ui)).andExpect(status().isOk());
        mvc.perform(get("/api/swagger-ui/swagger-initializer.js")).andExpect(status().isOk());
        mvc.perform(get("/api/tasks")).andExpect(status().isUnauthorized()); // old unversioned path is gone
    }

    @Test
    void meReportsPermissions() throws Exception {
        mvc.perform(get("/api/v1/me").with(bearer("bob", Perm.CLAIM, Perm.MANAGE)))
                .andExpect(jsonPath("$.name").value("bob"))
                .andExpect(jsonPath("$.canCreate").value(true))
                .andExpect(jsonPath("$.authorities").value(org.hamcrest.Matchers.hasItem("PERM_MANAGE")));
    }

    // ---------------------------------------------------------------- live updates (SSE)

    @Test
    void anonymousMaySubscribeToEventStreamsUnderPublicRead() throws Exception {
        mvc.perform(get("/events").accept("text/event-stream"))
                .andExpect(status().isOk()).andExpect(request().asyncStarted())
                .andExpect(header().doesNotExist("Set-Cookie"));
        mvc.perform(get("/api/v1/events").accept("text/event-stream"))
                .andExpect(status().isOk()).andExpect(request().asyncStarted());
    }

    @Test
    void apiEventStreamIsDocumented() throws Exception {
        mvc.perform(get("/api/v1/openapi.json")).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("\"/api/v1/events\"")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("text/event-stream")));
    }
}
