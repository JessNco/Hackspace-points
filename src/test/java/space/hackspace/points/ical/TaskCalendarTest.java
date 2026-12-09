package space.hackspace.points.ical;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;

class TaskCalendarTest {

    static final Instant NOW = Instant.parse("2026-12-09T10:15:30.123Z");

    static TaskCalendar.Entry entry(String slug, String name, String desc) {
        return new TaskCalendar.Entry(slug, name, desc, Duration.ofDays(7), "every 1 week", 40, 120,
                Instant.parse("2026-12-05T18:00:00Z"), "https://points.example.org/t/" + slug);
    }

    @Test
    void escapesTextValues() {
        assertThat(ICalWriter.escape("a\\b;c,d\ne\r\nf\rg")).isEqualTo("a\\\\b\\;c\\,d\\ne\\nf\\ng");
        assertThat(ICalWriter.escape("bell\u0007tab\tok")).isEqualTo("belltab\tok");
        assertThat(ICalWriter.escape(null)).isEmpty();
    }

    @Test
    void foldsAt75OctetsWithoutSplittingCodePoints() {
        // every alignment of a 4-byte emoji and a 2-byte é against the fold boundary
        for (int pad = 0; pad < 12; pad++) {
            String line = "SUMMARY:" + "x".repeat(pad) + "🔥é".repeat(40) + "y".repeat(pad);
            String folded = ICalWriter.fold(line);
            String[] parts = folded.split("\r\n", -1);
            assertThat(parts.length).isGreaterThan(1);
            for (int i = 0; i < parts.length; i++) {
                byte[] bytes = parts[i].getBytes(StandardCharsets.UTF_8);
                assertThat(bytes.length).as("pad %d line %d", pad, i).isLessThanOrEqualTo(75);
                if (i > 0) {
                    assertThat(parts[i]).startsWith(" ");
                    assertThat(bytes.length).as("continuations are filled").isGreaterThanOrEqualTo(i < parts.length - 1 ? 72 : 2);
                }
                // no lone surrogates: the part round-trips through UTF-8
                assertThat(new String(bytes, StandardCharsets.UTF_8)).isEqualTo(parts[i]);
            }
            StringBuilder unfolded = new StringBuilder(parts[0]);
            for (int i = 1; i < parts.length; i++) {
                unfolded.append(parts[i].substring(1));
            }
            assertThat(unfolded.toString()).isEqualTo(line);
        }
        assertThat(ICalWriter.fold("X:" + "a".repeat(73))).doesNotContain("\r\n"); // exactly 75
        assertThat(ICalWriter.fold("X:" + "a".repeat(74))).contains("\r\n ");     // 76
    }

    @Test
    void wholeCalendarIsStrictRfc5545AndParsesBack() {
        String nasty = "Tea, coffee; and \\milk\\ 🍵 — check the fridge\nthen wipe";
        String desc = "Line one\r\nLine two, with commas; and semis. " + "Ünïcødé ".repeat(12);
        String ics = TaskCalendar.render("Hackspace, chores", "points.example.org",
                List.of(entry("restock-tea", nasty, desc), entry("bins", "Empty the bins", "")), NOW);

        // CRLF everywhere, nothing else
        assertThat(ics).endsWith("END:VCALENDAR\r\n");
        assertThat(ics.replace("\r\n", "")).doesNotContain("\r").doesNotContain("\n");

        ICalParser.Component cal = ICalParser.parse(ics);
        assertThat(cal.name()).isEqualTo("VCALENDAR");
        assertThat(cal.get("VERSION")).isEqualTo("2.0");
        assertThat(cal.get("PRODID")).isNotBlank();
        assertThat(ICalParser.unescape(cal.get("X-WR-CALNAME"))).isEqualTo("Hackspace, chores");
        assertThat(cal.children()).hasSize(2);

        ICalParser.Component tea = cal.children().get(0);
        assertThat(tea.name()).isEqualTo("VEVENT");
        assertThat(tea.get("UID")).isEqualTo("due-restock-tea@points.example.org");
        assertThat(tea.get("DTSTAMP")).isEqualTo("20261209T101530Z");
        assertThat(tea.get("DTSTART")).isEqualTo("20261212T180000Z"); // last done + 7 days
        assertThat(tea.get("DTEND")).isEqualTo("20261212T183000Z");
        assertThat(ICalParser.unescape(tea.get("SUMMARY"))).isEqualTo("Due: " + nasty + " (40 pts)");
        assertThat(tea.get("SUMMARY")).contains("Tea\\, coffee\\; and \\\\milk\\\\").contains("\\nthen");
        String d = ICalParser.unescape(tea.get("DESCRIPTION"));
        assertThat(d).startsWith("Line one\nLine two, with commas; and semis.")
                .contains("40 points when due, growing to 120 while overdue (every 1 week).")
                .endsWith("Claim it: https://points.example.org/t/restock-tea");
        assertThat(tea.get("URL")).isEqualTo("https://points.example.org/t/restock-tea");

        ICalParser.Component bins = cal.children().get(1);
        assertThat(ICalParser.unescape(bins.get("DESCRIPTION"))).startsWith("40 points when due");
    }

    @Test
    void uidsAreStableAcrossRendersAndClaims() {
        String a = TaskCalendar.render("c", "h", List.of(entry("bins", "Bins", "")), NOW);
        TaskCalendar.Entry claimed = new TaskCalendar.Entry("bins", "Bins", "", Duration.ofDays(7), "every 1 week",
                40, 120, NOW, "https://points.example.org/t/bins");
        String b = TaskCalendar.render("c", "h", List.of(claimed), NOW.plusSeconds(60));
        String uidA = ICalParser.parse(a).children().get(0).get("UID");
        String uidB = ICalParser.parse(b).children().get(0).get("UID");
        assertThat(uidA).isEqualTo(uidB).isEqualTo("due-bins@h");
    }
}
