package dev.syncbridge.messaging.adapter.sqs;

import dev.syncbridge.messaging.api.Destination;
import dev.syncbridge.messaging.port.QueuePublisher;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import software.amazon.awssdk.services.sqs.SqsAsyncClient;
import software.amazon.awssdk.services.sqs.model.MessageAttributeValue;
import software.amazon.awssdk.services.sqs.model.SendMessageBatchRequestEntry;
import software.amazon.awssdk.services.sqs.model.SendMessageBatchResponse;

/** {@code SendMessageBatch} to the FIFO queues of ADR-0003 with the attributes of docs/12 §4.1; 5 s call timeout. */
public class SqsQueuePublisher implements QueuePublisher {

    private final SqsAsyncClient sqs;
    private final Map<Destination, String> queueNames;
    private final Duration timeout;
    private final Map<Destination, String> urls = new ConcurrentHashMap<>();

    public SqsQueuePublisher(SqsAsyncClient sqs, Map<Destination, String> queueNames, Duration timeout) {
        this.sqs = sqs;
        this.queueNames = Map.copyOf(queueNames);
        this.timeout = timeout;
    }

    @Override
    public List<Result> send(Destination destination, List<Outgoing> batch) {
        List<SendMessageBatchRequestEntry> entries = batch.stream().map(o -> SendMessageBatchRequestEntry.builder()
                .id(o.entryId())
                .messageGroupId(o.groupId())
                .messageDeduplicationId(o.deduplicationId())
                .messageBody(o.body())
                .messageAttributes(Map.of(
                        "type", text(o.type()),
                        "schemaVersion", text("1"),
                        "correlationId", text(o.correlationId().toString()),
                        "commandId", text(o.commandId().toString())))
                .build()).toList();
        SendMessageBatchResponse response;
        try {
            response = sqs.sendMessageBatch(b -> b.queueUrl(url(destination)).entries(entries))
                    .get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while sending to " + destination, e);
        } catch (Exception e) {
            throw new IllegalStateException("SendMessageBatch to " + destination + " failed: " + e, e);
        }
        List<Result> results = new ArrayList<>();
        response.successful().forEach(s -> results.add(new Result(s.id(), s.messageId(), null)));
        response.failed().forEach(f -> results.add(new Result(f.id(), null, f.code() + ": " + f.message())));
        return results;
    }

    /** Looked up outside {@code computeIfAbsent}: a blocking call in a map compute pins the carrier (docs/18 §5). */
    private String url(Destination d) {
        String known = urls.get(d);
        if (known != null) {
            return known;
        }
        String fetched = sqs.getQueueUrl(b -> b.queueName(queueNames.get(d))).join().queueUrl();
        String raced = urls.putIfAbsent(d, fetched);
        return raced == null ? fetched : raced;
    }

    private static MessageAttributeValue text(String value) {
        return MessageAttributeValue.builder().dataType("String").stringValue(value).build();
    }
}
