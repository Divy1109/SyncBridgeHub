package dev.syncbridge.salesforce.domain;

import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The org's daily API usage as reported in {@code Sforce-Limit-Info: api-usage=used/max} (ENT-09 observed_*). */
public record ApiUsage(int used, int max) {

    private static final Pattern HEADER = Pattern.compile("api-usage=(\\d+)/(\\d+)");

    public static Optional<ApiUsage> parse(String header) {
        Matcher m = HEADER.matcher(header);
        if (!m.find()) {
            return Optional.empty();
        }
        try {
            return Optional.of(new ApiUsage(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2))));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    /** Fraction of the daily allocation used, 0 when the maximum is unknown. */
    public double ratio() {
        return max <= 0 ? 0 : (double) used / max;
    }
}
