package dev.syncbridge.platform;

import static org.assertj.core.api.Assertions.assertThat;

import dev.syncbridge.platform.domain.PiiMaskingPolicy;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** docs/11 §2.6: one masking policy for viewers and logs. */
class PiiMaskingPolicyTest {

    @Test
    void addressLinesKeepTheLastTwoCharactersAndPostalCodesVanish() {
        @SuppressWarnings("unchecked")
        Map<String, Object> masked = (Map<String, Object>) PiiMaskingPolicy.maskTree(Map.of(
                "id", "001J00000000001AAA",
                "shippingAddress", Map.of("street", "14 Harbour Road", "city", "Pune", "postalCode", "411001",
                        "country", "IN"),
                "email", "someone@example.invalid",
                "lines", List.of(Map.of("sku", "SKU-PUMP-100", "quantity", 10))));
        assertThat(masked).doesNotContainKey("email");
        assertThat(masked.get("id")).isEqualTo("001J00000000001AAA");
        @SuppressWarnings("unchecked")
        Map<String, Object> address = (Map<String, Object>) masked.get("shippingAddress");
        assertThat(address).containsEntry("street", "••• ad").containsEntry("city", "••• ne")
                .containsEntry("postalCode", "•••").containsEntry("country", "IN");
        assertThat(masked.get("lines")).isEqualTo(List.of(Map.of("sku", "SKU-PUMP-100", "quantity", 10)));
    }

    @Test
    void freeTextLosesEmailsAndPhoneNumbersButKeepsIdsAndAmounts() { // NFR-11, ENT-13 error_message
        String masked = PiiMaskingPolicy.maskFreeText(
                "rejected for buyer@northwind.example (call +91 20 5555 0100): SKU-PUMP-100 qty 10 amount 13220000 at 2026-12-12T09:41:04Z");

        assertThat(masked).doesNotContain("buyer@").doesNotContain("5555")
                .contains("SKU-PUMP-100").contains("qty 10").contains("13220000").contains("2026-12-12T09:41:04Z");
    }
}
