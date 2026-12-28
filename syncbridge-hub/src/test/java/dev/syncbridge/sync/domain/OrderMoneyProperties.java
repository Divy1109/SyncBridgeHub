package dev.syncbridge.sync.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigInteger;
import java.util.List;
import java.util.UUID;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Combinators;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;

/** BR-03 money properties: integer minor units, exact totals, overflow never wraps silently. */
class OrderMoneyProperties {

    record Line(long quantity, long unitPriceMinor) {
    }

    @Provide
    Arbitrary<List<Line>> lines() {
        return Combinators.combine(Arbitraries.longs().between(1, 10_000),
                Arbitraries.longs().between(0, 10_000_000_000L)).as(Line::new).list().ofMinSize(1).ofMaxSize(30);
    }

    @Provide
    Arbitrary<List<Line>> hugeLines() {
        return Combinators.combine(Arbitraries.longs().between(1, Integer.MAX_VALUE),
                Arbitraries.longs().between(0, Long.MAX_VALUE)).as(Line::new).list().ofMinSize(1).ofMaxSize(5);
    }

    @Property(tries = 500, seed = "20261214")
    void totalIsTheExactSumOfQuantityTimesUnitPrice(@ForAll("lines") List<Line> lines) {
        CanonicalOrder order = build(lines);

        BigInteger expected = lines.stream()
                .map(l -> BigInteger.valueOf(l.quantity()).multiply(BigInteger.valueOf(l.unitPriceMinor())))
                .reduce(BigInteger.ZERO, BigInteger::add);
        assertThat(BigInteger.valueOf(order.total().minor())).isEqualTo(expected);
        assertThat(order.lines().stream().mapToLong(CanonicalOrderLine::lineTotalMinor).sum())
                .isEqualTo(order.total().minor());
    }

    @Property(tries = 500, seed = "20261214")
    void eitherTheExactTotalOrARejectionNeverAWrappedValue(@ForAll("hugeLines") List<Line> lines) {
        BigInteger exact = lines.stream()
                .map(l -> BigInteger.valueOf(l.quantity()).multiply(BigInteger.valueOf(l.unitPriceMinor())))
                .reduce(BigInteger.ZERO, BigInteger::add);
        if (exact.bitLength() < 64) {
            assertThat(build(lines).total().minor()).isEqualTo(exact.longValueExact());
        } else {
            assertThatThrownBy(() -> build(lines)).isInstanceOf(ValidationException.class);
        }
    }

    @Property(tries = 200, seed = "20261214")
    void theDeclaredAmountMustMatchToTheLastMinorUnit(@ForAll("lines") List<Line> lines) {
        long sum = build(lines).total().minor();

        assertThat(builder(lines).declaredAmountMinor(sum).build().total().minor()).isEqualTo(sum);
        assertThatThrownBy(() -> builder(lines).declaredAmountMinor(sum + 1).build())
                .isInstanceOf(ValidationException.class);
    }

    private static CanonicalOrder build(List<Line> lines) {
        return builder(lines).build();
    }

    private static CanonicalOrder.Builder builder(List<Line> lines) {
        CanonicalOrder.Builder b = CanonicalOrder.builder().externalRef("006J000000NwTrAIAV")
                .customer("001J000000NwTrAIAQ", "Northwind Traders", CanonicalAddress.empty()).currency("INR")
                .correlationId(UUID.fromString("0193b7e2-5a10-7c3e-9d41-6f2a8b1c0e01"));
        for (int i = 0; i < lines.size(); i++) {
            b.line(i + 1, "SKU-" + i, "P-" + i, lines.get(i).quantity(), lines.get(i).unitPriceMinor());
        }
        return b;
    }
}
