package dev.syncbridge.messaging.application;

import dev.syncbridge.messaging.api.FailureKind;
import dev.syncbridge.messaging.api.MessageFailureRecorder;
import dev.syncbridge.messaging.port.MessageFailureRepository;
import dev.syncbridge.platform.domain.ErrorClass;
import dev.syncbridge.platform.domain.ErrorCode;
import dev.syncbridge.platform.domain.PiiMaskingPolicy;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** TX-08 (docs/10 §9). A failure to record is logged at ERROR and never hides the original failure (CMP-11). */
@Service
public class DefaultMessageFailureRecorder implements MessageFailureRecorder {

    private static final Logger log = LoggerFactory.getLogger(DefaultMessageFailureRecorder.class);
    static final int MAX_MESSAGE = 2000;
    private final MessageFailureRepository failures;

    public DefaultMessageFailureRecorder(MessageFailureRepository failures) {
        this.failures = failures;
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void record(FailureKind kind, String sourceRef, int attempt, ErrorCode code, @Nullable String message,
                       @Nullable String exceptionType, @Nullable UUID correlationId) {
        try {
            failures.insert(kind.name(), sourceRef, attempt, storedClass(code.errorClass()).name(), code.name(),
                    mask(message), exceptionType, correlationId);
        } catch (RuntimeException e) {
            log.error("could not record failure {} of {} {} (correlation {})", code, kind, sourceRef, correlationId, e);
            throw e;
        }
    }

    /** ENT-13 stores three classes: conflicts and unknown failures are retried, business rejections are final. */
    static ErrorClass storedClass(ErrorClass c) {
        return switch (c) {
            case RETRYABLE, CONFLICT, UNKNOWN -> ErrorClass.RETRYABLE;
            case PERMANENT, BUSINESS_REJECTED -> ErrorClass.PERMANENT;
            case POISON -> ErrorClass.POISON;
        };
    }

    static @Nullable String mask(@Nullable String message) {
        if (message == null) {
            return null;
        }
        String masked = PiiMaskingPolicy.maskFreeText(message);
        return masked.length() <= MAX_MESSAGE ? masked : masked.substring(0, MAX_MESSAGE - 1) + "…";
    }
}
