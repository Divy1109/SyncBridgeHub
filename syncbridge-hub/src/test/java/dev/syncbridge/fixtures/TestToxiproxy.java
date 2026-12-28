package dev.syncbridge.fixtures;

import eu.rekawek.toxiproxy.Proxy;
import eu.rekawek.toxiproxy.ToxiproxyClient;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.testcontainers.Testcontainers;
import org.testcontainers.toxiproxy.ToxiproxyContainer;

/**
 * One Toxiproxy container per test JVM (ADR-0015) for latency, timeouts and outages. Upstreams on the test host
 * (in-process WireMock, an in-JVM mock ERP) are reached through {@code host.testcontainers.internal}. Each proxy gets
 * one of the container's pre-exposed ports (8666–8697).
 */
public final class TestToxiproxy {

    @SuppressWarnings("resource")
    private static final ToxiproxyContainer CONTAINER = new ToxiproxyContainer("ghcr.io/shopify/toxiproxy:2.12.0");
    private static final Map<String, Proxy> PROXIES = new ConcurrentHashMap<>();
    private static int nextPort = 8666;

    private TestToxiproxy() {
    }

    /** Creates (once) a proxy to a port on the test host and returns it; reach it at {@link #endpoint}. */
    public static synchronized Proxy proxyToHost(String name, int hostPort) {
        Testcontainers.exposeHostPorts(hostPort);
        if (!CONTAINER.isRunning()) {
            CONTAINER.start();
        }
        return PROXIES.computeIfAbsent(name, n -> {
            try {
                ToxiproxyClient client = new ToxiproxyClient(CONTAINER.getHost(), CONTAINER.getControlPort());
                int port = nextPort++;
                return client.createProxy(n, "0.0.0.0:" + port, "host.testcontainers.internal:" + hostPort);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
    }

    /** {@code http://host:mappedPort} of a proxy created by {@link #proxyToHost}. */
    public static String endpoint(Proxy proxy) {
        int listenPort = Integer.parseInt(proxy.getListen().substring(proxy.getListen().lastIndexOf(':') + 1));
        return "http://" + CONTAINER.getHost() + ":" + CONTAINER.getMappedPort(listenPort);
    }

    /** Removes all toxics and re-enables every proxy (between tests). */
    public static void resetAll() {
        PROXIES.values().forEach(p -> {
            try {
                p.enable();
                for (var t : p.toxics().getAll()) {
                    t.remove();
                }
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
    }
}
