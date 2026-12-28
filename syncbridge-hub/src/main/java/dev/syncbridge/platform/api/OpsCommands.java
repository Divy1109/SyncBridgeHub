package dev.syncbridge.platform.api;

import java.util.UUID;

/**
 * Idempotency of ops-api mutations (ENT-19, TX-09, docs/11 §2.2): one row per principal and {@code Idempotency-Key},
 * kept 24 hours. {@link #claim} and {@link #complete} join the caller's transaction, so the key, the action and its
 * audit row commit together; a second request with the same key waits for the first to commit (or times out on the
 * row lock, which the caller reports as {@code request-in-progress}).
 */
public interface OpsCommands {

    /** The outcome of claiming a key. */
    sealed interface Claim {
    }

    /** The key is new (or its earlier use expired): perform the action. */
    record Claimed() implements Claim {
    }

    /** The same request was completed before: return its stored response. */
    record Replay(int status, String body) implements Claim {
    }

    /** The key was used for a different request: {@code 422 idempotency-key-reused}. */
    record Reused() implements Claim {
    }

    /**
     * The same request is still running with its key committed (only mutations that call another system do that,
     * see {@link #release}): {@code 409 request-in-progress}.
     */
    record InProgress() implements Claim {
    }

    Claim claim(String principal, UUID key, String endpoint, byte[] requestHash);

    /** Stores the response of a claimed key. */
    void complete(String principal, UUID key, int status, String body);

    /**
     * Deletes a key that is still {@code IN_PROGRESS}, so it can be used again after a rejected or failed action
     * that committed its claim first (an action calling another system cannot run inside the claim's transaction).
     */
    void release(String principal, UUID key);

    /** Deletes keys past their 24 hours; returns how many. */
    int purgeExpired();
}
