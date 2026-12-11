package space.hackspace.points.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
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
import space.hackspace.points.domain.Completion;
import space.hackspace.points.domain.CompletionRepository;
import space.hackspace.points.domain.Task;
import space.hackspace.points.domain.TaskRepository;
import space.hackspace.points.ical.ICalParser;
import space.hackspace.points.qr.QrDecode;

/** Stream D pages and API additions with public-read on (the default). */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class FeaturePagesIntegrationTest {

    /** 2026-06-01 13:00 BST: season 2026-Q2 in Europe/London. */
    static final Instant NOW = Instant.parse("2026-06-01T12:00:00Z");

    @TestConfiguration
    static class ClockConfig {
        @Bean
        @Primary
        MutableClock testClock() {
            return new MutableClock(NOW);
        }
    }

    @Autowired MockMvc mvc;
    @Autowired TaskRepository tasks;
    @Autowired CompletionRepository completions;

    static String uniq(String s) {
        return s + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    Task task(String name) {
        String slug = uniq(name.toLowerCase().replaceAll("[^a-z0-9]+", "-"));
        return tasks.save(new Task(slug, name, "", Duration.ofDays(1), 10, 3, NOW.minus(Duration.ofDays(400)), "seed"));
    }

    // ---------------------------------------------------------------- D3 seasons

    @Test
    void leaderboardApiFiltersBySeasonAndKeepsDays() throws Exception {
        Task t = task("Season task");
        String q1User = uniq("q1user"), q2User = uniq("q2user");
        // 31 Mar 23:30 UTC is already 1 Apr 00:30 BST → Q2; 31 Mar 22:30 UTC is Q1
        completions.save(new Completion(t, q1User, q1User, 7_000_000, Instant.parse("2026-03-31T22:30:00Z")));
        completions.save(new Completion(t, q2User, q2User, 9_000_000, Instant.parse("2026-03-31T23:30:00Z")));

        mvc.perform(get("/api/v1/leaderboard").param("season", "2026-Q1")).andExpect(status().isOk())
                .andExpect(jsonPath("$[*].userSub", hasItem(q1User)))
                .andExpect(jsonPath("$[*].userSub", not(hasItem(q2User))));
        mvc.perform(get("/api/v1/leaderboard").param("season", "2026-Q2")).andExpect(status().isOk())
                .andExpect(jsonPath("$[*].userSub", hasItem(q2User)))
                .andExpect(jsonPath("$[*].userSub", not(hasItem(q1User))));
        mvc.perform(get("/api/v1/leaderboard").param("season", "current"))
                .andExpect(jsonPath("$[*].userSub", hasItem(q2User)));
        mvc.perform(get("/api/v1/leaderboard").param("season", "2026-13")).andExpect(status().isBadRequest());

        // days still works: both are within 90 days of 1 June, neither within 30
        mvc.perform(get("/api/v1/leaderboard").param("days", "90"))
                .andExpect(jsonPath("$[*].userSub", hasItem(q1User)))
                .andExpect(jsonPath("$[*].userSub", hasItem(q2User)));
        mvc.perform(get("/api/v1/leaderboard").param("days", "30"))
                .andExpect(jsonPath("$[*].userSub", not(hasItem(q1User))));
        mvc.perform(get("/api/v1/leaderboard")).andExpect(jsonPath("$[*].userSub", hasItem(q1User)));
    }

    @Test
    void leaderboardPageShowsSelectedSeasonWinnersAndAllTime() throws Exception {
        Task t = task("Winner task");
        String champ = uniq("champ");
        completions.save(new Completion(t, champ + "-sub", champ, 50_000_000, Instant.parse("2025-11-15T12:00:00Z")));

        mvc.perform(get("/")).andExpect(status().isOk())
                .andExpect(content().string(containsString("This season (2026-Q2)")))
                .andExpect(content().string(not(containsString("Last 30 days"))));
        mvc.perform(get("/leaderboard")).andExpect(status().isOk())
                .andExpect(content().string(containsString("Season <span>2026-Q2</span>")))
                .andExpect(content().string(containsString("Previous seasons")))
                .andExpect(content().string(containsString("2025-Q4")))
                .andExpect(content().string(containsString(champ)));
        mvc.perform(get("/leaderboard").param("season", "2025-Q4")).andExpect(status().isOk())
                .andExpect(content().string(containsString("Season <span>2025-Q4</span>")))
                .andExpect(content().string(containsString("1 Oct 2025 – 31 Dec 2025")));
        mvc.perform(get("/leaderboard").param("season", "nope")).andExpect(status().isBadRequest());
    }

    // ---------------------------------------------------------------- D1 QR

    @Test
    void qrSvgEncodesTheAbsoluteTaskUrlFromTheRequest() throws Exception {
        Task t = task("Empty the bins");
        String svg = mvc.perform(get("/t/" + t.getSlug() + "/qr.svg")).andExpect(status().isOk())
                .andExpect(header().string("Content-Type", containsString("image/svg+xml")))
                // browser-only: a shared cache must not keep a QR code built from a (forgeable) forwarded host
                .andExpect(header().string("Cache-Control", "max-age=3600, private"))
                .andReturn().getResponse().getContentAsString();
        assertThat(QrDecode.decode(svg)).isEqualTo("http://localhost/t/" + t.getSlug());

        // behind a reverse proxy (server.forward-headers-strategy=framework)
        String proxied = mvc.perform(get("/t/" + t.getSlug() + "/qr.svg")
                        .header("X-Forwarded-Proto", "https").header("X-Forwarded-Host", "points.example.net"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(QrDecode.decode(proxied)).isEqualTo("https://points.example.net/t/" + t.getSlug());

        mvc.perform(get("/t/no-such-task/qr.svg")).andExpect(status().isNotFound());
    }

    @Test
    void qrSheetListsChosenTasksWithDecodableCodes() throws Exception {
        Task a = task("Sheet alpha"), b = task("Sheet beta");
        String all = mvc.perform(get("/qr")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(all).contains("Sheet alpha", "Sheet beta", "localhost/t/" + a.getSlug(), "every 1 day")
                .contains("class=\"qr-page\"");

        String one = mvc.perform(get("/qr").param("task", b.getSlug()).param("size", "L").param("perPage", "4"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(one).contains("localhost/t/" + b.getSlug()).doesNotContain("localhost/t/" + a.getSlug())
                .contains("--cols:2;--rows:2;--qr:65.0mm");
        int start = one.indexOf("<svg xmlns"), end = one.indexOf("</svg>", start) + 6;
        assertThat(QrDecode.decode(one.substring(start, end))).isEqualTo("http://localhost/t/" + b.getSlug());
    }

    // ---------------------------------------------------------------- D4 iCal

    @Test
    void calendarFeedIsPublicAndParses() throws Exception {
        Task t = task("Calendar, task; one");
        String ics = mvc.perform(get("/calendar.ics").header("X-Forwarded-Proto", "https")
                        .header("X-Forwarded-Host", "points.example.net"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", containsString("text/calendar")))
                .andExpect(header().string("Cache-Control", "max-age=300, private"))
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        ICalParser.Component cal = ICalParser.parse(ics);
        ICalParser.Component ev = cal.children().stream()
                .filter(c -> ("due-" + t.getSlug() + "@points.example.net").equals(c.get("UID")))
                .findFirst().orElseThrow();
        assertThat(ICalParser.unescape(ev.get("SUMMARY"))).isEqualTo("Due: Calendar, task; one (10 pts)");
        // created 400 days ago with a 1-day interval: due 399 days ago
        assertThat(ev.get("DTSTART")).isEqualTo(space.hackspace.points.ical.ICalWriter.utc(
                NOW.minus(Duration.ofDays(399))));
        assertThat(ev.get("DTSTAMP")).isEqualTo("20260601T120000Z");
        assertThat(ev.get("URL")).isEqualTo("https://points.example.net/t/" + t.getSlug());
    }

    @Test
    void calendarUsesDueOverridesAndShowsRunningDeadTime() throws Exception {
        String slug = uniq("cal-milk");
        Task milk = new Task(slug, "Cal milk", "", Duration.ofDays(1), 10, 3, NOW, "seed");
        milk.configureRamp(space.hackspace.points.domain.Curve.LOGISTIC, Duration.ofHours(2), 6, 1);
        milk.markDone(NOW, NOW.plus(Duration.ofDays(3))); // a use-by date three days out
        tasks.save(milk);
        Task plain = task("Cal plain"); // no configured dead time: never a claimable event
        String ics = mvc.perform(get("/calendar.ics")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        var events = ICalParser.parse(ics).children();
        ICalParser.Component due = events.stream().filter(c -> ("due-" + slug + "@localhost").equals(c.get("UID")))
                .findFirst().orElseThrow();
        assertThat(due.get("DTSTART")).isEqualTo(space.hackspace.points.ical.ICalWriter.utc(NOW.plus(Duration.ofDays(3))));
        ICalParser.Component claimable = events.stream()
                .filter(c -> ("claimable-" + slug + "@localhost").equals(c.get("UID"))).findFirst().orElseThrow();
        // logistic: still worth nothing when the 2 h dead time ends, so the event is when it's worth a point
        assertThat(milk.claimableAt()).isAfter(NOW.plus(Duration.ofHours(2)));
        assertThat(claimable.get("DTSTART")).isEqualTo(space.hackspace.points.ical.ICalWriter.utc(milk.claimableAt()));
        assertThat(events).noneMatch(c -> ("claimable-" + plain.getSlug() + "@localhost").equals(c.get("UID")));
    }

    // ---------------------------------------------------------------- D2 kiosk

    @Test
    void kioskSortsByUrgencyAndShowsQrOnOverdueTiles() throws Exception {
        String fresh = uniq("Kiosk fresh"), overdue = uniq("Kiosk overdue"), maxed = uniq("Kiosk maxed");
        tasks.save(new Task(uniq("kf"), fresh, "", Duration.ofDays(10), 10, 3, NOW.minus(Duration.ofDays(1)), "seed"));
        Task o = tasks.save(new Task(uniq("ko"), overdue, "", Duration.ofDays(1), 10, 3, NOW.minus(Duration.ofHours(30)), "seed"));
        tasks.save(new Task(uniq("km"), maxed, "", Duration.ofDays(1), 10, 3, NOW.minus(Duration.ofDays(5)), "seed"));

        String html = mvc.perform(get("/kiosk")).andExpect(status().isOk())
                .andExpect(content().string(containsString("http-equiv=\"refresh\" content=\"30\"")))
                .andExpect(content().string(containsString("🏆 2026-Q2")))
                .andExpect(content().string(containsString("Updated 13:00"))) // local (BST) time
                .andReturn().getResponse().getContentAsString();
        int iMaxed = html.indexOf(maxed), iOver = html.indexOf(overdue), iFresh = html.indexOf(fresh);
        assertThat(iMaxed).isPositive().isLessThan(iOver);
        assertThat(iOver).isLessThan(iFresh);

        String maxedTile = html.substring(html.lastIndexOf("<article", iMaxed), html.indexOf("</article>", iMaxed));
        assertThat(maxedTile).contains("k-tile maxed").contains("scan to claim");
        String overTile = html.substring(html.lastIndexOf("<article", iOver), html.indexOf("</article>", iOver));
        assertThat(overTile).contains("k-tile urgent").contains("scan to claim");
        int s = overTile.indexOf("<svg xmlns"), e = overTile.indexOf("</svg>", s) + 6;
        assertThat(QrDecode.decode(overTile.substring(s, e))).isEqualTo("http://localhost/t/" + o.getSlug());
        String freshTile = html.substring(html.lastIndexOf("<article", iFresh), html.indexOf("</article>", iFresh));
        assertThat(freshTile).doesNotContain("scan to claim").doesNotContain("urgent").doesNotContain("maxed");

        mvc.perform(get("/kiosk").param("refresh", "1"))
                .andExpect(content().string(containsString("http-equiv=\"refresh\" content=\"10\"")));
    }
}
