package space.hackspace.points.service;

import java.time.ZoneId;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * The hackspace's time zone, for wall-clock display ("claimable at 14:05"), quarter boundaries and date fields.
 * {@code hackspace.timezone} (env {@code HACKSPACE_TIMEZONE}, default Europe/London in application.yml); the same
 * setting decides when seasons roll over. Falls back to the JVM's zone if blank. Timestamps stay UTC.
 */
@Component
public class LocalZone {

    private final ZoneId zone;

    public LocalZone(@Value("${hackspace.timezone:}") String zone) {
        this.zone = StringUtils.hasText(zone) ? ZoneId.of(zone) : ZoneId.systemDefault();
    }

    public ZoneId get() {
        return zone;
    }
}
