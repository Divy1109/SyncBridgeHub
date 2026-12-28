package dev.syncbridge.ops.domain;

import static dev.syncbridge.ops.domain.OpsRole.SB_ADMIN;
import static dev.syncbridge.ops.domain.OpsRole.SB_OPERATOR;
import static dev.syncbridge.ops.domain.OpsRole.SB_VIEWER;

import java.util.List;
import java.util.Set;

/**
 * The route table of the ops-api: who may call what (docs/11 §3, docs/05 §3.3). The security filter chain is built
 * from it and denies everything else; {@code OpsRoleMatrixIT} (TS-016) checks it against the inventory in docs/11.
 */
public final class OpsRoutes {

    private static final Set<OpsRole> ALL = Set.of(SB_VIEWER, SB_OPERATOR, SB_ADMIN);
    private static final Set<OpsRole> OPERATORS = Set.of(SB_OPERATOR, SB_ADMIN);
    private static final Set<OpsRole> ADMINS = Set.of(SB_ADMIN);

    public static final List<OpsRoute> ALL_ROUTES = List.of(
            new OpsRoute("API-01", "GET", "/status", ALL),
            new OpsRoute("API-02", "GET", "/listener/channels", ALL),
            new OpsRoute("API-03", "POST", "/backfills", OPERATORS),
            new OpsRoute("API-04", "GET", "/backfills/{id}", ALL),
            new OpsRoute("API-05", "GET", "/sync-records", ALL),
            new OpsRoute("API-06", "GET", "/sync-records/{id}", ALL),
            new OpsRoute("API-07", "POST", "/sync-records/{id}/resync", OPERATORS),
            new OpsRoute("API-08", "GET", "/inbox-events", ALL),
            new OpsRoute("API-09", "POST", "/inbox-events/{id}/retry", OPERATORS),
            new OpsRoute("API-10", "POST", "/inbox-events/{id}/skip", OPERATORS),
            new OpsRoute("API-11", "GET", "/sagas", ALL),
            new OpsRoute("API-12", "GET", "/sagas/{id}", ALL),
            new OpsRoute("API-13", "POST", "/sagas/{id}/retry", OPERATORS),
            new OpsRoute("API-14", "POST", "/sagas/{id}/compensation", OPERATORS),
            new OpsRoute("API-15", "GET", "/dlq-messages", ALL),
            new OpsRoute("API-16", "GET", "/dlq-messages/{id}", ALL),
            new OpsRoute("API-17", "POST", "/dlq-messages/{id}/replay", OPERATORS),
            new OpsRoute("API-18", "POST", "/dlq-messages/{id}/discard", ADMINS),
            new OpsRoute("API-19", "GET", "/flows", ALL),
            new OpsRoute("API-20", "PUT", "/flows/{flowId}/state", OPERATORS),
            new OpsRoute("API-21", "GET", "/conflicts", ALL),
            new OpsRoute("API-22", "GET", "/conflicts/{id}", ALL),
            new OpsRoute("API-23", "POST", "/conflicts/{id}/resolution", OPERATORS),
            new OpsRoute("API-24", "GET", "/field-policies", ALL),
            new OpsRoute("API-25", "PUT", "/field-policies/{entity}/{fieldGroup}", ADMINS),
            new OpsRoute("API-26", "POST", "/reconciliation-runs", OPERATORS),
            new OpsRoute("API-27", "GET", "/reconciliation-runs", ALL),
            new OpsRoute("API-28", "GET", "/reconciliation-runs/{id}", ALL),
            new OpsRoute("API-29", "GET", "/reconciliation-runs/{id}/diffs", ALL),
            new OpsRoute("API-30", "POST", "/reconciliation-diffs/{id}/repair", OPERATORS),
            new OpsRoute("API-31", "POST", "/reconciliation-diffs/{id}/dismissal", OPERATORS),
            new OpsRoute("API-32", "GET", "/governor", ALL),
            new OpsRoute("API-33", "GET", "/traces/{correlationId}", ALL),
            new OpsRoute("API-34", "GET", "/audit-events", OPERATORS),
            new OpsRoute("API-35", "PUT", "/governor/share", ADMINS),
            new OpsRoute("API-36", "GET", "/sync-records/{id}/timeline", ALL));

    private OpsRoutes() {
    }
}
