package dev.syncbridge.sync.application;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** FR-05 evidence: the integration user (15- or 18-character ID) or the hub's client tag. */
class EchoPolicyTest {

    private final EchoPolicy policy = new EchoPolicy("005J0000009SyncAAA");

    @Test
    void integrationUserMatchesInFifteenAndEighteenCharacterForms() {
        assertThat(policy.isCandidate("005J0000009Sync", null)).isTrue();
        assertThat(policy.isCandidate("005J0000009SyncAAA", "client=SalesforceUI")).isTrue();
        assertThat(policy.isCandidate("005j0000009syncAAA", null)).as("IDs are case-sensitive").isFalse();
    }

    @Test
    void clientTagIsEvidenceAndOtherOriginsAreNot() {
        assertThat(policy.isCandidate("005J0000004AbCdIAK", "com/salesforce/api/rest/66.0;client=SyncBridge")).isTrue();
        assertThat(policy.isCandidate("005J0000004AbCdIAK", "com/salesforce/api/soap/66.0;client=SalesforceUI"))
                .isFalse();
        assertThat(new EchoPolicy(null).isCandidate("005J0000009SyncAAA", null)).isFalse();
    }
}
