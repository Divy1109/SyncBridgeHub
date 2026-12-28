package dev.syncbridge.erp.adapter.resilience;

import dev.syncbridge.erp.port.ErpClient;
import dev.syncbridge.erp.port.ErpClient.ErpUnavailableException.Reason;
import dev.syncbridge.erp.port.ErpClient.Retried;
import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.retry.Retry;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/**
 * The ERP call behind docs/12 §3.3, outermost first: bulkhead → circuit breaker → retry → time limiter → HTTP. The
 * time limiter is the JDK client's connect and request timeouts in {@code HttpErpClient} (they cancel the exchange,
 * which a Resilience4j {@code TimeLimiter} around a blocking call cannot). Every ERP command carries its
 * {@code Idempotency-Key}, so every call is safe to retry with the same key; a retry that finds the ERP already
 * committed gets the stored response (FC-33).
 */
public class ResilientErpClient implements ErpClient {

    private final ErpClient delegate;
    private final Bulkhead bulkhead;
    private final CircuitBreaker breaker;
    private final Retry retry;

    public ResilientErpClient(ErpClient delegate, Bulkhead bulkhead, CircuitBreaker breaker, Retry retry) {
        this.delegate = delegate;
        this.bulkhead = bulkhead;
        this.breaker = breaker;
        this.retry = retry;
    }

    @Override
    public ErpResponse send(ErpCall call, UUID idempotencyKey, @Nullable UUID correlationId) {
        List<Retried> failures = new ArrayList<>();
        Supplier<ErpResponse> http = () -> {
            try {
                ErpResponse r = delegate.send(call, idempotencyKey, correlationId);
                if (failedAnswer(r)) {
                    failures.add(new Retried(r.status(), null, "HTTP " + r.status()));
                }
                return r;
            } catch (ErpUnavailableException e) {
                failures.add(new Retried(0, e.reason(), String.valueOf(e.getMessage())));
                throw e;
            }
        };
        Supplier<ErpResponse> decorated = Bulkhead.decorateSupplier(bulkhead,
                CircuitBreaker.decorateSupplier(breaker, Retry.decorateSupplier(retry, http)));
        try {
            ErpResponse r = decorated.get();
            return new ErpResponse(r.status(), r.body(), retriedBefore(failures, failedAnswer(r)));
        } catch (ErpUnavailableException e) {
            throw new ErpUnavailableException(String.valueOf(e.getMessage()), e.reason(), e.getCause(),
                    retriedBefore(failures, true));
        } catch (CallNotPermittedException e) {
            throw new ErpUnavailableException(call.operation() + " not sent: ERP circuit " + breaker.getState(),
                    Reason.CIRCUIT_OPEN, e);
        } catch (BulkheadFullException e) {
            throw new ErpUnavailableException(call.operation() + " not sent: ERP bulkhead full", Reason.BULKHEAD_FULL,
                    e);
        }
    }

    /** The failures that were retried: all of them, less the last one when the call ended with it. */
    private static List<Retried> retriedBefore(List<Retried> failures, boolean lastIsFinal) {
        return lastIsFinal && !failures.isEmpty() ? failures.subList(0, failures.size() - 1) : failures;
    }

    /** A 5xx or 429 answer is a failure for the breaker and the retry; other answers, 4xx included, are results. */
    static boolean failedAnswer(Object result) {
        return result instanceof ErpResponse r && (r.status() >= 500 || r.status() == 429);
    }
}
