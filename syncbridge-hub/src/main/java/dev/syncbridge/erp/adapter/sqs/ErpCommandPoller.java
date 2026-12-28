package dev.syncbridge.erp.adapter.sqs;

import dev.syncbridge.erp.application.ErpCommandHandler;
import dev.syncbridge.erp.application.ErpCommandHandler.Disposition;
import dev.syncbridge.platform.api.FlowControl;
import dev.syncbridge.platform.api.LoopHeartbeats;
import dev.syncbridge.platform.domain.FlowId;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.services.sqs.SqsAsyncClient;
import software.amazon.awssdk.services.sqs.model.Message;
import software.amazon.awssdk.services.sqs.model.MessageSystemAttributeName;

/**
 * {@code ErpCommandConsumer} of WF-06 on QUE-01: {@code workers} loops long-poll the FIFO queue, process each received
 * group's messages in order, and act on the handler's {@link Disposition}: delete, change visibility (retry), or send
 * to the DLQ and delete. When a message of a group is left for retry, the rest of that group in the batch is made
 * visible again at once; SQS FIFO keeps the group blocked until the retried head is done (CR-04). Flow
 * {@code erp-dispatch} paused, or the ERP circuit OPEN (docs/12 §3.3, T-4.1) → no receive, so an outage does not burn
 * receive counts towards the DLQ.
 */
public class ErpCommandPoller {

    public record Settings(String queue, String deadLetterQueue, int workers, int maxMessages, int waitSeconds,
                           Duration idlePoll, Duration callTimeout) {
    }

    private static final Logger log = LoggerFactory.getLogger(ErpCommandPoller.class);
    private static final Duration DRAIN_TIMEOUT = Duration.ofSeconds(10);
    private final SqsAsyncClient sqs;
    private final ErpCommandHandler handler;
    private final FlowControl flows;
    private final BooleanSupplier circuitAllowsPolling;
    private final Settings settings;
    private final LoopHeartbeats heartbeats;
    private final List<ScheduledFuture<?>> loops = new ArrayList<>();
    private final AtomicInteger active = new AtomicInteger();
    private volatile boolean running;
    private volatile String queueUrl;
    private volatile String dlqUrl;

    public ErpCommandPoller(SqsAsyncClient sqs, ErpCommandHandler handler, FlowControl flows,
                            BooleanSupplier circuitAllowsPolling, Settings settings, LoopHeartbeats heartbeats) {
        this.sqs = sqs;
        this.heartbeats = heartbeats;
        this.handler = handler;
        this.flows = flows;
        this.circuitAllowsPolling = circuitAllowsPolling;
        this.settings = settings;
    }

    public synchronized void start(ScheduledExecutorService scheduler) {
        if (running) {
            return;
        }
        running = true;
        for (int i = 0; i < settings.workers(); i++) {
            String name = "erp-commands#" + i;
            loops.add(scheduler.scheduleWithFixedDelay(heartbeats.beating(name, () -> loop(name)), 0,
                    settings.idlePoll().toMillis(), TimeUnit.MILLISECONDS));
        }
    }

    /**
     * Stops receiving and waits until every in-flight receive and its messages are done (at most the long-poll wait
     * plus {@code drainTimeout}), so no message is left received-but-abandoned until its visibility timeout.
     */
    public synchronized void stop() {
        running = false;
        loops.forEach(f -> f.cancel(false));
        loops.clear();
        long deadline = System.nanoTime() + Duration.ofSeconds(settings.waitSeconds()).plus(DRAIN_TIMEOUT).toNanos();
        synchronized (active) {
            while (active.get() > 0 && System.nanoTime() < deadline) {
                try {
                    active.wait(Math.max(1, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
        if (active.get() > 0) {
            log.warn("ERP command poller stopped with {} polls still in flight", active.get());
        }
    }

    public boolean isRunning() {
        return running;
    }

    private void loop(String name) {
        active.incrementAndGet();
        try {
            while (running && pollOnce() > 0) {
                heartbeats.beat(name); // keep receiving while there is work
            }
        } catch (RuntimeException e) {
            log.warn("ERP command poll failed: {}", e.toString());
        } finally {
            synchronized (active) {
                active.decrementAndGet();
                active.notifyAll();
            }
        }
    }

    /** One receive and the processing of what came back; returns the number of messages received. */
    public int pollOnce() {
        if (!flows.isRunning(FlowId.ERP_DISPATCH) || !circuitAllowsPolling.getAsBoolean()) {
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
            Disposition d = handler.handle(m.body(), receiveCount(m), m.messageId());
            switch (d.action()) {
                case DELETE -> delete(m);
                case DEAD_LETTER -> {
                    deadLetter(m, d);
                    delete(m);
                }
                case RETRY -> {
                    visibility(m, d.delay());
                    group.subList(i + 1, group.size()).forEach(rest -> visibility(rest, Duration.ZERO));
                    return;
                }
            }
        }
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

    private void deadLetter(Message m, Disposition d) {
        var attributes = new LinkedHashMap<>(m.messageAttributes());
        attributes.put("failureCode", software.amazon.awssdk.services.sqs.model.MessageAttributeValue.builder()
                .dataType("String").stringValue(String.valueOf(d.code())).build());
        sqs.sendMessage(b -> b.queueUrl(dlqUrl()).messageBody(m.body()).messageGroupId(group(m))
                        .messageDeduplicationId(m.messageId()).messageAttributes(attributes))
                .orTimeout(settings.callTimeout().toMillis(), TimeUnit.MILLISECONDS).join();
    }

    private static String group(Message m) {
        return m.attributes().getOrDefault(MessageSystemAttributeName.MESSAGE_GROUP_ID, "");
    }

    private static int receiveCount(Message m) {
        try {
            return Integer.parseInt(m.attributes().getOrDefault(MessageSystemAttributeName.APPROXIMATE_RECEIVE_COUNT,
                    "1"));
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
