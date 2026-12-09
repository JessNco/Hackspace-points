package space.hackspace.points.ical;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;

/**
 * Minimal RFC 5545 writer: CRLF line endings, content lines folded at 75 octets (never inside a UTF-8 sequence),
 * TEXT values escaped, and all times in UTC ("Z" form) so no VTIMEZONE is needed.
 */
public final class ICalWriter {

    static final int MAX_OCTETS = 75;
    static final String CRLF = "\r\n";
    private static final DateTimeFormatter UTC = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'")
            .withZone(ZoneOffset.UTC);

    private final StringBuilder out = new StringBuilder();

    /** Write a property whose value is already in its final form (dates, URIs, enumerated values). */
    public ICalWriter raw(String name, String value) {
        line(name + ":" + value);
        return this;
    }

    /** Write a TEXT property, escaping the value. */
    public ICalWriter text(String name, String value) {
        return raw(name, escape(value));
    }

    public ICalWriter time(String name, Instant t) {
        return raw(name, utc(t));
    }

    public ICalWriter begin(String component) {
        return raw("BEGIN", component);
    }

    public ICalWriter end(String component) {
        return raw("END", component);
    }

    @Override
    public String toString() {
        return out.toString();
    }

    private void line(String contentLine) {
        out.append(fold(contentLine)).append(CRLF);
    }

    public static String utc(Instant t) {
        return UTC.format(t.truncatedTo(ChronoUnit.SECONDS));
    }

    /** RFC 5545 §3.3.11: backslash, semicolon, comma and newlines; other control characters are dropped. */
    public static String escape(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder b = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\\' -> b.append("\\\\");
                case ';' -> b.append("\\;");
                case ',' -> b.append("\\,");
                case '\r' -> {
                    b.append("\\n");
                    if (i + 1 < s.length() && s.charAt(i + 1) == '\n') {
                        i++;
                    }
                }
                case '\n' -> b.append("\\n");
                default -> {
                    if (c >= 0x20 && c != 0x7F || c == '\t') {
                        b.append(c);
                    }
                }
            }
        }
        return b.toString();
    }

    /**
     * RFC 5545 §3.1: lines longer than 75 octets are split with CRLF + one space. The space counts towards the
     * continuation line's 75 octets. Splits happen between code points, so multi-byte characters stay whole.
     */
    public static String fold(String line) {
        if (line.getBytes(StandardCharsets.UTF_8).length <= MAX_OCTETS) {
            return line;
        }
        StringBuilder b = new StringBuilder(line.length() + line.length() / 70 * 3);
        int used = 0;
        int limit = MAX_OCTETS;
        for (int i = 0; i < line.length(); ) {
            int cp = line.codePointAt(i);
            int n = utf8Length(cp);
            if (used + n > limit) {
                b.append(CRLF).append(' ');
                used = 1;
                limit = MAX_OCTETS;
            }
            b.appendCodePoint(cp);
            used += n;
            i += Character.charCount(cp);
        }
        return b.toString();
    }

    static int utf8Length(int cp) {
        return cp < 0x80 ? 1 : cp < 0x800 ? 2 : cp < 0x10000 ? 3 : 4;
    }
}
