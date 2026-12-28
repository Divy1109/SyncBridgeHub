package dev.syncbridge.salesforce.adapter.governor;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** ALR-20 (docs/16 §3.1): event delivery use from {@code /limits}; NaN (not exported) when the org omits it. */
class GovernorRefresherTest {

    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    void deliveriesUsedPercentIsUsedOverMax() {
        assertThat(GovernorRefresher.usedPercent(json.readTree("{\"Max\":10000,\"Remaining\":2500}")))
                .isEqualTo(75.0);
    }

    @Test
    void missingOrZeroLimitIsNotANumber() {
        assertThat(GovernorRefresher.usedPercent(json.readTree("{}"))).isNaN();
        assertThat(GovernorRefresher.usedPercent(json.readTree("{\"Max\":0,\"Remaining\":0}"))).isNaN();
    }
}
