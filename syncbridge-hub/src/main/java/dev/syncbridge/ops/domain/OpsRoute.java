package dev.syncbridge.ops.domain;

import java.util.Set;

/**
 * One row of the docs/11 §3 API inventory: method, path pattern under {@code /api/v1} (Spring path syntax) and the
 * roles allowed.
 */
public record OpsRoute(String id, String method, String path, Set<OpsRole> roles) {

    public boolean mutation() {
        return method.equals("POST") || method.equals("PUT");
    }
}
