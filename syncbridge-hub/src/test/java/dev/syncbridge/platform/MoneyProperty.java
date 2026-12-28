package dev.syncbridge.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.syncbridge.platform.domain.Money;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.IntRange;
import net.jqwik.api.constraints.LongRange;
import org.junit.jupiter.api.Test;

/** BR-03: money is exact integer arithmetic in minor units; overflow and currency mixing fail loudly. */
class MoneyProperty {

    @Property(tries = 200)
    void lineTotalsAddUpExactly(@ForAll @LongRange(min = 0, max = 100_000_000) long unitMinor,
                                @ForAll @IntRange(min = 1, max = 10_000) int quantity) {
        Money line = Money.of(unitMinor, "INR").times(quantity);
        assertThat(line.minor()).isEqualTo(unitMinor * quantity);
        assertThat(line.plus(Money.of(0, "INR"))).isEqualTo(line);
    }

    @Test
    void workedExampleTotalsThirteenMillionTwoHundredTwentyThousandPaise() {
        Money total = Money.of(1_250_000, "INR").times(10).plus(Money.of(180_000, "INR").times(4));
        assertThat(total).isEqualTo(Money.of(13_220_000, "INR"));
    }

    @Test
    void mixingCurrenciesAndOverflowAreRejected() {
        assertThatThrownBy(() -> Money.of(1, "INR").plus(Money.of(1, "USD"))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Money.of(Long.MAX_VALUE, "INR").times(2)).isInstanceOf(ArithmeticException.class);
    }
}
