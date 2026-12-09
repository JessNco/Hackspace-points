package space.hackspace.points.service;

import java.time.ZoneId;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * The hackspace's time zone, for wall-clock display ("claimable at 14:05"), quarter boundaries and date fields.
 * {@code hackspace.time-zone} (env {@code HACKSPACE_TIME_ZONE}), default: the JVM's zone. Timestamps stay UTC.
 */
@Component
public class LocalZone {

    private final ZoneId zone;

    public LocalZone(@Value("${hackspace.time-zone:}") String zone) {
        this.zone = StringUtils.hasText(zone) ? ZoneId.of(zone) : ZoneId.systemDefault();
    }

    public ZoneId get() {
        return zone;
    }
}
