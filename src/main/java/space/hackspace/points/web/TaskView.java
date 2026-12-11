package space.hackspace.points.web;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

import space.hackspace.points.domain.Task;

/** Precomputed display values for a task at a given instant. */
public record TaskView(String slug, String name, String description, String every, int basePoints, double cap,
                       int maxPoints, int points, int barPercent, boolean overdue, String status,
                       boolean claimable, String claimableIn, String claimableAtText, Instant claimableAt,
                       String curve, String deadTime,
                       boolean longRunning, String holdTime, boolean held, String heldBySub, String heldByName,
                       Integer heldPoints, String heldFor, String releaseIn, String releaseAtText,
                       boolean oneOff, boolean spent) {

    public static TaskView of(Task t, Instant now) {
        return of(t, now, ZoneId.systemDefault());
    }

    public static TaskView of(Task t, Instant now, ZoneId zone) {
        double ratio = t.dueRatio(now);
        Duration dueIn = Duration.between(now, t.dueAt());
        boolean claimable = t.isClaimable(now);
        Duration restLeft = Duration.between(now, t.claimableAt());
        boolean held = t.isHeld(now);
        String status;
        if (held) {
            status = "🔒 picked up by " + t.getHeldByName();
        } else if (t.isSpent()) {
            status = "✅ done, waiting to be renewed";
        } else if (t.isOneOff()) {
            status = "fixed points, gone once claimed";
        } else if (!claimable) {
            status = "resting, claimable in " + humanUp(restLeft);
        } else if (t.currentPoints(now) >= t.maxPoints()) {
            status = "maxed out 🔥 (overdue by " + human(dueIn) + ")";
        } else if (!dueIn.isPositive() && dueIn.compareTo(Duration.ofMinutes(-1)) > 0) {
            status = "due now"; // e.g. a new task that started due: "overdue by moments" reads oddly
        } else if (dueIn.isNegative()) {
            status = "overdue by " + human(dueIn);
        } else {
            status = "due in " + human(dueIn);
        }
        // while held, show what the holder will get rather than the 0 left for everyone else
        // and for a spent one-off, what it's worth once renewed
        int points = held && t.getHeldPoints() != null ? t.getHeldPoints()
                : t.isSpent() ? t.getBasePoints() : t.currentPoints(now);
        int bar = t.maxPoints() == 0 ? 0 : (int) Math.round(Math.min((double) points / t.maxPoints(), 1.0) * 100);
        return new TaskView(t.getSlug(), t.getName(), t.getDescription(),
                t.isOneOff() ? "one-off" : every(t.getInterval()),
                t.getBasePoints(), t.getCap(), t.maxPoints(), points, bar, !t.isOneOff() && ratio >= 1, status,
                claimable, claimable ? "" : humanUp(restLeft), clockTime(t.claimableAt(), now, zone),
                t.claimableAt(), t.getCurve().getLabel(),
                t.getDeadTime().isZero() ? "none" : human(t.getDeadTime()),
                t.isLongRunning(), t.isLongRunning() ? human(t.getHoldTime()) : "",
                held, held ? t.getHeldBySub() : null, held ? t.getHeldByName() : null,
                held ? t.getHeldPoints() : null, held ? ago(t.getHeldAt(), now) : "",
                held ? humanUp(Duration.between(now, t.heldUntil())) : "",
                held ? clockTime(t.heldUntil(), now, zone) : "",
                t.isOneOff(), t.isSpent());
    }

    /** Like {@link #human}, but short waits are counted in seconds rather than "moments". */
    public static String humanUp(Duration d) {
        if (!d.isNegative() && d.toSeconds() < 60) {
            long s = Math.max(1, d.toSeconds());
            return s + " second" + (s == 1 ? "" : "s");
        }
        return human(d);
    }

    /** "14:05" today, "Tue 14:05" within a week, otherwise "12 Dec 14:05". */
    public static String clockTime(Instant at, Instant now, ZoneId zone) {
        ZonedDateTime z = at.atZone(zone);
        ZonedDateTime n = now.atZone(zone);
        String pattern;
        if (z.toLocalDate().equals(n.toLocalDate())) {
            pattern = "HH:mm";
        } else if (Math.abs(Duration.between(now, at).toDays()) < 6) {
            pattern = "EEE HH:mm";
        } else {
            pattern = "d MMM HH:mm";
        }
        return DateTimeFormatter.ofPattern(pattern, Locale.ENGLISH).format(z);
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
