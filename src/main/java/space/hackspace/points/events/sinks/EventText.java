package space.hackspace.points.events.sinks;

import java.util.stream.Collectors;

import space.hackspace.points.spi.PointsEvent;

/**
 * One-line human text for chat webhooks. Uses **bold**, which both Discord and Slack (as *bold*) render.
 * <p>
 * Task and member names are user input, so they are escaped for the target: Slack gets {@code & < >} as entities
 * (no {@code <!channel>}, {@code <@U123>} or {@code <url|text>} links), Discord gets markdown and mention syntax
 * backslash-escaped and every {@code @} defused with a zero-width space (and the sink sends
 * {@code allowed_mentions: {parse: []}} as well). Line breaks become spaces.
 */
final class EventText {

    private EventText() {
    }

    static String describe(PointsEvent e, boolean slack) {
        String b = slack ? "*" : "**";
        var t = e.task();
        String name = b + esc(t.name(), slack) + b;
        String text = switch (e.type()) {
            case PointsEvent.TASK_CREATED -> "New task " + name + " (" + t.basePoints() + " points when due, up to "
                    + t.maxPoints() + ")";
            case PointsEvent.TASK_UPDATED -> "Task " + name + " was changed";
            case PointsEvent.TASK_ARCHIVED -> "Task " + name + " was removed";
            case PointsEvent.TASK_CLAIMED -> who(e, slack) + " did " + name + " for " + plural(e.points() == null ? 0
                    : e.points());
            case PointsEvent.TASK_CLAIMABLE -> name + " can be claimed again (" + plural(t.points()) + " so far)";
            case PointsEvent.TASK_DUE -> name + " is due: " + plural(t.points()) + " up for grabs";
            case PointsEvent.TASK_MAXED -> name + " is maxed out at " + plural(t.points()) + "!";
            case PointsEvent.TASK_STARTED -> who(e, slack) + " picked up " + name + " (" + plural(e.points() == null
                    ? 0 : e.points()) + " when done)";
            case PointsEvent.TASK_RENEWED -> name + " is up for grabs again (" + plural(t.points()) + ")";
            case PointsEvent.TASK_RELEASED -> name + " is free again (" + who(e, slack) + " didn't finish it)";
            default -> e.type() + " " + name;
        };
        if (t.url() != null) {
            text += slack ? " <" + t.url() + "|open>" : " " + t.url();
        }
        return text;
    }

    private static String who(PointsEvent e, boolean slack) {
        if (e.participants().isEmpty()) {
            return "Someone";
        }
        return e.participants().stream().map(p -> esc(p.name(), slack)).collect(Collectors.joining(" & "));
    }

    static String esc(String s, boolean slack) {
        return slack ? slack(s) : discord(s);
    }

    /** Slack mrkdwn: only {@code & < >} are control characters (links, mentions, {@code <!channel>}). */
    static String slack(String s) {
        if (s == null) {
            return "";
        }
        return oneLine(s).replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    /** Discord: backslash-escape markdown, defuse mentions ({@code @everyone}, {@code <@id>}, {@code <#id>}). */
    static String discord(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder out = new StringBuilder();
        for (char c : oneLine(s).toCharArray()) {
            if ("\\*_~`|>[]()#<".indexOf(c) >= 0) {
                out.append('\\').append(c);
            } else if (c == '@') {
                out.append("@\u200b");
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    private static String oneLine(String s) {
        return s.replaceAll("[\\r\\n\\u2028\\u2029]+", " ");
    }

    private static String plural(int n) {
        return n + (n == 1 ? " point" : " points");
    }
}
