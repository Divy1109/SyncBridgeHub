package dev.syncbridge.ops;

import static org.assertj.core.api.Assertions.assertThat;

import dev.syncbridge.fixtures.AbstractOpsApiIT;
import dev.syncbridge.ops.domain.OpsRole;
import dev.syncbridge.ops.domain.OpsRoute;
import dev.syncbridge.ops.domain.OpsRoutes;
import java.io.IOException;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** TS-016 (FR-31): every endpoint × every role, against the inventory of docs/11 §3. */
class OpsRoleMatrixIT extends AbstractOpsApiIT {

    private static final Pattern ROW = Pattern.compile(
            "^\\| (API-\\d+) \\| (GET|POST|PUT) \\| `([^`]+)` \\| [^|]+ \\| ([^|]+) \\|");

    @Test // TS-016 part 1: the route table is the documented inventory, no more and no less
    void routeTableMatchesTheDocumentedInventory() throws IOException {
        List<OpsRoute> documented = new ArrayList<>();
        try (var files = Files.list(Path.of("..", "docs"))) {
            Path spec = files.filter(f -> f.getFileName().toString().startsWith("11-")).findFirst().orElseThrow();
            for (String line : Files.readAllLines(spec)) {
                Matcher m = ROW.matcher(line);
                if (m.find()) {
                    documented.add(new OpsRoute(m.group(1), m.group(2), m.group(3), roles(m.group(4))));
                }
            }
        }
        assertThat(documented).hasSize(36);
        assertThat(OpsRoutes.ALL_ROUTES).containsExactlyInAnyOrderElementsOf(documented);
    }

    @Test // TS-016 part 2: a role outside an endpoint's list gets 403; a role inside never gets 401 or 403
    void everyRoleGetsExactlyTheEndpointsItIsAllowed() {
        List<String> wrong = new ArrayList<>();
        for (OpsRoute route : OpsRoutes.ALL_ROUTES) {
            String path = "/api/v1" + route.path().replace("{flowId}", "sf-write").replace("{entity}", "account")
                    .replace("{fieldGroup}", "shipping_address").replaceAll("\\{[a-zA-Z]+}", UUID.randomUUID().toString());
            for (OpsRole role : OpsRole.values()) {
                HttpResponse<String> r = route.mutation()
                        ? send(route.method(), path, token(role.subject()), "{}", actor(UUID.randomUUID().toString()))
                        : get(path, token(role.subject()));
                boolean allowed = route.roles().contains(role);
                boolean ok = allowed ? r.statusCode() != 401 && r.statusCode() != 403 : r.statusCode() == 403;
                if (!ok) {
                    wrong.add(route.id() + " " + role + " → " + r.statusCode());
                }
            }
        }
        assertThat(wrong).isEmpty();
    }

    private static Set<OpsRole> roles(String cell) {
        Set<OpsRole> roles = EnumSet.noneOf(OpsRole.class);
        Map.of("V", OpsRole.SB_VIEWER, "O", OpsRole.SB_OPERATOR, "A", OpsRole.SB_ADMIN).forEach((letter, role) -> {
            if (Pattern.compile("\\b" + letter + "\\b").matcher(cell).find()) {
                roles.add(role);
            }
        });
        return roles;
    }
}
