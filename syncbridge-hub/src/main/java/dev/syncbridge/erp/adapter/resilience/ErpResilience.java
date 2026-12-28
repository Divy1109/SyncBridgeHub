package dev.syncbridge.erp.adapter.resilience;

import dev.syncbridge.erp.port.ErpClient;
import dev.syncbridge.erp.port.ErpClient.ErpUnavailableException;
import dev.syncbridge.platform.api.AuditActor;
import dev.syncbridge.platform.api.AuditEntry;
import dev.syncbridge.platform.api.AuditLog;
import dev.syncbridge.platform.api.InstanceId;
import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreaker.State;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig.SlidingWindowType;
import io.github.resilience4j.core.IntervalFunction;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Builds the bulkhead, circuit breaker and retry of docs/12 §3.3 from {@link Settings}, publishes
 * {@code syncbridge.erp.circuit.open} (ALR-10), {@code syncbridge.erp.bulkhead.available} and
 * {@code syncbridge.erp.retries}, and appends a system audit event {@code ERP_CIRCUIT_STATE_CHANGED} on every
 * transition (the Overview reads the latest one per instance, API-01).
 */
public final class ErpResilience {

    /** {@code syncbridge.erp.resilience.*} with the bulkhead size. */
    public record Settings(int bulkhead, Duration bulkheadMaxWait, int retryAttempts, Duration retryFirstWait,
                           double retryMultiplier, double retryJitter, int windowSize, int minimumCalls,
                           float failureRatePercent, Duration slowCall, float slowCallRatePercent,
                           Duration openDuration, int halfOpenCalls) {
    }

    private static final Logger log = LoggerFactory.getLogger(ErpResilience.class);
    private final Bulkhead bulkhead;
    private final CircuitBreaker breaker;
    private final Retry retry;

    public ErpResilience(Settings s, AuditLog audit, InstanceId instance, MeterRegistry meters) {
        this.bulkhead = Bulkhead.of("erp", BulkheadConfig.custom().maxConcurrentCalls(s.bulkhead())
                .maxWaitDuration(s.bulkheadMaxWait()).build());
        this.breaker = CircuitBreaker.of("erp", CircuitBreakerConfig.custom()
                .slidingWindow(s.windowSize(), s.minimumCalls(), SlidingWindowType.COUNT_BASED)
                .failureRateThreshold(s.failureRatePercent())
                .slowCallDurationThreshold(s.slowCall()).slowCallRateThreshold(s.slowCallRatePercent())
                .waitDurationInOpenState(s.openDuration())
                .permittedNumberOfCallsInHalfOpenState(s.halfOpenCalls())
                .automaticTransitionFromOpenToHalfOpenEnabled(true)
                .recordException(e -> e instanceof ErpUnavailableException)
                .recordResult(ResilientErpClient::failedAnswer)
                .build());
        this.retry = Retry.of("erp", RetryConfig.<ErpClient.ErpResponse>custom()
                .maxAttempts(s.retryAttempts())
                .intervalFunction(IntervalFunction.ofExponentialRandomBackoff(s.retryFirstWait(), s.retryMultiplier(),
                        s.retryJitter()))
                .retryOnException(e -> e instanceof ErpUnavailableException)
                .retryOnResult(ResilientErpClient::failedAnswer)
                .failAfterMaxAttempts(false)
                .build());

        meters.gauge("syncbridge.erp.circuit.open", breaker, b -> b.getState() == State.OPEN
                || b.getState() == State.FORCED_OPEN ? 1 : 0);
        meters.gauge("syncbridge.erp.bulkhead.available", bulkhead,
                b -> b.getMetrics().getAvailableConcurrentCalls());
        retry.getEventPublisher().onRetry(e -> meters.counter("syncbridge.erp.retries").increment());
        breaker.getEventPublisher().onStateTransition(e -> {
            String from = e.getStateTransition().getFromState().name();
            String to = e.getStateTransition().getToState().name();
            log.warn("ERP circuit {} -> {}", from, to);
            try {
                audit.append(new AuditEntry(AuditActor.system("erp-adapter"), "ERP_CIRCUIT_STATE_CHANGED",
                        "erp_circuit", instance.value(), null, "{\"state\":\"" + from + "\"}",
                        "{\"state\":\"" + to + "\"}", "SUCCEEDED", null, null));
            } catch (RuntimeException ex) {
                log.warn("could not audit ERP circuit transition {} -> {}: {}", from, to, ex.toString());
            }
        });
    }

    public ErpClient decorate(ErpClient http) {
        return new ResilientErpClient(http, bulkhead, breaker, retry);
    }

    /** The command poller receives only while this holds (docs/12 §3.3: OPEN → stop polling). */
    public boolean allowsPolling() {
        State s = breaker.getState();
        return s != State.OPEN && s != State.FORCED_OPEN;
    }

    public CircuitBreaker breaker() {
        return breaker;
    }
}
