package dev.syncbridge.fixtures;

import com.github.tomakehurst.wiremock.WireMockServer;
import dev.syncbridge.platform.api.AuditActor;
import dev.syncbridge.platform.api.FlowControl;
import dev.syncbridge.platform.domain.FlowId;
import dev.syncbridge.salesforce.domain.SalesforceSession;
import dev.syncbridge.salesforce.port.TokenMinter;
import dev.syncbridge.sfwriter.api.SfWriteOutcome;
import dev.syncbridge.sfwriter.api.SfWriteQueue;
import dev.syncbridge.sfwriter.api.SfWriteRequest;
import dev.syncbridge.sfwriter.port.WriteLane;
import dev.syncbridge.sfwriter.api.WriteOrigin;
import dev.syncbridge.sfwriter.application.SfWriter;
import dev.syncbridge.sfwriter.port.SfWriteOutcomeListener;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Salesforce writer tests (T-3.7): the writer against WireMock ({@code "salesforce"}) with a fake token minter (no keys
 * involved), driven by hand with {@code pollOnce}. A recording listener takes the {@code OPERATOR} origin.
 */
@TestPropertySource(properties = {
        "syncbridge.writer.enabled=true",
        "syncbridge.writer.auto-start=false"})
@Import(AbstractWriterIT.WriterTestConfig.class)
public abstract class AbstractWriterIT extends AbstractHubIT {

    protected static final String COMPOSITE = "/services/data/v66.0/composite/sobjects";
    protected static final UUID CORRELATION = UUID.fromString("0193b8e2-7c41-7a10-9a8e-2f4c5d6e7f80");

    @Autowired
    protected SfWriter writer;
    @Autowired
    protected SfWriteQueue queue;
    @Autowired
    protected RecordingWriteListener outcomes;
    @Autowired
    protected TransactionTemplate tx;
    @Autowired
    protected JdbcClient jdbc;
    @Autowired
    protected FlowControl flows;
    protected final WireMockServer sf = TestWireMock.server("salesforce");

    @BeforeEach
    void resetSalesforce() {
        TestWireMock.reset("salesforce");
        outcomes.received.clear();
    }

    @AfterEach
    void resumeWrites() {
        if (!flows.get(FlowId.SF_WRITE).running()) {
            flows.change(FlowId.SF_WRITE, true, "test resume", AuditActor.system("test"),
                    flows.get(FlowId.SF_WRITE).version());
        }
    }

    protected long enqueue(String sobject, String id, Map<String, @Nullable Object> fields, String ref) {
        return enqueue(sobject, id, fields, ref, WriteLane.LIVE);
    }

    protected long enqueue(String sobject, String id, Map<String, @Nullable Object> fields, String ref,
                           WriteLane lane) {
        Long rowId = tx.execute(s -> queue.enqueue(new SfWriteRequest(sobject, id, fields, lane,
                new WriteOrigin(WriteOrigin.Kind.OPERATOR, ref, true), CORRELATION)));
        return rowId == null ? -1 : rowId;
    }

    protected Map<String, Object> row(long id) {
        return jdbc.sql("""
                SELECT status, attempts, sf_error_code, fields::text AS fields, next_attempt_at > now() AS later
                  FROM sfwriter.sf_write_request WHERE id = :id""").param("id", id).query().singleRow();
    }

    /** Records outcomes for the {@code OPERATOR} origin. */
    public static class RecordingWriteListener implements SfWriteOutcomeListener {

        final List<SfWriteOutcome> received = new CopyOnWriteArrayList<>();

        @Override
        public Set<WriteOrigin.Kind> origins() {
            return Set.of(WriteOrigin.Kind.OPERATOR);
        }

        @Override
        public void onWriteOutcome(SfWriteOutcome outcome) {
            received.add(outcome);
        }

        public List<SfWriteOutcome> all() {
            return List.copyOf(received);
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class WriterTestConfig {

        @Bean
        RecordingWriteListener recordingWriteListener() {
            return new RecordingWriteListener();
        }

        @Bean
        @Primary
        TokenMinter fakeTokenMinter() {
            return () -> new SalesforceSession("test-access-token", TestWireMock.baseUrl("salesforce"),
                    "00DJ0000000SyncAAA", Instant.now());
        }
    }
}
