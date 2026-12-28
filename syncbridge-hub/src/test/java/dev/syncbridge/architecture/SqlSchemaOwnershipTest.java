package dev.syncbridge.architecture;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * ADR-0018 rule 4 (persistence ownership): SQL in a module references only that module's schema. ArchUnit cannot see
 * string constants, so this check scans the persistence adapters' sources for {@code <schema>.<table>} in SQL text,
 * the heuristic the ADR describes.
 */
class SqlSchemaOwnershipTest {

    private static final List<String> SCHEMAS = List.of("platform", "messaging", "ingest", "sync", "saga", "sfwriter",
            "salesforce", "recon");
    private static final Pattern TABLE_REF = Pattern.compile(
            "\\b(?:FROM|JOIN|INTO|UPDATE|TABLE|EXISTS \\(SELECT [^)]*FROM)\\s+(platform|messaging|ingest|sync|saga|sfwriter|salesforce|recon)\\.([a-z_]+)",
            Pattern.CASE_INSENSITIVE);

    @Test
    void persistenceAdaptersQueryOnlyTheirOwnSchema() throws IOException {
        Path root = Path.of("src/main/java/dev/syncbridge");
        List<String> violations = new ArrayList<>();
        int scanned = 0;
        for (String module : SCHEMAS) {
            Path dir = root.resolve(module).resolve("adapter").resolve("persistence");
            if (!Files.isDirectory(dir)) {
                continue;
            }
            try (Stream<Path> files = Files.walk(dir)) {
                for (Path f : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                    scanned++;
                    Matcher m = TABLE_REF.matcher(Files.readString(f));
                    while (m.find()) {
                        if (!m.group(1).equalsIgnoreCase(module)) {
                            violations.add(f.getFileName() + " references " + m.group(1) + "." + m.group(2));
                        }
                    }
                }
            }
        }
        assertThat(scanned).as("persistence adapters scanned").isPositive();
        assertThat(violations).as("cross-schema SQL").isEmpty();
    }
}
