package space.hackspace.points.db;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.Properties;

import org.junit.jupiter.api.Test;

class UtcDriverTimeZoneTest {

    private static Properties apply(String url, Properties props) {
        UtcDriverTimeZone.apply(url, props);
        return props;
    }

    @Test
    void addsUtcForMysqlAndMariadbOnly() {
        assertThat(apply("jdbc:mysql://db/points", new Properties()))
                .containsExactlyInAnyOrderEntriesOf(Map.of("connectionTimeZone", "UTC"));
        assertThat(apply("jdbc:mariadb://db/points?useSsl=true", new Properties()))
                .containsExactlyInAnyOrderEntriesOf(Map.of("connectionTimeZone", "UTC", "preserveInstants", "true"));
        assertThat(apply("jdbc:postgresql://db/points", new Properties())).isEmpty();
        assertThat(apply("jdbc:h2:mem:x", new Properties())).isEmpty();
    }

    @Test
    void anExplicitSettingWins() {
        assertThat(apply("jdbc:mysql://db/points?connectiontimezone=SERVER", new Properties())).isEmpty();
        assertThat(apply("jdbc:mysql://db/points?serverTimezone=UTC", new Properties())).isEmpty();
        assertThat(apply("jdbc:mariadb://db/points?a=b&connectionTimeZone=LOCAL", new Properties()))
                .containsExactlyInAnyOrderEntriesOf(Map.of("preserveInstants", "true"));
        // connectionTimeZone=UTC alone does nothing on MariaDB: preserveInstants is still added
        assertThat(apply("jdbc:mariadb://db/points?connectionTimeZone=UTC", new Properties()))
                .containsExactlyInAnyOrderEntriesOf(Map.of("preserveInstants", "true"));
        assertThat(apply("jdbc:mariadb://db/points?preserveInstants=false", new Properties()))
                .containsExactlyInAnyOrderEntriesOf(Map.of("connectionTimeZone", "UTC"));
        Properties p = new Properties();
        p.setProperty("connectionTimeZone", "Europe/Berlin");
        assertThat(apply("jdbc:mysql://db/points", p)).containsExactlyInAnyOrderEntriesOf(Map.of("connectionTimeZone", "Europe/Berlin"));
    }
}
