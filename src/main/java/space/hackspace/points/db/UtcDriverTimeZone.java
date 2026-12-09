package space.hackspace.points.db;

import java.util.Locale;
import java.util.Properties;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.stereotype.Component;

import com.zaxxer.hikari.HikariDataSource;

/**
 * MySQL / MariaDB: makes the JDBC driver work in UTC, whatever the JVM's default time zone.
 * <p>
 * Timestamps are {@code datetime(6)} columns holding UTC (MySQL has no "timestamp with time zone"). Hibernate
 * writes and reads {@code Instant}s as UTC on its own, but plain JDBC ({@code TaskAlertScanner} binds and reads
 * {@code OffsetDateTime}) goes through the driver's session time zone, which defaults to the JVM's. In a non-UTC
 * JVM the two disagree, and e.g. the scanner's {@code last_done_at = ?} check never matches. So unless the URL
 * (or {@code spring.datasource.hikari.data-source-properties}) sets {@code connectionTimeZone} itself, this adds
 * {@code connectionTimeZone=UTC}, plus {@code preserveInstants=true} for MariaDB Connector/J (where it defaults to
 * false and the connection time zone is otherwise ignored; MySQL Connector/J defaults to true).
 * No effect on other databases.
 */
@Component
public class UtcDriverTimeZone implements BeanPostProcessor {

    private static final Logger log = LoggerFactory.getLogger(UtcDriverTimeZone.class);

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) {
        if (bean instanceof HikariDataSource ds) {
            apply(ds.getJdbcUrl(), ds.getDataSourceProperties());
        }
        return bean;
    }

    /**
     * Adds the UTC settings for a MySQL / MariaDB URL unless the URL or the properties set the connection time zone
     * already (then only warns if it isn't UTC).
     */
    static void apply(String url, Properties props) {
        boolean mysql = url != null && url.startsWith("jdbc:mysql:");
        boolean mariadb = url != null && url.startsWith("jdbc:mariadb:");
        if (!mysql && !mariadb) {
            return;
        }
        String key = "connectionTimeZone";
        String explicit = props.getProperty(key);
        if (explicit == null) {
            explicit = urlParameter(url, key);
        }
        if (explicit == null && mysql) { // Connector/J's older alias
            explicit = props.getProperty("serverTimezone", urlParameter(url, "serverTimezone"));
        }
        if (explicit == null) {
            props.setProperty(key, "UTC");
            if (mariadb && props.getProperty("preserveInstants") == null
                    && urlParameter(url, "preserveInstants") == null) {
                props.setProperty("preserveInstants", "true");
            }
        } else if (!explicit.equalsIgnoreCase("UTC") && !explicit.equalsIgnoreCase("Z")
                && !explicit.equals("+00:00")) {
            log.warn("JDBC {}={} (not UTC): timestamps are stored as UTC, so time-based events may misbehave", key,
                    explicit);
        }
    }

    static String urlParameter(String url, String key) {
        int q = url.indexOf('?');
        if (q < 0) {
            return null;
        }
        String wanted = key.toLowerCase(Locale.ROOT);
        for (String pair : url.substring(q + 1).split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0 && pair.substring(0, eq).toLowerCase(Locale.ROOT).equals(wanted)) {
                return pair.substring(eq + 1);
            }
        }
        return null;
    }
}
