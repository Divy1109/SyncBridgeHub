package dev.syncbridge.salesforce.adapter.web;

import dev.syncbridge.platform.domain.SyncBridgeException;
import dev.syncbridge.salesforce.application.ConsoleAllowance;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/internal/console")
class ConsoleGovernorController {
    enum Operation { ROLE, QUERY, WRITE }

    record Permit(@NotNull UUID requestId, @NotNull String orgId, @NotNull Operation operation) {
    }

    record Feedback(@NotNull UUID requestId, @NotNull String orgId, @Min(0) @Max(599) int status,
                    @NotNull @Size(max = 256) String usage, boolean limited) {
    }

    private final String org;
    private final ConsoleAllowance allowance;

    ConsoleGovernorController(@Value("${syncbridge.ops-api.expected-issuer:}") String org, ConsoleAllowance allowance) {
        this.org = org;
        this.allowance = allowance;
    }

    @PostMapping("/permit")
    ResponseEntity<?> permit(@Valid @RequestBody Permit p) {
        if (!org.equals(p.orgId())) {
            return ResponseEntity.status(403).build();
        }
        try {
            int left = allowance.permit(org, p.requestId());
            return left < 0 ? ResponseEntity.status(429).build()
                    : ResponseEntity.ok(Map.of("requestId", p.requestId(), "remaining", left));
        } catch (SyncBridgeException denied) {
            return ResponseEntity.status(429).build();
        }
    }

    @PostMapping("/feedback")
    ResponseEntity<Void> feedback(@Valid @RequestBody Feedback f) {
        if (!org.equals(f.orgId()) || !allowance.feedback(org, f.requestId(), f.status(), f.usage(), f.limited())) {
            return ResponseEntity.status(409).build();
        }
        return ResponseEntity.noContent().build();
    }
}
