package space.hackspace.points.domain;

import java.time.Duration;
import java.time.Instant;

/**
 * The ramp maths. Points = {@code round(base × min(m(t), cap))} where {@code m} depends on the {@link Curve} and
 * {@code s = elapsed / interval}:
 * <ul>
 *   <li>LINEAR: {@code m = s}</li>
 *   <li>LOGISTIC: {@code m = cap / (1 + (cap − 1)·e^(−k(s − 1)))}; exactly 1 at due. Linear when {@code cap ≤ 1}.</li>
 *   <li>EXPONENTIAL: {@code m = start · 2^((t − deadTime) / interval)} for {@code t ≥ deadTime}</li>
 *   <li>STEP: {@code m = floor(s)}</li>
 * </ul>
 * Nothing accrues during dead time, whatever the curve.
 */
public final class Points {

    /** Dead time default for new tasks, as a fraction of the interval. */
    public static final double DEFAULT_DEAD_TIME_FRACTION = 0.12;
    public static final double DEFAULT_STEEPNESS = 6;
    public static final double DEFAULT_START_MULTIPLIER = 1;

    private Points() {
    }

    /** Parameters of one task's ramp. */
    public record Ramp(Curve curve, Duration interval, Duration deadTime, double cap, double steepness,
                       double startMultiplier) {

        public static Ramp linear(Duration interval, double cap) {
            return new Ramp(Curve.LINEAR, interval, Duration.ZERO, cap, DEFAULT_STEEPNESS, DEFAULT_START_MULTIPLIER);
        }

        /** The capped multiplier {@code min(m, cap)} after {@code elapsed}; 0 before the dead time ends. */
        public double multiplier(Duration elapsed) {
            if (elapsed.isNegative() || elapsed.compareTo(deadTime) < 0) {
                return 0;
            }
            double s = (double) elapsed.toMillis() / interval.toMillis();
            double m = switch (curve) {
                case LINEAR -> s;
                case LOGISTIC -> cap <= 1 ? s : cap / (1 + (cap - 1) * Math.exp(-steepness * (s - 1)));
                case EXPONENTIAL -> startMultiplier
                        * Math.pow(2, (double) elapsed.minus(deadTime).toMillis() / interval.toMillis());
                case STEP -> Math.floor(s);
            };
            if (Double.isNaN(m)) {
                return 0;
            }
            return Math.max(0, Math.min(m, cap));
        }

        public int points(int basePoints, Duration elapsed) {
            return (int) Math.round(basePoints * multiplier(elapsed));
        }
    }

    /** About 12% of the interval, rounded to the minute, never under a minute. */
    public static Duration defaultDeadTime(Duration interval) {
        long minutes = Math.round(interval.toSeconds() * DEFAULT_DEAD_TIME_FRACTION / 60.0);
        return Duration.ofMinutes(Math.max(1, minutes));
    }

    public static double ratio(Duration interval, Instant lastDone, Instant now) {
        long elapsedMs = Math.max(0, Duration.between(lastDone, now).toMillis());
        return (double) elapsedMs / interval.toMillis();
    }

    /** Linear ramp with no dead time (the original behaviour). */
    public static int current(int basePoints, Duration interval, Instant lastDone, Instant now, double cap) {
        return Ramp.linear(interval, cap).points(basePoints, Duration.between(lastDone, now));
    }
}
