package dev.syncbridge.erp.adapter.sqs;

import dev.syncbridge.erp.application.ErpEventIntake;
import dev.syncbridge.platform.api.FlowControl;
import dev.syncbridge.platform.domain.FlowId;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.services.sqs.SqsAsyncClient;
import software.amazon.awssdk.services.sqs.model.Message;
import software.amazon.awssdk.services.sqs.model.MessageAttributeValue;
import software.amazon.awssdk.services.sqs.model.MessageSystemAttributeName;

/**
 * {@code ErpEventConsumer} of WF-07 on QUE-03: each group's messages in order into the inbox; a poison message goes to
 * QUE-04 at once and is deleted, so the rest of its group continues (FC-23); a store failure leaves the message for
 * SQS redelivery with back-off and makes the rest of the group visible again. Flow {@code erp-event-intake} paused →
 * no receive.
 */
public class ErpEventPoller {

    public record Settings(String queue, String deadLetterQueue, int maxMessages, int waitSeconds,
                           Duration callTimeout, List<Duration> retryDelays) {
    }

    private static final Logger log = LoggerFactory.getLogger(ErpEventPoller.class);
    private final SqsAsyncClient sqs;
    private final ErpEventIntake intake;
    private final FlowControl flows;
    private final Settings settings;
    private volatile String queueUrl;
    private volatile String dlqUrl;

    public ErpEventPoller(SqsAsyncClient sqs, ErpEventIntake intake, FlowControl flows, Settings settings) {
        this.sqs = sqs;
        this.intake = intake;
        this.flows = flows;
        this.settings = settings;
    }

    /** One receive and its processing; returns the number of messages received. */
    public int pollOnce() {
        if (!flows.isRunning(FlowId.ERP_EVENT_INTAKE)) {
            return 0;
        }
        List<Message> messages = sqs.receiveMessage(b -> b.queueUrl(queueUrl()).maxNumberOfMessages(settings.maxMessages())
                        .waitTimeSeconds(settings.waitSeconds()).messageAttributeNames("All")
                        .messageSystemAttributeNames(MessageSystemAttributeName.MESSAGE_GROUP_ID,
                                MessageSystemAttributeName.APPROXIMATE_RECEIVE_COUNT))
                .join().messages();
        Map<String, List<Message>> byGroup = new LinkedHashMap<>();
        for (Message m : messages) {
            byGroup.computeIfAbsent(group(m), g -> new ArrayList<>()).add(m);
        }
        byGroup.values().forEach(this::processGroup);
        return messages.size();
    }

    private void processGroup(List<Message> group) {
        for (int i = 0; i < group.size(); i++) {
            Message m = group.get(i);
            int receiveCount = receiveCount(m);
            ErpEventIntake.Result r;
            try {
                r = intake.accept(m.body(), receiveCount, m.messageId());
            } catch (RuntimeException e) {
                log.warn("ERP event {} not stored (receive {}): {}", m.messageId(), receiveCount, e.toString());
                visibility(m, settings.retryDelays().get(Math.min(receiveCount, settings.retryDelays().size()) - 1));
                group.subList(i + 1, group.size()).forEach(rest -> visibility(rest, Duration.ZERO));
                return;
            }
            if (r == ErpEventIntake.Result.POISON) {
                deadLetter(m);
            }
            delete(m);
        }
    }

    private void deadLetter(Message m) {
        var attributes = new LinkedHashMap<>(m.messageAttributes());
        attributes.put("failureCode", MessageAttributeValue.builder().dataType("String")
                .stringValue("DESERIALIZATION_FAILED").build());
        sqs.sendMessage(b -> b.queueUrl(dlqUrl()).messageBody(m.body()).messageGroupId(group(m))
                        .messageDeduplicationId(m.messageId()).messageAttributes(attributes))
                .orTimeout(settings.callTimeout().toMillis(), TimeUnit.MILLISECONDS).join();
    }

    private void delete(Message m) {
        sqs.deleteMessage(b -> b.queueUrl(queueUrl()).receiptHandle(m.receiptHandle()))
                .orTimeout(settings.callTimeout().toMillis(), TimeUnit.MILLISECONDS).join();
    }

    private void visibility(Message m, Duration delay) {
        sqs.changeMessageVisibility(b -> b.queueUrl(queueUrl()).receiptHandle(m.receiptHandle())
                        .visibilityTimeout((int) Math.min(delay.toSeconds(), 43_200)))
                .orTimeout(settings.callTimeout().toMillis(), TimeUnit.MILLISECONDS).join();
    }

    private static String group(Message m) {
        return m.attributes().getOrDefault(MessageSystemAttributeName.MESSAGE_GROUP_ID, "");
    }

    private static int receiveCount(Message m) {
        try {
            return Math.max(1, Integer.parseInt(m.attributes().getOrDefault(
                    MessageSystemAttributeName.APPROXIMATE_RECEIVE_COUNT, "1")));
        } catch (NumberFormatException e) {
            return 1;
        }
    }

    private String queueUrl() {
        if (queueUrl == null) {
            queueUrl = sqs.getQueueUrl(b -> b.queueName(settings.queue())).join().queueUrl();
        }
        return queueUrl;
    }

    private String dlqUrl() {
        if (dlqUrl == null) {
            dlqUrl = sqs.getQueueUrl(b -> b.queueName(settings.deadLetterQueue())).join().queueUrl();
        }
        return dlqUrl;
    }
}
