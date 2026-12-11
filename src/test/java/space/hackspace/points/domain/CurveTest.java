package space.hackspace.points.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.Test;

import space.hackspace.points.domain.Points.Ramp;

class CurveTest {

    private static final Duration WEEK = Duration.ofDays(7);
    private static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");

    private static Ramp ramp(Curve c, Duration dead, double cap) {
        return new Ramp(c, WEEK, dead, cap, 6, 1);
    }

    private static int pts(Ramp r, Duration elapsed) {
        return r.points(10, elapsed);
    }

    private static Duration weeks(double w) {
        return Duration.ofMillis(Math.round(w * WEEK.toMillis()));
    }

    // ---------------------------------------------------------------- linear

    @Test
    void linearIsTheOriginalRamp() {
        Ramp r = ramp(Curve.LINEAR, Duration.ZERO, 3);
        assertThat(pts(r, Duration.ZERO)).isZero();
        assertThat(pts(r, weeks(0.5))).isEqualTo(5);
        assertThat(pts(r, WEEK)).isEqualTo(10);
        assertThat(pts(r, weeks(2))).isEqualTo(20);
        assertThat(pts(r, weeks(3))).isEqualTo(30);
        assertThat(pts(r, weeks(50))).isEqualTo(30);
        // same as the legacy helper
        assertThat(Points.current(10, WEEK, T0, T0.plus(weeks(1.7)), 3)).isEqualTo(pts(r, weeks(1.7)));
    }

    // ---------------------------------------------------------------- logistic

    @Test
    void logisticIsNearZeroAtStartExactlyOneAtDueAndTendsToCap() {
        Ramp r = ramp(Curve.LOGISTIC, Duration.ZERO, 3);
        assertThat(r.multiplier(Duration.ZERO)).isCloseTo(3 / (1 + 2 * Math.exp(6)), within(1e-12)).isLessThan(0.01);
        assertThat(r.multiplier(WEEK)).isCloseTo(1.0, within(1e-12));
        assertThat(pts(r, WEEK)).isEqualTo(10);
        assertThat(pts(r, weeks(0.5))).isEqualTo(1);   // 3/(1+2e^3) = 0.073
        assertThat(pts(r, weeks(1.5))).isEqualTo(27);  // 3/(1+2e^-3) = 2.73
        assertThat(pts(r, weeks(2))).isEqualTo(30);    // 2.985 rounds to the cap
        assertThat(r.multiplier(weeks(100))).isCloseTo(3, within(1e-9)).isLessThanOrEqualTo(3);
    }

    @Test
    void logisticIsMonotonicAndSteepnessSharpensIt() {
        Ramp soft = new Ramp(Curve.LOGISTIC, WEEK, Duration.ZERO, 3, 2, 1);
        Ramp sharp = new Ramp(Curve.LOGISTIC, WEEK, Duration.ZERO, 3, 12, 1);
        double prev = -1;
        for (int i = 0; i <= 100; i++) {
            double m = soft.multiplier(weeks(i * 0.05));
            assertThat(m).isGreaterThanOrEqualTo(prev);
            prev = m;
        }
        assertThat(sharp.multiplier(weeks(0.5))).isLessThan(soft.multiplier(weeks(0.5)));
        assertThat(sharp.multiplier(weeks(1.5))).isGreaterThan(soft.multiplier(weeks(1.5)));
        assertThat(sharp.multiplier(WEEK)).isCloseTo(1, within(1e-12));
    }

    @Test
    void logisticFallsBackToLinearWhenCapIsAtMostOne() {
        Ramp one = ramp(Curve.LOGISTIC, Duration.ZERO, 1);
        assertThat(pts(one, weeks(0.5))).isEqualTo(5);
        assertThat(pts(one, WEEK)).isEqualTo(10);
        assertThat(pts(one, weeks(5))).isEqualTo(10);
        Ramp half = ramp(Curve.LOGISTIC, Duration.ZERO, 0.5);
        assertThat(pts(half, weeks(0.25))).isEqualTo(3); // 2.5 rounds up
        assertThat(pts(half, weeks(4))).isEqualTo(5);
    }

    // ---------------------------------------------------------------- exponential

    @Test
    void exponentialWithoutDeadTimeStartsAtStartAndDoublesEachInterval() {
        Ramp r = ramp(Curve.EXPONENTIAL, Duration.ZERO, 3);
        assertThat(pts(r, Duration.ZERO)).isEqualTo(10);
        assertThat(pts(r, WEEK)).isEqualTo(20);
        assertThat(pts(r, weeks(0.5))).isEqualTo(14); // 2^0.5
        assertThat(pts(r, weeks(2))).isEqualTo(30);   // 4 → capped at 3
    }

    @Test
    void exponentialJumpsToStartWhenDeadTimeEnds() {
        Ramp r = new Ramp(Curve.EXPONENTIAL, WEEK, Duration.ofDays(1), 3, 6, 0.5);
        assertThat(pts(r, Duration.ofHours(23))).isZero();
        assertThat(pts(r, Duration.ofDays(1))).isEqualTo(5);                 // the "sudden jump"
        assertThat(pts(r, Duration.ofDays(1).plus(WEEK))).isEqualTo(10);    // dead time is the offset
        assertThat(pts(r, Duration.ofDays(1).plus(weeks(2)))).isEqualTo(20);
        Ramp big = new Ramp(Curve.EXPONENTIAL, WEEK, Duration.ZERO, 2, 6, 5);
        assertThat(pts(big, Duration.ZERO)).isEqualTo(20); // start above the cap is capped
    }

    // ---------------------------------------------------------------- step

    @Test
    void stepGivesOneStepPerInterval() {
        Ramp r = ramp(Curve.STEP, Duration.ZERO, 3);
        assertThat(pts(r, weeks(0.99))).isZero();
        assertThat(pts(r, WEEK)).isEqualTo(10);
        assertThat(pts(r, weeks(1.99))).isEqualTo(10);
        assertThat(pts(r, weeks(2.5))).isEqualTo(20);
        assertThat(pts(r, weeks(3))).isEqualTo(30);
        assertThat(pts(r, weeks(10))).isEqualTo(30);
        Ramp oneStep = ramp(Curve.STEP, Duration.ZERO, 1);
        assertThat(pts(oneStep, weeks(9))).isEqualTo(10); // a single step is basically dead time
    }

    // ---------------------------------------------------------------- dead time

    @Test
    void deadTimeGivesNothingOnEveryCurve() {
        for (Curve c : Curve.values()) {
            Ramp r = ramp(c, Duration.ofDays(2), 3);
            assertThat(r.multiplier(Duration.ofDays(2).minusSeconds(1))).as(c.name()).isZero();
            assertThat(r.multiplier(Duration.ofDays(2))).as(c.name()).isGreaterThanOrEqualTo(0);
        }
        Ramp lin = ramp(Curve.LINEAR, Duration.ofDays(1), 3);
        assertThat(pts(lin, Duration.ofDays(1))).isEqualTo(1);   // 1/7 of base, no catch-up jump
        assertThat(pts(lin, WEEK)).isEqualTo(10);                // due value unchanged by dead time
    }

    @Test
    void negativeElapsedNeverGoesNegative() {
        for (Curve c : Curve.values()) {
            assertThat(ramp(c, Duration.ZERO, 3).multiplier(Duration.ofSeconds(-60))).isZero();
        }
    }

    @Test
    void defaultDeadTimeIsAboutTwelvePercentRoundedToTheMinute() {
        assertThat(Points.defaultDeadTime(WEEK)).isEqualTo(Duration.ofMinutes(1210));
        assertThat(Points.defaultDeadTime(Duration.ofDays(1))).isEqualTo(Duration.ofMinutes(173));
        assertThat(Points.defaultDeadTime(Duration.ofMinutes(3))).isEqualTo(Duration.ofMinutes(1));
    }

    // ---------------------------------------------------------------- Task contract

    @Test
    void taskClaimableAtHonoursDeadTimeAndTheOneMinuteFloor() {
        // a high base makes the very first minute worth a point, so only the floor applies
        Task legacy = new Task("t", "T", "", WEEK, 100_000, 3, T0, "x");
        assertThat(legacy.getCurve()).isEqualTo(Curve.LINEAR);
        assertThat(legacy.getDeadTime()).isZero();
        assertThat(legacy.claimableAt()).isEqualTo(T0.plus(Task.MIN_DEAD_TIME));
        assertThat(legacy.isClaimable(T0.plusSeconds(59))).isFalse();
        assertThat(legacy.isClaimable(T0.plusSeconds(60))).isTrue();
        assertThat(legacy.currentPoints(T0.plusSeconds(59))).isZero();

        // exponential jumps to base when dead time ends, so the configured dead time is the whole lock
        Task t = new Task("u", "U", "", WEEK, 10, 3, T0, "x");
        t.configureRamp(Curve.EXPONENTIAL, Duration.ofHours(20), 6, 1);
        assertThat(t.claimableAt()).isEqualTo(T0.plus(Duration.ofHours(20)));
        assertThat(t.isClaimable(T0.plus(Duration.ofHours(20)).minusMillis(1))).isFalse();
        assertThat(t.isClaimable(T0.plus(Duration.ofHours(20)))).isTrue();
        assertThat(t.currentPoints(T0.plus(Duration.ofHours(20)))).isEqualTo(10);
        assertThat(t.dueAt()).isEqualTo(T0.plus(WEEK));
        t.markDone(T0.plus(WEEK));
        assertThat(t.claimableAt()).isEqualTo(T0.plus(WEEK).plus(Duration.ofHours(20)));
    }

    // ---------------------------------------------------------------- no zero-point claims

    @Test
    void aTaskIsNeverClaimableForZeroPoints() {
        // linear, base 10, a week: the first point (m = 0.05) comes after 0.05 weeks = 8h24m, long after the floor
        Task linear = new Task("l", "L", "", WEEK, 10, 3, T0, "x");
        assertThat(linear.claimableAt()).isEqualTo(T0.plus(Duration.ofMinutes(8 * 60 + 24)));
        assertThat(linear.currentPoints(linear.claimableAt())).isEqualTo(1);
        assertThat(linear.isClaimable(linear.claimableAt().minusSeconds(1))).isFalse();

        // logistic with 20 h dead time: still worth nothing when dead time ends, so it stays locked until a point
        Task logistic = new Task("s", "S", "", WEEK, 10, 3, T0, "x");
        logistic.configureRamp(Curve.LOGISTIC, Duration.ofHours(20), 6, 1);
        Instant at = logistic.claimableAt();
        assertThat(at).isAfter(T0.plus(Duration.ofHours(20)));
        assertThat(logistic.ramp().points(10, Duration.between(T0, at))).isEqualTo(1);
        assertThat(logistic.ramp().points(10, Duration.between(T0, at).minusSeconds(1))).isZero();
        assertThat(logistic.currentPoints(at)).isEqualTo(1);

        // steps: nothing at all until a full interval has passed
        Task steps = new Task("p", "P", "", WEEK, 10, 3, T0, "x");
        steps.configureRamp(Curve.STEP, Duration.ofHours(1), 6, 1);
        assertThat(steps.claimableAt()).isEqualTo(T0.plus(WEEK));
    }

    @Test
    void lockedForFindsTheFirstPointOnEveryCurveAndNeverEndsBeforeTheGate() {
        Duration gate = Duration.ofMinutes(1);
        for (Curve c : Curve.values()) {
            Ramp r = ramp(c, Duration.ZERO, 3);
            Duration lock = r.lockedFor(10, gate);
            assertThat(lock).as(c.name()).isGreaterThanOrEqualTo(gate);
            assertThat(r.points(10, lock)).as(c.name()).isGreaterThanOrEqualTo(1);
            if (lock.compareTo(gate) > 0) {
                assertThat(r.points(10, lock.minusSeconds(1))).as(c.name()).isZero();
            }
        }
        // a task that can never be worth a point only waits for the gate
        assertThat(ramp(Curve.LINEAR, Duration.ZERO, 3).lockedFor(0, gate)).isEqualTo(gate);
    }

    @Test
    void startingAsDueMakesANewTaskWorthItsBaseAndClaimableAtOnce() {
        Task t = new Task("d", "D", "", WEEK, 10, 3, T0, "x");
        t.configureRamp(Curve.LOGISTIC, Points.defaultDeadTime(WEEK), 6, 1);
        assertThat(t.isClaimable(T0)).isFalse();
        t.startAsDue(T0);
        assertThat(t.isClaimable(T0)).isTrue();
        assertThat(t.currentPoints(T0)).isEqualTo(10);
        assertThat(t.dueAt()).isEqualTo(T0);
        assertThat(t.getCreatedAt()).isEqualTo(T0);
    }
}
