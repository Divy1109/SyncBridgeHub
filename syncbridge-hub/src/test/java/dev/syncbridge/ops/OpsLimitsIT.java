package dev.syncbridge.ops;

import static org.assertj.core.api.Assertions.assertThat;

import dev.syncbridge.fixtures.AbstractOpsApiIT;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** docs/11 §2.7 and §2.1, docs/14 §8 API4: per-principal rate limits and the body size limit. */
class OpsLimitsIT extends AbstractOpsApiIT {

    @Test // 60 reads per minute per principal; the 61st waits, a second later one more is allowed
    void readsAreLimitedPerPrincipal() {
        Map<String, String> me = Map.of("X-SB-Actor-Id", "005J0000000ReadsAAA");
        for (int i = 0; i < 60; i++) {
            assertThat(read(me).statusCode()).as("read " + (i + 1)).isEqualTo(200);
        }
        HttpResponse<String> limited = read(me);
        assertThat(limited.statusCode()).isEqualTo(429);
        assertThat(limited.body()).contains("\"code\":\"rate-limited\"");
        assertThat(limited.headers().firstValue("Retry-After")).contains("1");
        assertThat(read(Map.of("X-SB-Actor-Id", "005J0000000OtherAAA")).statusCode()).isEqualTo(200); // another user

        clock.advance(Duration.ofSeconds(1));
        assertThat(read(me).statusCode()).isEqualTo(200);
    }

    @Test // 20 mutations per minute per principal, whatever their outcome
    void mutationsAreLimitedPerPrincipal() {
        Map<String, String> headers = new HashMap<>(actor("x"));
        headers.put("X-SB-Actor-Id", "005J0000000WriteAAA");
        for (int i = 0; i < 20; i++) {
            headers.put("Idempotency-Key", UUID.randomUUID().toString());
            assertThat(send("PUT", "/api/v1/flows/sf-write/state", token("sb-operator"), "{}", headers).statusCode())
                    .as("mutation " + (i + 1)).isEqualTo(400);
        }
        headers.put("Idempotency-Key", UUID.randomUUID().toString());
        assertThat(send("PUT", "/api/v1/flows/sf-write/state", token("sb-operator"), "{}", headers).statusCode())
                .isEqualTo(429);
    }

    @Test // docs/11 §2.1: a body above 64 KB is refused before it is read
    void largeBodiesAreRefused() {
        String big = "{\"reason\":\"" + "x".repeat(70_000) + "\"}";
        HttpResponse<String> r = send("PUT", "/api/v1/flows/sf-write/state", token("sb-operator"), big,
                actor(UUID.randomUUID().toString()));
        assertThat(r.statusCode()).isEqualTo(413);
        assertThat(r.body()).contains("\"code\":\"payload-too-large\"");
    }

    private HttpResponse<String> read(Map<String, String> headers) {
        HttpRequest.Builder b = HttpRequest.newBuilder(java.net.URI.create("http://localhost:" + port + "/api/v1/flows"))
                .header("Authorization", "Bearer " + token("sb-viewer"));
        headers.forEach(b::header);
        try {
            return java.net.http.HttpClient.newHttpClient().send(b.build(), HttpResponse.BodyHandlers.ofString());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
