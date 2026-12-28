package dev.syncbridge.mockerp;

import static org.assertj.core.api.Assertions.assertThat;

import dev.syncbridge.mockerp.events.ErpEventPublisher;
import dev.syncbridge.mockerp.persistence.ErpOutboxRepository;
import dev.syncbridge.mockerp.service.ErpEvents;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.sqs.SqsAsyncClient;
import software.amazon.awssdk.services.sqs.model.Message;
import software.amazon.awssdk.services.sqs.model.QueueAttributeName;

/** ERP-09 → QUE-03: the ERP outbox is published head of group first, deduplicated by eventId (TS-026 events part). */
class ErpEventPublisherIT extends AbstractMockErpIT {

    static final String QUEUE = "syncbridge-erp-events.fifo";

    @SuppressWarnings("resource")
    static final GenericContainer<?> ELASTICMQ = new GenericContainer<>("softwaremill/elasticmq-native:1.6.14")
            .withExposedPorts(9324).waitingFor(Wait.forListeningPort());
    static SqsAsyncClient sqs;

    @Autowired
    ErpEvents events;
    @Autowired
    ErpOutboxRepository outbox;
    @Autowired
    TransactionTemplate tx;

    @BeforeAll
    static void queue() {
        ELASTICMQ.start();
        sqs = SqsAsyncClient.builder()
                .endpointOverride(URI.create("http://" + ELASTICMQ.getHost() + ":" + ELASTICMQ.getMappedPort(9324)))
                .region(Region.AP_SOUTH_1)
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("local", "local")))
                .build();
        sqs.createQueue(b -> b.queueName(QUEUE).attributes(Map.of(QueueAttributeName.FIFO_QUEUE, "true",
                QueueAttributeName.CONTENT_BASED_DEDUPLICATION, "false"))).join();
    }

    @AfterAll
    static void close() {
        sqs.close();
        ELASTICMQ.stop();
    }

    void emit(String group, int seq) {
        tx.executeWithoutResult(s -> events.emit("SalesOrderStatusChanged", group, "sales_order", group,
                Map.of("seq", seq)));
    }

    @Test
    void publishesOnlyTheHeadOfEachGroupPerRoundAndKeepsGroupOrder() { // ERP-09, ADR-0002 (ERP side)
        emit("sales-order:SO-000201", 1);
        emit("sales-order:SO-000201", 2);
        emit("sales-order:SO-000201", 3);
        emit("sales-order:SO-000202", 1);
        ErpEventPublisher publisher = new ErpEventPublisher(outbox, sqs, QUEUE);

        List<Integer> rounds = new ArrayList<>();
        int n;
        while ((n = publisher.publishOnce()) > 0) {
            rounds.add(n);
        }

        assertThat(rounds).containsExactly(2, 1, 1);
        assertThat(jdbc.sql("SELECT count(*) FROM erp.erp_outbox WHERE published_at IS NULL").query(Long.class)
                .single()).isZero();
        List<Message> received = receiveAll(4);
        assertThat(received.stream().filter(m -> m.attributes().get(
                        software.amazon.awssdk.services.sqs.model.MessageSystemAttributeName.MESSAGE_GROUP_ID)
                        .equals("sales-order:SO-000201"))
                .map(m -> m.body().replaceAll("(?s).*\"seq\":\\s*(\\d+).*", "$1")).toList())
                .containsExactly("1", "2", "3");
        assertThat(received).allSatisfy(m -> assertThat(m.messageAttributes()).containsKeys("type", "eventId"));
    }

    @Test
    void aFailedSendLeavesTheRowUnpublishedAndCountsTheAttempt() { // ERP-09 retry
        emit("sales-order:SO-000203", 1);
        ErpEventPublisher broken = new ErpEventPublisher(outbox, sqs, "no-such-queue.fifo");

        assertThat(broken.publishOnce()).isZero();

        assertThat(jdbc.sql("SELECT published_at IS NULL AS pending, attempts FROM erp.erp_outbox").query().singleRow())
                .containsEntry("pending", true).containsEntry("attempts", 1);
    }

    private List<Message> receiveAll(int expected) {
        String url = sqs.getQueueUrl(b -> b.queueName(QUEUE)).join().queueUrl();
        List<Message> all = new ArrayList<>();
        for (int i = 0; i < 20 && all.size() < expected; i++) {
            List<Message> batch = sqs.receiveMessage(b -> b.queueUrl(url).maxNumberOfMessages(10).waitTimeSeconds(1)
                    .messageSystemAttributeNames(
                            software.amazon.awssdk.services.sqs.model.MessageSystemAttributeName.MESSAGE_GROUP_ID)
                    .messageAttributeNames("All")).join().messages();
            all.addAll(batch);
            batch.forEach(m -> sqs.deleteMessage(d -> d.queueUrl(url).receiptHandle(m.receiptHandle())).join());
        }
        return all;
    }
}
