package space.hackspace.points.domain;

import java.time.Duration;
import java.time.Instant;

/** The ramp: 0 right after completion, base after one interval, keeps growing while overdue, capped. */
public final class Points {

    private Points() {
    }

    public static double ratio(Duration interval, Instant lastDone, Instant now) {
        long elapsedMs = Math.max(0, Duration.between(lastDone, now).toMillis());
        return (double) elapsedMs / interval.toMillis();
    }

    public static int current(int basePoints, Duration interval, Instant lastDone, Instant now, double cap) {
        return (int) Math.round(basePoints * Math.min(ratio(interval, lastDone, now), cap));
    }
}
