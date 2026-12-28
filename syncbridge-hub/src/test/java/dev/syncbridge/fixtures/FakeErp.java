package dev.syncbridge.fixtures;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * A stateful in-JVM ERP for the hub's failure-catalogue tests (S4): the ERPAPI-01/04/07/08/09/10 contract of docs/12
 * §3.2 with idempotency records ({@code Idempotency-Key} → stored response, FR-21), stock per SKU, and fault rules
 * shaped like ERPADM-01 ({@code HTTP_500}, {@code HTTP_422}, {@code COMMIT_THEN_DROP}, seeded {@code ERROR_RATE}).
 * The real mock ERP's contract is proven by TS-026 in the mock-erp module; this fake lets the hub's tests count effects
 * and inject faults per path without a second application context. One instance per test JVM; {@link #reset} between
 * tests.
 */
public final class FakeErp {

    public enum Kind {
        /** 500 before any effect. */
        HTTP_500,
        /** 422 validation problem before any effect (permanent). */
        HTTP_422,
        /** Apply the effect and store the idempotency record, then close the connection without a reply (FC-33). */
        COMMIT_THEN_DROP,
        /** Apply the effect and store the idempotency record, then hold the reply until released (a crash window). */
        COMMIT_THEN_HOLD,
        /** 500 before any effect for a seeded share of matching calls (FC-04). */
        ERROR_RATE
    }

    /** A fault rule: {@code times} matching calls (-1 = until removed); {@code rate} only for {@link Kind#ERROR_RATE}. */
    public record Fault(String method, String pathRegex, Kind kind, int times, double rate, long seed) {

        public static Fault of(String method, String pathRegex, Kind kind, int times) {
            return new Fault(method, pathRegex, kind, times, 1.0, 0);
        }

        public static Fault errorRate(double rate, long seed) {
            return new Fault(".*", ".*", Kind.ERROR_RATE, -1, rate, seed);
        }
    }

    /** One request as received (before faults). */
    public record Call(String method, String path, String idempotencyKey) {
    }

    private record Stored(int status, String body) {
    }

    private static final class ActiveFault {
        final Fault fault;
        final Pattern path;
        final Random random;
        int remaining;

        ActiveFault(Fault fault) {
            this.fault = fault;
            this.path = Pattern.compile(fault.pathRegex());
            this.random = new Random(fault.seed());
            this.remaining = fault.times();
        }
    }

    private static final class Order {
        final String id;
        final String externalRef;
        final JsonNode lines;
        final long totalMinor;
        final String currency;
        String status = "CREATED";
        int version = 1;
        String reservationId;

        Order(String id, String externalRef, JsonNode lines, long totalMinor, String currency) {
            this.id = id;
            this.externalRef = externalRef;
            this.lines = lines;
            this.totalMinor = totalMinor;
            this.currency = currency;
        }
    }

    private static final class Reservation {
        final String id;
        final String orderId;
        final Map<String, Integer> quantities;
        String status = "HELD";

        Reservation(String id, String orderId, Map<String, Integer> quantities) {
            this.id = id;
            this.orderId = orderId;
            this.quantities = quantities;
        }
    }

    private CountDownLatch hold = new CountDownLatch(1);
    private static final Pattern CUSTOMER = Pattern.compile("/erp/v1/customers/by-external-ref/([^/]+)");
    private static final Pattern RESERVE = Pattern.compile("/erp/v1/orders/([^/]+)/reservations");
    private static final Pattern CONFIRM = Pattern.compile("/erp/v1/orders/([^/]+)/confirmation");
    private static final Pattern CANCEL = Pattern.compile("/erp/v1/orders/([^/]+)/cancellation");
    private static final Pattern RELEASE = Pattern.compile("/erp/v1/reservations/([^/]+)/release");
    private static final FakeErp SHARED = new FakeErp();
    private static final int DEFAULT_STOCK = 1_000_000;

    private final JsonMapper json = JsonMapper.builder().build();
    private final HttpServer server;
    private final List<ActiveFault> faults = new ArrayList<>();
    private final List<Call> calls = new ArrayList<>();
    private final Map<String, Stored> idempotency = new HashMap<>();
    private final Map<String, String> customersByRef = new LinkedHashMap<>();
    private final Map<String, Order> ordersById = new LinkedHashMap<>();
    private final Map<String, String> orderIdByRef = new HashMap<>();
    private final Map<String, Reservation> reservations = new LinkedHashMap<>();
    private final Map<String, Integer> stock = new HashMap<>();
    private int customerSeq;
    private int orderSeq;
    private int reservationSeq;

    private FakeErp() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 64);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/erp/v1", this::handle);
        server.start();
    }

    public static FakeErp shared() {
        return SHARED;
    }

    public int port() {
        return server.getAddress().getPort();
    }

    /** Base URL as the hub's {@code syncbridge.erp.base-url}. */
    public String baseUrl() {
        return "http://127.0.0.1:" + port() + "/erp/v1";
    }

    public synchronized void reset() {
        releaseHolds();
        faults.clear();
        calls.clear();
        idempotency.clear();
        customersByRef.clear();
        ordersById.clear();
        orderIdByRef.clear();
        reservations.clear();
        stock.clear();
        customerSeq = 44;
        orderSeq = 122;
        reservationSeq = 76;
    }

    /** Lets every held reply go (to a client that may be gone). */
    public synchronized void releaseHolds() {
        hold.countDown();
        hold = new CountDownLatch(1);
    }

    public synchronized void stock(String sku, int quantity) {
        stock.put(sku, quantity);
    }

    public synchronized void fault(Fault f) {
        faults.add(new ActiveFault(f));
    }

    public synchronized void clearFaults() {
        faults.clear();
    }

    public synchronized List<Call> calls() {
        return List.copyOf(calls);
    }

    public synchronized int customers() {
        return customersByRef.size();
    }

    public synchronized int orders() {
        return ordersById.size();
    }

    public synchronized int reservations() {
        return reservations.size();
    }

    public synchronized long reservations(String status) {
        return reservations.values().stream().filter(r -> r.status.equals(status)).count();
    }

    public synchronized long orders(String status) {
        return ordersById.values().stream().filter(o -> o.status.equals(status)).count();
    }

    /** The ERP order ID created for {@code externalRef}, or null. */
    public synchronized String orderId(String externalRef) {
        return orderIdByRef.get(externalRef);
    }

    public synchronized String orderStatus(String externalRef) {
        String id = orderIdByRef.get(externalRef);
        return id == null ? "NONE" : ordersById.get(id).status;
    }

    private void handle(HttpExchange ex) throws IOException {
        String method = ex.getRequestMethod();
        String path = ex.getRequestURI().getPath();
        String key = ex.getRequestHeaders().getFirst("Idempotency-Key");
        String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        Stored answer;
        boolean drop = false;
        CountDownLatch held = null;
        synchronized (this) {
            calls.add(new Call(method, path, key == null ? "" : key));
            ActiveFault f = match(method, path);
            Kind kind = f == null ? null : f.fault.kind();
            if (kind == Kind.ERROR_RATE && f.random.nextDouble() >= f.fault.rate()) {
                kind = null;
            }
            if (kind == Kind.HTTP_500 || kind == Kind.ERROR_RATE) {
                answer = new Stored(500, problem("internal", "Injected fault"));
            } else if (kind == Kind.HTTP_422) {
                answer = new Stored(422, problem("validation", "Injected validation fault"));
            } else if (key != null && idempotency.containsKey(key)) {
                answer = idempotency.get(key);
            } else {
                answer = apply(method, path, body);
                if (key != null && answer.status() < 500) {
                    idempotency.put(key, answer);
                }
                drop = kind == Kind.COMMIT_THEN_DROP;
                held = kind == Kind.COMMIT_THEN_HOLD ? hold : null;
            }
        }
        if (held != null) {
            try {
                held.await(60, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        if (drop) {
            ex.close(); // no status line: the client sees the connection closed without a reply
            return;
        }
        byte[] bytes = answer.body().getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", answer.status() >= 400 ? "application/problem+json"
                : "application/json");
        ex.sendResponseHeaders(answer.status(), bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) {
            ex.getResponseBody().write(bytes);
        }
        ex.close();
    }

    private ActiveFault match(String method, String path) {
        for (ActiveFault f : faults) {
            if (f.remaining != 0 && method.matches(f.fault.method()) && f.path.matcher(path).matches()) {
                if (f.remaining > 0) {
                    f.remaining--;
                }
                return f;
            }
        }
        return null;
    }

    private Stored apply(String method, String path, String body) {
        Matcher m;
        if (method.equals("PUT") && (m = CUSTOMER.matcher(path)).matches()) {
            String ref = m.group(1);
            boolean created = !customersByRef.containsKey(ref);
            String id = customersByRef.computeIfAbsent(ref, r -> "C-%06d".formatted(++customerSeq));
            ObjectNode n = json.createObjectNode().put("id", id).put("externalRef", ref).put("version", 1);
            return new Stored(created ? 201 : 200, n.toString());
        }
        if (method.equals("POST") && path.equals("/erp/v1/orders")) {
            JsonNode req = json.readTree(body);
            String ref = req.path("externalRef").asString();
            String existing = orderIdByRef.get(ref);
            if (existing != null) {
                return new Stored(409, json.createObjectNode().put("code", "order-exists").put("matches", true)
                        .put("orderId", existing).toString());
            }
            long total = 0;
            for (JsonNode l : req.path("lines")) {
                total += l.path("quantity").asLong() * l.path("unitPriceMinor").asLong();
            }
            Order o = new Order("SO-%06d".formatted(++orderSeq), ref, req.path("lines"), total,
                    req.path("currency").asString());
            ordersById.put(o.id, o);
            orderIdByRef.put(ref, o.id);
            return new Stored(201, orderJson(o).toString());
        }
        if (method.equals("POST") && (m = RESERVE.matcher(path)).matches()) {
            Order o = ordersById.get(m.group(1));
            if (o == null) {
                return new Stored(404, problem("not-found", "No order " + m.group(1)));
            }
            if (o.reservationId != null) {
                Reservation r = reservations.get(o.reservationId);
                return new Stored(201, reservationJson(r).toString());
            }
            if (!o.status.equals("CREATED")) {
                return new Stored(409, problem("invalid-state", "Order is " + o.status));
            }
            Map<String, Integer> wanted = new LinkedHashMap<>();
            for (JsonNode l : o.lines) {
                wanted.merge(l.path("sku").asString(), l.path("quantity").asInt(), Integer::sum);
            }
            var shortages = json.createArrayNode();
            wanted.forEach((sku, q) -> {
                int available = stock.getOrDefault(sku, DEFAULT_STOCK);
                if (available < q) {
                    shortages.add(json.createObjectNode().put("sku", sku).put("requested", q)
                            .put("available", available));
                }
            });
            if (!shortages.isEmpty()) {
                ObjectNode p = json.createObjectNode().put("code", "out-of-stock").put("status", 409);
                p.set("shortages", shortages);
                return new Stored(409, p.toString());
            }
            wanted.forEach((sku, q) -> stock.put(sku, stock.getOrDefault(sku, DEFAULT_STOCK) - q));
            Reservation r = new Reservation("R-%06d".formatted(++reservationSeq), o.id, wanted);
            reservations.put(r.id, r);
            o.reservationId = r.id;
            return new Stored(201, reservationJson(r).toString());
        }
        if (method.equals("POST") && (m = CONFIRM.matcher(path)).matches()) {
            Order o = ordersById.get(m.group(1));
            if (o == null) {
                return new Stored(404, problem("not-found", "No order " + m.group(1)));
            }
            if (!o.status.equals("CONFIRMED")) {
                if (!o.status.equals("CREATED") || o.reservationId == null) {
                    return new Stored(409, problem("invalid-state", "Order is " + o.status));
                }
                o.status = "CONFIRMED";
                o.version++;
                reservations.get(o.reservationId).status = "CONSUMED";
            }
            return new Stored(200, orderJson(o).toString());
        }
        if (method.equals("POST") && (m = CANCEL.matcher(path)).matches()) {
            Order o = ordersById.get(m.group(1));
            if (o == null) {
                return new Stored(404, problem("not-found", "No order " + m.group(1)));
            }
            if (o.status.equals("CONFIRMED")) {
                return new Stored(409, problem("invalid-state", "Order is CONFIRMED"));
            }
            if (!o.status.equals("CANCELLED")) {
                o.status = "CANCELLED";
                o.version++;
            }
            return new Stored(200, orderJson(o).toString());
        }
        if (method.equals("POST") && (m = RELEASE.matcher(path)).matches()) {
            Reservation r = reservations.get(m.group(1));
            if (r == null) {
                return new Stored(404, problem("not-found", "No reservation " + m.group(1)));
            }
            if (r.status.equals("CONSUMED")) {
                return new Stored(409, problem("invalid-state", "Reservation is CONSUMED"));
            }
            if (r.status.equals("HELD")) {
                r.status = "RELEASED";
                r.quantities.forEach((sku, q) -> stock.merge(sku, q, Integer::sum));
            }
            return new Stored(200, json.createObjectNode().put("reservationId", r.id).put("status", r.status)
                    .toString());
        }
        return new Stored(404, problem("not-found", method + " " + path));
    }

    private ObjectNode orderJson(Order o) {
        return json.createObjectNode().put("id", o.id).put("externalRef", o.externalRef).put("status", o.status)
                .put("totalMinor", o.totalMinor).put("currency", o.currency).put("version", o.version);
    }

    private ObjectNode reservationJson(Reservation r) {
        ObjectNode n = json.createObjectNode().put("reservationId", r.id).put("status", r.status);
        n.set("lines", json.createArrayNode());
        return n;
    }

    private String problem(String code, String detail) {
        return json.createObjectNode().put("code", code).put("detail", detail).toString();
    }
}
