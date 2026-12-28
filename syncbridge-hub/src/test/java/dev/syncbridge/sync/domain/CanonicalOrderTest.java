package dev.syncbridge.sync.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.syncbridge.platform.domain.ErrorCode;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** BR-02 and BR-03 enforced by the only way to build a {@link CanonicalOrder}. */
class CanonicalOrderTest {

    private static final UUID CORR = UUID.fromString("0193b7e2-5a10-7c3e-9d41-6f2a8b1c0e01");

    private static CanonicalOrder.Builder workedExample() {
        return CanonicalOrder.builder()
                .externalRef("006J000000NwTrAIAV")
                .customer("001J000000NwTrAIAQ", "Northwind Traders",
                        new CanonicalAddress(" 14 Harbour Road ", "Pune", "MH", "411001", "in"))
                .currency("INR")
                .declaredAmountMinor(13_220_000L)
                .correlationId(CORR)
                .line(1, "SKU-PUMP-100", "P-000101", 10L, 1_250_000L)
                .line(2, "SKU-VALVE-020", "P-000102", 4L, 180_000L);
    }

    @Test
    void workedExampleTotalsThirteenMillionTwoHundredTwentyThousandPaise() { // TS-001 input, BR-03
        CanonicalOrder order = workedExample().build();

        assertThat(order.total().minor()).isEqualTo(13_220_000L);
        assertThat(order.currency().getCurrencyCode()).isEqualTo("INR");
        assertThat(order.lines()).extracting(CanonicalOrderLine::lineTotalMinor).containsExactly(12_500_000L, 720_000L);
        assertThat(order.customer().shippingAddress().street()).isEqualTo("14 Harbour Road");
        assertThat(order.customer().shippingAddress().country()).isEqualTo("IN");
    }

    @Test
    void lineWithoutErpProductIdIsMappingMissing() { // TS-002 input, BR-02
        assertThatThrownBy(() -> workedExample().line(3, "SKU-NEW-001", null, 1L, 100L).build())
                .isInstanceOfSatisfying(ValidationException.class, e -> {
                    assertThat(e.code()).isEqualTo(ErrorCode.MAPPING_MISSING);
                    assertThat(e.violations()).extracting(Violation::field).contains("lines[2].productId");
                });
    }

    @Test
    void orderWithoutLinesIsRejected() { // BR-02
        assertThatThrownBy(() -> CanonicalOrder.builder().externalRef("006J000000NwTrAIAV")
                .customer("001J000000NwTrAIAQ", "Northwind Traders", CanonicalAddress.empty()).currency("INR")
                .correlationId(CORR).build())
                .isInstanceOfSatisfying(ValidationException.class, e -> {
                    assertThat(e.code()).isEqualTo(ErrorCode.VALIDATION_FAILED);
                    assertThat(e.violations()).extracting(Violation::field).containsExactly("lines");
                });
    }

    @Test
    void zeroNegativeOrMissingQuantityIsRejectedAndEveryViolationIsReported() { // BR-02
        assertThatThrownBy(() -> workedExample().declaredAmountMinor(null)
                .line(3, "SKU-A", "P-1", 0L, 1L).line(4, "SKU-B", "P-2", -2L, 1L).line(5, "SKU-C", "P-3", null, 1L)
                .build())
                .isInstanceOfSatisfying(ValidationException.class, e -> assertThat(e.violations())
                        .extracting(Violation::field)
                        .containsExactly("lines[2].quantity", "lines[3].quantity", "lines[4].quantity"));
    }

    @Test
    void declaredAmountThatDiffersFromLineSumIsRejected() { // BR-03, docs/12 §4.4
        assertThatThrownBy(() -> workedExample().declaredAmountMinor(13_220_001L).build())
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.getMessage()).contains("13220001").contains("13220000"));
    }

    @Test
    void amountsThatOverflowSixtyFourBitsAreRejectedNotWrapped() { // BR-03
        assertThatThrownBy(() -> workedExample().declaredAmountMinor(null)
                .line(3, "SKU-BIG", "P-9", (long) Integer.MAX_VALUE, Long.MAX_VALUE / 2).build())
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.violations()).extracting(Violation::message)
                                .contains("amount overflows 64-bit minor units"));
    }

    @Test
    void unknownCurrencyAndBadCountryAreRejected() { // BR-03, docs/12 §2.4
        assertThatThrownBy(() -> workedExample().currency("XYZ1")
                .customer("001J000000NwTrAIAQ", "Northwind Traders",
                        new CanonicalAddress(null, null, null, null, "India")).build())
                .isInstanceOfSatisfying(ValidationException.class, e -> assertThat(e.violations())
                        .extracting(Violation::field)
                        .contains("currency", "customer.shippingAddress.country"));
    }

    @Test
    void duplicateLineNumbersAreRejected() {
        assertThatThrownBy(() -> workedExample().declaredAmountMinor(null).line(2, "SKU-X", "P-7", 1L, 5L).build())
                .isInstanceOfSatisfying(ValidationException.class, e -> assertThat(e.violations())
                        .extracting(Violation::field).containsExactly("lines[2].lineNo"));
    }
}
