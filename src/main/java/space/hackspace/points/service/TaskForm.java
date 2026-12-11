package space.hackspace.points.service;

import java.time.Duration;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import com.fasterxml.jackson.annotation.JsonIgnore;

import space.hackspace.points.domain.Curve;
import space.hackspace.points.domain.ExtraField;

/** Create/edit input, shared by the HTML form and the JSON API. */
public class TaskForm {

    public enum Unit {
        HOURS(Duration.ofHours(1)), DAYS(Duration.ofDays(1)), WEEKS(Duration.ofDays(7));

        final Duration length;

        Unit(Duration length) {
            this.length = length;
        }

        public Duration length() {
            return length;
        }
    }

    /** Units for dead time on the HTML form. */
    public enum DeadUnit {
        MINUTES(Duration.ofMinutes(1)), HOURS(Duration.ofHours(1)), DAYS(Duration.ofDays(1));

        final Duration length;

        DeadUnit(Duration length) {
            this.length = length;
        }
    }

    @NotBlank @Size(max = 80)
    private String name;
    @Size(max = 1000)
    private String description = "";
    @NotNull @Positive @DecimalMax("100000")
    private Double amount = 1.0;
    @NotNull
    private Unit unit = Unit.WEEKS;
    @NotNull @Min(1) @Max(1_000_000)
    private Integer basePoints = 10;
    @NotNull @DecimalMin("1") @DecimalMax("100")
    private Double cap = 3.0;

    // Curve fields: null means "default" on create and "unchanged" on update, so old-shape requests keep working.
    private Curve curve;
    /** Dead time in seconds (API). Takes precedence over amount + unit. */
    @Min(0)
    private Long deadTimeSeconds;
    /** Dead time on the HTML form; blank = automatic (about 12% of the interval) for new tasks. */
    @DecimalMin("0") @DecimalMax("100000")
    private Double deadTimeAmount;
    private DeadUnit deadTimeUnit = DeadUnit.MINUTES;
    @DecimalMin("0.5") @DecimalMax("50")
    private Double steepness;
    @DecimalMin("0.01") @DecimalMax("100")
    private Double startMultiplier;

    /**
     * Create only: true = never done, so the task starts due (worth its base points, claimable at once);
     * false or null = just done, so it starts at 0 and builds up. Ignored on update.
     */
    private Boolean startDue;

    /**
     * Long-running task (picked up first, marked done later). HTML form: always sent by its select; true needs
     * {@link #holdAmount}. Null = default (normal task) on create, unchanged on update.
     */
    private Boolean longRunning;
    /**
     * One-off: worth a fixed {@link #basePoints} (no ramping; interval, cap and curve are ignored) and gone once
     * claimed until a task manager renews it. Null = recurring on create, unchanged on update.
     */
    private Boolean oneOff;

    /** How long a pick-up lasts, in seconds (API); 0 = a normal task. Takes precedence over the form fields. */
    @Min(0) @Max(31_536_000)
    private Long holdSeconds;
    /** How long a pick-up lasts (HTML form). */
    @DecimalMin("0") @DecimalMax("100000")
    private Double holdAmount;
    private DeadUnit holdUnit = DeadUnit.DAYS;

    /** The hold time asked for (0 = a normal task), or null if the request didn't say. */
    public Duration holdTime() {
        if (holdSeconds != null) {
            return Duration.ofSeconds(holdSeconds);
        }
        if (Boolean.FALSE.equals(longRunning)) {
            return Duration.ZERO;
        }
        if (Boolean.TRUE.equals(longRunning) && holdAmount != null) {
            DeadUnit u = holdUnit == null ? DeadUnit.DAYS : holdUnit;
            return Duration.ofSeconds(Math.round(holdAmount * u.length.toSeconds()));
        }
        return null;
    }

    /** A long-running task needs a time to finish it in. */
    @JsonIgnore
    @AssertTrue(message = "Give a long-running task a time to finish it in (at least a minute, at most a year)")
    public boolean isHoldValid() {
        if (!Boolean.TRUE.equals(longRunning) || holdSeconds != null) {
            return true;
        }
        Duration d = holdTime();
        return d != null && d.compareTo(Duration.ofMinutes(1)) >= 0 && d.compareTo(Duration.ofDays(365)) <= 0;
    }

    /** Extra fields as JSON (API). Takes precedence over {@link #fieldsSpec}. Null = default/unchanged. */
    private java.util.List<ExtraField> extraFields;
    /** Extra fields as editor text, one per line (HTML form). Null = default/unchanged; blank = none. */
    @Size(max = 2000)
    private String fieldsSpec;

    /** The extra fields asked for, or null if the request didn't say. Throws IllegalArgumentException if invalid. */
    public java.util.List<ExtraField> extraFieldsOrNull() {
        if (extraFields != null) {
            return ExtraField.validate(extraFields);
        }
        return fieldsSpec == null ? null : ExtraField.parse(fieldsSpec);
    }

    @JsonIgnore
    @AssertTrue(message = "Extra fields: write one per line as “Label: type”")
    public boolean isFieldsSpecValid() {
        try {
            extraFieldsOrNull();
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /** The parse error for the extra fields, if any (shown next to the editor). */
    @JsonIgnore
    public String getFieldsError() {
        try {
            extraFieldsOrNull();
            return null;
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
    }

    public Duration interval() {
        return Duration.ofSeconds(Math.round(amount * unit.length.toSeconds()));
    }

    /** The dead time asked for, or null if the request didn't say. */
    public Duration deadTime() {
        if (deadTimeSeconds != null) {
            return Duration.ofSeconds(deadTimeSeconds);
        }
        if (deadTimeAmount != null) {
            DeadUnit u = deadTimeUnit == null ? DeadUnit.MINUTES : deadTimeUnit;
            return Duration.ofSeconds(Math.round(deadTimeAmount * u.length.toSeconds()));
        }
        return null;
    }

    /** Dead time may not be longer than the interval. */
    @JsonIgnore
    @AssertTrue(message = "Dead time can't be longer than the interval")
    public boolean isDeadTimeValid() {
        Duration d = deadTime();
        return d == null || amount == null || unit == null || amount <= 0 || d.compareTo(interval()) <= 0;
    }

    public static TaskForm from(space.hackspace.points.domain.Task t) {
        TaskForm f = new TaskForm();
        f.name = t.getName();
        f.description = t.getDescription();
        long secs = t.getInterval().toSeconds();
        f.unit = Unit.HOURS;
        f.amount = secs / 3600.0;
        for (Unit u : new Unit[]{Unit.WEEKS, Unit.DAYS}) {
            if (secs % u.length.toSeconds() == 0) {
                f.unit = u;
                f.amount = (double) (secs / u.length.toSeconds());
                break;
            }
        }
        f.basePoints = t.getBasePoints();
        f.cap = t.getCap();
        f.curve = t.getCurve();
        long dead = t.getDeadTime().toSeconds();
        f.deadTimeUnit = DeadUnit.MINUTES;
        f.deadTimeAmount = Math.round(dead / 60.0 * 100) / 100.0;
        for (DeadUnit u : new DeadUnit[]{DeadUnit.DAYS, DeadUnit.HOURS}) {
            if (dead > 0 && dead % u.length.toSeconds() == 0) {
                f.deadTimeUnit = u;
                f.deadTimeAmount = (double) (dead / u.length.toSeconds());
                break;
            }
        }
        f.steepness = t.getSteepness();
        f.startMultiplier = t.getStartMultiplier();
        f.fieldsSpec = ExtraField.toSpec(t.getExtraFields());
        f.oneOff = t.isOneOff();
        f.longRunning = t.isLongRunning();
        long hold = t.getHoldTime().toSeconds();
        f.holdUnit = DeadUnit.DAYS;
        f.holdAmount = t.isLongRunning() ? Math.round(hold / 86400.0 * 100) / 100.0 : null;
        for (DeadUnit u : new DeadUnit[]{DeadUnit.DAYS, DeadUnit.HOURS, DeadUnit.MINUTES}) {
            if (hold > 0 && hold % u.length.toSeconds() == 0) {
                f.holdUnit = u;
                f.holdAmount = (double) (hold / u.length.toSeconds());
                break;
            }
        }
        return f;
    }

    public String getName() { return name; }
    public void setName(String name) { this.name = name == null ? null : name.strip().replaceAll("\\s+", " "); }
    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description == null ? "" : description.strip(); }
    public Double getAmount() { return amount; }
    public void setAmount(Double amount) { this.amount = amount; }
    public Unit getUnit() { return unit; }
    public void setUnit(Unit unit) { this.unit = unit; }
    public Integer getBasePoints() { return basePoints; }
    public void setBasePoints(Integer basePoints) { this.basePoints = basePoints; }
    public Double getCap() { return cap; }
    public void setCap(Double cap) { this.cap = cap; }
    public Curve getCurve() { return curve; }
    public void setCurve(Curve curve) { this.curve = curve; }
    public Long getDeadTimeSeconds() { return deadTimeSeconds; }
    public void setDeadTimeSeconds(Long deadTimeSeconds) { this.deadTimeSeconds = deadTimeSeconds; }
    public Double getDeadTimeAmount() { return deadTimeAmount; }
    public void setDeadTimeAmount(Double deadTimeAmount) { this.deadTimeAmount = deadTimeAmount; }
    public DeadUnit getDeadTimeUnit() { return deadTimeUnit; }
    public void setDeadTimeUnit(DeadUnit deadTimeUnit) { this.deadTimeUnit = deadTimeUnit; }
    public Double getSteepness() { return steepness; }
    public void setSteepness(Double steepness) { this.steepness = steepness; }
    public Double getStartMultiplier() { return startMultiplier; }
    public java.util.List<ExtraField> getExtraFields() { return extraFields; }
    public void setExtraFields(java.util.List<ExtraField> extraFields) { this.extraFields = extraFields; }
    public String getFieldsSpec() { return fieldsSpec; }
    public void setFieldsSpec(String fieldsSpec) { this.fieldsSpec = fieldsSpec; }
    public void setStartMultiplier(Double startMultiplier) { this.startMultiplier = startMultiplier; }
    public Boolean getStartDue() { return startDue; }
    public void setStartDue(Boolean startDue) { this.startDue = startDue; }
    public Boolean getOneOff() { return oneOff; }
    public void setOneOff(Boolean oneOff) { this.oneOff = oneOff; }
    public Boolean getLongRunning() { return longRunning; }
    public void setLongRunning(Boolean longRunning) { this.longRunning = longRunning; }
    public Long getHoldSeconds() { return holdSeconds; }
    public void setHoldSeconds(Long holdSeconds) { this.holdSeconds = holdSeconds; }
    public Double getHoldAmount() { return holdAmount; }
    public void setHoldAmount(Double holdAmount) { this.holdAmount = holdAmount; }
    public DeadUnit getHoldUnit() { return holdUnit; }
    public void setHoldUnit(DeadUnit holdUnit) { this.holdUnit = holdUnit; }
}
