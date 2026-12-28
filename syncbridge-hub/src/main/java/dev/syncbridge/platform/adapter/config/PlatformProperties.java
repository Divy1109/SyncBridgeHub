package dev.syncbridge.platform.adapter.config;

import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Typed platform settings (docs/19 §4.2).
 *
 * @param environment {@code local} or {@code demo}; {@code local-auth} is refused unless this is {@code local}
 */
@Validated
@ConfigurationProperties("syncbridge")
public record PlatformProperties(@NotBlank String environment) {

    public PlatformProperties {
        if (environment == null || environment.isBlank()) {
            environment = "local";
        }
    }
}
