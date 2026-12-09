package space.hackspace.points.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrlPattern;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.OidcLoginRequestPostProcessor;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import space.hackspace.points.domain.Task;
import space.hackspace.points.domain.TaskRepository;
import space.hackspace.points.security.Perm;

/** htmx progressive enhancement and PWA: fragment endpoints, htmx-aware security responses, no-JS delete. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class HtmxFrontendTest {

    @Autowired MockMvc mvc;
    @Autowired TaskRepository tasks;

    private Task task(String name) {
        String slug = name.toLowerCase().replaceAll("[^a-z0-9]+", "-") + "-" + UUID.randomUUID().toString().substring(0, 6);
        return tasks.save(new Task(slug, name, "", Duration.ofDays(1), 10, 3, Instant.now().minus(Duration.ofHours(12)), "seed"));
    }

    static OidcLoginRequestPostProcessor browser(String user, Perm... perms) {
        return oidcLogin()
                .idToken(t -> t.subject(user + "-sub").claim("preferred_username", user))
                .authorities(Arrays.stream(perms).<GrantedAuthority>map(p -> new SimpleGrantedAuthority(p.authority())).toList());
    }

    /** What htmx sends for a non-boosted request (poll, hx-post) issued from the given page. */
    static MockHttpServletRequestBuilder hx(MockHttpServletRequestBuilder b, String currentUrl) {
        return b.header("HX-Request", "true").header("HX-Current-URL", currentUrl);
    }

    // ---------------------------------------------------------------- pages carry the enhancement hooks

    @Test
    void pagesAreBoostedAndPollWithNoscriptFallback() throws Exception {
        Task t = task("Hooks");
        mvc.perform(get("/")).andExpect(status().isOk()).andExpect(content().string(allOf(
                containsString("<body hx-boost=\"true\">"),
                containsString("<noscript><meta http-equiv=\"refresh\" content=\"60\"></noscript>"),
                containsString("hx-get=\"/fragments/tasks\""),
                containsString("hx-get=\"/fragments/leaderboards\""),
                containsString("hx-trigger=\"every 20s, sse:task.created"),
                containsString("/js/htmx.min.js"),
                containsString("rel=\"manifest\""))));
        mvc.perform(get("/t/" + t.getSlug())).andExpect(content().string(allOf(
                containsString("hx-get=\"/fragments/task/" + t.getSlug() + "/points\""),
                not(containsString("http-equiv=\"refresh\"")))));
    }

    @Test
    void pagesConnectToTheLiveUpdateStream() throws Exception {
        Task t = task("Live");
        String connect = "hx-ext=\"sse\" sse-connect=\"/events\"";
        for (String page : new String[] {"/", "/t/" + t.getSlug(), "/kiosk", "/leaderboard"}) {
            mvc.perform(get(page)).andExpect(status().isOk()).andExpect(content().string(allOf(
                    containsString(connect), containsString("/js/htmx-ext-sse.min.js"),
                    containsString("sse:task.claimed delay:200ms"))));
        }
        // the kiosk keeps its no-JS meta refresh; a past season's leaderboard never changes: no stream
        mvc.perform(get("/kiosk")).andExpect(content().string(containsString("http-equiv=\"refresh\" content=\"30\"")));
        mvc.perform(get("/leaderboard?season=2020-Q1")).andExpect(content().string(allOf(
                not(containsString("sse-connect")), not(containsString("hx-get=")))));
    }

    // ---------------------------------------------------------------- fragments

    @Test
    void fragmentsRenderTheSameBlocksAsThePages() throws Exception {
        Task t = task("Fragment me");
        mvc.perform(hx(get("/fragments/tasks"), "http://localhost/")).andExpect(status().isOk())
                .andExpect(content().string(allOf(containsString("id=\"task-list\""), containsString("Fragment me"),
                        containsString("hx-trigger=\"every 20s, sse:task.created"), not(containsString("<html")), not(containsString("<header")))));
        mvc.perform(get("/fragments/leaderboards")).andExpect(status().isOk())
                .andExpect(content().string(allOf(containsString("id=\"leaderboards\""), containsString("This season ("))));
        mvc.perform(get("/fragments/task/" + t.getSlug() + "/points")).andExpect(status().isOk())
                .andExpect(content().string(allOf(containsString("id=\"task-points\""), containsString("never done"),
                        containsString(">5<")))); // half the interval elapsed: 5 of 10 base points
    }

    @Test
    void fragmentsNeverLeakControlsEvenToAdmins() throws Exception {
        Task t = task("No controls");
        for (String url : new String[]{"/fragments/task/" + t.getSlug() + "/points", "/fragments/tasks", "/fragments/leaderboards"}) {
            mvc.perform(get(url).with(browser("carol", Perm.CLAIM, Perm.MANAGE, Perm.DELETE)))
                    .andExpect(status().isOk())
                    .andExpect(content().string(allOf(not(containsString("<form")), not(containsString("_csrf")),
                            not(containsString("I did it")), not(containsString("Save changes")),
                            not(containsString("Remove task")))));
        }
    }

    @Test
    void fragmentOfUnknownOrRemovedTaskIs404() throws Exception {
        Task t = task("Gone soon");
        mvc.perform(post("/t/" + t.getSlug() + "/delete").with(browser("carol", Perm.DELETE)).with(csrf()));
        mvc.perform(get("/fragments/task/" + t.getSlug() + "/points")).andExpect(status().isNotFound());
        mvc.perform(get("/fragments/task/does-not-exist/points")).andExpect(status().isNotFound());
    }

    // ---------------------------------------------------------------- htmx-aware security

    @Test
    void htmxRequestsWithoutLoginGetHxRedirectNotALoginPage() throws Exception {
        Task t = task("Expired");
        String page = "http://localhost/t/" + t.getSlug();
        // hx-post (claim) from a task page by someone whose session is gone: reload that page
        MvcResult r = mvc.perform(hx(post("/t/" + t.getSlug() + "/done"), page).with(csrf()))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("HX-Redirect", "/t/" + t.getSlug()))
                .andExpect(header().doesNotExist("Location"))
                .andReturn();
        // ...and the XHR is not remembered as the post-login target
        var session = r.getRequest().getSession(false);
        assertThat(session == null ? null : session.getAttribute("SPRING_SECURITY_SAVED_REQUEST")).isNull();

        // boosted link to a protected page: reload exactly that URL (normal login flow then takes over)
        mvc.perform(get("/new").header("HX-Request", "true").header("HX-Boosted", "true")
                        .header("HX-Current-URL", "http://localhost/"))
                .andExpect(status().isUnauthorized()).andExpect(header().string("HX-Redirect", "/new"));
        // the redirect target is never a fragment, and never another origin
        mvc.perform(hx(post("/t/" + t.getSlug() + "/done"), "http://localhost/fragments/tasks").with(csrf()))
                .andExpect(header().string("HX-Redirect", "/"));
        mvc.perform(hx(post("/t/" + t.getSlug() + "/done"), "http://localhost//evil.example/x").with(csrf()))
                .andExpect(header().string("HX-Redirect", "/"));
        // plain browser requests are unchanged: redirect to the IdP
        mvc.perform(post("/t/" + t.getSlug() + "/done").with(csrf()))
                .andExpect(redirectedUrlPattern("**/oauth2/authorization/oidc"));
    }

    @Test
    void csrfFailureOnHtmxRequestReloadsThePage() throws Exception {
        Task t = task("Csrf hx");
        String page = "http://localhost/t/" + t.getSlug();
        mvc.perform(hx(post("/t/" + t.getSlug() + "/done"), page).with(browser("alice", Perm.CLAIM)))
                .andExpect(status().isForbidden())
                .andExpect(header().string("HX-Redirect", "/t/" + t.getSlug()));
        // without htmx: the plain 403 as before
        mvc.perform(post("/t/" + t.getSlug() + "/done").with(browser("alice", Perm.CLAIM)))
                .andExpect(status().isForbidden()).andExpect(header().doesNotExist("HX-Redirect"));
    }

    @Test
    void csrfTokenInHeaderIsAccepted() throws Exception {
        Task t = task("Header csrf");
        String page = "http://localhost/t/" + t.getSlug();
        // what app.js sends: the token as X-CSRF-TOKEN header (hx-post on the GET-method delete form)
        // (any PRG redirect: stream A changes the claim target to a celebration page)
        mvc.perform(hx(post("/t/" + t.getSlug() + "/done"), page).with(browser("alice", Perm.CLAIM)).with(csrf().asHeader()))
                .andExpect(status().is3xxRedirection());
        mvc.perform(hx(post("/t/" + t.getSlug() + "/delete"), page).with(browser("carol", Perm.DELETE)).with(csrf().asHeader()))
                .andExpect(redirectedUrl("/"));
        mvc.perform(get("/t/" + t.getSlug())).andExpect(status().isNotFound());
    }

    @Test
    void realPermissionDenialOnHtmxRequestIsAPlain403() throws Exception {
        Task t = task("Not yours");
        mvc.perform(hx(post("/t/" + t.getSlug() + "/done"), "http://localhost/t/" + t.getSlug())
                        .with(browser("dave")).with(csrf()))
                .andExpect(status().isForbidden()).andExpect(header().doesNotExist("HX-Redirect"));
    }

    // ---------------------------------------------------------------- delete without JS

    @Test
    void deleteButtonIsAGetFormWithHtmxConfirm() throws Exception {
        Task t = task("Delete markup");
        mvc.perform(get("/t/" + t.getSlug()).with(browser("carol", Perm.DELETE)))
                .andExpect(content().string(allOf(
                        containsString("method=\"get\" action=\"/t/" + t.getSlug() + "/delete\""),
                        containsString("hx-post=\"/t/" + t.getSlug() + "/delete\""),
                        containsString("hx-confirm=\"Remove this task?"),
                        not(containsString("onsubmit")))));
    }

    @Test
    void noJsDeleteConfirmationPageNeverDeletesByItself() throws Exception {
        Task t = task("Confirm me");
        mvc.perform(get("/t/" + t.getSlug() + "/delete").with(browser("carol", Perm.DELETE)))
                .andExpect(status().isOk())
                .andExpect(content().string(allOf(containsString("Remove <span>Confirm me</span>?"),
                        containsString("method=\"post\" action=\"/t/" + t.getSlug() + "/delete\""),
                        containsString("name=\"_csrf\""), containsString("Yes, remove task"))));
        assertThat(tasks.findById(t.getId()).orElseThrow().isArchived()).isFalse();

        mvc.perform(get("/t/" + t.getSlug() + "/delete").with(browser("bob", Perm.CLAIM, Perm.MANAGE)))
                .andExpect(status().isForbidden());
        mvc.perform(get("/t/" + t.getSlug() + "/delete"))
                .andExpect(redirectedUrlPattern("**/oauth2/authorization/oidc"));

        mvc.perform(post("/t/" + t.getSlug() + "/delete").with(browser("carol", Perm.DELETE)).with(csrf()))
                .andExpect(redirectedUrl("/"));
        assertThat(tasks.findById(t.getId()).orElseThrow().isArchived()).isTrue();
        mvc.perform(get("/t/" + t.getSlug() + "/delete").with(browser("carol", Perm.DELETE)))
                .andExpect(status().isNotFound());
    }

    // ---------------------------------------------------------------- PWA

    @Test
    void pwaAssetsArePublicAndCreateNoSession() throws Exception {
        for (String url : new String[]{"/manifest.webmanifest", "/sw.js", "/offline.html", "/icons/icon.svg",
                "/icons/icon-192.png", "/icons/icon-512.png", "/icons/icon-maskable-512.png", "/js/htmx.min.js",
                "/js/app.js"}) {
            MvcResult r = mvc.perform(get(url)).andExpect(status().isOk()).andReturn();
            assertThat(r.getRequest().getSession(false)).as(url).isNull();
            assertThat(r.getResponse().getHeader("Set-Cookie")).as(url).isNull();
        }
        mvc.perform(get("/manifest.webmanifest"))
                .andExpect(content().string(allOf(containsString("\"display\": \"standalone\""),
                        containsString("\"purpose\": \"maskable\""))));
    }
}
