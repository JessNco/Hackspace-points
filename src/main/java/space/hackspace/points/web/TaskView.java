package space.hackspace.points.web;

import java.time.Duration;
import java.time.Instant;

import space.hackspace.points.domain.Task;

/** Precomputed display values for a task at a given instant. */
public record TaskView(String slug, String name, String description, String every, int basePoints, double cap,
                       int maxPoints, int points, int barPercent, boolean overdue, String status) {

    public static TaskView of(Task t, Instant now) {
        double ratio = t.dueRatio(now);
        Duration dueIn = Duration.between(now, t.getLastDoneAt().plus(t.getInterval()));
        String status;
        if (ratio >= t.getCap()) {
            status = "maxed out 🔥 (overdue by " + human(dueIn) + ")";
        } else if (dueIn.isNegative()) {
            status = "overdue by " + human(dueIn);
        } else {
            status = "due in " + human(dueIn);
        }
        return new TaskView(t.getSlug(), t.getName(), t.getDescription(), every(t.getInterval()),
                t.getBasePoints(), t.getCap(), t.maxPoints(), t.currentPoints(now),
                (int) Math.round(Math.min(ratio / t.getCap(), 1.0) * 100), ratio >= 1, status);
    }

    public static String human(Duration d) {
        long secs = Math.abs(d.toSeconds());
        String[] units = {"week", "day", "hour", "minute"};
        long[] lens = {604800, 86400, 3600, 60};
        for (int i = 0; i < units.length; i++) {
            if (secs >= lens[i]) {
                double v = (double) secs / lens[i];
                String num = v >= 10 ? String.valueOf((long) v) : trim(Math.round(v * 10) / 10.0);
                return num + " " + units[i] + (num.equals("1") ? "" : "s");
            }
        }
        return "moments";
    }

    public static String ago(Instant then, Instant now) {
        return human(Duration.between(then, now)) + " ago";
    }

    static String every(Duration d) {
        long secs = d.toSeconds();
        String[] units = {"week", "day", "hour"};
        long[] lens = {604800, 86400, 3600};
        for (int i = 0; i < units.length; i++) {
            if (secs % lens[i] == 0) {
                long v = secs / lens[i];
                return "every " + v + " " + units[i] + (v == 1 ? "" : "s");
            }
        }
        return "every " + human(d);
    }

    private static String trim(double v) {
        return v == Math.floor(v) ? String.valueOf((long) v) : String.valueOf(v);
    }
}
