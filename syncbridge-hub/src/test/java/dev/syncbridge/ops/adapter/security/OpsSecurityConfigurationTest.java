package dev.syncbridge.ops.adapter.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.syncbridge.fixtures.OpsTokens;
import dev.syncbridge.ops.adapter.config.OpsApiProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;

/** docs/14 §3 and §10 "unsafe profile in AWS": local-auth starts only in the local environment. */
class OpsSecurityConfigurationTest {

    @Test
    void localAuthIsRefusedOutsideLocal() {
        assertThatThrownBy(() -> OpsSecurityConfiguration.refuseUnsafeProfile(true, "demo"))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("local-auth");
        assertThatCode(() -> OpsSecurityConfiguration.refuseUnsafeProfile(true, "local")).doesNotThrowAnyException();
        assertThatCode(() -> OpsSecurityConfiguration.refuseUnsafeProfile(false, "demo")).doesNotThrowAnyException();
    }

    // FC-39: the first rollout runs before the org's certificate exists; SSM then holds the Terraform placeholder
    @Test
    void theSsmPlaceholderCountsAsNotSetSoTheHubStartsAndRefusesEveryToken() {
        String ph = OpsApiProperties.SSM_PLACEHOLDER;
        OpsApiProperties p = properties(ph, ph, ph);

        assertThat(p.expectedIssuer()).isEmpty();
        assertThat(p.signingCertPem()).isEmpty();
        assertThat(p.signingCertPemNext()).isEmpty();
        JwtDecoder decoder = new OpsSecurityConfiguration().opsJwtDecoder(p, new MockEnvironment(), CLOCK);
        assertThatThrownBy(() -> decoder.decode("eyJhbGciOiJSUzI1NiJ9.e30.c2ln")).isInstanceOf(JwtException.class);
    }

    // FC-39: only the placeholder is forgiven; a value that is meant to be a certificate and is not still stops startup
    @Test
    void anyOtherValueThatIsNotAPemStillStopsStartup() {
        OpsApiProperties p = properties("00DJ0000000NwTrMAK", "-----BEGIN CERTIFICATE-----\nnot base64\n"
                + "-----END CERTIFICATE-----", "");

        assertThatThrownBy(() -> new OpsSecurityConfiguration().opsJwtDecoder(p, new MockEnvironment(), CLOCK))
                .isInstanceOf(RuntimeException.class);
    }

    // ADR-0022, C06 §2: the console issuer runs in a local window or beside the AWS demo hub, and nowhere else
    @Test
    void consoleIssuerStartsOnlyInALocalWindowOrTheDemo() {
        OpsApiProperties p = properties("00DJ0000000NwTrMAK", "", "");
        for (String environment : new String[] {"local", "demo"}) {
            assertThatCode(() -> new OpsSecurityConfiguration().opsJwtDecoder(p, console(environment), CLOCK))
                    .as(environment).doesNotThrowAnyException();
        }
        assertThatThrownBy(() -> new OpsSecurityConfiguration().opsJwtDecoder(p, console("production"), CLOCK))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("Console");
    }

    // FC-39: before the owner puts the console key in SSM, the placeholder leaves the console issuer off; the hub starts
    @Test
    void aPlaceholderConsoleKeyLeavesTheConsoleIssuerOff() {
        OpsApiProperties p = properties("00DJ0000000NwTrMAK", "", "");
        MockEnvironment env = new MockEnvironment().withProperty("syncbridge.environment", "demo")
                .withProperty("syncbridge.ops-api.console-issuer.public-key-pem", OpsApiProperties.SSM_PLACEHOLDER);
        JwtDecoder decoder = new OpsSecurityConfiguration().opsJwtDecoder(p, env, CLOCK);
        assertThatThrownBy(() -> decoder.decode("eyJhbGciOiJSUzI1NiJ9.e30.c2ln")).isInstanceOf(JwtException.class);
    }

    private static MockEnvironment console(String environment) {
        return new MockEnvironment().withProperty("syncbridge.environment", environment)
                .withProperty("syncbridge.ops-api.console-issuer.public-key-pem", OpsTokens.publicPem(OpsTokens.STRANGER));
    }

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-17T00:00:00Z"), ZoneOffset.UTC);

    private static OpsApiProperties properties(String issuer, String cert, String next) {
        return new OpsApiProperties(issuer, "syncbridge-ops-api", cert, next, "", Duration.ofSeconds(30),
                Duration.ofMinutes(5), 60, 20, 65536, Duration.ofSeconds(5));
    }
}
