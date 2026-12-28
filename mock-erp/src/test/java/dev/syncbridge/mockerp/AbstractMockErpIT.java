package dev.syncbridge.mockerp;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Mock ERP on a random port against its own PostgreSQL 17 (one container per JVM). */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
public abstract class AbstractMockErpIT {

    protected static final String API_KEY = "test-only-erp-key";

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withDatabaseName("erp");

    static {
        POSTGRES.start();
    }

    @LocalServerPort
    protected int port;
    @Autowired
    protected JdbcClient jdbc;
    protected final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();

    @BeforeEach
    void resetErp() {
        jdbc.sql("TRUNCATE erp.customer, erp.sales_order, erp.order_line, erp.reservation, erp.idempotency_record, "
                + "erp.erp_outbox, erp.fault_rule CASCADE").update();
        // seeded catalogue back to V2 values (tests reserve, ship and edit it)
        jdbc.sql("""
                UPDATE erp.stock_item SET reserved = 0, on_hand = CASE product_id WHEN 'P-000101' THEN 50
                       WHEN 'P-000102' THEN 200 WHEN 'P-000103' THEN 6 END""").update();
        jdbc.sql("""
                UPDATE erp.product SET active = true, name = CASE id WHEN 'P-000101' THEN 'Centrifugal pump 100'
                       WHEN 'P-000102' THEN 'Gate valve 20 mm' WHEN 'P-000103' THEN 'Mechanical seal 5' END""")
                .update();
        jdbc.sql("""
                UPDATE erp.price SET list_price_minor = CASE product_id WHEN 'P-000101' THEN 1250000
                       WHEN 'P-000102' THEN 180000 WHEN 'P-000103' THEN 25000 END""").update();
    }

    protected HttpResponse<String> send(String method, String path, String body, UUID idempotencyKey,
                                        Duration timeout) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .timeout(timeout).header("X-ERP-Api-Key", API_KEY).header("Content-Type", "application/json")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body));
        if (idempotencyKey != null) {
            b.header("Idempotency-Key", idempotencyKey.toString());
        }
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    protected HttpResponse<String> send(String method, String path, String body, UUID key) throws Exception {
        return send(method, path, body, key, Duration.ofSeconds(10));
    }
}
