package dev.syncbridge.mockerp;

import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** Mock ERP settings. {@code apiKey} is required (from SSM in AWS, `.env` locally). */
@Validated
@ConfigurationProperties("mockerp")
public record MockErpProperties(@NotBlank String apiKey, Chaos chaos, Events events) {

    public record Chaos(long holdMs) {
    }

    public record Events(String queue, boolean publishEnabled, long pollMs) {
    }
}
