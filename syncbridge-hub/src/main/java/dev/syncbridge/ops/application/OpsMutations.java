package dev.syncbridge.ops.application;

import dev.syncbridge.platform.api.ApiProblemException;
import dev.syncbridge.platform.api.AuditEntry;
import dev.syncbridge.platform.api.AuditLog;
import dev.syncbridge.platform.api.CorrelationContext;
import dev.syncbridge.platform.api.OpsCommands;
import dev.syncbridge.platform.api.RequestIdContext;
import dev.syncbridge.platform.domain.OptimisticConflictException;
import dev.syncbridge.platform.domain.SyncBridgeException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.UUID;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * TX-09 for every ops-api mutation (docs/11 §2.2, §2.5): in one transaction the {@code Idempotency-Key} is claimed
 * (ENT-19, lock level 1), the action runs (its service writes the business audit event) and the response is stored.
 * The same key and request again returns the stored response; the same key with another request is
 * {@code 422 idempotency-key-reused}; a key still held by a running request is {@code 409 request-in-progress}
 * (the row lock times out). A rejected or failed action stores nothing, so the key can be used again, and is audited
 * {@code REJECTED} or {@code FAILED} in a transaction of its own.
 */
@Service
public class OpsMutations {

    /** A response: HTTP status and JSON body. */
    public record Response(int status, String json) {
    }

    /**
     * One mutation request.
     *
     * @param endpoint route ID and target, e.g. {@code API-20 PUT /flows/sf-write/state}
     * @param action audit action for a rejection or failure, e.g. {@code FLOW_STATE_CHANGE}
     */
    public record Request(Caller caller, UUID key, String endpoint, Object body, String action, String targetType,
                          String targetId, @Nullable String reason) {
    }

    private final OpsCommands commands;
    private final AuditLog audit;
    private final TransactionTemplate tx;
    private final JsonMapper json;

    public OpsMutations(OpsCommands commands, AuditLog audit, PlatformTransactionManager transactions, JsonMapper json) {
        this.commands = commands;
        this.audit = audit;
        this.tx = new TransactionTemplate(transactions);
        this.json = json;
    }

    public Response run(Request r, Supplier<Response> action) {
        byte[] hash = hash(r);
        try (CorrelationContext.Scope ignored = RequestIdContext.open(r.key())) {
            try {
                Response out = tx.execute(status -> {
                    Response stored = claim(r, hash);
                    if (stored != null) {
                        return stored;
                    }
                    Response done = action.get();
                    commands.complete(r.caller().principal(), r.key(), done.status(), done.json());
                    return done;
                });
                return java.util.Objects.requireNonNull(out);
            } catch (RuntimeException e) {
                throw translate(r, e);
            }
        }
    }

    /**
     * For an action that calls another system (no such call inside a transaction, docs/13 §2): the key is claimed
     * and committed {@code IN_PROGRESS} first, so a concurrent request with it gets {@code 409 request-in-progress};
     * the action runs with its own transactions; the response is stored after. A rejected or failed action releases
     * the key. A crash leaves the key {@code IN_PROGRESS} for at most 10 minutes.
     */
    public Response runTwoPhase(Request r, Supplier<Response> action) {
        byte[] hash = hash(r);
        try (CorrelationContext.Scope ignored = RequestIdContext.open(r.key())) {
            Response stored;
            try {
                stored = tx.execute(status -> claim(r, hash));
            } catch (RuntimeException e) {
                throw translate(r, e);
            }
            if (stored != null) {
                return stored;
            }
            Response done;
            try {
                done = action.get();
            } catch (RuntimeException e) {
                commands.release(r.caller().principal(), r.key());
                throw translate(r, e);
            }
            tx.executeWithoutResult(status ->
                    commands.complete(r.caller().principal(), r.key(), done.status(), done.json()));
            return done;
        }
    }

    /** The stored response for a repeat, or null when the key was claimed for this request. */
    private @Nullable Response claim(Request r, byte[] hash) {
        return switch (commands.claim(r.caller().principal(), r.key(), r.endpoint(), hash)) {
            case OpsCommands.Replay replay -> new Response(replay.status(), replay.body());
            case OpsCommands.Reused reused -> throw new KeyReused();
            case OpsCommands.InProgress running -> throw new PessimisticLockingFailureException("key in progress");
            case OpsCommands.Claimed claimed -> null;
        };
    }

    private RuntimeException translate(Request r, RuntimeException e) {
        return switch (e) {
            case KeyReused k -> new ApiProblemException(422, "idempotency-key-reused",
                    "Idempotency-Key " + r.key() + " was used for a different request");
            case PessimisticLockingFailureException l -> new ApiProblemException(409, "request-in-progress",
                    "A request with Idempotency-Key " + r.key() + " is still running");
            case ApiProblemException p -> {
                record(r, p.status() < 500 ? "REJECTED" : "FAILED", p.code());
                yield p;
            }
            case OptimisticConflictException c -> {
                record(r, "REJECTED", "conflict-changed");
                yield c;
            }
            case SyncBridgeException d -> {
                boolean rejected = switch (d.code()) {
                    case NOT_FOUND, INVALID_STATE, VALIDATION_FAILED, OPTIMISTIC_CONFLICT -> true;
                    default -> false;
                };
                record(r, rejected ? "REJECTED" : "FAILED", d.code().name());
                yield d;
            }
            case IllegalArgumentException v -> {
                record(r, "REJECTED", "validation-failed");
                yield v;
            }
            default -> {
                record(r, "FAILED", "internal-error");
                yield e;
            }
        };
    }

    private byte[] hash(Request r) {
        return sha256(r.endpoint() + "\n" + json.writeValueAsString(r.body()));
    }

    /** The {@code id} field of a JSON response (for its {@code Location}). */
    public @Nullable Object idOf(String json) {
        return this.json.readTree(json).path("id").asString(null);
    }

    /** JSON of a response body. */
    public String json(Object body) {
        return json.writeValueAsString(body);
    }

    private void record(Request r, String outcome, String code) {
        tx.executeWithoutResult(status -> audit.append(new AuditEntry(r.caller().auditActor(), r.action(),
                r.targetType(), r.targetId(), r.reason(), null, "{\"code\":\"" + code + "\"}", outcome, r.key(),
                CorrelationContext.current().orElse(null))));
    }

    private static byte[] sha256(String s) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static final class KeyReused extends RuntimeException {
        KeyReused() {
            super(null, null, false, false);
        }
    }
}
