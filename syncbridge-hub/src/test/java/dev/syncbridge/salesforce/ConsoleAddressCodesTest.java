package dev.syncbridge.salesforce;

import static org.assertj.core.api.Assertions.assertThat;

import dev.syncbridge.ingest.application.SnapshotQueries;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * FC-55: the hub reads the org's state and country ISO codes (FC-51), so the console on AWS must read and write the
 * same fields. Found 20 Dec 2026 in the live console test: without {@code SF_ADDRESS_CODES} the Playground filled
 * the address form with "Maharashtra" and "India", which its code fields refused, so no Salesforce address could
 * be saved.
 */
class ConsoleAddressCodesTest {

    private static final Path COMPOSE = Path.of("../deploy/compose/compose.yaml");

    @Test // FC-55: the AWS console uses the same address fields as the hub
    void theAwsConsoleReadsTheAddressCodesTheHubReads() throws IOException {
        assertThat(SnapshotQueries.byId("account", "001000000000000AAA"))
                .contains("ShippingStateCode", "ShippingCountryCode");

        String compose = Files.readString(COMPOSE);
        String console = compose.substring(compose.indexOf("\n  console:\n"));
        console = console.substring(0, console.indexOf("\n\n"));

        assertThat(console).contains("CONSOLE_DEPLOYMENT: demo").contains("SF_ADDRESS_CODES: \"true\"");
    }
}
