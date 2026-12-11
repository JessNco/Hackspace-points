package space.hackspace.points.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.OidcLoginRequestPostProcessor;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import space.hackspace.points.MutableClock;
import space.hackspace.points.domain.Task;
import space.hackspace.points.domain.TaskRepository;
import space.hackspace.points.security.Perm;

/** One-off tasks: fixed points, gone once claimed, renewed by task managers. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class OneOffTaskTest {

    @TestConfiguration
    static class ClockConfig {
        @Bean
        @Primary
        MutableClock testClock() {
            return new MutableClock(Instant.parse("2026-10-01T12:00:00Z"));
        }
    }

    @Autowired MockMvc mvc;
    @Autowired TaskRepository tasks;
    @Autowired MutableClock clock;

    static java.util.Collection<GrantedAuthority> grants(Perm... perms) {
        return Arrays.stream(perms).<GrantedAuthority>map(p -> new SimpleGrantedAuthority(p.authority())).toList();
    }

    static OidcLoginRequestPostProcessor browser(String user, Perm... perms) {
        return oidcLogin().idToken(t -> t.subject(user + "-sub").claim("preferred_username", user))
                .authorities(grants(perms));
    }

    static JwtRequestPostProcessor bearer(String user, Perm... perms) {
        return jwt().jwt(j -> j.subject(user + "-sub").claim("preferred_username", user)).authorities(grants(perms));
    }

    String oneOff(String name, int points, String extra) throws Exception {
        String created = mvc.perform(post("/api/v1/tasks").with(bearer("bob", Perm.MANAGE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"" + name + "\",\"amount\":1,\"unit\":\"WEEKS\",\"basePoints\":" + points
                                + ",\"cap\":3,\"oneOff\":true" + extra + "}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.oneOff").value(true))
                .andExpect(jsonPath("$.spent").value(false))
                .andReturn().getResponse().getContentAsString();
        return created.replaceAll(".*\"slug\":\"([^\"]+)\".*", "$1");
    }

    Task load(String slug) {
        return tasks.findBySlugAndArchivedFalse(slug).orElseThrow();
    }

    @Test
    void worthFixedPointsAtOnceThenGoneOnceClaimed() throws Exception {
        String slug = oneOff("Clear out the old filament", 25, "");
        mvc.perform(get("/api/v1/tasks/" + slug))
                .andExpect(jsonPath("$.claimable").value(true))
                .andExpect(jsonPath("$.currentPoints").value(25))
                .andExpect(jsonPath("$.maxPoints").value(25))
                .andExpect(jsonPath("$.dueAt").doesNotExist());
        mvc.perform(get("/api/v1/tasks")).andExpect(jsonPath("$[*].slug", hasItem(slug)));

        // no ramp: a month later it's worth exactly the same
        clock.advance(Duration.ofDays(30));
        mvc.perform(get("/api/v1/tasks/" + slug)).andExpect(jsonPath("$.currentPoints").value(25));

        mvc.perform(post("/api/v1/tasks/" + slug + "/claim").with(bearer("alice", Perm.CLAIM)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.points").value(25));

        // gone from the list, waiting in the spent list, and can't be claimed again
        mvc.perform(get("/api/v1/tasks")).andExpect(jsonPath("$[*].slug", not(hasItem(slug))));
        mvc.perform(get("/api/v1/tasks?spent=true")).andExpect(jsonPath("$[*].slug", hasItem(slug)));
        mvc.perform(get("/api/v1/tasks/" + slug))
                .andExpect(jsonPath("$.spent").value(true))
                .andExpect(jsonPath("$.claimable").value(false));
        clock.advance(Duration.ofDays(30));
        mvc.perform(post("/api/v1/tasks/" + slug + "/claim").with(bearer("carl", Perm.CLAIM)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("This one-off has already been done; a task manager can renew it"));
        // and it's not in the calendar feed (no schedule)
        mvc.perform(get("/calendar.ics")).andExpect(content().string(not(containsString(slug))));
    }

    @Test
    void taskManagersRenewIt() throws Exception {
        String slug = oneOff("Sort the screw drawer", 15, "");
        mvc.perform(post("/api/v1/tasks/" + slug + "/renew").with(bearer("bob", Perm.MANAGE)))
                .andExpect(status().isConflict()); // nothing to renew yet
        mvc.perform(post("/api/v1/tasks/" + slug + "/claim").with(bearer("alice", Perm.CLAIM)))
                .andExpect(status().isOk());

        mvc.perform(post("/api/v1/tasks/" + slug + "/renew").with(bearer("alice", Perm.CLAIM)))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/tasks/" + slug + "/renew").with(bearer("bob", Perm.MANAGE)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.spent").value(false))
                .andExpect(jsonPath("$.claimable").value(true))
                .andExpect(jsonPath("$.currentPoints").value(15));
        mvc.perform(get("/api/v1/tasks")).andExpect(jsonPath("$[*].slug", hasItem(slug)));
        mvc.perform(post("/api/v1/tasks/" + slug + "/claim").with(bearer("carl", Perm.CLAIM)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.points").value(15));

        // only one-offs can be renewed
        String recurring = mvc.perform(post("/api/v1/tasks").with(bearer("bob", Perm.MANAGE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Recurring one\",\"amount\":1,\"unit\":\"DAYS\",\"basePoints\":10,\"cap\":3}"))
                .andExpect(jsonPath("$.oneOff").value(false))
                .andReturn().getResponse().getContentAsString().replaceAll(".*\"slug\":\"([^\"]+)\".*", "$1");
        mvc.perform(post("/api/v1/tasks/" + recurring + "/renew").with(bearer("bob", Perm.MANAGE)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void aLongRunningOneOffIsSpentWhenMarkedDone() throws Exception {
        String slug = oneOff("Rewire the bench lights", 40, ",\"holdSeconds\":1209600");
        mvc.perform(post("/api/v1/tasks/" + slug + "/claim").with(bearer("alice", Perm.CLAIM)))
                .andExpect(status().isConflict()); // pick it up first
        mvc.perform(post("/api/v1/tasks/" + slug + "/pick-up").with(bearer("alice", Perm.CLAIM)))
                .andExpect(jsonPath("$.heldBy.points").value(40));
        clock.advance(Duration.ofDays(3));
        mvc.perform(post("/api/v1/tasks/" + slug + "/claim").with(bearer("alice", Perm.CLAIM)))
                .andExpect(jsonPath("$.points").value(40));
        assertThat(load(slug).isSpent()).isTrue();
        mvc.perform(post("/api/v1/tasks/" + slug + "/pick-up").with(bearer("carl", Perm.CLAIM)))
                .andExpect(status().isConflict());
    }

    @Test
    void editingBetweenOneOffAndRecurringLeavesItAvailable() throws Exception {
        String slug = oneOff("Maybe recurring", 10, "");
        mvc.perform(post("/api/v1/tasks/" + slug + "/claim").with(bearer("alice", Perm.CLAIM)));
        assertThat(load(slug).isSpent()).isTrue();
        // left out = unchanged
        mvc.perform(put("/api/v1/tasks/" + slug).with(bearer("bob", Perm.MANAGE)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Maybe recurring\",\"amount\":1,\"unit\":\"WEEKS\",\"basePoints\":10,\"cap\":3}"))
                .andExpect(jsonPath("$.oneOff").value(true))
                .andExpect(jsonPath("$.spent").value(true));
        mvc.perform(put("/api/v1/tasks/" + slug).with(bearer("bob", Perm.MANAGE)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Maybe recurring\",\"amount\":1,\"unit\":\"WEEKS\",\"basePoints\":10,\"cap\":3,"
                                + "\"oneOff\":false}"))
                .andExpect(jsonPath("$.oneOff").value(false))
                .andExpect(jsonPath("$.spent").value(false));
        mvc.perform(get("/api/v1/tasks")).andExpect(jsonPath("$[*].slug", hasItem(slug)));
    }

    @Test
    void thePagesWalkThroughClaimReviewAndRenew() throws Exception {
        mvc.perform(post("/new").with(browser("bob", Perm.MANAGE)).with(csrf())
                        .param("name", "Descale the kettle").param("amount", "1").param("unit", "WEEKS")
                        .param("basePoints", "20").param("cap", "3").param("oneOff", "true"))
                .andExpect(status().is3xxRedirection());
        Task t = tasks.findAll().stream().filter(x -> x.getName().equals("Descale the kettle")).findFirst().orElseThrow();
        assertThat(t.isOneOff()).isTrue();
        String page = "/t/" + t.getSlug();

        mvc.perform(get(page).with(browser("alice", Perm.CLAIM)))
                .andExpect(content().string(containsString("I did it! (+20)")))
                .andExpect(content().string(containsString("fixed points, up for grabs")))
                .andExpect(content().string(not(containsString("curve-details"))));
        mvc.perform(get("/fragments/tasks").with(browser("alice", Perm.CLAIM)))
                .andExpect(content().string(containsString("Descale the kettle")));

        String url = mvc.perform(post(page + "/done").with(browser("alice", Perm.CLAIM)).with(csrf()))
                .andReturn().getResponse().getRedirectedUrl();
        mvc.perform(get(url).with(browser("alice", Perm.CLAIM)))
                .andExpect(content().string(containsString("+20")))
                .andExpect(content().string(containsString("off the list until it's renewed")));
        // the stats style shows what a one-off is, not a curve or interval it doesn't have
        mvc.perform(get(url + "?style=stats").with(browser("alice", Perm.CLAIM)))
                .andExpect(content().string(containsString("One-off, fixed points")))
                .andExpect(content().string(containsString("one-off: off the list until renewed")))
                .andExpect(content().string(not(containsString("Left undone for"))))
                .andExpect(content().string(not(containsString("<th>Curve</th>"))));

        // off the front page; its own page says so; only managers get the review page and Renew
        mvc.perform(get("/fragments/tasks").with(browser("alice", Perm.CLAIM)))
                .andExpect(content().string(not(containsString("Descale the kettle"))));
        mvc.perform(get(page).with(browser("alice", Perm.CLAIM)))
                .andExpect(content().string(containsString("This is a one-off")))
                .andExpect(content().string(not(containsString("Renew ("))))
                .andExpect(content().string(not(containsString("I did it!"))));
        mvc.perform(get("/one-offs").with(browser("alice", Perm.CLAIM))).andExpect(status().isForbidden());
        // task managers find it from the header on every page; members don't see the link
        for (String p : new String[]{"/", "/new", "/leaderboard", "/qr", page}) {
            mvc.perform(get(p).with(browser("bob", Perm.MANAGE)))
                    .andExpect(content().string(containsString("href=\"/one-offs\"")))
                    .andExpect(content().string(containsString("class=\"who\">bob</span>")));
        }
        mvc.perform(get("/leaderboard").with(browser("alice", Perm.CLAIM)))
                .andExpect(content().string(not(containsString("href=\"/one-offs\""))));
        mvc.perform(get("/one-offs").with(browser("bob", Perm.MANAGE)))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Descale the kettle")))
                .andExpect(content().string(containsString("done by alice")));
        mvc.perform(get(page).with(browser("bob", Perm.MANAGE)))
                .andExpect(content().string(containsString("Renew (+20 for the next person)")));

        mvc.perform(post(page + "/renew").with(browser("bob", Perm.MANAGE)).with(csrf()).param("back", "one-offs"))
                .andExpect(redirectedUrl("/one-offs"));
        mvc.perform(get("/fragments/tasks").with(browser("alice", Perm.CLAIM)))
                .andExpect(content().string(containsString("Descale the kettle")));
        mvc.perform(get("/one-offs").with(browser("bob", Perm.MANAGE)))
                .andExpect(content().string(not(containsString("Descale the kettle"))));
    }
}
