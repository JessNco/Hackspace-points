package space.hackspace.points.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.Test;

class PointsTest {

    private static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");
    private static final Duration WEEK = Duration.ofDays(7);

    private static int at(Duration elapsed, double cap) {
        return Points.current(10, WEEK, T0, T0.plus(elapsed), cap);
    }

    @Test
    void rampsLinearlyThenCaps() {
        assertThat(at(Duration.ZERO, 3)).isZero();
        assertThat(at(Duration.ofHours(84), 3)).isEqualTo(5);   // half an interval
        assertThat(at(WEEK, 3)).isEqualTo(10);                  // exactly due
        assertThat(at(Duration.ofDays(14), 3)).isEqualTo(20);   // overdue keeps growing
        assertThat(at(Duration.ofDays(100), 3)).isEqualTo(30);  // capped
        assertThat(at(Duration.ofDays(100), 1)).isEqualTo(10);
    }

    @Test
    void clockSkewNeverGoesNegative() {
        assertThat(Points.current(10, WEEK, T0, T0.minusSeconds(60), 3)).isZero();
    }
}
