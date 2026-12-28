package dev.syncbridge.platform;

import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.github.tomakehurst.wiremock.WireMockServer;
import dev.syncbridge.fixtures.AbstractHubIT;
import dev.syncbridge.fixtures.TestQueues;
import dev.syncbridge.fixtures.TestToxiproxy;
import dev.syncbridge.fixtures.TestWireMock;
import eu.rekawek.toxiproxy.Proxy;
import eu.rekawek.toxiproxy.model.ToxicDirection;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/** T-1.5 harness self-test: every double starts and behaves, so later failures point at the code, not the harness. */
class HarnessSelfIT extends AbstractHubIT {

    @Autowired JdbcClient jdbc;

    @Test
    void databaseQueuesWireMockAndToxiproxyAreUsable() throws Exception {
        assertThat(jdbc.sql("SELECT count(*) FROM platform.flow_control").query(Long.class).single()).isEqualTo(7L);
        try (var sqs = TestQueues.client()) {
            assertThat(sqs.listQueues().queueUrls()).hasSize(4);
        }

        WireMockServer wm = TestWireMock.server("harness");
        wm.stubFor(get("/ping").willReturn(okJson("{\"ok\":true}")));
        Proxy proxy = TestToxiproxy.proxyToHost("harness-wiremock", wm.port());
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
        URI viaProxy = URI.create(TestToxiproxy.endpoint(proxy) + "/ping");
        assertThat(http.send(HttpRequest.newBuilder(viaProxy).build(), HttpResponse.BodyHandlers.ofString()).body())
                .contains("ok");

        proxy.toxics().latency("slow", ToxicDirection.DOWNSTREAM, 1_500);
        assertThatThrownBy(() -> http.send(HttpRequest.newBuilder(viaProxy).timeout(Duration.ofMillis(500)).build(),
                HttpResponse.BodyHandlers.ofString())).isInstanceOf(HttpTimeoutException.class);
        TestToxiproxy.resetAll();
    }
}
