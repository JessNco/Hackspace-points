package space.hackspace.points.web;

import java.time.Duration;

import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;

import space.hackspace.points.domain.Curve;
import space.hackspace.points.domain.Points;
import space.hackspace.points.domain.Task;
import space.hackspace.points.service.TaskForm;

/**
 * Curve preview as a bare HTML fragment, for live previews while editing (htmx: {@code hx-get="/fragments/curve"}
 * with {@code hx-include} of the task form). Takes the same parameter names as the task form; out-of-range values
 * are clamped rather than rejected, since it is only a picture.
 */
@Controller
public class CurveFragmentController {

    @GetMapping("/fragments/curve")
    String curve(@ModelAttribute("form") TaskForm form, Model model) {
        model.addAttribute("curve", preview(form));
        return "curve :: svg(c=${curve})";
    }

    /** The preview for a (possibly half-filled) task form, defaults as for a new task. */
    public static CurveSvg preview(TaskForm form) {
        double amount = clamp(form.getAmount(), 0.01, 100_000, 1);
        TaskForm.Unit unit = form.getUnit() == null ? TaskForm.Unit.WEEKS : form.getUnit();
        Duration interval = Duration.ofSeconds(Math.round(amount * unit.length().toSeconds()));
        if (interval.compareTo(Duration.ofMinutes(1)) < 0) {
            interval = Duration.ofMinutes(1);
        }
        Duration dead = form.deadTime() == null ? Points.defaultDeadTime(interval) : form.deadTime();
        if (dead.isNegative()) {
            dead = Duration.ZERO;
        }
        if (dead.compareTo(interval) > 0) {
            dead = interval;
        }
        Points.Ramp ramp = new Points.Ramp(
                form.getCurve() == null ? Curve.LOGISTIC : form.getCurve(), interval, dead,
                clamp(form.getCap(), 1, 100, 3),
                clamp(form.getSteepness(), 0.5, 50, Points.DEFAULT_STEEPNESS),
                clamp(form.getStartMultiplier(), 0.01, 100, Points.DEFAULT_START_MULTIPLIER));
        int base = (int) clamp(form.getBasePoints() == null ? null : form.getBasePoints().doubleValue(), 1, 1_000_000, 10);
        return CurveSvg.of(ramp, base, ramp.lockedFor(base, gate(dead)), null);
    }

    /** The effective dead time, as {@link Task#claimableAt()} applies it. */
    public static Duration gate(Duration deadTime) {
        return deadTime.compareTo(Task.MIN_DEAD_TIME) < 0 ? Task.MIN_DEAD_TIME : deadTime;
    }

    private static double clamp(Double v, double min, double max, double dflt) {
        if (v == null || v.isNaN()) {
            return dflt;
        }
        return Math.max(min, Math.min(max, v));
    }
}
