package space.hackspace.points.season;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class SeasonTest {

    static final ZoneId LONDON = ZoneId.of("Europe/London");

    private static Season at(String instant, SeasonLength len) {
        return Season.containing(Instant.parse(instant), len, LONDON);
    }

    @ParameterizedTest
    @CsvSource({
            // instant (UTC)            , length , label
            "2026-01-01T00:00:00Z, QUARTER, 2026-Q1",   // GMT: local midnight == UTC midnight
            "2025-12-31T23:59:59Z, QUARTER, 2025-Q4",
            "2026-03-31T22:59:59Z, QUARTER, 2026-Q1",   // 23:59:59 BST on 31 Mar
            "2026-03-31T23:00:00Z, QUARTER, 2026-Q2",   // 00:00 BST on 1 Apr: already Q2 locally
            "2026-03-31T23:30:00Z, QUARTER, 2026-Q2",
            "2026-09-30T22:59:59Z, QUARTER, 2026-Q3",
            "2026-09-30T23:00:00Z, QUARTER, 2026-Q4",
            "2026-12-09T12:00:00Z, QUARTER, 2026-Q4",
            "2026-12-09T12:00:00Z, MONTH,   2026-12",
            "2026-10-31T23:59:59Z, MONTH,   2026-10",   // clocks went back 25 Oct: GMT again
            "2026-11-01T00:00:00Z, MONTH,   2026-11",
            "2026-06-30T23:30:00Z, MONTH,   2026-07",   // BST: 00:30 on 1 Jul
            "2026-12-09T12:00:00Z, YEAR,    2026",
            "2026-12-31T23:59:59Z, YEAR,    2026",
            "2027-01-01T00:00:00Z, YEAR,    2027",
    })
    void seasonContainingAnInstantRollsOverAtLocalMidnight(String instant, SeasonLength len, String label) {
        Season s = at(instant, len);
        assertThat(s.label()).isEqualTo(label);
        assertThat(s.contains(Instant.parse(instant))).isTrue();
    }

    @Test
    void boundsAreHalfOpenLocalMidnights() {
        Season q2 = Season.parse("2026-Q2", SeasonLength.QUARTER, LONDON);
        assertThat(q2.start()).isEqualTo(Instant.parse("2026-03-31T23:00:00Z")); // 1 Apr 00:00 BST
        assertThat(q2.end()).isEqualTo(Instant.parse("2026-06-30T23:00:00Z"));   // 1 Jul 00:00 BST
        assertThat(q2.contains(q2.start())).isTrue();
        assertThat(q2.contains(q2.end())).isFalse();
        assertThat(q2.contains(q2.end().minusNanos(1))).isTrue();
        assertThat(q2.next().start()).isEqualTo(q2.end());

        Season q4 = Season.parse("2026-Q4", SeasonLength.QUARTER, LONDON);
        assertThat(q4.start()).isEqualTo(Instant.parse("2026-09-30T23:00:00Z")); // 1 Oct 00:00 BST
        assertThat(q4.end()).isEqualTo(Instant.parse("2027-01-01T00:00:00Z"));   // 1 Jan 00:00 GMT
        assertThat(q4.lastDay()).hasToString("2026-12-31");
    }

    @Test
    void yearRollsOverForwardsAndBackwards() {
        Season q4 = Season.parse("2026-Q4", SeasonLength.QUARTER, LONDON);
        assertThat(q4.next().label()).isEqualTo("2027-Q1");
        assertThat(q4.next().previous()).isEqualTo(q4);
        assertThat(Season.parse("2026-01", SeasonLength.MONTH, LONDON).previous().label()).isEqualTo("2025-12");
        assertThat(Season.parse("2026-12", SeasonLength.MONTH, LONDON).next().label()).isEqualTo("2027-01");
        assertThat(Season.parse("2026", SeasonLength.YEAR, LONDON).previous().label()).isEqualTo("2025");
    }

    @Test
    void consecutiveSeasonsTileTimeWithoutGapsOrOverlap() {
        for (SeasonLength len : SeasonLength.values()) {
            Season s = Season.containing(Instant.parse("2024-01-15T00:00:00Z"), len, LONDON);
            for (int i = 0; i < 30; i++) {
                Season n = s.next();
                assertThat(n.start()).isEqualTo(s.end());
                assertThat(n.label()).isNotEqualTo(s.label());
                assertThat(Season.parse(n.label(), len, LONDON)).isEqualTo(n);
                s = n;
            }
        }
    }

    @Test
    void timeZoneDecidesTheRollover() {
        Instant t = Instant.parse("2026-12-31T23:30:00Z");
        assertThat(Season.containing(t, SeasonLength.QUARTER, ZoneOffset.UTC).label()).isEqualTo("2026-Q4");
        assertThat(Season.containing(t, SeasonLength.QUARTER, ZoneId.of("Europe/Berlin")).label()).isEqualTo("2027-Q1");
        assertThat(Season.containing(t, SeasonLength.QUARTER, ZoneId.of("America/New_York")).label()).isEqualTo("2026-Q4");
    }

    @ParameterizedTest
    @CsvSource({"QUARTER, 2026-Q4", "QUARTER, 1999-Q1", "MONTH, 2026-02", "MONTH, 2026-12", "YEAR, 2030"})
    void labelsRoundTrip(SeasonLength len, String label) {
        assertThat(Season.parse(label, len, LONDON).label()).isEqualTo(label);
    }

    @ParameterizedTest
    @CsvSource({"QUARTER, 2026-Q5", "QUARTER, 2026-Q0", "QUARTER, 2026-11", "QUARTER, 2026", "MONTH, 2026-13",
            "MONTH, 2026-1", "MONTH, 2026-Q4", "YEAR, 26", "YEAR, 2026-Q1", "QUARTER, ''", "QUARTER, '2026-Q4;x'"})
    void badOrMismatchedLabelsAreRejected(SeasonLength len, String label) {
        assertThatThrownBy(() -> Season.parse(label, len, LONDON)).isInstanceOf(IllegalArgumentException.class);
    }
}
