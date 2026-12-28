package dev.syncbridge.platform;

import static org.assertj.core.api.Assertions.assertThat;

import dev.syncbridge.fixtures.AbstractHubIT;
import dev.syncbridge.platform.api.ApiProblemException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** docs/11 §2.9: problems carry the URN type, the stable code and the correlation ID that the response echoes. */
@Import(ApiExceptionHandlerIT.ProbeConfig.class)
class ApiExceptionHandlerIT extends AbstractHubIT {

    @LocalServerPort int port;

    @Test
    void invalidStateBecomesProblemJsonWithCodeAndEchoedCorrelationId() throws Exception {
        String corr = "0193b8e2-7c41-7a10-9a8e-2f4c5d6e7f80";
        HttpResponse<String> r = HttpClient.newHttpClient().send(HttpRequest.newBuilder(
                URI.create("http://localhost:" + port + "/test-probe/invalid-state")).header("X-Correlation-Id", corr).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(r.statusCode()).isEqualTo(409);
        assertThat(r.headers().firstValue("Content-Type")).get().asString().startsWith("application/problem+json");
        assertThat(r.headers().firstValue("X-Correlation-Id")).contains(corr);
        assertThat(r.body()).contains("\"type\":\"urn:syncbridge:problem:invalid-state\"", "\"code\":\"invalid-state\"",
                "\"correlationId\":\"" + corr + "\"");
    }

    @Test
    void unexpectedErrorsRevealNothingButTheCode() throws Exception {
        HttpResponse<String> r = HttpClient.newHttpClient().send(HttpRequest.newBuilder(
                URI.create("http://localhost:" + port + "/test-probe/boom")).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(r.statusCode()).isEqualTo(500);
        assertThat(r.body()).contains("internal-error").doesNotContain("secret detail");
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class ProbeConfig {
        @Bean
        Probe probe() {
            return new Probe();
        }

        @Bean
        @org.springframework.core.annotation.Order(0)
        SecurityFilterChain probeChain(HttpSecurity http) throws Exception {
            return http.securityMatcher("/test-probe/**").authorizeHttpRequests(a -> a.anyRequest().permitAll())
                    .csrf(c -> c.disable()).build();
        }
    }

    @RestController
    static class Probe {
        @GetMapping("/test-probe/invalid-state")
        String invalid() {
            throw ApiProblemException.invalidState("Saga passed its pivot step; compensation is not allowed.");
        }

        @GetMapping("/test-probe/boom")
        String boom() {
            throw new IllegalStateException("secret detail");
        }
    }
}
