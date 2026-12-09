package space.hackspace.points.domain;

/**
 * How a task's multiplier grows with time since it was last done. {@code s = elapsed / interval}; the result is
 * capped by the caller and multiplied by the base points. See {@link Points#multiplier}.
 */
public enum Curve {
    /** S-shaped: near 0 after completion, exactly 1 at due, levels off towards the cap. The default for new tasks. */
    LOGISTIC("Logistic (S-curve)"),
    /** Straight ramp: 0 at completion, 1 at due, keeps rising to the cap. Tasks created before curves existed. */
    LINEAR("Linear ramp"),
    /** Jumps to {@code start} when dead time ends, then doubles every interval. */
    EXPONENTIAL("Exponential (jump, then doubling)"),
    /** Whole steps: 0 until due, 1 at due, 2 after two intervals, … */
    STEP("Steps (one per interval)");

    private final String label;

    Curve(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }
}
