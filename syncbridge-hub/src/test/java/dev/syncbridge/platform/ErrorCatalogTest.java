package dev.syncbridge.platform;

import static org.assertj.core.api.Assertions.assertThat;

import dev.syncbridge.platform.domain.ErrorClass;
import dev.syncbridge.platform.domain.ErrorCode;
import java.util.Arrays;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** docs/13 §3.2: each code maps to exactly one class, and the stored class fits the ENT-13 CHECK. */
class ErrorCatalogTest {

    @Test
    void everyCodeHasOneClassAndAStorableClass() {
        Set<String> stored = Set.of("RETRYABLE", "PERMANENT", "POISON");
        for (ErrorCode code : ErrorCode.values()) {
            assertThat(code.errorClass()).as(code.name()).isNotNull();
            assertThat(stored).contains(code.errorClass().storedClass());
        }
    }

    @Test
    void catalogueMatchesTheDocumentedCodes() {
        assertThat(Arrays.stream(ErrorCode.values()).map(Enum::name)).containsExactlyInAnyOrder(
                "SF_TIMEOUT", "SF_5XX", "SF_LIMIT_EXCEEDED", "SF_AUTH", "SF_AUTH_CONFIG", "SF_LOCK", "SF_VALIDATION", "SF_NOT_FOUND",
                "SF_REPLAY_INVALID", "ERP_TIMEOUT", "ERP_5XX", "ERP_429", "ERP_CIRCUIT_OPEN", "ERP_OUT_OF_STOCK",
                "ERP_INVALID_STATE", "ERP_VERSION_MISMATCH", "ERP_ORDER_MISMATCH", "ERP_VALIDATION", "ERP_NOT_FOUND",
                "DB_LOCK_TIMEOUT", "DB_SERIALIZATION", "DB_UNAVAILABLE", "VALIDATION_FAILED", "MAPPING_MISSING",
                "UNKNOWN_SCHEMA_VERSION", "DESERIALIZATION_FAILED", "PAYLOAD_TOO_LARGE", "OPTIMISTIC_CONFLICT",
                "NOT_FOUND", "INVALID_STATE", "GOVERNOR_NO_TOKEN", "RECON_TIME_LIMIT", "INTERNAL");
    }

    @Test
    void outOfStockIsABusinessAnswerNotARetry() {
        assertThat(ErrorCode.ERP_OUT_OF_STOCK.errorClass()).isEqualTo(ErrorClass.BUSINESS_REJECTED);
        assertThat(ErrorCode.ERP_OUT_OF_STOCK.errorClass().retryable()).isFalse();
        assertThat(ErrorCode.INTERNAL.errorClass().retryable()).isTrue();
        assertThat(ErrorCode.DESERIALIZATION_FAILED.errorClass()).isEqualTo(ErrorClass.POISON);
    }
}
