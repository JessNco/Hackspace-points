package space.hackspace.points.db;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Migration layout: db/migration is shared by every database; db/vendor/{vendor} holds the rest. h2 and postgresql
 * use the same SQL-standard files, mysql and mariadb the same MySQL ones, so each pair must stay byte-identical
 * (a jdbc:mysql URL pointed at a MariaDB server resolves to "mysql", and vice versa).
 */
class MigrationLayoutTest {

    private static final Path DB = Path.of("src/main/resources/db");

    private static List<String> names(Path dir) throws IOException {
        try (Stream<Path> s = Files.list(dir)) {
            return s.map(p -> p.getFileName().toString()).sorted().toList();
        }
    }

    @Test
    void pairsAreIdentical() throws IOException {
        for (String[] pair : new String[][] {{"h2", "postgresql"}, {"mysql", "mariadb"}}) {
            Path a = DB.resolve("vendor").resolve(pair[0]), b = DB.resolve("vendor").resolve(pair[1]);
            assertThat(names(b)).isEqualTo(names(a));
            for (String n : names(a)) {
                if (pair[0].equals("h2") && (n.startsWith("V20__") || n.startsWith("V22__"))) {
                    // V20 Spring Session: LONGVARBINARY vs BYTEA; V22 Spring Integration: sequence default,
                    // BYTEA and the Postgres-only NOTIFY trigger
                    continue;
                }
                assertThat(Files.readString(b.resolve(n))).as(pair[1] + "/" + n).isEqualTo(Files.readString(a.resolve(n)));
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"h2", "postgresql", "mysql", "mariadb"})
    void everyVendorGetsTheSameUniqueVersions(String vendor) throws IOException {
        List<String> versions = new ArrayList<>();
        for (Path dir : List.of(DB.resolve("migration"), DB.resolve("vendor").resolve(vendor))) {
            names(dir).forEach(n -> versions.add(n.substring(0, n.indexOf("__"))));
        }
        assertThat(versions).doesNotHaveDuplicates();
        assertThat(versions.stream().sorted(java.util.Comparator.comparingInt(v -> Integer.parseInt(v.substring(1)))))
                .containsExactly("V1", "V10", "V11", "V12", "V13", "V20", "V21", "V22", "V23", "V24");
    }
}
