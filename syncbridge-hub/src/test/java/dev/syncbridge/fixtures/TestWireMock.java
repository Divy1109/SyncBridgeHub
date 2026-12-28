package dev.syncbridge.fixtures;

import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;

import com.github.tomakehurst.wiremock.WireMockServer;

/**
 * In-process WireMock servers (standalone, shaded jar) for the Salesforce REST/OAuth stubs and ERP adapter tests
 * (ADR-0015). One server per name per JVM; {@link #reset} clears stubs and the request journal between tests.
 */
public final class TestWireMock {

    private static final java.util.Map<String, WireMockServer> SERVERS = new java.util.concurrent.ConcurrentHashMap<>();

    private TestWireMock() {
    }

    public static WireMockServer server(String name) {
        return SERVERS.computeIfAbsent(name, n -> {
            WireMockServer server = new WireMockServer(options().dynamicPort().containerThreads(20)
                    .extensions(new CompositeEcho()));
            server.start();
            return server;
        });
    }

    public static String baseUrl(String name) {
        return server(name).baseUrl();
    }

    public static void reset(String name) {
        server(name).resetAll();
    }
}
