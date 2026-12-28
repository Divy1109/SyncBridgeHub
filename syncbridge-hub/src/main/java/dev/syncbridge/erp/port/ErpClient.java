package dev.syncbridge.erp.port;

import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * The ERP HTTP API (docs/12 §3) as one generic call: the command mapping decides method, path and body, the adapter adds
 * {@code X-ERP-Api-Key}, {@code Idempotency-Key} and {@code X-Correlation-Id}. Transport failures (connect error,
 * timeout) throw {@link ErpUnavailableException}; every HTTP answer, error or not, is returned.
 */
public interface ErpClient {

    record ErpCall(String operation, String method, String path, @Nullable String jsonBody, @Nullable String ifMatch) {
    }

    /**
     * An HTTP answer. {@code retried} lists the failed attempts the resilience stack retried inside this call (oldest
     * first), so the caller can put them on the timeline (FC-33); empty for a plain client.
     */
    record ErpResponse(int status, String body, List<Retried> retried) {

        public ErpResponse(int status, String body) {
            this(status, body, List.of());
        }

        public ErpResponse {
            retried = List.copyOf(retried);
        }
    }

    /** One failed attempt that was retried: an HTTP status ({@code 0} for no answer) or the reason there was none. */
    record Retried(int status, ErpUnavailableException.@Nullable Reason reason, String detail) {
    }

    ErpResponse send(ErpCall call, UUID idempotencyKey, @Nullable UUID correlationId);

    /** No HTTP answer: connection refused or reset, the read timeout passed, or the resilience stack refused the call. */
    final class ErpUnavailableException extends RuntimeException {

        /** Why there is no answer; the classifier maps it to a catalogue code (docs/13 §3.2). */
        public enum Reason {
            TIMEOUT, CONNECTION, CIRCUIT_OPEN, BULKHEAD_FULL
        }

        private final Reason reason;
        private final List<Retried> retried;

        public ErpUnavailableException(String message, boolean timeout, Throwable cause) {
            this(message, timeout ? Reason.TIMEOUT : Reason.CONNECTION, cause);
        }

        public ErpUnavailableException(String message, Reason reason, @Nullable Throwable cause) {
            this(message, reason, cause, List.of());
        }

        public ErpUnavailableException(String message, Reason reason, @Nullable Throwable cause,
                                       List<Retried> retried) {
            super(message, cause);
            this.reason = reason;
            this.retried = List.copyOf(retried);
        }

        /** Failed attempts retried before this last one gave up. */
        public List<Retried> retried() {
            return retried;
        }

        public boolean timeout() {
            return reason == Reason.TIMEOUT;
        }

        public Reason reason() {
            return reason;
        }
    }
}
