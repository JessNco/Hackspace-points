package space.hackspace.points.domain;

import java.math.BigDecimal;
import java.text.Normalizer;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * An optional piece of data a task asks for at claim time ("Use by" date for milk, litres for the dehumidifier).
 * Written on the HTML form as one line per field, e.g. {@code Use by: date required due} or
 * {@code Brand: choice(Tesco|Lidl|Other)}.
 */
public record ExtraField(
        @Schema(description = "Key in claim data; derived from the label if omitted") String key,
        String label,
        Type type,
        boolean required,
        @Schema(description = "CHOICE only: the allowed values") List<String> choices,
        @Schema(description = "DATE only: the date entered becomes the task's next due time") boolean drivesDue) {

    public enum Type { DATE, NUMBER, TEXT, CHOICE }

    public static final int MAX_FIELDS = 8;
    public static final int MAX_TEXT = 200;

    public ExtraField {
        choices = choices == null ? List.of() : List.copyOf(choices);
        if (key == null || key.isBlank()) {
            key = keyFor(label);
        }
    }

    public static String keyFor(String label) {
        String k = Normalizer.normalize(label == null ? "" : label, Normalizer.Form.NFKD).toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
        return k.isEmpty() ? "field" : k.length() > 40 ? k.substring(0, 40) : k;
    }

    /** Normalises a submitted value; null for "not given". Throws IllegalArgumentException with a friendly message. */
    public String normalise(String raw) {
        String v = raw == null ? "" : raw.strip();
        if (v.isEmpty()) {
            if (required) {
                throw new IllegalArgumentException(label + " is required");
            }
            return null;
        }
        switch (type) {
            case DATE -> {
                try {
                    return LocalDate.parse(v).toString();
                } catch (DateTimeParseException e) {
                    throw new IllegalArgumentException(label + " must be a date (yyyy-mm-dd)");
                }
            }
            case NUMBER -> {
                try {
                    return new BigDecimal(v.replace(',', '.')).stripTrailingZeros().toPlainString();
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException(label + " must be a number");
                }
            }
            case CHOICE -> {
                return choices.stream().filter(c -> c.equalsIgnoreCase(v)).findFirst()
                        .orElseThrow(() -> new IllegalArgumentException(label + " must be one of " + String.join(", ", choices)));
            }
            default -> {
                if (v.length() > MAX_TEXT) {
                    throw new IllegalArgumentException(label + " is too long (max " + MAX_TEXT + " characters)");
                }
                return v;
            }
        }
    }

    /** The one-line form used in the task editor. */
    public String toSpec() {
        StringBuilder b = new StringBuilder(label).append(": ");
        b.append(type == Type.CHOICE ? "choice(" + String.join("|", choices) + ")" : type.name().toLowerCase(Locale.ROOT));
        if (required) {
            b.append(" required");
        }
        if (drivesDue) {
            b.append(" due");
        }
        return b.toString();
    }

    public static String toSpec(List<ExtraField> fields) {
        return String.join("\n", fields.stream().map(ExtraField::toSpec).toList());
    }

    /** Parses the editor text (one field per line). Throws IllegalArgumentException with a friendly message. */
    public static List<ExtraField> parse(String spec) {
        List<ExtraField> out = new ArrayList<>();
        if (spec == null) {
            return out;
        }
        int n = 0;
        for (String rawLine : spec.split("\\R")) {
            n++;
            String line = rawLine.strip();
            if (line.isEmpty()) {
                continue;
            }
            int colon = line.lastIndexOf(':');
            if (colon <= 0) {
                throw new IllegalArgumentException("Line " + n + ": write it as “Label: type”, e.g. “Use by: date”");
            }
            String label = line.substring(0, colon).strip();
            String rest = line.substring(colon + 1).strip();
            List<String> choices = List.of();
            String typeWord;
            int paren = rest.indexOf('(');
            if (paren >= 0) {
                int close = rest.indexOf(')', paren);
                if (close < 0) {
                    throw new IllegalArgumentException("Line " + n + ": missing “)” after the choices");
                }
                typeWord = rest.substring(0, paren).strip();
                choices = new ArrayList<>();
                for (String c : rest.substring(paren + 1, close).split("\\|")) {
                    if (!c.isBlank()) {
                        choices.add(c.strip());
                    }
                }
                rest = typeWord + " " + rest.substring(close + 1);
            }
            String[] words = rest.strip().toLowerCase(Locale.ROOT).split("[\\s,]+");
            Type type;
            try {
                type = Type.valueOf(words[0].toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("Line " + n + ": type must be date, number, text or choice(a|b)");
            }
            boolean required = false, due = false;
            for (int i = 1; i < words.length; i++) {
                switch (words[i]) {
                    case "required" -> required = true;
                    case "optional", "" -> { }
                    case "due" -> due = true;
                    default -> throw new IllegalArgumentException("Line " + n + ": unknown option “" + words[i]
                            + "” (use required, due)");
                }
            }
            out.add(new ExtraField(null, label, type, required, choices, due));
        }
        return validate(out);
    }

    /** Checks a whole set of definitions (labels, keys, choices, at most one due field). */
    public static List<ExtraField> validate(List<ExtraField> fields) {
        if (fields.size() > MAX_FIELDS) {
            throw new IllegalArgumentException("At most " + MAX_FIELDS + " extra fields");
        }
        List<String> keys = new ArrayList<>();
        int dueFields = 0;
        for (ExtraField f : fields) {
            if (f.label() == null || f.label().isBlank() || f.label().length() > 40) {
                throw new IllegalArgumentException("Field labels must be 1–40 characters");
            }
            if (f.type() == null) {
                throw new IllegalArgumentException(f.label() + ": missing type");
            }
            if (keys.contains(f.key())) {
                throw new IllegalArgumentException("Two fields called “" + f.label() + "”");
            }
            keys.add(f.key());
            if (f.choices().size() > 20 || f.choices().stream().anyMatch(c -> c.isBlank() || c.length() > 40)) {
                throw new IllegalArgumentException(f.label() + ": at most 20 choices of 1–40 characters");
            }
            if (f.type() == Type.CHOICE && f.choices().size() < 2) {
                throw new IllegalArgumentException(f.label() + ": a choice needs at least two options, e.g. choice(a|b)");
            }
            if (f.drivesDue()) {
                if (f.type() != Type.DATE) {
                    throw new IllegalArgumentException(f.label() + ": only a date field can set the next due time");
                }
                dueFields++;
            }
        }
        int size = fields.stream().mapToInt(f -> 100 + 2 * f.label().length()
                + f.choices().stream().mapToInt(c -> c.length() + 3).sum()).sum();
        if (size > 3500) { // stored as JSON in a varchar(4000)
            throw new IllegalArgumentException("Extra fields are too long in total: use fewer or shorter choices");
        }
        if (dueFields > 1) {
            throw new IllegalArgumentException("Only one date field can set the next due time");
        }
        return List.copyOf(fields);
    }
}
