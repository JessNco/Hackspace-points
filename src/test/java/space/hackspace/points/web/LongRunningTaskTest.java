package space.hackspace.points.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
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
import space.hackspace.points.domain.CompletionRepository;
import space.hackspace.points.domain.Task;
import space.hackspace.points.domain.TaskRepository;
import space.hackspace.points.security.Perm;

/** Long-running tasks: pick up (locks the task and its points), mark done, release by hand or automatically. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class LongRunningTaskTest {

    private static final Duration WEEK = Duration.ofDays(7);

    @TestConfiguration
    static class ClockConfig {
        @Bean
        @Primary
        MutableClock testClock() {
            return new MutableClock(Instant.parse("2026-09-01T12:00:00Z"));
        }
    }

    @Autowired MockMvc mvc;
    @Autowired TaskRepository tasks;
    @Autowired CompletionRepository completions;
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

    /** "Wash tea towels": weekly, 10 base points, held for at most 7 days, due now so it can be picked up. */
    String teaTowels(String name) throws Exception {
        String created = mvc.perform(post("/api/v1/tasks").with(bearer("bob", Perm.MANAGE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"" + name + "\",\"amount\":1,\"unit\":\"WEEKS\",\"basePoints\":10,"
                                + "\"cap\":3,\"startDue\":true,\"holdSeconds\":" + WEEK.toSeconds() + "}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.longRunning").value(true))
                .andExpect(jsonPath("$.holdSeconds").value(WEEK.toSeconds()))
                .andExpect(jsonPath("$.heldBy").doesNotExist())
                .andReturn().getResponse().getContentAsString();
        return created.replaceAll(".*\"slug\":\"([^\"]+)\".*", "$1");
    }

    Task load(String slug) {
        return tasks.findBySlugAndArchivedFalse(slug).orElseThrow();
    }

    @Test
    void pickUpLocksTheTaskAndItsPointsThenTheHolderMarksItDone() throws Exception {
        String slug = teaTowels("Wash tea towels");

        // can't skip the pick-up
        mvc.perform(post("/api/v1/tasks/" + slug + "/claim").with(bearer("alice", Perm.CLAIM)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(containsString("Pick this task up first")));

        mvc.perform(post("/api/v1/tasks/" + slug + "/pick-up").with(bearer("alice", Perm.CLAIM)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.heldBy.name").value("alice"))
                .andExpect(jsonPath("$.heldBy.points").value(10))
                .andExpect(jsonPath("$.heldBy.until").value(clock.instant().plus(WEEK).toString()))
                .andExpect(jsonPath("$.claimable").value(false));

        // nobody else can pick it up or claim it, and a second press by alice is refused too
        mvc.perform(post("/api/v1/tasks/" + slug + "/pick-up").with(bearer("carl", Perm.CLAIM)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("alice has already picked this up"));
        mvc.perform(post("/api/v1/tasks/" + slug + "/claim").with(bearer("carl", Perm.CLAIM)))
                .andExpect(status().isConflict());
        mvc.perform(post("/api/v1/tasks/" + slug + "/pick-up").with(bearer("alice", Perm.CLAIM)))
                .andExpect(status().isConflict());

        // two days later it would be worth more, but alice gets what she locked in
        clock.advance(Duration.ofDays(2));
        Instant doneAt = clock.instant();
        mvc.perform(post("/api/v1/tasks/" + slug + "/claim").with(bearer("alice", Perm.CLAIM)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.points").value(10));
        Task t = load(slug);
        assertThat(t.isHeld(clock.instant())).isFalse();
        assertThat(t.getHeldBySub()).isNull();
        assertThat(t.getLastDoneAt()).isEqualTo(doneAt);
        assertThat(completions.findAll().stream().filter(c -> c.getTask().getId().equals(t.getId()))
                .map(c -> c.getUserName() + " " + c.getPoints())).containsExactly("alice 10");
    }

    @Test
    void theHolderManagersAndAdminsCanReleaseOthersCanNot() throws Exception {
        String slug = teaTowels("Release me");
        Instant lastDone = load(slug).getLastDoneAt();

        mvc.perform(post("/api/v1/tasks/" + slug + "/release").with(bearer("alice", Perm.CLAIM)))
                .andExpect(status().isConflict()); // nobody has it

        mvc.perform(post("/api/v1/tasks/" + slug + "/pick-up").with(bearer("alice", Perm.CLAIM)))
                .andExpect(status().isOk());
        mvc.perform(post("/api/v1/tasks/" + slug + "/release").with(bearer("carl", Perm.CLAIM)))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/tasks/" + slug + "/release").with(bearer("alice", Perm.CLAIM)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.heldBy").doesNotExist())
                .andExpect(jsonPath("$.claimable").value(true));
        // back as it was: the timer wasn't reset
        assertThat(load(slug).getLastDoneAt()).isEqualTo(lastDone);

        mvc.perform(post("/api/v1/tasks/" + slug + "/pick-up").with(bearer("carl", Perm.CLAIM)))
                .andExpect(status().isOk());
        mvc.perform(post("/api/v1/tasks/" + slug + "/release").with(bearer("bob", Perm.MANAGE)))
                .andExpect(status().isOk());

        mvc.perform(post("/api/v1/tasks/" + slug + "/pick-up").with(bearer("carl", Perm.CLAIM)))
                .andExpect(status().isOk());
        mvc.perform(post("/api/v1/tasks/" + slug + "/release").with(bearer("dora", Perm.DELETE)))
                .andExpect(status().isOk());
        assertThat(load(slug).isHeld(clock.instant())).isFalse();
    }

    @Test
    void aPickUpIsReleasedAutomaticallyAfterTheHoldTime() throws Exception {
        String slug = teaTowels("Auto release");
        mvc.perform(post("/api/v1/tasks/" + slug + "/pick-up").with(bearer("alice", Perm.CLAIM)))
                .andExpect(status().isOk());

        clock.advance(WEEK.minusSeconds(1));
        assertThat(load(slug).isHeld(clock.instant())).isTrue();
        clock.advance(Duration.ofSeconds(1));
        assertThat(load(slug).isHeld(clock.instant())).isFalse();
        mvc.perform(get("/api/v1/tasks/" + slug))
                .andExpect(jsonPath("$.heldBy").doesNotExist())
                .andExpect(jsonPath("$.claimable").value(true));

        // too late for alice; someone else can take it now, at today's (higher) value
        mvc.perform(post("/api/v1/tasks/" + slug + "/claim").with(bearer("alice", Perm.CLAIM)))
                .andExpect(status().isConflict());
        mvc.perform(post("/api/v1/tasks/" + slug + "/pick-up").with(bearer("carl", Perm.CLAIM)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.heldBy.name").value("carl"))
                .andExpect(jsonPath("$.heldBy.points").value(org.hamcrest.Matchers.greaterThan(10)));
    }

    @Test
    void theTaskPageWalksThroughPickUpDoneAndRelease() throws Exception {
        mvc.perform(post("/new").with(browser("bob", Perm.MANAGE)).with(csrf())
                        .param("name", "Wash tea towels ui").param("amount", "1").param("unit", "WEEKS")
                        .param("basePoints", "10").param("cap", "3").param("startDue", "true")
                        .param("longRunning", "true").param("holdAmount", "7").param("holdUnit", "DAYS"))
                .andExpect(status().is3xxRedirection());
        Task t = tasks.findAll().stream().filter(x -> x.getName().equals("Wash tea towels ui")).findFirst().orElseThrow();
        assertThat(t.getHoldTime()).isEqualTo(WEEK);
        String page = "/t/" + t.getSlug();

        mvc.perform(get(page).with(browser("alice", Perm.CLAIM)))
                .andExpect(content().string(containsString("Pick it up (+10 when done)")))
                .andExpect(content().string(containsString("You'll have <span>1 week</span> to finish")))
                .andExpect(content().string(not(containsString("I did it!"))));

        mvc.perform(post(page + "/pick-up").with(browser("alice", Perm.CLAIM)).with(csrf()))
                .andExpect(status().is3xxRedirection());
        mvc.perform(get(page).with(browser("alice", Perm.CLAIM)))
                .andExpect(content().string(containsString("picked this up")))
                .andExpect(content().string(containsString("Done! (+10)")))
                // the chart marks the pick-up with the locked-in points, not a drifting "now"
                .andExpect(content().string(containsString("locked in: 10")))
                .andExpect(content().string(not(containsString("now: "))))
                .andExpect(content().string(containsString("Give it back unfinished")))
                .andExpect(content().string(not(containsString("Pick it up ("))));
        // someone else sees who has it, and can't do anything with it
        mvc.perform(get(page).with(browser("carl", Perm.CLAIM)))
                .andExpect(content().string(containsString("<b>alice</b>")))
                .andExpect(content().string(containsString("picked up by alice")))
                .andExpect(content().string(not(containsString("Done! ("))))
                .andExpect(content().string(not(containsString("Pick it up ("))))
                .andExpect(content().string(not(containsString("Release it"))));
        // a task manager can release it
        mvc.perform(get(page).with(browser("bob", Perm.MANAGE)))
                .andExpect(content().string(containsString("Release it")));

        String url = mvc.perform(post(page + "/done").with(browser("alice", Perm.CLAIM)).with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andReturn().getResponse().getRedirectedUrl();
        assertThat(url).contains("/done/");
        mvc.perform(get(url).with(browser("alice", Perm.CLAIM))).andExpect(content().string(containsString("+10")));
    }

    @Test
    void editingCanTurnItIntoAOneStepTaskWhichEndsAPickUp() throws Exception {
        String slug = teaTowels("Change my type");
        mvc.perform(post("/api/v1/tasks/" + slug + "/pick-up").with(bearer("alice", Perm.CLAIM)))
                .andExpect(status().isOk());
        // left out = unchanged
        mvc.perform(put("/api/v1/tasks/" + slug).with(bearer("bob", Perm.MANAGE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Change my type\",\"amount\":1,\"unit\":\"WEEKS\",\"basePoints\":10,\"cap\":3}"))
                .andExpect(jsonPath("$.longRunning").value(true))
                .andExpect(jsonPath("$.heldBy.name").value("alice"));
        mvc.perform(put("/api/v1/tasks/" + slug).with(bearer("bob", Perm.MANAGE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Change my type\",\"amount\":1,\"unit\":\"WEEKS\",\"basePoints\":10,"
                                + "\"cap\":3,\"holdSeconds\":0}"))
                .andExpect(jsonPath("$.longRunning").value(false))
                .andExpect(jsonPath("$.heldBy").doesNotExist());
        // now a normal task again: one-step claim
        mvc.perform(post("/api/v1/tasks/" + slug + "/claim").with(bearer("carl", Perm.CLAIM)))
                .andExpect(status().isOk());

        // the HTML form insists on a time to finish for a long-running task
        mvc.perform(post("/new").with(browser("bob", Perm.MANAGE)).with(csrf())
                        .param("name", "No hold time").param("amount", "1").param("unit", "WEEKS")
                        .param("basePoints", "10").param("cap", "3").param("longRunning", "true"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Give a long-running task a time to finish it in")));
    }
}
