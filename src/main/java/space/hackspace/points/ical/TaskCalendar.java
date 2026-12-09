package space.hackspace.points.ical;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * Builds the task calendar: one VEVENT per task at its next due time ({@code Task.dueAt()}, so due-date overrides
 * count), plus a "claimable again" VEVENT while a task's configured dead time is running.
 */
public final class TaskCalendar {

    /**
     * What the calendar needs to know about a task.
     *
     * @param due           when the task is due ({@code Task.dueAt()})
     * @param claimableFrom end of the configured dead time if that is still in the future, else null (no event)
     */
    public record Entry(String slug, String name, String description, String every, int basePoints,
                        int maxPoints, Instant lastDoneAt, Instant due, Instant claimableFrom, String url) {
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
            if (e.claimableFrom() != null) {
                w.begin("VEVENT")
                        .raw("UID", "claimable-" + e.slug() + "@" + uidDomain)
                        .time("DTSTAMP", now)
                        .time("DTSTART", e.claimableFrom())
                        .time("DTEND", e.claimableFrom().plus(EVENT_LENGTH))
                        .time("LAST-MODIFIED", e.lastDoneAt())
                        .text("SUMMARY", "Claimable again: " + e.name())
                        .text("DESCRIPTION", "The dead time after the last claim is over: " + e.name()
                                + " can be claimed again (points keep growing until it's due).\nClaim it: " + e.url())
                        .raw("URL", e.url())
                        .raw("TRANSP", "TRANSPARENT")
                        .raw("STATUS", "CONFIRMED")
                        .end("VEVENT");
            }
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
