package dev.syncbridge.ops.adapter.security;

import dev.syncbridge.ops.domain.OpsRole;
import java.security.interfaces.RSAPublicKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.JwtValidationException;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

/**
 * ADR-0010 §3, docs/14 §3: RS256 only, signed by one of the org's certificates (current and next during a rotation),
 * {@code iss} = the org ID, {@code aud} contains {@code syncbridge-ops-api}, {@code exp} present and in the future,
 * {@code nbf} not in the future, {@code iat} at most 5 minutes old, 30 s skew, {@code sub} one of the three roles.
 */
final class OpsJwtDecoder implements JwtDecoder {

    private final List<NimbusJwtDecoder> decoders;

    OpsJwtDecoder(List<RSAPublicKey> keys, String issuer, String audience, Duration skew, Duration maxAge,
                  Clock clock) {
        OAuth2TokenValidator<Jwt> validator = validator(issuer, audience, skew, maxAge, clock);
        List<NimbusJwtDecoder> list = new ArrayList<>();
        for (RSAPublicKey key : keys) {
            NimbusJwtDecoder d = NimbusJwtDecoder.withPublicKey(key).signatureAlgorithm(SignatureAlgorithm.RS256).build();
            d.setJwtValidator(validator);
            list.add(d);
        }
        this.decoders = List.copyOf(list);
    }

    @Override
    public Jwt decode(String token) throws JwtException {
        JwtException last = new BadJwtException("no ops-api verification key is configured");
        for (NimbusJwtDecoder d : decoders) {
            try {
                return d.decode(token);
            } catch (JwtValidationException e) {
                throw e; // the signature matched this key; the claims are wrong
            } catch (JwtException e) {
                last = e; // try the next key (rotation)
            }
        }
        throw last;
    }

    static OAuth2TokenValidator<Jwt> validator(String issuer, String audience, Duration skew, Duration maxAge,
                                               Clock clock) {
        JwtTimestampValidator timestamps = new JwtTimestampValidator(skew);
        timestamps.setClock(clock);
        return new DelegatingOAuth2TokenValidator<>(timestamps,
                claim("iss", jwt -> !issuer.isBlank() && issuer.equals(jwt.getClaimAsString("iss"))),
                claim("aud", jwt -> {
                    Collection<String> aud = jwt.getAudience();
                    return aud != null && aud.contains(audience);
                }),
                claim("exp", jwt -> jwt.getExpiresAt() != null),
                claim("iat", jwt -> {
                    Instant iat = jwt.getIssuedAt();
                    Instant now = clock.instant();
                    return iat != null && !iat.isBefore(now.minus(maxAge).minus(skew)) && !iat.isAfter(now.plus(skew));
                }),
                claim("sub", jwt -> jwt.getSubject() != null && OpsRole.ofSubject(jwt.getSubject()).isPresent()));
    }

    private static OAuth2TokenValidator<Jwt> claim(String name, java.util.function.Predicate<Jwt> ok) {
        OAuth2Error error = new OAuth2Error("invalid_token", "claim " + name + " is not acceptable", null);
        return jwt -> ok.test(jwt) ? OAuth2TokenValidatorResult.success() : OAuth2TokenValidatorResult.failure(error);
    }
}
