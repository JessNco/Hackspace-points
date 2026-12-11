package space.hackspace.points.web;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import space.hackspace.points.domain.Points;

/**
 * Geometry for the server-rendered curve preview (templates/curve.html). Everything is precomputed numbers and
 * fixed strings, so the template only places them; no user text ends up in the SVG.
 */
public record CurveSvg(int width, int height, double left, double right, double top, double bottom,
                       String line, String area, double deadX, double dueX, double baseY, double capY,
                       String basePoints, String maxPoints, String endLabel, List<Tick> ticks,
                       boolean hasNow, double nowX, double nowY, String nowLabel, String description) {

    public record Tick(double x, String label) {
    }

    private static final int W = 340, H = 150;
    private static final double L = 38, R = W - 10, T = 12, B = H - 22;
    private static final int SAMPLES = 240;

    /**
     * @param elapsedNow time since the task was last done, to mark "now" on the curve; null on forms
     * @param gate       effective dead time (at least the server-side minimum)
     */
    public static CurveSvg of(Points.Ramp ramp, int basePoints, Duration gate, Duration elapsedNow) {
        return of(ramp, basePoints, gate, elapsedNow, null);
    }

    /**
     * @param markerLabel text for the marker instead of "now: N", e.g. "locked in: 10" for a picked-up task,
     *                    whose marker sits at the pick-up rather than now; null for the default
     */
    public static CurveSvg of(Points.Ramp ramp, int basePoints, Duration gate, Duration elapsedNow,
                              String markerLabel) {
        double interval = ramp.interval().toMillis();
        double gateS = gate.toMillis() / interval;
        double cap = Math.max(ramp.cap(), 0.0001);

        // x range: until the curve has (nearly) reached the cap, at least two intervals, at most ten
        double reach = 10;
        for (double s = 0; s <= 10; s += 0.02) {
            if (value(ramp, s, gateS) >= cap * 0.98) {
                reach = s;
                break;
            }
        }
        double xMax = Math.min(10, Math.max(2, Math.max(reach * 1.15, gateS * 1.3)));
        if (elapsedNow != null) {
            xMax = Math.min(10, Math.max(xMax, elapsedNow.toMillis() / interval * 1.05));
        }

        StringBuilder line = new StringBuilder();
        double lastX = 0, lastY = 0;
        for (int i = 0; i <= SAMPLES; i++) {
            double s = xMax * i / SAMPLES;
            lastX = x(s, xMax);
            lastY = y(value(ramp, s, gateS), cap);
            line.append(i == 0 ? "M" : " L").append(fmt(lastX)).append(',').append(fmt(lastY));
        }
        String area = line + " L" + fmt(lastX) + "," + fmt(B) + " L" + fmt(L) + "," + fmt(B) + " Z";

        List<Tick> ticks = new ArrayList<>();
        for (int k = 1; k <= Math.floor(xMax); k++) {
            if (k == 1 || x(k, xMax) < R - 50) { // keep clear of the end label
                ticks.add(new Tick(x(k, xMax), k == 1 ? "due" : k + "×"));
            }
        }

        boolean hasNow = elapsedNow != null;
        double nowS = hasNow ? Math.min(xMax, Math.max(0, elapsedNow.toMillis() / interval)) : 0;
        int nowPts = hasNow ? (int) Math.round(basePoints * value(ramp, nowS, gateS)) : 0;

        int max = (int) Math.round(basePoints * ramp.cap());
        String desc = String.format(Locale.ROOT,
                "%s curve: nothing for %s, %d points when due after %s, up to %d points.",
                ramp.curve().getLabel(), TaskView.human(gate), basePoints, TaskView.human(ramp.interval()), max);
        return new CurveSvg(W, H, L, R, T, B, line.toString(), area,
                x(Math.min(gateS, xMax), xMax), x(1, xMax), y(1, cap), y(cap, cap),
                String.valueOf(basePoints), String.valueOf(max),
                TaskView.human(Duration.ofMillis(Math.round(xMax * interval))), ticks,
                hasNow, x(nowS, xMax), y(value(ramp, nowS, gateS), cap),
                markerLabel != null ? markerLabel : "now: " + nowPts, desc);
    }

    /** The capped multiplier at {@code s} intervals, honouring the effective dead time. */
    private static double value(Points.Ramp ramp, double s, double gateS) {
        if (s < gateS) {
            return 0;
        }
        return ramp.multiplier(Duration.ofMillis(Math.round(s * ramp.interval().toMillis())));
    }

    private static double x(double s, double xMax) {
        return L + (R - L) * s / xMax;
    }

    private static double y(double m, double cap) {
        return B - (B - T) * Math.min(m, cap) / cap;
    }

    private static String fmt(double v) {
        return String.format(Locale.ROOT, "%.1f", v);
    }
}
