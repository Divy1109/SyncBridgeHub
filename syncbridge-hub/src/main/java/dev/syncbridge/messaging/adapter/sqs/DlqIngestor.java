package dev.syncbridge.messaging.adapter.sqs;

import dev.syncbridge.messaging.application.DlqIngestService;
import dev.syncbridge.messaging.port.DlqRepository;
import dev.syncbridge.platform.api.LeaseService;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.services.sqs.SqsAsyncClient;
import software.amazon.awssdk.services.sqs.model.Message;
import software.amazon.awssdk.services.sqs.model.MessageSystemAttributeName;

/**
 * {@code DlqIngestor} of WF-12 under lease {@code dlq-ingestor}: receives from QUE-02 and QUE-04, stores each message
 * in ENT-14 and deletes it only after that commit; a failed ingest leaves the message in the DLQ (alarm on DLQ age).
 * Gauge {@code syncbridge.dlq.open}.
 */
public class DlqIngestor {

    public record Settings(List<String> queues, int maxMessages, Duration leaseTtl, Duration callTimeout) {
    }

    private static final Logger log = LoggerFactory.getLogger(DlqIngestor.class);
    private final SqsAsyncClient sqs;
    private final DlqIngestService ingest;
    private final DlqRepository dlq;
    private final LeaseService leases;
    private final Settings settings;
    private final AtomicLong open = new AtomicLong();
    private final Map<String, String> urls = new ConcurrentHashMap<>();

    public DlqIngestor(SqsAsyncClient sqs, DlqIngestService ingest, DlqRepository dlq, LeaseService leases,
                       MeterRegistry meters, Settings settings) {
        this.sqs = sqs;
        this.ingest = ingest;
        this.dlq = dlq;
        this.leases = leases;
        this.settings = settings;
        meters.gauge("syncbridge.dlq.open", open);
    }

    public void tick() {
        try {
            if (leases.tryAcquire("dlq-ingestor", settings.leaseTtl()).isPresent()) {
                pollOnce();
            }
        } catch (RuntimeException e) {
            log.warn("DLQ ingest failed: {}", e.toString());
        }
    }

    /** One receive per DLQ; returns the number of messages stored. */
    public int pollOnce() {
        int stored = 0;
        for (String queue : settings.queues()) {
            String url = url(queue);
            List<Message> messages = sqs.receiveMessage(b -> b.queueUrl(url).maxNumberOfMessages(settings.maxMessages())
                            .waitTimeSeconds(0).messageAttributeNames("All")
                            .messageSystemAttributeNames(MessageSystemAttributeName.ALL))
                    .orTimeout(settings.callTimeout().toMillis(), TimeUnit.MILLISECONDS).join().messages();
            for (Message m : messages) {
                Map<String, String> attributes = new HashMap<>();
                m.attributes().forEach((k, v) -> attributes.put(k.toString(), v));
                m.messageAttributes().forEach((k, v) -> {
                    if (v.stringValue() != null) {
                        attributes.put(k, v.stringValue());
                    }
                });
                try {
                    if (ingest.ingest(new DlqIngestService.Received(queue, m.messageId(),
                            m.attributes().get(MessageSystemAttributeName.MESSAGE_GROUP_ID),
                            m.attributes().get(MessageSystemAttributeName.MESSAGE_DEDUPLICATION_ID), m.body(),
                            attributes))) {
                        stored++;
                    }
                    sqs.deleteMessage(b -> b.queueUrl(url).receiptHandle(m.receiptHandle()))
                            .orTimeout(settings.callTimeout().toMillis(), TimeUnit.MILLISECONDS).join();
                } catch (RuntimeException e) {
                    log.warn("DLQ message {} on {} not ingested: {}", m.messageId(), queue, e.toString());
                }
            }
        }
        open.set(dlq.countOpen());
        return stored;
    }

    /** Looked up outside {@code computeIfAbsent}: a blocking call in a map compute pins the carrier (docs/18 §5). */
    private String url(String queue) {
        String known = urls.get(queue);
        if (known != null) {
            return known;
        }
        String fetched = sqs.getQueueUrl(b -> b.queueName(queue)).join().queueUrl();
        String raced = urls.putIfAbsent(queue, fetched);
        return raced == null ? fetched : raced;
    }
}
