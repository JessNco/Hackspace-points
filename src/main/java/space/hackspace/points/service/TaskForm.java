package space.hackspace.points.service;

import java.time.Duration;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

/** Create/edit input, shared by the HTML form and the JSON API. */
public class TaskForm {

    public enum Unit {
        HOURS(Duration.ofHours(1)), DAYS(Duration.ofDays(1)), WEEKS(Duration.ofDays(7));

        final Duration length;

        Unit(Duration length) {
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

    public Duration interval() {
        return Duration.ofSeconds(Math.round(amount * unit.length.toSeconds()));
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
}
