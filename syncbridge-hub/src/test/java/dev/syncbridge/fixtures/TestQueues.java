package dev.syncbridge.fixtures;

import java.net.URI;
import java.util.List;
import java.util.Map;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.QueueAttributeName;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

/**
 * One ElasticMQ container per test JVM with the four FIFO queues of ADR-0003 (QUE-01–QUE-04), DLQ redrive after
 * 10 receives. ElasticMQ needs no credentials; the SDK gets placeholder values.
 */
public final class TestQueues {

    public static final String COMMANDS = "syncbridge-erp-commands.fifo";
    public static final String COMMANDS_DLQ = "syncbridge-erp-commands-dlq.fifo";
    public static final String EVENTS = "syncbridge-erp-events.fifo";
    public static final String EVENTS_DLQ = "syncbridge-erp-events-dlq.fifo";
    public static final List<String> ALL = List.of(COMMANDS, COMMANDS_DLQ, EVENTS, EVENTS_DLQ);

    @SuppressWarnings("resource")
    private static final GenericContainer<?> CONTAINER = new GenericContainer<>("softwaremill/elasticmq-native:1.6.14")
            .withExposedPorts(9324).waitingFor(Wait.forListeningPort());

    private TestQueues() {
    }

    public static synchronized String endpoint() {
        if (!CONTAINER.isRunning()) {
            CONTAINER.start();
            createQueues();
        }
        return "http://" + CONTAINER.getHost() + ":" + CONTAINER.getMappedPort(9324);
    }

    /** The host port ElasticMQ listens on (for a Toxiproxy proxy in front of it). */
    public static int hostPort() {
        endpoint();
        return CONTAINER.getMappedPort(9324);
    }

    public static SqsClient client() {
        return SqsClient.builder().endpointOverride(URI.create(endpoint())).region(Region.AP_SOUTH_1)
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("local", "local")))
                .build();
    }

    /** Removes every message from every queue (between tests). */
    public static void purgeAll() {
        try (SqsClient sqs = client()) {
            for (String q : ALL) {
                sqs.purgeQueue(b -> b.queueUrl(sqs.getQueueUrl(g -> g.queueName(q)).queueUrl()));
            }
        }
    }

    private static void createQueues() {
        try (SqsClient sqs = client()) {
            for (String dlq : List.of(COMMANDS_DLQ, EVENTS_DLQ)) {
                sqs.createQueue(b -> b.queueName(dlq).attributes(fifo(Map.of())));
            }
            createWithDlq(sqs, COMMANDS, COMMANDS_DLQ);
            createWithDlq(sqs, EVENTS, EVENTS_DLQ);
        }
    }

    private static void createWithDlq(SqsClient sqs, String queue, String dlq) {
        String dlqArn = sqs.getQueueAttributes(b -> b.queueUrl(sqs.getQueueUrl(g -> g.queueName(dlq)).queueUrl())
                .attributeNames(QueueAttributeName.QUEUE_ARN)).attributes().get(QueueAttributeName.QUEUE_ARN);
        sqs.createQueue(b -> b.queueName(queue).attributes(fifo(Map.of(
                QueueAttributeName.VISIBILITY_TIMEOUT, "60",
                QueueAttributeName.REDRIVE_POLICY,
                "{\"deadLetterTargetArn\":\"" + dlqArn + "\",\"maxReceiveCount\":\"10\"}"))));
    }

    private static Map<QueueAttributeName, String> fifo(Map<QueueAttributeName, String> extra) {
        java.util.HashMap<QueueAttributeName, String> m = new java.util.HashMap<>(extra);
        m.put(QueueAttributeName.FIFO_QUEUE, "true");
        m.put(QueueAttributeName.CONTENT_BASED_DEDUPLICATION, "false");
        return m;
    }
}
