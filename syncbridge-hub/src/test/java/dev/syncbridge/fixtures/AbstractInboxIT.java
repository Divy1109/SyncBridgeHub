package dev.syncbridge.fixtures;

import dev.syncbridge.messaging.api.InboxSource;
import dev.syncbridge.messaging.api.InboxStatus;
import dev.syncbridge.messaging.api.InboxWriter;
import dev.syncbridge.messaging.api.NewInboxEvent;
import dev.syncbridge.platform.api.AuditActor;
import dev.syncbridge.platform.api.FlowControl;
import dev.syncbridge.platform.domain.FlowId;
import dev.syncbridge.sync.application.InboxProcessor;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Inbox processing tests (T-3.2): the real processor against PostgreSQL; events are stored the way the listener stores
 * them (InboxWriter, TX-01 shape). The processor does not start with the context; tests start it or drive claims.
 */
@TestPropertySource(properties = {
        "syncbridge.inbox.enabled=true",
        "syncbridge.inbox.auto-start=false",
        "syncbridge.inbox.idle-poll=20ms",
        "syncbridge.sync.integration-user-id=" + AbstractInboxIT.INTEGRATION_USER,
        "syncbridge.inbox.retry-delays=10ms"})
public abstract class AbstractInboxIT extends AbstractHubIT {

    /** Synthetic integration user the hub writes as. */
    public static final String INTEGRATION_USER = "005J0000009SyncAAA";
    public static final String UI_ORIGIN = "com/salesforce/api/soap/66.0;client=SalesforceUI";
    public static final String HUB_ORIGIN = "com/salesforce/api/rest/66.0;client=SyncBridge";

    @Autowired
    protected InboxProcessor processor;
    @Autowired
    protected InboxWriter inbox;
    @Autowired
    protected TransactionTemplate tx;
    @Autowired
    protected JdbcClient jdbc;
    @Autowired
    protected FlowControl flows;

    @AfterEach
    void stopProcessor() {
        processor.stop();
        if (!flows.get(FlowId.INBOX_PROCESSING).running()) { // through the API, so the 2 s flow cache is invalidated
            flows.change(FlowId.INBOX_PROCESSING, true, "test resume", AuditActor.system("test"),
                    flows.get(FlowId.INBOX_PROCESSING).version());
        }
    }

    /** One synthetic Account CDC event, as the listener's mapper would store it. */
    public record AccountEvent(String eventId, String accountId, String changeType, Instant commitTs,
                               @Nullable String commitUser, @Nullable String changeOrigin, @Nullable String name,
                               @Nullable String street, @Nullable String city, List<String> changedFields) {

        public static AccountEvent rename(String eventId, String accountId, Instant commitTs, String name) {
            return new AccountEvent(eventId, accountId, "UPDATE", commitTs, Northwind.USER_SUBMITTER, UI_ORIGIN, name,
                    null, null, List.of("Name"));
        }

        public static AccountEvent address(String eventId, String accountId, Instant commitTs, String user,
                                           String origin, String street, String city) {
            return new AccountEvent(eventId, accountId, "UPDATE", commitTs, user, origin, null, street, city,
                    List.of("ShippingAddress.Street", "ShippingAddress.City"));
        }

        String payload() {
            String address = street == null ? "" : """
                    ,"ShippingAddress":{"Street":"%s","City":"%s","StateCode":"MH","PostalCode":"411001",
                     "CountryCode":"IN"}""".formatted(street, city);
            String nameField = name == null ? "" : ",\"Name\":\"" + name + "\"";
            return """
                    {"ChangeEventHeader":{"entityName":"Account","recordIds":["%s"],"changeType":"%s",
                     "commitTimestamp":%d,"commitUser":"%s"}%s%s}""".formatted(accountId, changeType,
                    commitTs.toEpochMilli(), commitUser, nameField, address);
        }
    }

    protected long store(AccountEvent e) {
        NewInboxEvent row = new NewInboxEvent(InboxSource.SF_CDC, e.eventId(), "/data/AccountChangeEvent", null,
                "account", e.accountId(), e.changeType(), e.commitTs(), null, e.commitUser(), e.changeOrigin(),
                e.changedFields(), "AccountChangeEvent-v1", e.payload(), UUID.randomUUID(), InboxStatus.RECEIVED,
                null, null);
        return storeRow(row);
    }

    protected long storeRow(NewInboxEvent row) {
        tx.executeWithoutResult(s -> inbox.store(List.of(row)));
        return jdbc.sql("SELECT id FROM messaging.inbox_event WHERE source = :s AND event_id = :e")
                .param("s", row.source().name()).param("e", row.eventId()).query(Long.class).single();
    }

    protected String status(long id) {
        return jdbc.sql("SELECT status FROM messaging.inbox_event WHERE id = :id").param("id", id)
                .query(String.class).single();
    }

    protected @Nullable String note(long id) {
        return jdbc.sql("SELECT outcome_note FROM messaging.inbox_event WHERE id = :id").param("id", id)
                .query(String.class).optional().orElse(null);
    }

    /** A separate connection as the migrator, e.g. to hold row locks the way a long transaction elsewhere would. */
    protected static Connection migratorConnection() throws SQLException {
        return DriverManager.getConnection(TestDatabase.jdbcUrl(), TestDatabase.MIGRATOR,
                TestDatabase.TEST_PASSWORD_MIGRATOR);
    }

    protected void pauseInboxFlow() {
        flows.change(FlowId.INBOX_PROCESSING, false, "test pause", AuditActor.system("test"),
                flows.get(FlowId.INBOX_PROCESSING).version());
    }

    protected long recordVersion(String accountId) {
        return jdbc.sql("SELECT version FROM sync.sync_record WHERE entity = 'account' AND sf_id = :id")
                .param("id", accountId).query(Long.class).single();
    }
}
