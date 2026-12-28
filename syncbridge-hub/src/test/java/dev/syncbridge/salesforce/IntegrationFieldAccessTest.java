package dev.syncbridge.salesforce;

import static org.assertj.core.api.Assertions.assertThat;

import dev.syncbridge.ingest.application.SnapshotQueries;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * FC-54: every field the hub's Salesforce queries read must be readable by the integration user. A field the user
 * cannot see is answered with {@code HTTP 400 INVALID_FIELD}, not left empty, so one missing grant stops the whole
 * query. Found 20 Dec 2026 on AWS: an Opportunity resync's gap fetch read {@code AccountId}, which
 * {@code SyncBridge_Integration} did not grant.
 */
class IntegrationFieldAccessTest {

    private static final Path PERMISSION_SET =
            Path.of("../salesforce/force-app/main/default/permissionsets/SyncBridge_Integration.permissionset-meta.xml");
    private static final List<Path> QUERY_SOURCES = List.of(
            Path.of("src/main/java/dev/syncbridge/recon/application/EntitySources.java"),
            Path.of("src/main/java/dev/syncbridge/recon/application/ReconComparer.java"),
            Path.of("src/main/java/dev/syncbridge/recon/application/MissedOrders.java"));
    /**
     * Fields Salesforce shows to anyone who can read the object: field-level security does not apply to them
     * ({@code EntityParticle.IsPermissionable = false} in the org, checked 20 Dec 2026; currency codes have no FLS).
     */
    private static final Set<String> ALWAYS_VISIBLE = Set.of("Id", "Name", "StageName", "CloseDate", "IsWon",
            "LastModifiedDate", "LastModifiedById", "SystemModstamp", "Quantity", "UnitPrice", "IsActive",
            "CurrencyIsoCode");
    private static final Set<String> SHIPPING_PARTS = Set.of("ShippingStreet", "ShippingCity", "ShippingStateCode",
            "ShippingPostalCode", "ShippingCountryCode");
    private static final Pattern LITERAL = Pattern.compile("\"((?:[^\"\\\\]|\\\\.)*)\"");
    private static final Pattern QUERY = Pattern.compile("SELECT (.+?) FROM (\\w+)");
    private static final Pattern GRANT = Pattern.compile(
            "<fieldPermissions>\\s*<editable>\\w+</editable>\\s*<field>([\\w.]+)</field>\\s*<readable>true</readable>");

    @Test // FC-54: a gap fetch, missed-order repair or reconciliation read fails if one field is not granted
    void everyFieldTheHubQueriesIsReadableByTheIntegrationUser() throws IOException {
        List<String> queries = new ArrayList<>();
        for (String entity : SnapshotQueries.ENTITIES) {
            queries.add(SnapshotQueries.byId(entity, "001000000000000AAA"));
        }
        for (Path source : QUERY_SOURCES) {
            StringBuilder literals = new StringBuilder();
            Matcher m = LITERAL.matcher(Files.readString(source));
            while (m.find()) {
                literals.append(m.group(1));
            }
            queries.add(literals.toString());
        }

        Set<String> granted = new TreeSet<>();
        Matcher g = GRANT.matcher(Files.readString(PERMISSION_SET));
        while (g.find()) {
            granted.add(g.group(1));
        }

        Set<String> read = new TreeSet<>();
        for (String text : queries) {
            Matcher q = QUERY.matcher(text);
            while (q.find()) {
                for (String field : q.group(1).split(",")) {
                    String f = field.trim();
                    if (f.isEmpty() || f.startsWith("COUNT(")) {
                        continue;
                    }
                    read.add(f.contains(".") ? f : q.group(2) + "." + f);
                }
            }
        }

        assertThat(read).as("the scan found the hub's queries").contains("Opportunity.Amount", "Account.ShippingCity",
                "Product2.SB_ERP_Product_Id__c", "PricebookEntry.SB_ERP_Price_Key__c");
        assertThat(read).filteredOn(f -> !readable(f, granted))
                .as("fields the hub reads that SyncBridge_Integration does not grant (HTTP 400 INVALID_FIELD)")
                .isEmpty();
    }

    private static boolean readable(String field, Set<String> granted) {
        String name = field.substring(field.indexOf('.') + 1);
        if (ALWAYS_VISIBLE.contains(name) || granted.contains(field)) {
            return true;
        }
        return field.startsWith("Account.") && SHIPPING_PARTS.contains(name)
                && granted.contains("Account.ShippingAddress");
    }
}
