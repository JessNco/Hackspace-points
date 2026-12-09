package space.hackspace.points.ical;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

/** Builds the task calendar: one VEVENT per task at its next due time (last done + interval). */
public final class TaskCalendar {

    /** What the calendar needs to know about a task. */
    public record Entry(String slug, String name, String description, Duration interval, String every,
                        int basePoints, int maxPoints, Instant lastDoneAt, String url) {
        public Instant due() {
            return lastDoneAt.plus(interval);
        }
    }

    static final Duration EVENT_LENGTH = Duration.ofMinutes(30);

    private TaskCalendar() {
    }

    /**
     * @param uidDomain right-hand side of the UIDs (e.g. the public host), so they are globally unique but stable
     *                  for a task: the event moves when the task is claimed instead of piling up
     */
    public static String render(String calName, String uidDomain, List<Entry> entries, Instant now) {
        ICalWriter w = new ICalWriter()
                .begin("VCALENDAR")
                .raw("VERSION", "2.0")
                .raw("PRODID", "-//Hackspace Points//Task calendar//EN")
                .raw("CALSCALE", "GREGORIAN")
                .raw("METHOD", "PUBLISH")
                .text("X-WR-CALNAME", calName)
                .raw("REFRESH-INTERVAL;VALUE=DURATION", "PT1H")
                .raw("X-PUBLISHED-TTL", "PT1H");
        for (Entry e : entries) {
            Instant due = e.due();
            StringBuilder desc = new StringBuilder();
            if (e.description() != null && !e.description().isBlank()) {
                desc.append(e.description().strip()).append("\n\n");
            }
            desc.append(e.basePoints()).append(" points when due, growing to ").append(e.maxPoints())
                    .append(" while overdue (").append(e.every()).append(").\nClaim it: ").append(e.url());
            w.begin("VEVENT")
                    .raw("UID", "due-" + e.slug() + "@" + uidDomain)
                    .time("DTSTAMP", now)
                    .time("DTSTART", due)
                    .time("DTEND", due.plus(EVENT_LENGTH))
                    .time("LAST-MODIFIED", e.lastDoneAt())
                    .text("SUMMARY", "Due: " + e.name() + " (" + e.basePoints() + " pts)")
                    .text("DESCRIPTION", desc.toString())
                    .raw("URL", e.url())
                    .raw("TRANSP", "TRANSPARENT")
                    .raw("STATUS", "CONFIRMED")
                    .end("VEVENT");
        }
        return w.end("VCALENDAR").toString();
    }
}
