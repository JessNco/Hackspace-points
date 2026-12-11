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
import java.util.UUID;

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
import space.hackspace.points.domain.Curve;
import space.hackspace.points.domain.Member;
import space.hackspace.points.domain.MemberRepository;
import space.hackspace.points.domain.Task;
import space.hackspace.points.domain.TaskRepository;
import space.hackspace.points.security.Perm;

/** Stream A: curves, dead time, celebration, joint claims and extra data, through the real web layer. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ClaimMechanicsTest {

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
    @Autowired MemberRepository members;

    Task task(String name, Curve curve, Duration dead) {
        String slug = name.toLowerCase().replaceAll("[^a-z0-9]+", "-") + "-" + UUID.randomUUID().toString().substring(0, 6);
        Task t = new Task(slug, name, "", Duration.ofDays(1), 10, 3, clock.instant(), "seed");
        t.configureRamp(curve, dead, 6, 1);
        return tasks.save(t);
    }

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

    // ---------------------------------------------------------------- A1: curves + dead time

    @Test
    void taskPageShowsCountdownAndDisabledButtonDuringDeadTime() throws Exception {
        // exponential is worth its base as soon as dead time ends, so the countdown is exactly the dead time
        Task t = task("Resting", Curve.EXPONENTIAL, Duration.ofHours(3));
        clock.advance(Duration.ofHours(1));
        mvc.perform(get("/t/" + t.getSlug()).with(browser("alice", Perm.CLAIM)))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("disabled")))
                .andExpect(content().string(containsString("Available in")))
                .andExpect(content().string(containsString("2 hours")))
                .andExpect(content().string(not(containsString("I did it! (+"))))
                .andExpect(content().string(containsString("<svg")));
        clock.advance(Duration.ofHours(2));
        mvc.perform(get("/t/" + t.getSlug()).with(browser("alice", Perm.CLAIM)))
                .andExpect(content().string(containsString("I did it! (+")))
                .andExpect(content().string(not(containsString("Available in"))));
    }

    @Test
    void apiClaimDuringDeadTimeIs409WithClaimableAt() throws Exception {
        Task t = task("Api resting", Curve.LINEAR, Duration.ofHours(2));
        clock.advance(Duration.ofHours(1));
        mvc.perform(get("/api/v1/tasks/" + t.getSlug()))
                .andExpect(jsonPath("$.claimable").value(false))
                .andExpect(jsonPath("$.curve").value("LINEAR"))
                .andExpect(jsonPath("$.deadTimeSeconds").value(7200))
                .andExpect(jsonPath("$.currentPoints").value(0));
        mvc.perform(post("/api/v1/tasks/" + t.getSlug() + "/claim").with(bearer("alice", Perm.CLAIM)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.claimableAt").value(clock.instant().plus(Duration.ofHours(1)).toString()));
        assertThat(completions.findAll().stream().noneMatch(c -> c.getTask().getId().equals(t.getId()))).isTrue();
        clock.advance(Duration.ofHours(1));
        mvc.perform(post("/api/v1/tasks/" + t.getSlug() + "/claim").with(bearer("alice", Perm.CLAIM)))
                .andExpect(status().isOk());
        // straight after a claim, even a task with no dead time refuses for a minute (double presses)
        Task z = task("No dead time", Curve.EXPONENTIAL, Duration.ZERO);
        clock.advance(Duration.ofHours(5));
        mvc.perform(post("/api/v1/tasks/" + z.getSlug() + "/claim").with(bearer("alice", Perm.CLAIM)))
                .andExpect(status().isOk());
        clock.advance(Duration.ofSeconds(30));
        mvc.perform(post("/api/v1/tasks/" + z.getSlug() + "/claim").with(bearer("bob", Perm.CLAIM)))
                .andExpect(status().isConflict());
        clock.advance(Duration.ofSeconds(30));
        mvc.perform(post("/api/v1/tasks/" + z.getSlug() + "/claim").with(bearer("bob", Perm.CLAIM)))
                .andExpect(status().isOk());
    }

    @Test
    void aTaskWorthNothingYetCanNotBeClaimed() throws Exception {
        // linear, 1 day, base 10: past the one-minute floor but worth 0 until 72 minutes (10 × 72/1440 = 0.5 → 1)
        Task t = task("Worthless yet", Curve.LINEAR, Duration.ZERO);
        clock.advance(Duration.ofMinutes(10));
        mvc.perform(get("/api/v1/tasks/" + t.getSlug()))
                .andExpect(jsonPath("$.claimable").value(false))
                .andExpect(jsonPath("$.claimableAt").value(t.getLastDoneAt().plus(Duration.ofMinutes(72)).toString()));
        mvc.perform(post("/api/v1/tasks/" + t.getSlug() + "/claim").with(bearer("alice", Perm.CLAIM)))
                .andExpect(status().isConflict());
        mvc.perform(get("/t/" + t.getSlug()).with(browser("alice", Perm.CLAIM)))
                .andExpect(content().string(containsString("Available in")))
                .andExpect(content().string(not(containsString("I did it! (+0)"))));
        clock.advance(Duration.ofMinutes(62));
        mvc.perform(post("/api/v1/tasks/" + t.getSlug() + "/claim").with(bearer("alice", Perm.CLAIM)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.points").value(1));
    }

    @Test
    void newTasksCanStartDueFromTheApiAndTheForm() throws Exception {
        String created = mvc.perform(post("/api/v1/tasks").with(bearer("bob", Perm.MANAGE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Never done\",\"amount\":1,\"unit\":\"DAYS\",\"basePoints\":15,\"cap\":3,"
                                + "\"startDue\":true}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.claimable").value(true))
                .andExpect(jsonPath("$.currentPoints").value(15))
                .andReturn().getResponse().getContentAsString();
        String slug = created.replaceAll(".*\"slug\":\"([^\"]+)\".*", "$1");
        mvc.perform(post("/api/v1/tasks/" + slug + "/claim").with(bearer("alice", Perm.CLAIM)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.points").value(15));

        // without it (the default) a new task starts as if just done
        mvc.perform(post("/api/v1/tasks").with(bearer("bob", Perm.MANAGE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Just done\",\"amount\":1,\"unit\":\"DAYS\",\"basePoints\":15,\"cap\":3}"))
                .andExpect(jsonPath("$.claimable").value(false))
                .andExpect(jsonPath("$.currentPoints").value(0));

        // the HTML form offers the choice on create only
        mvc.perform(get("/new").with(browser("bob", Perm.MANAGE)))
                .andExpect(content().string(containsString("When was it last done?")))
                .andExpect(content().string(containsString("name=\"startDue\" value=\"false\" checked=\"checked\"")));
        mvc.perform(post("/new").with(browser("bob", Perm.MANAGE)).with(csrf())
                        .param("name", "Form never done").param("amount", "1").param("unit", "DAYS")
                        .param("basePoints", "10").param("cap", "3").param("startDue", "true"))
                .andExpect(status().is3xxRedirection());
        Task f = tasks.findAll().stream().filter(x -> x.getName().equals("Form never done")).findFirst().orElseThrow();
        assertThat(f.isClaimable(clock.instant())).isTrue();
        assertThat(f.currentPoints(clock.instant())).isEqualTo(10);
        mvc.perform(get("/t/" + f.getSlug()).with(browser("bob", Perm.MANAGE)))
                .andExpect(content().string(containsString("due now")))
                .andExpect(content().string(not(containsString("When was it last done?"))));
    }

    @Test
    void newTasksDefaultToLogisticWithDeadTimeAndOldShapeUpdatesKeepTheCurve() throws Exception {
        String created = mvc.perform(post("/api/v1/tasks").with(bearer("bob", Perm.MANAGE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Defaults\",\"amount\":1,\"unit\":\"DAYS\",\"basePoints\":10,\"cap\":3}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.curve").value("LOGISTIC"))
                .andExpect(jsonPath("$.deadTimeSeconds").value(173 * 60))
                .andExpect(jsonPath("$.steepness").value(6.0))
                .andReturn().getResponse().getContentAsString();
        String slug = created.replaceAll(".*\"slug\":\"([^\"]+)\".*", "$1");

        Task legacy = task("Legacy", Curve.LINEAR, Duration.ZERO);
        mvc.perform(put("/api/v1/tasks/" + legacy.getSlug()).with(bearer("bob", Perm.MANAGE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Legacy renamed\",\"amount\":2,\"unit\":\"DAYS\",\"basePoints\":10,\"cap\":3}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.curve").value("LINEAR"))
                .andExpect(jsonPath("$.deadTimeSeconds").value(0));

        mvc.perform(put("/api/v1/tasks/" + slug).with(bearer("bob", Perm.MANAGE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Defaults\",\"amount\":1,\"unit\":\"DAYS\",\"basePoints\":10,\"cap\":3,"
                                + "\"curve\":\"STEP\",\"deadTimeSeconds\":600}"))
                .andExpect(jsonPath("$.curve").value("STEP"))
                .andExpect(jsonPath("$.deadTimeSeconds").value(600));
        mvc.perform(put("/api/v1/tasks/" + slug).with(bearer("bob", Perm.MANAGE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Defaults\",\"amount\":1,\"unit\":\"DAYS\",\"basePoints\":10,\"cap\":3,"
                                + "\"deadTimeSeconds\":100000}"))
                .andExpect(status().isBadRequest()); // dead time longer than the interval
    }

    @Test
    void htmlFormSetsCurveAndDeadTime() throws Exception {
        mvc.perform(post("/new").with(browser("bob", Perm.MANAGE)).with(csrf())
                        .param("name", "Form curve").param("amount", "2").param("unit", "WEEKS")
                        .param("basePoints", "20").param("cap", "2")
                        .param("curve", "EXPONENTIAL").param("deadTimeAmount", "3").param("deadTimeUnit", "DAYS")
                        .param("startMultiplier", "0.5").param("steepness", ""))
                .andExpect(status().is3xxRedirection());
        Task t = tasks.findAll().stream().filter(x -> x.getName().equals("Form curve")).findFirst().orElseThrow();
        assertThat(t.getCurve()).isEqualTo(Curve.EXPONENTIAL);
        assertThat(t.getDeadTime()).isEqualTo(Duration.ofDays(3));
        assertThat(t.getStartMultiplier()).isEqualTo(0.5);
        assertThat(t.getSteepness()).isEqualTo(6.0);

        mvc.perform(post("/new").with(browser("bob", Perm.MANAGE)).with(csrf())
                        .param("name", "Too long dead").param("amount", "1").param("unit", "DAYS")
                        .param("basePoints", "20").param("cap", "2")
                        .param("deadTimeAmount", "2").param("deadTimeUnit", "DAYS"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("longer than the interval")));

        mvc.perform(get("/new").with(browser("bob", Perm.MANAGE)))
                .andExpect(content().string(containsString("Logistic (S-curve)")))
                .andExpect(content().string(containsString("<svg")));
    }

    @Test
    void curveFragmentIsPublicAndClampsNonsense() throws Exception {
        mvc.perform(get("/fragments/curve").param("curve", "STEP").param("amount", "1").param("unit", "DAYS")
                        .param("basePoints", "10").param("cap", "3"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("<svg")))
                .andExpect(content().string(containsString("Steps (one per interval) curve")))
                .andExpect(content().string(not(containsString("<html"))));
        mvc.perform(get("/fragments/curve").param("amount", "-5").param("cap", "1000").param("steepness", "NaN"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("<svg")));
    }

    // ---------------------------------------------------------------- A2: members

    @Test
    void membersAreUpsertedOnUiAndApiUse() throws Exception {
        mvc.perform(get("/").with(browser("erin"))).andExpect(status().isOk());
        Member erin = members.findById("erin-sub").orElseThrow();
        assertThat(erin.getDisplayName()).isEqualTo("erin");
        Instant first = erin.getFirstSeen();

        clock.advance(Duration.ofMinutes(10));
        mvc.perform(get("/api/v1/me").with(jwt().jwt(j -> j.subject("erin-sub").claim("preferred_username", "erin2"))))
                .andExpect(status().isOk());
        erin = members.findById("erin-sub").orElseThrow();
        assertThat(erin.getDisplayName()).isEqualTo("erin2");
        assertThat(erin.getFirstSeen()).isEqualTo(first);
        assertThat(erin.getLastSeen()).isEqualTo(clock.instant());

        mvc.perform(get("/api/v1/tasks")).andExpect(status().isOk()); // anonymous: nobody to record
        assertThat(members.findById("anonymousUser")).isEmpty();
    }

    // ---------------------------------------------------------------- A3: celebration

    @Test
    void claimRedirectsToAReloadableCelebrationPage() throws Exception {
        Task t = task("Celebrate", Curve.LINEAR, Duration.ZERO);
        clock.advance(Duration.ofDays(1));
        String url = mvc.perform(post("/t/" + t.getSlug() + "/done").with(browser("fay", Perm.CLAIM)).with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andReturn().getResponse().getRedirectedUrl();
        long id = completions.findAll().stream().filter(c -> c.getTask().getId().equals(t.getId()))
                .findFirst().orElseThrow().getId();
        assertThat(url).isEqualTo("/t/" + t.getSlug() + "/done/" + id);
        for (int i = 0; i < 2; i++) { // reload works: everything comes from the DB
            mvc.perform(get(url).with(browser("fay", Perm.CLAIM)))
                    .andExpect(status().isOk())
                    .andExpect(content().string(containsString("+10")))
                    .andExpect(content().string(containsString("Nice one fay!")))
                    .andExpect(content().string(containsString("class=\"confetti\"")))
                    .andExpect(content().string(org.hamcrest.Matchers.matchesPattern("(?s).*Q\\d \\d{4} total.*")))
                    .andExpect(content().string(containsString("Rank")))
                    // linear, 1 day, base 10: claimable again once worth a point, 72 minutes after the claim
                    .andExpect(content().string(containsString("in 1.2 hours")));
        }
        // wrong task in the URL: 404
        Task other = task("Other", Curve.LINEAR, Duration.ZERO);
        mvc.perform(get("/t/" + other.getSlug() + "/done/" + id).with(browser("fay", Perm.CLAIM)))
                .andExpect(status().isNotFound());
    }

    @Test
    void rankAndRankChangeOnTheCelebrationPage() throws Exception {
        clock.advance(Duration.ofDays(400)); // a fresh quarter nobody has points in yet
        Task a = task("Rank a", Curve.LINEAR, Duration.ZERO);
        clock.advance(Duration.ofDays(2));
        mvc.perform(post("/t/" + a.getSlug() + "/done").with(browser("gus", Perm.CLAIM)).with(csrf())); // gus 20
        Task b = task("Rank b", Curve.LINEAR, Duration.ZERO);
        clock.advance(Duration.ofDays(1));
        mvc.perform(post("/t/" + b.getSlug() + "/done").with(browser("hal", Perm.CLAIM)).with(csrf())); // hal 10
        clock.advance(Duration.ofDays(3));
        String url = mvc.perform(post("/t/" + a.getSlug() + "/done").with(browser("hal", Perm.CLAIM)).with(csrf()))
                .andReturn().getResponse().getRedirectedUrl();
        mvc.perform(get(url + "?style=stats").with(browser("hal", Perm.CLAIM)))
                .andExpect(content().string(containsString("#1 of 2")))
                .andExpect(content().string(containsString("Up 1 place (was #2)")))
                .andExpect(content().string(containsString("Left undone for")));
    }

    @Test
    void celebrationStyleIsAPerMemberSetting() throws Exception {
        Task t = task("Styled", Curve.LINEAR, Duration.ZERO);
        clock.advance(Duration.ofDays(1));
        mvc.perform(get("/me/settings").with(browser("ivy", Perm.CLAIM)))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Confetti")))
                .andExpect(content().string(containsString("Calm")))
                .andExpect(content().string(containsString("Stats nerd")));
        mvc.perform(post("/me/settings").with(browser("ivy", Perm.CLAIM)).with(csrf()).param("celebration", "calm"))
                .andExpect(status().is3xxRedirection());
        assertThat(members.findById("ivy-sub").orElseThrow().preference("celebration")).isEqualTo("calm");
        mvc.perform(post("/me/settings").with(browser("ivy", Perm.CLAIM)).with(csrf()).param("celebration", "nope"))
                .andExpect(status().isBadRequest());
        String url = mvc.perform(post("/t/" + t.getSlug() + "/done").with(browser("ivy", Perm.CLAIM)).with(csrf()))
                .andReturn().getResponse().getRedirectedUrl();
        mvc.perform(get(url).with(browser("ivy", Perm.CLAIM)))
                .andExpect(content().string(containsString("Thank you, ivy.")))
                .andExpect(content().string(not(containsString("class=\"confetti\""))));
    }

    // ---------------------------------------------------------------- A4: joint claims

    /** Makes someone an eligible co-claimer: they claim something themselves. */
    void soloClaim(String user) throws Exception {
        Task t = task("Solo " + user, Curve.LINEAR, Duration.ZERO);
        clock.advance(Duration.ofMinutes(72)); // the first point
        mvc.perform(post("/api/v1/tasks/" + t.getSlug() + "/claim").with(bearer(user, Perm.CLAIM)))
                .andExpect(status().isOk());
    }

    @Test
    void jointClaimSplitsThePotEquallyWithRemainderToTheClaimer() throws Exception {
        soloClaim("jon");
        soloClaim("kim");
        mvc.perform(get("/api/v1/me").with(bearer("lou"))); // a member who never claimed: not eligible
        Task t = task("Joint", Curve.LINEAR, Duration.ZERO);
        clock.advance(Duration.ofDays(1)); // pot 10

        mvc.perform(post("/api/v1/tasks/" + t.getSlug() + "/claim").with(bearer("amy", Perm.CLAIM))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"coClaimers\":[\"lou-sub\"]}"))
                .andExpect(status().isBadRequest());

        mvc.perform(post("/api/v1/tasks/" + t.getSlug() + "/claim").with(bearer("amy", Perm.CLAIM))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"coClaimers\":[\"jon-sub\",\"kim\",\"amy-sub\",\"kim-sub\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.points").value(4))
                .andExpect(jsonPath("$.potTotal").value(10))
                .andExpect(jsonPath("$.participants.length()").value(3))
                .andExpect(jsonPath("$.participants[0].name").value("amy"))
                .andExpect(jsonPath("$.participants[0].claimer").value(true))
                .andExpect(jsonPath("$.participants[1].points").value(3))
                .andExpect(jsonPath("$.participants[2].points").value(3));

        var rows = completions.findAll().stream().filter(c -> c.getTask().getId().equals(t.getId())).toList();
        assertThat(rows).hasSize(3);
        assertThat(rows).extracting(c -> c.getClaimGroupId()).containsOnly(rows.get(0).getClaimGroupId()).doesNotContainNull();
        assertThat(rows).extracting(c -> c.getClaimerSub()).containsOnly("amy-sub");
        assertThat(rows).extracting(c -> c.getPoints()).containsExactlyInAnyOrder(4, 3, 3);

        // co-claimed points count on the leaderboard
        mvc.perform(get("/api/v1/leaderboard"))
                .andExpect(content().string(containsString("\"userSub\":\"jon-sub\"")));
        // being added as a co-claimer doesn't make you eligible yourself: lou still isn't, jon/kim stay
        Task t2 = task("Joint 2", Curve.LINEAR, Duration.ZERO);
        clock.advance(Duration.ofDays(1));
        mvc.perform(get("/t/" + t2.getSlug()).with(browser("amy", Perm.CLAIM)))
                .andExpect(content().string(containsString("Did it with someone?")))
                .andExpect(content().string(containsString("value=\"jon-sub\"")))
                .andExpect(content().string(not(containsString("value=\"lou-sub\""))))
                .andExpect(content().string(not(containsString("value=\"amy-sub\""))));
        // history folds the joint claim into one row
        mvc.perform(get("/t/" + t.getSlug()))
                .andExpect(content().string(containsString("with jon, kim")));
    }

    @Test
    void jointClaimFromTheUiShowsSharesOnTheCelebration() throws Exception {
        soloClaim("max");
        Task t = task("Joint ui", Curve.LINEAR, Duration.ZERO);
        clock.advance(Duration.ofDays(1).plusHours(3)); // pot round(11.25) = 11 → 6 + 5
        String url = mvc.perform(post("/t/" + t.getSlug() + "/done").with(browser("ned", Perm.CLAIM)).with(csrf())
                        .param("coClaimers", "max-sub"))
                .andReturn().getResponse().getRedirectedUrl();
        mvc.perform(get(url).with(browser("ned", Perm.CLAIM)))
                .andExpect(content().string(containsString("+6")))
                .andExpect(content().string(containsString("Shared with")))
                .andExpect(content().string(containsString("max")))
                .andExpect(content().string(containsString("(+5)")));
        Task t2 = task("Joint ui bad", Curve.LINEAR, Duration.ZERO);
        clock.advance(Duration.ofDays(1));
        mvc.perform(post("/t/" + t2.getSlug() + "/done").with(browser("ned", Perm.CLAIM)).with(csrf())
                        .param("coClaimers", "nobody-sub"))
                .andExpect(status().is3xxRedirection())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash()
                        .attribute("claimMessage", containsString("Unknown co-claimer")));
    }

    // ---------------------------------------------------------------- A5: extra data

    @Test
    void extraFieldsAreFilledAtClaimTimeAndShownInHistory() throws Exception {
        String created = mvc.perform(post("/api/v1/tasks").with(bearer("bob", Perm.MANAGE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Buy milk","amount":3,"unit":"DAYS","basePoints":10,"cap":3,"deadTimeSeconds":0,
                                 "extraFields":[{"label":"Use by","type":"DATE","required":true,"drivesDue":true},
                                                {"label":"Brand","type":"CHOICE","choices":["Tesco","Lidl"]}]}"""))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.extraFields[0].key").value("use-by"))
                .andExpect(jsonPath("$.extraFields[1].choices[1]").value("Lidl"))
                .andReturn().getResponse().getContentAsString();
        String slug = created.replaceAll(".*\"slug\":\"([^\"]+)\".*", "$1");
        clock.advance(Duration.ofDays(2)); // logistic over 3 days: worth 2 points by now

        mvc.perform(post("/api/v1/tasks/" + slug + "/claim").with(bearer("alice", Perm.CLAIM)))
                .andExpect(status().isBadRequest()); // use-by is required
        mvc.perform(post("/api/v1/tasks/" + slug + "/claim").with(bearer("alice", Perm.CLAIM))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"data\":{\"use-by\":\"soon\"}}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/tasks/" + slug + "/claim").with(bearer("alice", Perm.CLAIM))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"data\":{\"use-by\":\"2026-12-01\",\"colour\":\"x\"}}"))
                .andExpect(status().isBadRequest()); // unknown field

        Instant now = clock.instant();
        String useBy = now.atZone(java.time.ZoneId.systemDefault()).toLocalDate().plusDays(10).toString();
        mvc.perform(post("/api/v1/tasks/" + slug + "/claim").with(bearer("alice", Perm.CLAIM))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"data\":{\"use-by\":\"" + useBy + "\",\"brand\":\"lidl\"}}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.use-by").value(useBy))
                .andExpect(jsonPath("$.data.brand").value("Lidl"));

        // the use-by date drives the next due time (start of that day in the hackspace zone)
        Task t = tasks.findBySlugAndArchivedFalse(slug).orElseThrow();
        assertThat(t.dueAt()).isEqualTo(java.time.LocalDate.parse(useBy).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant());
        String shown = java.time.format.DateTimeFormatter.ofPattern(
                java.time.LocalDate.parse(useBy).getYear() == now.atZone(java.time.ZoneId.systemDefault()).getYear()
                        ? "d MMM" : "d MMM yyyy", java.util.Locale.ENGLISH).format(java.time.LocalDate.parse(useBy));
        mvc.perform(get("/t/" + slug))
                .andExpect(content().string(containsString("Use by: " + shown)))
                .andExpect(content().string(containsString("Brand: Lidl")));

        // UI claim with the form fields, after the use-by-driven cycle has passed
        clock.advance(Duration.ofDays(11));
        mvc.perform(get("/t/" + slug).with(browser("alice", Perm.CLAIM)))
                .andExpect(content().string(containsString("name=\"data.use-by\"")))
                .andExpect(content().string(containsString("sets when this is next due")));
        String useBy2 = clock.instant().atZone(java.time.ZoneId.systemDefault()).toLocalDate().plusDays(3).toString();
        String shown2 = java.time.format.DateTimeFormatter.ofPattern(
                java.time.LocalDate.parse(useBy2).getYear() == clock.instant().atZone(java.time.ZoneId.systemDefault()).getYear()
                        ? "d MMM" : "d MMM yyyy", java.util.Locale.ENGLISH).format(java.time.LocalDate.parse(useBy2));
        String url = mvc.perform(post("/t/" + slug + "/done").with(browser("alice", Perm.CLAIM)).with(csrf())
                        .param("data.use-by", useBy2).param("data.brand", ""))
                .andExpect(status().is3xxRedirection())
                .andReturn().getResponse().getRedirectedUrl();
        assertThat(url).contains("/done/");
        mvc.perform(get(url).with(browser("alice", Perm.CLAIM)))
                .andExpect(content().string(containsString("Use by: " + shown2)));
        assertThat(tasks.findBySlugAndArchivedFalse(slug).orElseThrow().getDueOverrideAt()).isNotNull();
    }

    @Test
    void htmlFormEditsExtraFieldsAsText() throws Exception {
        mvc.perform(post("/new").with(browser("bob", Perm.MANAGE)).with(csrf())
                        .param("name", "Dehumidifier").param("amount", "1").param("unit", "WEEKS")
                        .param("basePoints", "5").param("cap", "3").param("fieldsSpec", "Litres: number required"))
                .andExpect(status().is3xxRedirection());
        Task t = tasks.findAll().stream().filter(x -> x.getName().equals("Dehumidifier")).findFirst().orElseThrow();
        assertThat(t.getExtraFields()).extracting(f -> f.key()).containsExactly("litres");
        mvc.perform(get("/t/" + t.getSlug()).with(browser("bob", Perm.MANAGE)))
                .andExpect(content().string(containsString("Litres: number required")));
        mvc.perform(post("/new").with(browser("bob", Perm.MANAGE)).with(csrf())
                        .param("name", "Bad fields").param("amount", "1").param("unit", "WEEKS")
                        .param("basePoints", "5").param("cap", "3").param("fieldsSpec", "Colour: rainbow"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("type must be date, number, text or choice")));
    }

    @Test
    void aDueDateCanNotShortenDeadTimeOrBeTodayOrEarlier() throws Exception {
        String created = mvc.perform(post("/api/v1/tasks").with(bearer("bob", Perm.MANAGE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Farm milk\",\"amount\":7,\"unit\":\"DAYS\",\"basePoints\":10,\"cap\":3,"
                                + "\"deadTimeSeconds\":600,\"fieldsSpec\":\"Use by: date required due\"}"))
                .andReturn().getResponse().getContentAsString();
        String slug = created.replaceAll(".*\"slug\":\"([^\"]+)\".*", "$1");
        clock.advance(Duration.ofDays(5)); // logistic over 7 days: worth a few points by now
        java.time.ZoneId z = java.time.ZoneId.systemDefault();
        java.time.LocalDate today = clock.instant().atZone(z).toLocalDate();
        for (java.time.LocalDate bad : java.util.List.of(today, today.minusDays(3))) {
            mvc.perform(post("/api/v1/tasks/" + slug + "/claim").with(bearer("alice", Perm.CLAIM))
                            .contentType(MediaType.APPLICATION_JSON).content("{\"data\":{\"use-by\":\"" + bad + "\"}}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.detail").value("Use by must be after today"));
        }
        Instant claimedAt = clock.instant();
        mvc.perform(post("/api/v1/tasks/" + slug + "/claim").with(bearer("alice", Perm.CLAIM))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"data\":{\"use-by\":\"" + today.plusDays(1) + "\"}}"))
                .andExpect(status().isOk());
        Task t = tasks.findBySlugAndArchivedFalse(slug).orElseThrow();
        // configured dead time still applies (and the task also waits until it's worth a point)
        assertThat(t.claimableAt()).isAfterOrEqualTo(claimedAt.plusSeconds(600));
        mvc.perform(get("/api/v1/tasks/" + slug)).andExpect(jsonPath("$.claimableAt").value(t.claimableAt().toString()));
        Instant gateEnd = claimedAt.plusSeconds(600);
        Instant tomorrow = today.plusDays(1).atStartOfDay(z).toInstant();
        Instant expectedDue = tomorrow.isBefore(gateEnd) ? gateEnd : tomorrow;
        assertThat(t.dueAt()).isEqualTo(expectedDue);
        assertThat(t.effectiveInterval()).isGreaterThanOrEqualTo(Duration.ofSeconds(600));
        // just before it unlocks: nothing; the pot never exceeds base before the date
        assertThat(t.currentPoints(t.claimableAt().minusSeconds(1))).isZero();
        assertThat(t.currentPoints(t.claimableAt())).isPositive();
        assertThat(t.currentPoints(expectedDue)).isEqualTo(10);
    }
}
