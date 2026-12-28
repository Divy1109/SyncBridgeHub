package dev.syncbridge.ops.adapter.security;

import dev.syncbridge.ops.adapter.config.OpsApiProperties;
import dev.syncbridge.ops.domain.OpsRole;
import dev.syncbridge.ops.domain.OpsRoute;
import dev.syncbridge.ops.domain.OpsRoutes;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import java.security.interfaces.RSAPublicKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.session.DisableEncodeUrlFilter;
import tools.jackson.databind.json.JsonMapper;

/**
 * docs/14 §3–§4, ADR-0010: the ops-api under {@code /api/v1} is a stateless resource server. Every route of
 * {@link OpsRoutes} is open to its roles only and everything else is denied; liveness and readiness are open (the
 * edge exposes nothing else); every other path is denied. Profile {@code local-auth} adds the developer's test key and
 * is refused outside {@code syncbridge.environment=local}.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET) // FC-38: no web stack in a migrate run
class OpsSecurityConfiguration {

    private static final Logger LOG = LoggerFactory.getLogger(OpsSecurityConfiguration.class);

    @Bean
    ProblemResponses opsProblemResponses(JsonMapper json, MeterRegistry meters) {
        return new ProblemResponses(json, meters);
    }

    @Bean
    RateLimits opsRateLimits(Clock clock) {
        return new RateLimits(clock);
    }

    @Bean
    JwtDecoder opsJwtDecoder(OpsApiProperties p, Environment env, Clock clock) {
        boolean localAuth = env.matchesProfiles("local-auth");
        refuseUnsafeProfile(localAuth, env.getProperty("syncbridge.environment", "local"));
        List<RSAPublicKey> keys = new ArrayList<>();
        for (String pem : List.of(p.signingCertPem(), p.signingCertPemNext())) {
            if (!pem.isBlank()) {
                keys.add(PemKeys.rsaPublicKey(pem));
            }
        }
        if (localAuth && !p.localPublicKeyPem().isBlank()) {
            keys.add(PemKeys.rsaPublicKey(p.localPublicKeyPem()));
        }
        if (keys.isEmpty() || p.expectedIssuer().isBlank()) {
            LOG.warn("ops-api has no verification key or expected issuer: every /api/v1 request is refused with 401");
        }
        JwtDecoder org = new OpsJwtDecoder(keys, p.expectedIssuer(), p.audience(), p.clockSkew(), p.maxTokenAge(), clock);
        String pem = OpsApiProperties.unsetIfPlaceholder(
                env.getProperty("syncbridge.ops-api.console-issuer.public-key-pem", ""));
        if (pem.isBlank()) {
            return org;
        }
        var key = PemKeys.rsaPublicKey(pem);
        // ADR-0022: a local console window, or the console beside the AWS demo hub (the owner, 18 Dec 2026); never another
        // environment.
        String environment = env.getProperty("syncbridge.environment", "");
        if (!(environment.equals("local") || environment.equals("demo"))
                || !p.expectedIssuer().matches("00D[a-zA-Z0-9]{15}")
                || keys.contains(key) || key.getModulus().bitLength() < 2048) {
            throw new IllegalStateException(
                    "Console requires the local or demo environment, an org ID and an independent RSA key");
        }
        JwtDecoder console = consoleDecoder(key, clock, false);
        return token -> {
            try {
                return org.decode(token);
            } catch (org.springframework.security.oauth2.jwt.JwtException invalidOrgToken) {
                return console.decode(token);
            }
        };
    }

    /**
     * ALR-15 (docs/16 §6): days until the earliest configured signing certificate expires; NaN without one. The hub's
     * Salesforce certificate lives in the org and the TLS certificate is renewed by Caddy, so neither is visible here
     * (RB-09 keeps a calendar check for the first).
     */
    @Bean
    MeterBinder signingCertificateExpiry(OpsApiProperties p, Clock clock) {
        List<Instant> expiries = Stream.of(p.signingCertPem(), p.signingCertPemNext()).filter(s -> !s.isBlank())
                .map(PemKeys::notAfter).flatMap(Optional::stream).toList();
        return meters -> Gauge.builder("syncbridge.certificates.min.days.left", () -> expiries.stream()
                        .mapToDouble(t -> Duration.between(clock.instant(), t).toMinutes() / 1440.0)
                        .min().orElse(Double.NaN))
                .description("Days until the earliest ops-api signing certificate expires (ALR-15)")
                .register(meters);
    }

    /** docs/14 §3, §10: {@code local-auth} only where {@code syncbridge.environment} is {@code local}. */
    static void refuseUnsafeProfile(boolean localAuth, String environment) {
        if (localAuth && !"local".equals(environment)) {
            throw new IllegalStateException("profile local-auth is refused when syncbridge.environment is "
                    + environment + " (docs/14 §3)");
        }
    }

    private static JwtDecoder consoleDecoder(RSAPublicKey key, Clock clock, boolean service) {
        var decoder = org.springframework.security.oauth2.jwt.NimbusJwtDecoder.withPublicKey(key).build();
        String audience = service ? "syncbridge-console-governor" : "syncbridge-ops-api";
        decoder.setJwtValidator(jwt -> {
            var issued = jwt.getIssuedAt();
            var expires = jwt.getExpiresAt();
            boolean subject = service ? "console-service".equals(jwt.getSubject())
                    : jwt.getSubject() != null && OpsRole.ofSubject(jwt.getSubject()).isPresent();
            if (subject && "syncbridge-console".equals(jwt.getClaimAsString("iss"))
                    && List.of(audience).equals(jwt.getAudience()) && issued != null && expires != null
                    && !issued.isAfter(clock.instant().plusSeconds(30)) && expires.isAfter(clock.instant())
                    && expires.isAfter(issued) && !expires.isAfter(issued.plusSeconds(120))
                    && (jwt.getNotBefore() == null || !jwt.getNotBefore().isAfter(clock.instant().plusSeconds(30)))
                    && jwt.getClaim("actor") instanceof String actor && actor.matches("005[A-Za-z0-9]{15}")
                    && (service || jwt.getClaim("name") instanceof String name && !name.isBlank() && name.length() <= 255)) {
                return org.springframework.security.oauth2.core.OAuth2TokenValidatorResult.success();
            }
            return org.springframework.security.oauth2.core.OAuth2TokenValidatorResult.failure(
                    new org.springframework.security.oauth2.core.OAuth2Error("invalid_token"));
        });
        return decoder;
    }

    @Bean
    @Order(5)
    SecurityFilterChain governorChain(HttpSecurity http, Environment env, Clock clock) throws Exception {
        String pem = OpsApiProperties.unsetIfPlaceholder(
                env.getProperty("syncbridge.ops-api.console-issuer.public-key-pem", ""));
        http.securityMatcher("/internal/console/**").csrf(c -> c.disable()).requestCache(c -> c.disable())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS));
        if (pem.isBlank()) {
            return http.authorizeHttpRequests(a -> a.anyRequest().denyAll()).build();
        }
        JwtDecoder service = consoleDecoder(PemKeys.rsaPublicKey(pem), clock, true);
        return http.authorizeHttpRequests(a -> a.requestMatchers(HttpMethod.POST, "/internal/console/permit",
                        "/internal/console/feedback").authenticated().anyRequest().denyAll())
                .oauth2ResourceServer(o -> o.jwt(j -> j.decoder(service))).build();
    }

    @Bean
    @Order(10)
    SecurityFilterChain opsApiChain(HttpSecurity http, JwtDecoder opsJwtDecoder, ProblemResponses problems,
                                    OpsApiProperties p, RateLimits opsRateLimits, MeterRegistry meters)
            throws Exception {
        JwtAuthenticationConverter roles = new JwtAuthenticationConverter();
        roles.setJwtGrantedAuthoritiesConverter(jwt -> OpsRole.ofSubject(jwt.getSubject())
                .<java.util.Collection<org.springframework.security.core.GrantedAuthority>>map(
                        r -> List.of(new SimpleGrantedAuthority(r.authority())))
                .orElse(List.of()));
        http.securityMatcher("/api/v1/**")
                .authorizeHttpRequests(a -> {
                    for (OpsRoute r : OpsRoutes.ALL_ROUTES) {
                        a.requestMatchers(HttpMethod.valueOf(r.method()), "/api/v1" + r.path())
                                .hasAnyRole(r.roles().stream().map(Enum::name).toArray(String[]::new));
                    }
                    a.anyRequest().denyAll();
                })
                .oauth2ResourceServer(o -> o.jwt(j -> j.decoder(opsJwtDecoder).jwtAuthenticationConverter(roles))
                        .authenticationEntryPoint(problems).accessDeniedHandler(problems))
                .exceptionHandling(e -> e.authenticationEntryPoint(problems).accessDeniedHandler(problems))
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(c -> c.disable())
                .requestCache(c -> c.disable())
                .addFilterBefore(new ApiOutcomeFilter(meters), DisableEncodeUrlFilter.class)
                .addFilterBefore(new BodySizeFilter(p.maxBodyBytes(), problems), BearerTokenAuthenticationFilter.class)
                .addFilterAfter(new RateLimitFilter(p.readsPerMinute(), p.mutationsPerMinute(), opsRateLimits, problems),
                        BearerTokenAuthenticationFilter.class);
        return http.build();
    }

    @Bean
    @Order(20)
    SecurityFilterChain managementChain(HttpSecurity http) throws Exception {
        return http.securityMatcher("/actuator/**")
                .authorizeHttpRequests(a -> a.requestMatchers("/actuator/health/**", "/actuator/health",
                        "/actuator/info", "/actuator/prometheus").permitAll().anyRequest().denyAll())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(c -> c.disable()).build();
    }

    @Bean
    @Order(30)
    SecurityFilterChain denyEverythingElse(HttpSecurity http, ProblemResponses problems) throws Exception {
        return http.authorizeHttpRequests(a -> a.anyRequest().denyAll())
                .exceptionHandling(e -> e.authenticationEntryPoint(problems).accessDeniedHandler(problems))
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(c -> c.disable()).build();
    }
}
