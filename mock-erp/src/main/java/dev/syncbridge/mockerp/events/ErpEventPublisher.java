package dev.syncbridge.mockerp.events;

import dev.syncbridge.mockerp.persistence.ErpOutboxRepository;
import dev.syncbridge.mockerp.persistence.ErpOutboxRepository.Pending;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.services.sqs.SqsAsyncClient;
import software.amazon.awssdk.services.sqs.model.MessageAttributeValue;
import software.amazon.awssdk.services.sqs.model.SendMessageBatchRequestEntry;
import software.amazon.awssdk.services.sqs.model.SendMessageBatchResponse;

/**
 * Publishes ERP-09 rows to {@code syncbridge-erp-events.fifo} (QUE-03), head of group first, deduplicated by
 * {@code eventId}. Single instance (ERP-09 "simplified"); the hub's inbox tolerates duplicates either way.
 */
public class ErpEventPublisher {

    private static final Logger log = LoggerFactory.getLogger(ErpEventPublisher.class);
    private final ErpOutboxRepository outbox;
    private final SqsAsyncClient sqs;
    private final String queueName;
    private volatile String queueUrl;

    public ErpEventPublisher(ErpOutboxRepository outbox, SqsAsyncClient sqs, String queueName) {
        this.outbox = outbox;
        this.sqs = sqs;
        this.queueName = queueName;
    }

    /** Sends one batch of group heads; returns how many were published. */
    public int publishOnce() {
        List<Pending> heads = outbox.heads(10);
        if (heads.isEmpty()) {
            return 0;
        }
        List<SendMessageBatchRequestEntry> entries = heads.stream().map(p -> SendMessageBatchRequestEntry.builder()
                .id(Long.toString(p.id()))
                .messageGroupId(p.groupId())
                .messageDeduplicationId(p.deduplicationId())
                .messageBody(p.body())
                .messageAttributes(Map.of("type", text(p.type()), "schemaVersion", text("1"),
                        "eventId", text(p.eventId().toString())))
                .build()).toList();
        SendMessageBatchResponse response;
        try {
            response = sqs.sendMessageBatch(b -> b.queueUrl(url()).entries(entries)).get(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return 0;
        } catch (Exception e) {
            log.warn("ERP event publish failed: {}", e.toString());
            heads.forEach(p -> outbox.failed(p.id()));
            return 0;
        }
        response.successful().forEach(s -> outbox.published(Long.parseLong(s.id())));
        response.failed().forEach(f -> outbox.failed(Long.parseLong(f.id())));
        return response.successful().size();
    }

    private String url() {
        if (queueUrl == null) {
            queueUrl = sqs.getQueueUrl(b -> b.queueName(queueName)).join().queueUrl();
        }
        return queueUrl;
    }

    private static MessageAttributeValue text(String v) {
        return MessageAttributeValue.builder().dataType("String").stringValue(v).build();
    }
}
