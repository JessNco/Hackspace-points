package space.hackspace.points.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import space.hackspace.points.MutableClock;
import space.hackspace.points.domain.Curve;
import space.hackspace.points.domain.LeaderboardEntry;
import space.hackspace.points.domain.Task;
import space.hackspace.points.domain.TaskRepository;
import space.hackspace.points.season.SeasonService;
import space.hackspace.points.security.Perm;

/**
 * With monthly seasons the celebration page's season total and rank follow the leaderboard season (here March),
 * not the calendar quarter: a February claim doesn't count, and the numbers match /leaderboard and the index.
 */
@SpringBootTest(properties = "hackspace.season=MONTH")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CelebrationMonthSeasonTest {

    @TestConfiguration
    static class ClockConfig {
        @Bean
        @Primary
        MutableClock testClock() {
            return new MutableClock(Instant.parse("2026-02-26T12:00:00Z"));
        }
    }

    @Autowired MockMvc mvc;
    @Autowired TaskRepository tasks;
    @Autowired MutableClock clock;
    @Autowired SeasonService seasons;

    Task task(String name) {
        String slug = name.toLowerCase().replaceAll("[^a-z0-9]+", "-") + "-" + UUID.randomUUID().toString().substring(0, 6);
        Task t = new Task(slug, name, "", Duration.ofDays(1), 10, 3, clock.instant(), "seed");
        t.configureRamp(Curve.LINEAR, Duration.ZERO, 6, 1);
        return tasks.save(t);
    }

    @Test
    void celebrationUsesTheConfiguredSeason() throws Exception {
        Task a = task("Month a");
        clock.advance(Duration.ofDays(2)); // 28 Feb
        mvc.perform(post("/t/" + a.getSlug() + "/done").with(ClaimMechanicsTest.browser("mia", Perm.CLAIM))
                .with(csrf())).andExpect(status().is3xxRedirection()); // mia: 20 in February
        clock.advance(Duration.ofDays(1)); // 1 March: a new month, same quarter
        String url = mvc.perform(post("/t/" + a.getSlug() + "/done").with(ClaimMechanicsTest.browser("ned", Perm.CLAIM))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection()).andReturn().getResponse().getRedirectedUrl(); // ned: 10

        // with quarters ned would be #2 of 2 behind mia's 20; with months February is another season
        mvc.perform(get(url + "?style=stats").with(ClaimMechanicsTest.browser("ned", Perm.CLAIM)))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("March 2026 total")))
                .andExpect(content().string(containsString("10 points from 1 claim<")))
                .andExpect(content().string(containsString("#1 of 1")));

        assertThat(seasons.current().label()).isEqualTo("2026-03");
        assertThat(seasons.leaderboard(seasons.current(), 10)).extracting(LeaderboardEntry::userName,
                LeaderboardEntry::total).containsExactly(org.assertj.core.groups.Tuple.tuple("ned", 10L));
        mvc.perform(get("/leaderboard")).andExpect(status().isOk())
                .andExpect(content().string(containsString("2026-03")))
                .andExpect(content().string(containsString("ned")));
        mvc.perform(get("/")).andExpect(content().string(containsString("This season (2026-03)")));
    }
}
