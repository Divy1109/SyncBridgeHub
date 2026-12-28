package dev.syncbridge.salesforce.application;

import dev.syncbridge.platform.api.ClockPort;
import dev.syncbridge.platform.domain.ErrorCode;
import dev.syncbridge.platform.domain.SyncBridgeException;
import dev.syncbridge.salesforce.domain.SalesforceSession;
import dev.syncbridge.salesforce.port.TokenMinter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * WF-16: one valid access token per process. Mints on first use, after {@code maxAge}, or after a caller reports the
 * token rejected; concurrent callers wait on the single in-progress mint. Network failures are retried after each of
 * {@code retryDelays}; configuration failures ({@code SF_AUTH_CONFIG}) are not retried and mark the state
 * {@link AuthState#MISCONFIGURED} for the health indicator.
 */
public class SalesforceTokenProvider {

    public enum AuthState { UNKNOWN, OK, FAILING, MISCONFIGURED }

    /** Waits between retries; a no-op in tests. */
    @FunctionalInterface
    public interface Pause {
        void pause(Duration d);
    }

    private static final Logger log = LoggerFactory.getLogger(SalesforceTokenProvider.class);
    private final TokenMinter minter;
    private final ClockPort clock;
    private final Duration maxAge;
    private final List<Duration> retryDelays;
    private final Pause pause;
    private final MeterRegistry meters;
    private final AtomicReference<@Nullable SalesforceSession> current = new AtomicReference<>();
    private final ReentrantLock mintLock = new ReentrantLock();
    private volatile AuthState state = AuthState.UNKNOWN;
    private volatile @Nullable String lastError;

    public SalesforceTokenProvider(TokenMinter minter, ClockPort clock, Duration maxAge, List<Duration> retryDelays,
                                   Pause pause, MeterRegistry meters) {
        this.minter = minter;
        this.clock = clock;
        this.maxAge = maxAge;
        this.retryDelays = List.copyOf(retryDelays);
        this.pause = pause;
        this.meters = meters;
    }

    /** A valid session, minting one if needed. */
    public SalesforceSession session() {
        SalesforceSession s = current.get();
        if (fresh(s)) {
            return s;
        }
        mintLock.lock();
        try {
            s = current.get();
            if (fresh(s)) {
                return s;
            }
            SalesforceSession minted = mintWithRetries();
            current.set(minted);
            return minted;
        } finally {
            mintLock.unlock();
        }
    }

    /**
     * Reports that Salesforce rejected {@code rejected} ({@code 401 INVALID_SESSION_ID}). Only the session that was
     * rejected is dropped, so many callers reporting the same token cause one re-mint.
     */
    public void invalidate(SalesforceSession rejected) {
        current.compareAndSet(rejected, null);
    }

    public AuthState state() {
        return state;
    }

    public @Nullable String lastError() {
        return lastError;
    }

    private boolean fresh(@Nullable SalesforceSession s) {
        return s != null && clock.now().isBefore(s.mintedAt().plus(maxAge));
    }

    private SalesforceSession mintWithRetries() {
        for (int attempt = 0; ; attempt++) {
            try {
                SalesforceSession s = minter.mint();
                count("success");
                state = AuthState.OK;
                lastError = null;
                return s;
            } catch (SyncBridgeException e) {
                lastError = e.code() + ": " + e.getMessage();
                if (e.code() == ErrorCode.SF_AUTH_CONFIG) {
                    count("config_error");
                    state = AuthState.MISCONFIGURED;
                    log.error("Salesforce token mint refused: {} (RB-09)", e.getMessage());
                    throw e;
                }
                state = AuthState.FAILING;
                if (attempt >= retryDelays.size()) {
                    count("failure");
                    throw e;
                }
                count("retry");
                log.warn("Salesforce token mint failed ({}), retrying in {}", e.getMessage(), retryDelays.get(attempt));
                pause.pause(retryDelays.get(attempt));
            }
        }
    }

    private void count(String outcome) {
        meters.counter("syncbridge.sf.token.mints", "outcome", outcome).increment();
    }
}
