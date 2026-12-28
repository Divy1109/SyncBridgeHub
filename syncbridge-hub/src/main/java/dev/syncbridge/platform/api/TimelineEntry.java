package dev.syncbridge.platform.api;

import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * One entry of a trace (API-33) or record timeline (API-36): when, which system it concerns ({@code SALESFORCE},
 * {@code HUB}, {@code ERP}), what kind of step, a reference {@code <table>:<id>}, a sentence and a status.
 */
public record TimelineEntry(Instant at, String system, String kind, String ref, String summary, String status,
                            @Nullable String correlationId) {
}
