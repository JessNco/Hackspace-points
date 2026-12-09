package space.hackspace.points.season;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A leaderboard season: a calendar quarter, month or year in the hackspace's local time zone. Seasons are computed
 * from dates, never stored. The range is half-open: {@code [start, end)}.
 */
public record Season(SeasonLength length, LocalDate firstDay, ZoneId zone) {

    private static final Pattern QUARTER = Pattern.compile("(\\d{4})-Q([1-4])");
    private static final Pattern MONTH = Pattern.compile("(\\d{4})-(0[1-9]|1[0-2])");
    private static final Pattern YEAR = Pattern.compile("(\\d{4})");

    /** The season containing {@code instant}, rolling over at local midnight in {@code zone}. */
    public static Season containing(Instant instant, SeasonLength length, ZoneId zone) {
        LocalDate d = instant.atZone(zone).toLocalDate();
        LocalDate first = switch (length) {
            case MONTH -> d.withDayOfMonth(1);
            case QUARTER -> LocalDate.of(d.getYear(), ((d.getMonthValue() - 1) / 3) * 3 + 1, 1);
            case YEAR -> d.withDayOfYear(1);
        };
        return new Season(length, first, zone);
    }

    /**
     * Parse a label such as {@code 2026-Q4}, {@code 2026-11} or {@code 2026}. The label must match the configured
     * season length, so one URL always means one range.
     *
     * @throws IllegalArgumentException if the label is malformed or of another length
     */
    public static Season parse(String label, SeasonLength length, ZoneId zone) {
        String s = label == null ? "" : label.trim();
        Matcher m;
        switch (length) {
            case QUARTER -> {
                m = QUARTER.matcher(s);
                if (m.matches()) {
                    int q = Integer.parseInt(m.group(2));
                    return new Season(length, LocalDate.of(Integer.parseInt(m.group(1)), (q - 1) * 3 + 1, 1), zone);
                }
            }
            case MONTH -> {
                m = MONTH.matcher(s);
                if (m.matches()) {
                    return new Season(length, LocalDate.of(Integer.parseInt(m.group(1)),
                            Integer.parseInt(m.group(2)), 1), zone);
                }
            }
            case YEAR -> {
                m = YEAR.matcher(s);
                if (m.matches()) {
                    return new Season(length, LocalDate.of(Integer.parseInt(m.group(1)), 1, 1), zone);
                }
            }
        }
        throw new IllegalArgumentException("Not a " + length.name().toLowerCase() + " season label: '" + s
                + "' (expected e.g. " + length.example() + ")");
    }

    public String label() {
        return switch (length) {
            case QUARTER -> firstDay.getYear() + "-Q" + ((firstDay.getMonthValue() - 1) / 3 + 1);
            case MONTH -> String.format("%04d-%02d", firstDay.getYear(), firstDay.getMonthValue());
            case YEAR -> String.valueOf(firstDay.getYear());
        };
    }

    private LocalDate nextFirstDay() {
        return switch (length) {
            case MONTH -> firstDay.plusMonths(1);
            case QUARTER -> firstDay.plusMonths(3);
            case YEAR -> firstDay.plusYears(1);
        };
    }

    /** Inclusive start: local midnight on the first day. */
    public Instant start() {
        return firstDay.atStartOfDay(zone).toInstant();
    }

    /** Exclusive end: local midnight on the first day of the next season. */
    public Instant end() {
        return nextFirstDay().atStartOfDay(zone).toInstant();
    }

    public boolean contains(Instant t) {
        return !t.isBefore(start()) && t.isBefore(end());
    }

    public Season next() {
        return new Season(length, nextFirstDay(), zone);
    }

    public Season previous() {
        return new Season(length, switch (length) {
            case MONTH -> firstDay.minusMonths(1);
            case QUARTER -> firstDay.minusMonths(3);
            case YEAR -> firstDay.minusYears(1);
        }, zone);
    }

    /** Last local day of the season, for display. */
    public LocalDate lastDay() {
        return nextFirstDay().minusDays(1);
    }

    public ZonedDateTime startLocal() {
        return firstDay.atStartOfDay(zone);
    }

    @Override
    public String toString() {
        return label();
    }
}
