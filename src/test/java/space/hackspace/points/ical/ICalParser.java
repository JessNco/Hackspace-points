package space.hackspace.points.ical;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Deliberately strict little RFC 5545 reader for tests: rejects bare LF/CR, over-long physical lines and unbalanced
 * BEGIN/END, unfolds continuation lines, and unescapes TEXT values.
 */
public final class ICalParser {

    public record Component(String name, Map<String, String> props, List<Component> children) {
        public String get(String prop) {
            return props.get(prop);
        }
    }

    private ICalParser() {
    }

    public static Component parse(String ics) {
        if (!ics.endsWith("\r\n")) {
            throw new IllegalArgumentException("must end with CRLF");
        }
        String[] physical = ics.substring(0, ics.length() - 2).split("\r\n", -1);
        List<String> logical = new ArrayList<>();
        for (String p : physical) {
            if (p.indexOf('\n') >= 0 || p.indexOf('\r') >= 0) {
                throw new IllegalArgumentException("bare CR or LF in: " + p);
            }
            if (p.getBytes(StandardCharsets.UTF_8).length > 75) {
                throw new IllegalArgumentException("physical line over 75 octets: " + p);
            }
            if (p.startsWith(" ") || p.startsWith("\t")) {
                if (logical.isEmpty()) {
                    throw new IllegalArgumentException("continuation before first line");
                }
                int last = logical.size() - 1;
                logical.set(last, logical.get(last) + p.substring(1));
            } else {
                if (p.isEmpty()) {
                    throw new IllegalArgumentException("empty content line");
                }
                logical.add(p);
            }
        }
        Deque<Component> stack = new ArrayDeque<>();
        Component root = null;
        for (String l : logical) {
            int colon = l.indexOf(':');
            if (colon < 0) {
                throw new IllegalArgumentException("no colon: " + l);
            }
            String name = l.substring(0, colon);
            String value = l.substring(colon + 1);
            if (name.equals("BEGIN")) {
                Component c = new Component(value, new LinkedHashMap<>(), new ArrayList<>());
                if (stack.isEmpty()) {
                    if (root != null) {
                        throw new IllegalArgumentException("two top-level components");
                    }
                    root = c;
                } else {
                    stack.peek().children().add(c);
                }
                stack.push(c);
            } else if (name.equals("END")) {
                if (stack.isEmpty() || !stack.pop().name().equals(value)) {
                    throw new IllegalArgumentException("unbalanced END:" + value);
                }
            } else {
                if (stack.isEmpty()) {
                    throw new IllegalArgumentException("property outside component: " + l);
                }
                stack.peek().props().put(name, value);
            }
        }
        if (!stack.isEmpty() || root == null) {
            throw new IllegalArgumentException("unterminated calendar");
        }
        return root;
    }

    /** Reverse of TEXT escaping; rejects invalid escapes and unescaped , or ;. */
    public static String unescape(String v) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            if (c == ',' || c == ';') {
                throw new IllegalArgumentException("unescaped " + c + " in " + v);
            }
            if (c != '\\') {
                b.append(c);
                continue;
            }
            if (++i >= v.length()) {
                throw new IllegalArgumentException("dangling backslash");
            }
            char e = v.charAt(i);
            switch (e) {
                case '\\', ';', ',' -> b.append(e);
                case 'n', 'N' -> b.append('\n');
                default -> throw new IllegalArgumentException("bad escape \\" + e);
            }
        }
        return b.toString();
    }
}
