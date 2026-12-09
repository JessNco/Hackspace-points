package space.hackspace.points.season;

import java.time.ZoneId;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Settings for the display features (seasons, kiosk, QR sheets, calendar).
 *
 * @param publicBaseUrl absolute base for links in QR codes and the calendar, e.g. {@code https://points.example.org};
 *                      empty = derive from the request (honouring X-Forwarded-* headers)
 * @param season        leaderboard season length
 * @param timezone      local time zone: seasons roll over at local midnight here
 */
@ConfigurationProperties("hackspace")
public record FeatureProperties(
        @DefaultValue("") String publicBaseUrl,
        @DefaultValue("QUARTER") SeasonLength season,
        @DefaultValue("Europe/London") ZoneId timezone) {
}
