package dev.syncbridge.erp.application;

import dev.syncbridge.erp.api.CommandOutcome;
import dev.syncbridge.erp.api.CommandOutcome.Status;
import dev.syncbridge.erp.port.ErpClient;
import dev.syncbridge.erp.port.ErpClient.ErpCall;
import dev.syncbridge.erp.port.ErpClient.ErpResponse;
import dev.syncbridge.erp.port.ErpClient.ErpUnavailableException;
import dev.syncbridge.erp.port.ErpClient.Retried;
import dev.syncbridge.messaging.api.FailureKind;
import dev.syncbridge.messaging.api.MessageFailureRecorder;
import dev.syncbridge.platform.domain.ErrorCode;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.dao.TransientDataAccessException;

/**
 * WF-06 steps 1–5 for one delivered command, without any SQS detail: parse (POISON → DLQ), call the ERP with
 * {@code Idempotency-Key = commandId} outside any transaction, classify, record failures in ENT-13 (TX-08), hand the
 * outcome to its owner in TX-05, and say what to do with the message. The ERP's idempotency record makes a redelivered
 * command a no-op there, so a command has one effect however often it is delivered.
 */
public class ErpCommandHandler {

    /** What the queue adapter does with the message after {@link #handle}. */
    public record Disposition(Action action, Duration delay, @Nullable ErrorCode code) {

        public enum Action {
            /** Outcome committed: delete the message. */
            DELETE,
            /** Leave the message; make it visible again after {@code delay} (SQS redelivery is the retry). */
            RETRY,
            /** Permanent or poison: send to the DLQ, then delete, so the group is not blocked (docs/12 §3.3). */
            DEAD_LETTER
        }

        static Disposition delete() {
            return new Disposition(Action.DELETE, Duration.ZERO, null);
        }

        static Disposition retry(Duration delay, ErrorCode code) {
            return new Disposition(Action.RETRY, delay, code);
        }

        static Disposition deadLetter(ErrorCode code) {
            return new Disposition(Action.DEAD_LETTER, Duration.ZERO, code);
        }
    }

    private static final Logger log = LoggerFactory.getLogger(ErpCommandHandler.class);
    private final CommandEnvelopeParser parser;
    private final ErpClient erp;
    private final OutcomeClassifier classifier;
    private final CommandOutcomeDispatcher dispatcher;
    private final MessageFailureRecorder failures;
    private final List<Duration> retryDelays;
    private final MeterRegistry meters;

    public ErpCommandHandler(CommandEnvelopeParser parser, ErpClient erp, OutcomeClassifier classifier,
                             CommandOutcomeDispatcher dispatcher, MessageFailureRecorder failures,
                             List<Duration> retryDelays, MeterRegistry meters) {
        if (retryDelays.isEmpty()) {
            throw new IllegalArgumentException("retryDelays must not be empty");
        }
        this.parser = parser;
        this.erp = erp;
        this.classifier = classifier;
        this.dispatcher = dispatcher;
        this.failures = failures;
        this.retryDelays = List.copyOf(retryDelays);
        this.meters = meters;
    }

    /**
     * @param body         SQS message body
     * @param receiveCount {@code ApproximateReceiveCount} (1 on first delivery)
     * @param transportId  the SQS message ID, used as the failure reference when the body cannot be parsed
     */
    public Disposition handle(String body, int receiveCount, String transportId) {
        ErpCommand command;
        ErpCall call;
        try {
            command = parser.parse(body);
            call = parser.call(command);
        } catch (PoisonCommandException e) {
            record("sqs:" + transportId, receiveCount, ErrorCode.DESERIALIZATION_FAILED, e.getMessage(), e, null);
            count("unknown", "poison");
            return Disposition.deadLetter(ErrorCode.DESERIALIZATION_FAILED);
        }
        if (!dispatcher.hasListener(command.type())) {
            // a wiring error: do not touch the ERP when nobody can take the outcome
            record(command.commandId().toString(), receiveCount, ErrorCode.INTERNAL,
                    "No CommandOutcomeListener handles " + command.type(), null, command.correlationId());
            return Disposition.retry(delay(receiveCount), ErrorCode.INTERNAL);
        }

        CommandOutcome outcome;
        Timer.Sample sample = Timer.start(meters);
        try {
            ErpResponse response = erp.send(call, command.commandId(), command.correlationId());
            recordRetried(command, receiveCount, response.retried());
            outcome = classifier.classify(command, response, receiveCount);
        } catch (ErpUnavailableException e) {
            recordRetried(command, receiveCount, e.retried());
            outcome = classifier.unavailable(command, e, receiveCount);
        }
        sample.stop(meters.timer("syncbridge.erp.latency", "operation", call.operation()));
        count(call.operation(), outcome.status().name());

        if (outcome.status() == Status.FAILED_RETRYABLE || outcome.status() == Status.FAILED_PERMANENT) {
            record(command.commandId().toString(), receiveCount, outcome.code(), outcome.detail(), null,
                    command.correlationId());
        }
        try {
            dispatcher.dispatch(outcome);
        } catch (CannotAcquireLockException e) {
            return afterDispatchFailure(command, receiveCount, ErrorCode.DB_LOCK_TIMEOUT, e);
        } catch (ConcurrencyFailureException e) {
            return afterDispatchFailure(command, receiveCount, ErrorCode.DB_SERIALIZATION, e);
        } catch (TransientDataAccessException e) {
            return afterDispatchFailure(command, receiveCount, ErrorCode.DB_UNAVAILABLE, e);
        } catch (RuntimeException e) {
            log.error("outcome of command {} could not be recorded", command.commandId(), e);
            return afterDispatchFailure(command, receiveCount, ErrorCode.INTERNAL, e);
        }
        return switch (outcome.status()) {
            case SUCCEEDED, BUSINESS_REJECTED -> Disposition.delete();
            case FAILED_PERMANENT -> Disposition.deadLetter(java.util.Objects.requireNonNull(outcome.code()));
            case FAILED_RETRYABLE -> Disposition.retry(delay(receiveCount),
                    java.util.Objects.requireNonNull(outcome.code()));
        };
    }

    /** SQS visibility back-off by delivery: 30 s, 2 min, 10 min, 30 min, then 30 min (docs/12 §3.3). */
    Duration delay(int receiveCount) {
        return retryDelays.get(Math.min(Math.max(receiveCount, 1) - 1, retryDelays.size() - 1));
    }

    private Disposition afterDispatchFailure(ErpCommand c, int receiveCount, ErrorCode code, RuntimeException e) {
        record(c.commandId().toString(), receiveCount, code, e.getMessage(), e, c.correlationId());
        return Disposition.retry(delay(receiveCount), code);
    }

    /** In-call retries (docs/12 §3.3) go on the command's failure timeline too, so an operator sees them (FC-33). */
    private void recordRetried(ErpCommand c, int receiveCount, List<Retried> retried) {
        for (int i = 0; i < retried.size(); i++) {
            Retried r = retried.get(i);
            ErrorCode code = r.reason() == ErpUnavailableException.Reason.TIMEOUT ? ErrorCode.ERP_TIMEOUT
                    : r.status() == 429 ? ErrorCode.ERP_429 : ErrorCode.ERP_5XX;
            record(c.commandId().toString(), receiveCount, code, "retried in call (" + (i + 1) + "): " + r.detail(),
                    null, c.correlationId());
        }
    }

    private void record(String ref, int attempt, @Nullable ErrorCode code, @Nullable String message,
                        @Nullable Throwable e, @Nullable UUID correlationId) {
        try {
            failures.record(FailureKind.ERP_COMMAND, ref, attempt, code == null ? ErrorCode.INTERNAL : code, message,
                    e == null ? null : e.getClass().getName(), correlationId);
        } catch (RuntimeException recordFailure) {
            log.warn("could not record ERP command failure for {}: {}", ref, recordFailure.toString());
        }
    }

    private void count(String operation, String outcome) {
        meters.counter("syncbridge.erp.calls", "operation", operation, "outcome", outcome).increment();
    }
}
