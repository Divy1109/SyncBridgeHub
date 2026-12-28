package dev.syncbridge.sync.domain;

import dev.syncbridge.platform.domain.ErrorCode;
import dev.syncbridge.platform.domain.Money;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Currency;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * The order to create in the ERP, built only through {@link Builder}, which enforces BR-02 (lines, mapped products,
 * whole quantities ≥ 1) and BR-03 (integer minor units, totals that add up, no overflow). An instance is always valid.
 */
public record CanonicalOrder(String externalRef, CanonicalCustomer customer, Money total, List<CanonicalOrderLine> lines,
                             UUID correlationId, @Nullable Instant submittedAt, int schemaVersion) {

    public CanonicalOrder {
        lines = List.copyOf(lines);
    }

    public Currency currency() {
        return total.currency();
    }

    public static Builder builder() {
        return new Builder();
    }

    /** Collects every violation, then fails once with all of them (operators see the whole list). */
    public static final class Builder {

        /** Raw line as received; values are checked in {@link #build()}. */
        private record RawLine(@Nullable Integer lineNo, @Nullable String sku, @Nullable String productId,
                               @Nullable Long quantity, @Nullable Long unitPriceMinor) {
        }

        private @Nullable String externalRef;
        private @Nullable String sfAccountId;
        private @Nullable String customerName;
        private CanonicalAddress shippingAddress = CanonicalAddress.empty();
        private @Nullable String currencyCode;
        private @Nullable Long declaredAmountMinor;
        private @Nullable UUID correlationId;
        private @Nullable Instant submittedAt;
        private int schemaVersion = 1;
        private final List<RawLine> lines = new ArrayList<>();

        private Builder() {
        }

        public Builder externalRef(@Nullable String opportunityId) {
            this.externalRef = opportunityId;
            return this;
        }

        public Builder customer(@Nullable String sfAccountId, @Nullable String name, CanonicalAddress address) {
            this.sfAccountId = sfAccountId;
            this.customerName = name;
            this.shippingAddress = address;
            return this;
        }

        public Builder currency(@Nullable String isoCode) {
            this.currencyCode = isoCode;
            return this;
        }

        /** The amount Salesforce reported; must equal the sum of the lines (docs/12 §4.4). */
        public Builder declaredAmountMinor(@Nullable Long amountMinor) {
            this.declaredAmountMinor = amountMinor;
            return this;
        }

        public Builder correlationId(UUID correlationId) {
            this.correlationId = correlationId;
            return this;
        }

        public Builder submittedAt(@Nullable Instant submittedAt) {
            this.submittedAt = submittedAt;
            return this;
        }

        public Builder schemaVersion(int schemaVersion) {
            this.schemaVersion = schemaVersion;
            return this;
        }

        public Builder line(@Nullable Integer lineNo, @Nullable String sku, @Nullable String productId,
                            @Nullable Long quantity, @Nullable Long unitPriceMinor) {
            lines.add(new RawLine(lineNo, sku, productId, quantity, unitPriceMinor));
            return this;
        }

        public CanonicalOrder build() {
            List<Violation> v = new ArrayList<>();
            require(externalRef, "externalRef", v);
            require(sfAccountId, "customer.sfAccountId", v);
            require(customerName, "customer.name", v);
            if (correlationId == null) {
                v.add(new Violation(ErrorCode.VALIDATION_FAILED, "correlationId", "missing"));
            }
            if (!shippingAddress.countryIsAlpha2()) {
                v.add(new Violation(ErrorCode.VALIDATION_FAILED, "customer.shippingAddress.country",
                        "not an ISO 3166-1 alpha-2 code: " + shippingAddress.country()));
            }
            Currency currency = currency(v);
            if (lines.isEmpty()) {
                v.add(new Violation(ErrorCode.VALIDATION_FAILED, "lines", "an order needs at least one line (BR-02)"));
            }
            List<CanonicalOrderLine> built = new ArrayList<>();
            Set<Integer> lineNumbers = new HashSet<>();
            long sum = 0;
            boolean sumValid = true;
            for (int i = 0; i < lines.size(); i++) {
                RawLine r = lines.get(i);
                String at = "lines[" + i + "]";
                int lineNo = r.lineNo() == null ? i + 1 : r.lineNo();
                if (!lineNumbers.add(lineNo)) {
                    v.add(new Violation(ErrorCode.VALIDATION_FAILED, at + ".lineNo", "duplicate line number " + lineNo));
                }
                if (r.productId() == null || r.productId().isBlank()) {
                    v.add(new Violation(ErrorCode.MAPPING_MISSING, at + ".productId",
                            "product " + r.sku() + " has no ERP product ID (BR-02)"));
                }
                if (r.sku() == null || r.sku().isBlank()) {
                    v.add(new Violation(ErrorCode.VALIDATION_FAILED, at + ".sku", "missing"));
                }
                if (r.quantity() == null || r.quantity() < 1 || r.quantity() > Integer.MAX_VALUE) {
                    v.add(new Violation(ErrorCode.VALIDATION_FAILED, at + ".quantity",
                            "must be a whole number ≥ 1 (BR-02), got " + r.quantity()));
                    sumValid = false;
                    continue;
                }
                if (r.unitPriceMinor() == null || r.unitPriceMinor() < 0) {
                    v.add(new Violation(ErrorCode.VALIDATION_FAILED, at + ".unitPriceMinor",
                            "must be ≥ 0 minor units (BR-03), got " + r.unitPriceMinor()));
                    sumValid = false;
                    continue;
                }
                long lineTotal;
                try {
                    lineTotal = Math.multiplyExact(r.quantity(), r.unitPriceMinor());
                    sum = Math.addExact(sum, lineTotal);
                } catch (ArithmeticException overflow) {
                    v.add(new Violation(ErrorCode.VALIDATION_FAILED, at, "amount overflows 64-bit minor units"));
                    sumValid = false;
                    continue;
                }
                built.add(new CanonicalOrderLine(lineNo, nz(r.sku()), nz(r.productId()), r.quantity().intValue(),
                        r.unitPriceMinor(), lineTotal));
            }
            if (sumValid && declaredAmountMinor != null && declaredAmountMinor != sum) {
                v.add(new Violation(ErrorCode.VALIDATION_FAILED, "amountMinor", "declared " + declaredAmountMinor
                        + " ≠ Σ quantity × unitPriceMinor = " + sum + " (discounts are not supported in v1)"));
            }
            if (!v.isEmpty()) {
                // MAPPING_MISSING first if present: it names the fix (map the product) most precisely
                v.sort((a, b) -> Boolean.compare(b.code() == ErrorCode.MAPPING_MISSING, a.code() == ErrorCode.MAPPING_MISSING));
                throw new ValidationException(v);
            }
            return new CanonicalOrder(nz(externalRef),
                    new CanonicalCustomer(nz(sfAccountId), nz(customerName), shippingAddress),
                    new Money(sum, currency), built, correlationId, submittedAt, schemaVersion);
        }

        private @Nullable Currency currency(List<Violation> v) {
            if (currencyCode == null || currencyCode.isBlank()) {
                v.add(new Violation(ErrorCode.VALIDATION_FAILED, "currency", "missing (BR-03)"));
                return null;
            }
            try {
                return Currency.getInstance(currencyCode);
            } catch (IllegalArgumentException e) {
                v.add(new Violation(ErrorCode.VALIDATION_FAILED, "currency", "not ISO 4217: " + currencyCode));
                return null;
            }
        }

        private static void require(@Nullable String value, String field, List<Violation> v) {
            if (value == null || value.isBlank()) {
                v.add(new Violation(ErrorCode.VALIDATION_FAILED, field, "missing"));
            }
        }

        private static String nz(@Nullable String s) {
            return s == null ? "" : s;
        }
    }
}
