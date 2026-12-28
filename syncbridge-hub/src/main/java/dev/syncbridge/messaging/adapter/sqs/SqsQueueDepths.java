package dev.syncbridge.messaging.adapter.sqs;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import dev.syncbridge.messaging.api.QueueDepths;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.services.sqs.SqsAsyncClient;
import software.amazon.awssdk.services.sqs.model.QueueAttributeName;

/**
 * {@code ApproximateNumberOfMessages} of the two ERP queues, cached 30 s (API-01). Display only, never used for a
 * decision (ADR-0019); an SQS error shows as unknown.
 */
public class SqsQueueDepths implements QueueDepths {

    private static final Logger log = LoggerFactory.getLogger(SqsQueueDepths.class);

    private final SqsAsyncClient sqs;
    private final String commands;
    private final String events;
    private final Cache<String, Depths> cache = Caffeine.newBuilder().expireAfterWrite(Duration.ofSeconds(30)).build();

    public SqsQueueDepths(SqsAsyncClient sqs, String commandsQueue, String eventsQueue) {
        this.sqs = sqs;
        this.commands = commandsQueue;
        this.events = eventsQueue;
    }

    @Override
    public Depths visible() {
        return cache.get("depths", k -> new Depths(depth(commands), depth(events)));
    }

    private @Nullable Long depth(String queue) {
        try {
            String url = sqs.getQueueUrl(b -> b.queueName(queue)).get(2, TimeUnit.SECONDS).queueUrl();
            String n = sqs.getQueueAttributes(b -> b.queueUrl(url)
                            .attributeNames(QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES))
                    .get(2, TimeUnit.SECONDS).attributes().get(QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES);
            return n == null ? null : Long.parseLong(n);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Exception e) {
            log.debug("queue depth of {} unknown: {}", queue, e.toString());
            return null;
        }
    }
}
