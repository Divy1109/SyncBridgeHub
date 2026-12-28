package dev.syncbridge.fixtures;

import com.github.tomakehurst.wiremock.WireMockServer;
import dev.syncbridge.erp.adapter.sqs.ErpCommandPoller;
import dev.syncbridge.erp.api.CommandOutcome;
import dev.syncbridge.erp.api.ErpCommandType;
import dev.syncbridge.erp.port.CommandOutcomeListener;
import dev.syncbridge.platform.api.AuditActor;
import dev.syncbridge.platform.api.FlowControl;
import dev.syncbridge.platform.domain.FlowId;
import dev.syncbridge.saga.application.SagaOutcomeHandler;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import dev.syncbridge.erp.adapter.resilience.ErpResilience;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.Message;
import software.amazon.awssdk.services.sqs.model.MessageSystemAttributeName;

/**
 * ERP adapter tests (T-3.5): the QUE-01 poller against ElasticMQ, the ERP stubbed in WireMock ({@code "erp"}), and a
 * recording {@link CommandOutcomeListener} for every command type. The poller is driven by hand ({@code pollOnce})
 * unless a test starts it.
 */
@TestPropertySource(properties = {
        "syncbridge.erp.commands.enabled=true",
        "syncbridge.erp.commands.auto-start=false",
        "syncbridge.erp.commands.wait-seconds=1",
        "syncbridge.erp.commands.workers=3",
        "syncbridge.erp.commands.idle-poll=20ms",
        "syncbridge.erp.commands.retry-delays=1s",
        "syncbridge.erp.api-key=test-only-erp-key"})
@Import(AbstractErpIT.ListenerConfig.class)
public abstract class AbstractErpIT extends AbstractOutboxIT {

    protected static final String API_KEY = "test-only-erp-key";

    @Autowired
    protected ErpCommandPoller poller;
    @Autowired
    protected RecordingListener outcomes;
    /** Replaced so the recording listener can own every command type; the mock handles none. */
    @MockitoBean
    SagaOutcomeHandler sagaOutcomes;
    /** Likewise the sync module's MSG-07 owner and {@code EnsureCustomer} observer. */
    @MockitoBean
    dev.syncbridge.sync.application.CustomerCommandOutcomes customerOutcomes;
    @Autowired
    protected FlowControl flows;
    protected final WireMockServer erp = TestWireMock.server("erp");

    @DynamicPropertySource
    static void erpUrl(DynamicPropertyRegistry r) {
        r.add("syncbridge.erp.base-url", () -> TestWireMock.baseUrl("erp") + "/erp/v1");
    }

    @Autowired
    protected ErpResilience resilience;

    @BeforeEach
    void resetErp() {
        resilience.breaker().reset();
        TestWireMock.reset("erp");
        outcomes.clear();
    }

    @AfterEach
    void resumeDispatch() {
        poller.stop();
        if (!flows.get(FlowId.ERP_DISPATCH).running()) {
            flows.change(FlowId.ERP_DISPATCH, true, "test resume", AuditActor.system("test"),
                    flows.get(FlowId.ERP_DISPATCH).version());
        }
    }

    /** A docs/12 §4.2 envelope as the outbox would write it. */
    protected static String envelope(UUID commandId, String type, String aggregateId, String payload) {
        return """
                {"messageId":"%s","commandId":"%s","type":"%s","schemaVersion":1,"occurredAt":"2026-12-12T09:41:05Z",
                 "correlationId":"0193b8e2-7c41-7a10-9a8e-2f4c5d6e7f80","causationRef":"test:%s","replayOf":null,
                 "aggregate":{"type":"order","id":"%s"},"payload":%s}"""
                .formatted(commandId, commandId, type, commandId, aggregateId, payload);
    }

    /** Sends straight to QUE-01 with its own deduplication ID (so a repeat is a real second delivery). */
    protected static void sendCommand(String group, String body) {
        try (SqsClient sqs = TestQueues.client()) {
            String url = sqs.getQueueUrl(b -> b.queueName(TestQueues.COMMANDS)).queueUrl();
            sqs.sendMessage(b -> b.queueUrl(url).messageGroupId(group)
                    .messageDeduplicationId(UUID.randomUUID().toString()).messageBody(body));
        }
    }

    protected static List<Message> drain(String queue) {
        List<Message> all = new ArrayList<>();
        try (SqsClient sqs = TestQueues.client()) {
            String url = sqs.getQueueUrl(b -> b.queueName(queue)).queueUrl();
            List<Message> batch;
            do {
                batch = sqs.receiveMessage(b -> b.queueUrl(url).maxNumberOfMessages(10).waitTimeSeconds(1)
                        .visibilityTimeout(0).messageAttributeNames("All")
                        .messageSystemAttributeNames(MessageSystemAttributeName.ALL)).messages();
                all.addAll(batch);
                batch.forEach(m -> sqs.deleteMessage(d -> d.queueUrl(url).receiptHandle(m.receiptHandle())));
            } while (!batch.isEmpty());
        }
        return all;
    }

    /** Messages in the queue, visible or in flight (ElasticMQ attribute counts). */
    protected static int queued(String queue) {
        try (SqsClient sqs = TestQueues.client()) {
            String url = sqs.getQueueUrl(b -> b.queueName(queue)).queueUrl();
            var a = sqs.getQueueAttributes(b -> b.queueUrl(url).attributeNames(
                    software.amazon.awssdk.services.sqs.model.QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES,
                    software.amazon.awssdk.services.sqs.model.QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES_NOT_VISIBLE))
                    .attributes();
            return a.values().stream().mapToInt(Integer::parseInt).sum();
        }
    }

    protected void pauseDispatch() {
        flows.change(FlowId.ERP_DISPATCH, false, "test pause", AuditActor.system("test"),
                flows.get(FlowId.ERP_DISPATCH).version());
    }

    /** Records outcomes in arrival order; can be told to fail the next N calls (TX-05 rollback). */
    public static class RecordingListener implements CommandOutcomeListener {

        private final List<CommandOutcome> received = new CopyOnWriteArrayList<>();
        private final AtomicInteger failNext = new AtomicInteger();

        @Override
        public Set<ErpCommandType> handles() {
            return EnumSet.allOf(ErpCommandType.class);
        }

        @Override
        public boolean onOutcome(CommandOutcome outcome) {
            if (failNext.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
                throw new IllegalStateException("listener told to fail");
            }
            received.add(outcome);
            return true;
        }

        public List<CommandOutcome> all() {
            return List.copyOf(received);
        }

        public void failNext(int n) {
            failNext.set(n);
        }

        void clear() {
            received.clear();
            failNext.set(0);
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class ListenerConfig {
        @Bean
        RecordingListener recordingOutcomeListener() {
            return new RecordingListener();
        }
    }
}
