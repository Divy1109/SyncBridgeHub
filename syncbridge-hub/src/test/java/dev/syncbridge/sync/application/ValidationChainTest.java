package dev.syncbridge.sync.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.syncbridge.platform.domain.ErrorCode;
import dev.syncbridge.sync.domain.CanonicalOrder;
import dev.syncbridge.sync.domain.CustomerChange;
import dev.syncbridge.sync.domain.InboundEvent;
import dev.syncbridge.sync.domain.OpportunityChange;
import dev.syncbridge.sync.domain.ValidationException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** docs/12 §5: envelope → schema version → transformer and canonical builder, against the synthetic recordings. */
class ValidationChainTest {

    private static final UUID CORR = UUID.fromString("0193b7e2-5a10-7c3e-9d41-6f2a8b1c0e01");
    private final JsonMapper json = JsonMapper.builder().build();
    private final ValidationChain chain = new ValidationChain(new TransformerRegistry(List.of(
            new OrderSubmittedTransformer(json), new AccountCdcTransformer(json), new OpportunityCdcTransformer(json))),
            json);

    private String recordedPayload(String file, int line) throws IOException {
        try (InputStream in = getClass().getResourceAsStream("/recorded/events/" + file)) {
            String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            return json.readTree(text.lines().toList().get(line)).get("payload").toString();
        }
    }

    private static InboundEvent orderEvent(String payload) {
        return new InboundEvent("SF_PLATFORM_EVENT", "opportunity", "006J000000NwTrAIAV", "ORDER_SUBMITTED", payload,
                CORR, null, "005J0000004AbCdIAK", null, List.of());
    }

    @Test
    void recordedOrderSubmittedBecomesTheWorkedExampleOrder() throws IOException { // TS-001 input, FR-06
        CanonicalOrder order = (CanonicalOrder) chain.transform(orderEvent(recordedPayload("order-submitted.jsonl", 0)));

        assertThat(order.externalRef()).isEqualTo("006J000000NwTrAIAV");
        assertThat(order.customer().sfAccountId()).isEqualTo("001J000000NwTrAIAQ");
        assertThat(order.total().minor()).isEqualTo(13_220_000L);
        assertThat(order.lines()).hasSize(2);
        assertThat(order.correlationId()).isEqualTo(CORR);
        assertThat(order.submittedAt()).hasToString("2026-12-12T09:41:04.812Z");
    }

    @Test
    void snapshotWithUnmappedProductFailsAsMappingMissing() throws IOException { // TS-002 input, BR-02
        String payload = recordedPayload("order-submitted.jsonl", 0).replace("\\\"erpProductId\\\":\\\"P-000102\\\"",
                "\\\"erpProductId\\\":null");

        assertThatThrownBy(() -> chain.transform(orderEvent(payload)))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.MAPPING_MISSING));
    }

    @Test
    void unknownSchemaVersionIsPermanent() throws IOException { // docs/12 §5 link 2
        String payload = recordedPayload("order-submitted.jsonl", 0).replace("\"Schema_Version__c\":1.0",
                "\"Schema_Version__c\":2.0");

        assertThatThrownBy(() -> chain.transform(orderEvent(payload)))
                .isInstanceOfSatisfying(ValidationException.class, e -> {
                    assertThat(e.code()).isEqualTo(ErrorCode.UNKNOWN_SCHEMA_VERSION);
                    assertThat(e.code().errorClass().name()).isEqualTo("PERMANENT");
                });
    }

    @Test
    void envelopeRejectsOversizedAndNonJsonPayloads() { // docs/12 §5 link 1
        assertThatThrownBy(() -> chain.transform(orderEvent("{\"x\":\"" + "a".repeat(130 * 1024) + "\"}")))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.PAYLOAD_TOO_LARGE));
        assertThatThrownBy(() -> chain.transform(orderEvent("not json")))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.DESERIALIZATION_FAILED));
        assertThatThrownBy(() -> chain.transform(orderEvent("[1,2]")))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.VALIDATION_FAILED));
    }

    @Test
    void accountUpdateSetsOnlyTheChangedGroups() throws IOException { // docs/12 §2.4, FR-08
        String payload = recordedPayload("account-changes.jsonl", 1);
        List<String> changed = json.readTree(payload).path("ChangeEventHeader").path("changedFields").valueStream()
                .map(n -> n.asString()).toList();
        CustomerChange change = (CustomerChange) chain.transform(new InboundEvent("SF_CDC", "account",
                "001J000000NwTrAIAQ", "UPDATE", payload, CORR, null, "005J0000004AbCdIAK", null, changed));

        assertThat(change.sfAccountId()).isEqualTo("001J000000NwTrAIAQ");
        assertThat(change.changedGroups()).isNotEmpty()
                .allMatch(g -> g.equals(CustomerChange.GROUP_NAME) || g.equals(CustomerChange.GROUP_SHIPPING_ADDRESS));
        if (change.changedGroups().contains(CustomerChange.GROUP_SHIPPING_ADDRESS)) {
            assertThat(change.shippingAddress().countryIsAlpha2()).isTrue();
        }
    }

    @Test
    void opportunityChangeCarriesStageAndChangedFields() throws IOException { // input to BR-05/BR-06
        String payload = recordedPayload("opportunity-changes.jsonl", 0);
        List<String> changed = json.readTree(payload).path("ChangeEventHeader").path("changedFields").valueStream()
                .map(n -> n.asString()).toList();
        OpportunityChange change = (OpportunityChange) chain.transform(new InboundEvent("SF_CDC", "opportunity",
                "006J000000NwTrAIAV", "UPDATE", payload, CORR, null, null, null, changed));

        assertThat(change.changedFields()).containsExactlyInAnyOrderElementsOf(changed);
    }

    @Test
    void registryRefusesTwoTransformersForOneKey() {
        assertThatThrownBy(() -> new TransformerRegistry(List.of(new OrderSubmittedTransformer(json),
                new OrderSubmittedTransformer(json)))).isInstanceOf(IllegalStateException.class);
    }
}
