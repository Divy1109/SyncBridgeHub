package dev.syncbridge.salesforce.adapter.http;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.stubbing.Scenario;
import dev.syncbridge.fixtures.MutableClock;
import dev.syncbridge.fixtures.TestWireMock;
import dev.syncbridge.platform.api.ClockPort;
import dev.syncbridge.platform.domain.ErrorCode;
import dev.syncbridge.platform.domain.SyncBridgeException;
import dev.syncbridge.salesforce.adapter.config.SalesforceProperties;
import dev.syncbridge.fixtures.RecordingApiGovernor;
import dev.syncbridge.salesforce.application.SalesforceTokenProvider;
import dev.syncbridge.salesforce.application.SalesforceTokenProvider.AuthState;
import dev.syncbridge.salesforce.domain.ApiUsage;
import dev.syncbridge.salesforce.domain.Lane;
import dev.syncbridge.salesforce.domain.SalesforceSession;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * WF-16 token lifecycle and the REST client's auth, limit and error handling against WireMock (FC-18). Keys are
 * generated per run and never written to disk.
 */
class SfTokenIT {

    static final String ACCOUNT_PATH = "/services/data/v66.0/sobjects/Account/001J000000NwTrAIAQ";
    static final Instant T0 = Instant.parse("2026-12-12T09:41:00Z");
    static KeyPair keys;
    static String pem;

    final WireMockServer sf = TestWireMock.server("salesforce");
    final JsonMapper json = JsonMapper.builder().build();
    final MutableClock clock = new MutableClock(T0);
    final List<Duration> pauses = new ArrayList<>();
    RecordingApiGovernor governor;
    SalesforceTokenProvider tokens;
    SalesforceRestClient client;

    @BeforeAll
    static void generateKey() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(2048);
        keys = g.generateKeyPair();
        pem = "-----BEGIN PRIVATE KEY-----\n"
                + Base64.getMimeEncoder(64, "\n".getBytes()).encodeToString(keys.getPrivate().getEncoded())
                + "\n-----END PRIVATE KEY-----\n";
    }

    @BeforeEach
    void wire() {
        TestWireMock.reset("salesforce");
        SalesforceProperties props = new SalesforceProperties(sf.baseUrl(), null, "v66.0", "test-consumer-key",
                "integration@northwind.example.com", pem, Duration.ofSeconds(2), Duration.ofSeconds(2),
                Duration.ofMinutes(60), List.of(Duration.ofSeconds(1), Duration.ofSeconds(5), Duration.ofSeconds(30)),
                "localhost:0");
        ClockPort clockPort = new ClockPort() {
            @Override
            public Instant now() {
                return clock.instant();
            }

            @Override
            public Instant databaseNow() {
                return clock.instant();
            }
        };
        HttpClient http = HttpClient.newHttpClient();
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        governor = new RecordingApiGovernor();
        tokens = new SalesforceTokenProvider(new JwtBearerTokenMinter(props, http, json, clockPort), clockPort,
                props.tokenMaxAge(), props.tokenRetryDelays(), pauses::add, meters);
        client = new SalesforceRestClient(tokens, governor, http, json, "v66.0", Duration.ofSeconds(2));
    }

    @Test
    void singleRemintOn401() { // TS-118, FC-18
        stubTokens("t1", "t2");
        sf.stubFor(get(ACCOUNT_PATH).withHeader("Authorization", equalTo("Bearer t1")).willReturn(invalidSession()));
        sf.stubFor(get(ACCOUNT_PATH).withHeader("Authorization", equalTo("Bearer t2")).willReturn(aResponse()
                .withStatus(200).withHeader("Content-Type", "application/json")
                .withHeader("Sforce-Limit-Info", "api-usage=25/15000")
                .withBody("{\"Id\":\"001J000000NwTrAIAQ\",\"Name\":\"Northwind Traders\"}")));

        SalesforceRestClient.Response r = client.get("/sobjects/Account/001J000000NwTrAIAQ", Lane.LIVE);

        assertThat(r.status()).isEqualTo(200);
        assertThat(r.body().path("Name").asString()).isEqualTo("Northwind Traders");
        sf.verify(2, postRequestedFor(urlEqualTo("/services/oauth2/token")));
        sf.verify(2, getRequestedFor(urlEqualTo(ACCOUNT_PATH))
                .withHeader("Sforce-Call-Options", equalTo("client=SyncBridge")));
        assertThat(governor.latest()).isEqualTo(new ApiUsage(25, 15000));
    }

    @Test
    void secondRejectionAfterRemintFailsClearlyWithoutAThirdMint() { // TS-118, FC-18
        stubTokens("t1", "t2", "t3");
        sf.stubFor(get(ACCOUNT_PATH).willReturn(invalidSession()));

        assertThatThrownBy(() -> client.get("/sobjects/Account/001J000000NwTrAIAQ", Lane.LIVE))
                .isInstanceOfSatisfying(SyncBridgeException.class, e -> {
                    assertThat(e.code()).isEqualTo(ErrorCode.SF_AUTH);
                    assertThat(e.getMessage()).contains("INVALID_SESSION_ID");
                });
        sf.verify(2, postRequestedFor(urlEqualTo("/services/oauth2/token")));
    }

    @Test
    void concurrentCallersWaitForOneMint() throws Exception { // WF-16 single flight
        sf.stubFor(post("/services/oauth2/token").willReturn(tokenResponse("t1").withFixedDelay(300)));
        Set<String> seen = ConcurrentHashMap.newKeySet();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<SalesforceSession>> calls = new ArrayList<>();
            for (int i = 0; i < 16; i++) {
                calls.add(pool.submit(tokens::session));
            }
            for (Future<SalesforceSession> f : calls) {
                seen.add(f.get().accessToken());
            }
        }
        assertThat(seen).containsExactly("t1");
        sf.verify(1, postRequestedFor(urlEqualTo("/services/oauth2/token")));
    }

    @Test
    void tokenIsReMintedAfterSixtyMinutes() {
        stubTokens("t1", "t2");
        assertThat(tokens.session().accessToken()).isEqualTo("t1");
        clock.advance(Duration.ofMinutes(59));
        assertThat(tokens.session().accessToken()).isEqualTo("t1");
        clock.advance(Duration.ofMinutes(1));
        assertThat(tokens.session().accessToken()).isEqualTo("t2");
    }

    @Test
    void invalidGrantIsAConfigurationErrorAndIsNotRetried() { // WF-16 errors
        sf.stubFor(post("/services/oauth2/token").willReturn(aResponse().withStatus(400)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"error\":\"invalid_grant\",\"error_description\":\"user hasn't approved this consumer\"}")));

        assertThatThrownBy(tokens::session).isInstanceOfSatisfying(SyncBridgeException.class,
                e -> assertThat(e.code()).isEqualTo(ErrorCode.SF_AUTH_CONFIG));
        sf.verify(1, postRequestedFor(urlEqualTo("/services/oauth2/token")));
        assertThat(tokens.state()).isEqualTo(AuthState.MISCONFIGURED);
        assertThat(pauses).isEmpty();
    }

    @Test
    void tokenEndpointOutageIsRetriedAfterOneAndFiveSeconds() { // WF-16 errors
        sf.stubFor(post("/services/oauth2/token").inScenario("outage").whenScenarioStateIs(Scenario.STARTED)
                .willReturn(aResponse().withStatus(503)).willSetStateTo("second"));
        sf.stubFor(post("/services/oauth2/token").inScenario("outage").whenScenarioStateIs("second")
                .willReturn(aResponse().withStatus(503)).willSetStateTo("up"));
        sf.stubFor(post("/services/oauth2/token").inScenario("outage").whenScenarioStateIs("up")
                .willReturn(tokenResponse("t1")));

        assertThat(tokens.session().accessToken()).isEqualTo("t1");
        assertThat(pauses).containsExactly(Duration.ofSeconds(1), Duration.ofSeconds(5));
        assertThat(tokens.state()).isEqualTo(AuthState.OK);
    }

    @Test
    void assertionIsAnRs256JwtForTheIntegrationUserValidForThreeMinutes() throws Exception { // ADR-0009 §3
        stubTokens("t1");
        SalesforceSession s = tokens.session();

        assertThat(s.orgId()).isEqualTo("00DJ0000000NwTrMAK");
        assertThat(s.toString()).doesNotContain("t1");
        String form = sf.getAllServeEvents().getFirst().getRequest().getBodyAsString();
        assertThat(form).contains("grant_type=" + java.net.URLEncoder.encode(JwtBearerTokenMinter.GRANT,
                StandardCharsets.UTF_8));
        String jwt = URLDecoder.decode(form.substring(form.indexOf("assertion=") + 10), StandardCharsets.UTF_8);
        String[] parts = jwt.split("\\.");
        Signature rsa = Signature.getInstance("SHA256withRSA");
        rsa.initVerify(keys.getPublic());
        rsa.update((parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII));
        assertThat(rsa.verify(Base64.getUrlDecoder().decode(parts[2]))).isTrue();
        JsonNode claims = json.readTree(Base64.getUrlDecoder().decode(parts[1]));
        assertThat(claims.path("iss").asString()).isEqualTo("test-consumer-key");
        assertThat(claims.path("sub").asString()).isEqualTo("integration@northwind.example.com");
        assertThat(claims.path("aud").asString()).isEqualTo(sf.baseUrl());
        assertThat(claims.path("exp").asLong()).isEqualTo(T0.plusSeconds(180).getEpochSecond());
    }

    @Test
    void salesforceErrorsAreClassified() { // docs/12 §2.6 error map
        stubTokens("t1");
        sf.stubFor(get("/services/data/v66.0/limits-exceeded").willReturn(aResponse().withStatus(403)
                .withBody("[{\"errorCode\":\"REQUEST_LIMIT_EXCEEDED\",\"message\":\"TotalRequests Limit exceeded.\"}]")));
        sf.stubFor(get("/services/data/v66.0/down").willReturn(aResponse().withStatus(503)));
        sf.stubFor(get("/services/data/v66.0/missing").willReturn(aResponse().withStatus(404)
                .withBody("[{\"errorCode\":\"NOT_FOUND\",\"message\":\"The requested resource does not exist\"}]")));

        assertThat(codeOf("/limits-exceeded")).isEqualTo(ErrorCode.SF_LIMIT_EXCEEDED);
        assertThat(codeOf("/down")).isEqualTo(ErrorCode.SF_5XX);
        assertThat(codeOf("/missing")).isEqualTo(ErrorCode.SF_NOT_FOUND);
    }

    private ErrorCode codeOf(String path) {
        try {
            client.get(path, Lane.LIVE);
            throw new AssertionError("expected a failure for " + path);
        } catch (SyncBridgeException e) {
            return e.code();
        }
    }

    private void stubTokens(String... sequence) {
        String state = Scenario.STARTED;
        for (int i = 0; i < sequence.length; i++) {
            String next = "minted-" + (i + 1);
            sf.stubFor(post(urlPathEqualTo("/services/oauth2/token")).inScenario("tokens").whenScenarioStateIs(state)
                    .withRequestBody(containing("assertion=")).willReturn(tokenResponse(sequence[i]))
                    .willSetStateTo(next));
            state = next;
        }
    }

    private com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder tokenResponse(String token) {
        return aResponse().withStatus(200).withHeader("Content-Type", "application/json").withBody("""
                {"access_token":"%s","instance_url":"%s","id":"%s/id/00DJ0000000NwTrMAK/005J0000000NwTrIAK",
                 "token_type":"Bearer","issued_at":"1765532460000"}""".formatted(token, sf.baseUrl(), sf.baseUrl()));
    }

    private static com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder invalidSession() {
        return aResponse().withStatus(401).withHeader("Content-Type", "application/json")
                .withBody("[{\"message\":\"Session expired or invalid\",\"errorCode\":\"INVALID_SESSION_ID\"}]");
    }
}
