package dev.syncbridge.recon.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/** WF-11 small rules: the daily slot, timestamps of both sides, and money between major and minor units. */
class ReconCalculationsTest {

    private static final org.springframework.scheduling.support.CronExpression SLOT =
            org.springframework.scheduling.support.CronExpression.parse("0 0 21 * * *");

    @Test // WF-11 trigger (docs/19 syncbridge.recon.schedule): before 21:00 UTC the latest slot is yesterday's, from 21:00 on it is today's
    void latestSlotIsTheMostRecentDailyTwentyOneHundredUtc() {
        assertThat(ReconScheduler.latestSlot(Instant.parse("2026-12-12T09:41:00Z"), SLOT))
                .isEqualTo(Instant.parse("2026-12-11T21:00:00Z"));
        assertThat(ReconScheduler.latestSlot(Instant.parse("2026-12-12T21:00:00Z"), SLOT))
                .isEqualTo(Instant.parse("2026-12-12T21:00:00Z"));
    }

    @Test // docs/12 §2.4: Salesforce and ERP timestamps read to the same instant
    void bothTimestampFormatsAreRead() {
        assertThat(EntitySource.timestamp("2026-12-12T07:41:00.000+0000"))
                .isEqualTo(EntitySource.timestamp("2026-12-12T07:41:00Z"));
        assertThat(EntitySource.timestamp(null)).isNull();
    }

    @Test // docs/18 §5: money is exact; a value finer than the currency allows is kept as text so it shows as drift
    void moneyMovesBetweenMajorAndMinorUnitsExactly() {
        assertThat(EntitySource.minor("12500.00", "INR")).isEqualTo("1250000");
        assertThat(EntitySource.minor("12500", "INR")).isEqualTo("1250000");
        assertThat(EntitySource.minor("1000", "JPY")).isEqualTo("1000");
        assertThat(EntitySource.minor("0.125", "INR")).isEqualTo("0.125");
        assertThat(EntitySource.major("1275050", "INR")).isEqualByComparingTo(new BigDecimal("12750.50"));
        assertThat(EntitySource.major("1275050", "INR").toPlainString()).isEqualTo("12750.50");
    }
}
