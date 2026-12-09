package space.hackspace.points.events.sinks;

import java.util.stream.Collectors;

import space.hackspace.points.spi.PointsEvent;

/** One-line human text for chat webhooks. Uses **bold**, which both Discord and Slack (as *bold*) render. */
final class EventText {

    private EventText() {
    }

    static String describe(PointsEvent e, boolean slack) {
        String b = slack ? "*" : "**";
        var t = e.task();
        String name = b + t.name() + b;
        String text = switch (e.type()) {
            case PointsEvent.TASK_CREATED -> "New task " + name + " (" + t.basePoints() + " points when due, up to "
                    + t.maxPoints() + ")";
            case PointsEvent.TASK_UPDATED -> "Task " + name + " was changed";
            case PointsEvent.TASK_ARCHIVED -> "Task " + name + " was removed";
            case PointsEvent.TASK_CLAIMED -> who(e) + " did " + name + " for " + plural(e.points() == null ? 0
                    : e.points());
            case PointsEvent.TASK_CLAIMABLE -> name + " can be claimed again (" + plural(t.points()) + " so far)";
            case PointsEvent.TASK_DUE -> name + " is due: " + plural(t.points()) + " up for grabs";
            case PointsEvent.TASK_MAXED -> name + " is maxed out at " + plural(t.points()) + "!";
            default -> e.type() + " " + name;
        };
        if (t.url() != null) {
            text += slack ? " <" + t.url() + "|open>" : " " + t.url();
        }
        return text;
    }

    private static String who(PointsEvent e) {
        if (e.participants().isEmpty()) {
            return "Someone";
        }
        return e.participants().stream().map(PointsEvent.Participant::name).collect(Collectors.joining(" & "));
    }

    private static String plural(int n) {
        return n + (n == 1 ? " point" : " points");
    }
}
