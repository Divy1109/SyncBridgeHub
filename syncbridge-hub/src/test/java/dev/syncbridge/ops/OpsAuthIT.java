package dev.syncbridge.ops;

import static org.assertj.core.api.Assertions.assertThat;

import com.nimbusds.jwt.JWTClaimsSet;
import dev.syncbridge.fixtures.AbstractOpsApiIT;
import dev.syncbridge.fixtures.OpsTokens;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** docs/14 §3, ADR-0010: the token rules of the ops-api, each refused case answered 401 with no reason. */
class OpsAuthIT extends AbstractOpsApiIT {

    @Test // CTS-051: without console trust, neither the org key nor an independent key authorises this issuer
    void consoleIssuerDisabledByDefault() {
        var claims = OpsTokens.claims("sb-admin", clock.instant()).issuer("syncbridge-console")
                .claim("actor", OPERATOR_ID).claim("name", OPERATOR_NAME).build();
        for (var key : java.util.List.of(OpsTokens.CURRENT, OpsTokens.STRANGER)) {
            assertThat(api.get("/api/v1/flows", OpsTokens.signed(key, claims),
                    actor(java.util.UUID.randomUUID().toString())).statusCode()).isEqualTo(401);
        }
    }

    @Test // ADR-0010 §1: each of the three principals reads; the role comes from sub
    void eachRoleWithAValidTokenReadsTheFlows() {
        for (String sub : new String[] {"sb-viewer", "sb-operator", "sb-admin"}) {
            HttpResponse<String> r = get("/api/v1/flows", token(sub));
            assertThat(r.statusCode()).as(sub).isEqualTo(200);
            assertThat(r.body()).contains("\"flowId\":\"sf-write\"", "\"effect\":");
            assertThat(r.headers().firstValue("Cache-Control")).get().asString().contains("no-store");
        }
    }

    @Test // docs/14 §3 failure rule: 401 unauthenticated, problem JSON, nothing about why
    void missingTokenIsRefusedWithoutAReason() {
        HttpResponse<String> r = get("/api/v1/flows", null);
        assertThat(r.statusCode()).isEqualTo(401);
        assertThat(r.headers().firstValue("Content-Type")).get().asString().startsWith("application/problem+json");
        assertThat(r.headers().firstValue("WWW-Authenticate")).contains("Bearer");
        assertThat(r.body()).contains("\"code\":\"unauthenticated\"", "\"correlationId\"")
                .doesNotContain("expired", "signature", "issuer");
    }

    @Test // docs/14 §3 claims and algorithms: every rule broken once
    void tokensBreakingAnyRuleAreRefused() {
        Instant now = clock.instant();
        Map<String, String> bad = new LinkedHashMap<>();
        bad.put("expired beyond the 30 s skew", OpsTokens.token("sb-admin", now, c -> c.expirationTime(at(now, -31))));
        bad.put("not valid yet", OpsTokens.token("sb-admin", now, c -> c.notBeforeTime(at(now, 60))));
        bad.put("issued more than 5 minutes ago", OpsTokens.token("sb-admin", now, c -> c.issueTime(at(now, -331))));
        bad.put("issued in the future", OpsTokens.token("sb-admin", now, c -> c.issueTime(at(now, 60))));
        bad.put("no issue time", OpsTokens.token("sb-admin", now, c -> c.issueTime(null)));
        bad.put("no expiry", OpsTokens.token("sb-admin", now, c -> c.expirationTime(null)));
        bad.put("another org", OpsTokens.token("sb-admin", now, c -> c.issuer("00DJ0000000OtherMAK")));
        bad.put("another audience", OpsTokens.token("sb-admin", now, c -> c.audience("someone-else")));
        bad.put("unknown principal", OpsTokens.token("sb-superuser", now));
        bad.put("signed by an unknown key", OpsTokens.signed(OpsTokens.STRANGER, OpsTokens.claims("sb-admin", now).build()));
        bad.put("HS256", OpsTokens.hs256(OpsTokens.claims("sb-admin", now).build()));
        bad.put("alg none", OpsTokens.unsigned(OpsTokens.claims("sb-admin", now).build()));
        bad.put("not a JWT", "not-a-token");
        bad.forEach((why, token) -> {
            HttpResponse<String> r = get("/api/v1/flows", token);
            assertThat(r.statusCode()).as(why).isEqualTo(401);
            assertThat(r.body()).as(why).contains("\"code\":\"unauthenticated\"");
        });
    }

    @Test // docs/14 §3: 30 s clock skew is tolerated
    void expiryWithinTheSkewIsAccepted() {
        Instant now = clock.instant();
        assertThat(get("/api/v1/flows", OpsTokens.token("sb-viewer", now,
                c -> c.issueTime(at(now, -60)).notBeforeTime(at(now, -60)).expirationTime(at(now, -20))))
                .statusCode()).isEqualTo(200);
    }

    @Test // ADR-0010 risk "certificate rotated": the next certificate is accepted alongside the current one
    void tokensSignedWithTheNextCertificateAreAccepted() {
        JWTClaimsSet claims = OpsTokens.claims("sb-operator", clock.instant()).build();
        assertThat(get("/api/v1/flows", OpsTokens.signed(OpsTokens.NEXT, claims)).statusCode()).isEqualTo(200);
    }

    @Test // docs/11 §2.3: unmapped paths are denied, also to admins; other paths are closed entirely
    void unmappedPathsAreDenied() {
        HttpResponse<String> r = get("/api/v1/not-an-endpoint", token("sb-admin"));
        assertThat(r.statusCode()).isEqualTo(403);
        assertThat(r.body()).contains("\"code\":\"forbidden\"");
        assertThat(get("/anything-else", token("sb-admin")).statusCode()).isIn(401, 403);
    }

    private static Date at(Instant now, int seconds) {
        return Date.from(now.plusSeconds(seconds));
    }
}
