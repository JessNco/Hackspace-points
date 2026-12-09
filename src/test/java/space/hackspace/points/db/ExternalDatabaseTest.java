package space.hackspace.points.db;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import space.hackspace.points.domain.Completion;
import space.hackspace.points.domain.CompletionRepository;
import space.hackspace.points.domain.LeaderboardEntry;
import space.hackspace.points.domain.Member;
import space.hackspace.points.domain.MemberRepository;
import space.hackspace.points.domain.Task;
import space.hackspace.points.domain.TaskRepository;
import space.hackspace.points.events.TaskAlertScanner;
import space.hackspace.points.metrics.TaskMetrics;
import space.hackspace.points.season.SeasonCompletions;

/**
 * MySQL / MariaDB specifics, on top of the whole suite. Runs only when the suite is pointed at one of them:
 * <pre>
 * SPRING_DATASOURCE_URL=jdbc:mysql://127.0.0.1:3306/points_test SPRING_DATASOURCE_USERNAME=points \
 * SPRING_DATASOURCE_PASSWORD=points mvn test     # (empty database; jdbc:mariadb://... likewise)
 * </pre>
 * Checks that Instants are stored as UTC by both Hibernate and plain JDBC (whatever the JVM time zone: run with
 * {@code -DargLine=-Duser.timezone=Asia/Kolkata} to prove it), that text is full Unicode and compared
 * case-sensitively like on PostgreSQL, and that the hand-written queries run.
 */
@SpringBootTest
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "SPRING_DATASOURCE_URL", matches = "jdbc:(mysql|mariadb):.*")
class ExternalDatabaseTest {

    @Autowired JdbcTemplate jdbc;
    @Autowired TaskRepository tasks;
    @Autowired CompletionRepository completions;
    @Autowired MemberRepository members;
    @Autowired SeasonCompletions season;
    @Autowired TaskAlertScanner scanner;
    @Autowired TaskMetrics metrics;

    private static final Instant T = Instant.parse("2026-07-01T12:34:56.123456Z");

    @Test
    void instantsAreStoredAsUtcByHibernateAndByPlainJdbc() {
        String slug = "utc-" + System.nanoTime();
        Task t = tasks.save(new Task(slug, "UTC", "", Duration.ofDays(1), 10, 3, T, "test"));
        assertThat(jdbc.queryForObject("select date_format(last_done_at, '%Y-%m-%d %H:%i:%s.%f') from task where id = ?",
                String.class, t.getId())).isEqualTo("2026-07-01 12:34:56.123456");
        assertThat(tasks.findById(t.getId()).orElseThrow().getLastDoneAt()).isEqualTo(T);

        scanner.scan(); // first sighting writes task_alert.cycle_start through JdbcTemplate (OffsetDateTime)
        assertThat(jdbc.queryForObject(
                "select date_format(cycle_start, '%Y-%m-%d %H:%i:%s.%f') from task_alert where task_id = ?",
                String.class, t.getId())).isEqualTo("2026-07-01 12:34:56.123456");
        // and the scanner's CAS sees Hibernate's value as equal to its own
        assertThat(jdbc.queryForObject("select count(*) from task_alert a join task t on t.id = a.task_id "
                + "where t.id = ? and a.cycle_start = t.last_done_at", Integer.class, t.getId())).isEqualTo(1);
    }

    @Test
    void textIsUnicodeAndCaseSensitive() {
        String n = String.valueOf(System.nanoTime());
        members.save(new Member("Sub-" + n, "Zoë 🧹 Ünïcode 日本", T));
        members.save(new Member("sub-" + n, "zoe", T)); // differs only in case: a different member, as on Postgres
        assertThat(members.findById("Sub-" + n).orElseThrow().getDisplayName()).isEqualTo("Zoë 🧹 Ünïcode 日本");
        assertThat(members.findById("sub-" + n).orElseThrow().getDisplayName()).isEqualTo("zoe");
        assertThat(members.findByDisplayName("ZOE")).isEmpty();

        tasks.save(new Task("Tea-" + n, "Tea ☕", "", Duration.ofDays(1), 10, 3, T, "test"));
        tasks.save(new Task("tea-" + n, "tea", "", Duration.ofDays(1), 10, 3, T, "test"));
        assertThat(tasks.findBySlugAndArchivedFalse("tea-" + n).orElseThrow().getName()).isEqualTo("tea");
        assertThat(tasks.findBySlugAndArchivedFalse("TEA-" + n)).isEmpty();
    }

    @Test
    void leaderboardSeasonAndMetricsQueriesRun() {
        String n = String.valueOf(System.nanoTime());
        Task t = tasks.save(new Task("lb-" + n, "Leaderboard", "", Duration.ofDays(1), 10, 3, T, "test"));
        Instant since = T.plusSeconds(1);
        completions.save(new Completion(t, "a-" + n, "Ann", 7, since.plusSeconds(10)));
        completions.save(new Completion(t, "b-" + n, "Bob", 3, since.plusSeconds(20), "g-" + n, "a-" + n));
        completions.save(new Completion(t, "a-" + n, "Ann", 4, since.plusSeconds(20), "g-" + n, "a-" + n));
        members.save(new Member("a-" + n, "Ann", T));

        List<LeaderboardEntry> between = season.leaderboardBetween(since, since.plusSeconds(30), PageRequest.of(0, 10));
        assertThat(between).filteredOn(e -> e.userSub().endsWith(n))
                .extracting(LeaderboardEntry::userSub, LeaderboardEntry::total, LeaderboardEntry::count)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("a-" + n, 11L, 2L),
                        org.assertj.core.groups.Tuple.tuple("b-" + n, 3L, 1L));
        assertThat(completions.leaderboard(since, PageRequest.of(0, 1000))).anyMatch(e -> e.userSub().equals("a-" + n));
        assertThat(completions.totalsSince(since)).anyMatch(u -> u.userSub().equals("a-" + n) && u.total() == 11);
        assertThat(completions.findByTaskOrderByDoneAtDescIdAsc(t, PageRequest.of(0, 10)))
                .extracting(Completion::getUserSub).containsExactly("b-" + n, "a-" + n, "a-" + n);
        assertThat(members.claimers()).extracting(Member::getSub).contains("a-" + n);
        assertThat(season.firstDoneAt()).isNotNull();

        metrics.refresh();
        String scrape = metrics.scrapePublic("text/plain; version=0.0.4; charset=utf-8");
        // 2 claims (one solo, one joint), 14 points
        assertThat(scrape).contains("hackspace_claims_total{task=\"lb-" + n + "\"} 2.0")
                .contains("hackspace_task_points_awarded_total{task=\"lb-" + n + "\"} 14.0");
    }
}
