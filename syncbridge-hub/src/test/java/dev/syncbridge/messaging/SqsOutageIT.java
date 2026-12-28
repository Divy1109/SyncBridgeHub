package dev.syncbridge.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.syncbridge.fixtures.AbstractOutboxIT;
import dev.syncbridge.fixtures.TestQueues;
import dev.syncbridge.fixtures.TestToxiproxy;
import dev.syncbridge.messaging.adapter.sqs.SqsQueuePublisher;
import dev.syncbridge.messaging.api.Destination;
import dev.syncbridge.messaging.application.OutboxRelay;
import eu.rekawek.toxiproxy.Proxy;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.sqs.SqsAsyncClient;
import software.amazon.awssdk.services.sqs.model.Message;

/**
 * FC-13: SQS unreachable (Toxiproxy between the relay and ElasticMQ disabled). The 5-minute outage of docs/17 is
 * scaled to a few seconds of relay rounds; what matters is that the outbox holds every message and the relay keeps
 * group order once SQS is back.
 */
class SqsOutageIT extends AbstractOutboxIT {

    private static final Proxy SQS_PROXY = TestToxiproxy.proxyToHost("elasticmq", TestQueues.hostPort());

    @AfterEach
    void reconnect() throws Exception {
        SQS_PROXY.enable();
    }

    @Test
    void outboxDrainsInOrderAfterOutage() throws Exception { // TS-113, FC-13, FR-20, NFR-03
        try (SqsAsyncClient viaProxy = SqsAsyncClient.builder()
                .endpointOverride(URI.create(TestToxiproxy.endpoint(SQS_PROXY))).region(Region.AP_SOUTH_1)
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("local", "local")))
                .overrideConfiguration(ClientOverrideConfiguration.builder().apiCallTimeout(Duration.ofSeconds(2))
                        .build()).build()) {
            OutboxRelay relay = relay("outage-relay", Duration.ofSeconds(30), new SqsQueuePublisher(viaProxy,
                    Map.of(Destination.ERP_COMMANDS, TestQueues.COMMANDS), Duration.ofSeconds(2)));
            List<String> groups = List.of("order:006J00000O00000001", "order:006J00000O00000002",
                    "order:006J00000O00000003");
            SQS_PROXY.disable();

            for (int seq = 1; seq <= 4; seq++) {
                for (String g : groups) {
                    append(g, "CreateSalesOrder", seq);
                }
            }
            for (int round = 0; round < 5; round++) {
                relay.pollOnce();
            }
            for (String g : groups) { // the business keeps writing during the outage
                append(g, "CreateSalesOrder", 5);
            }
            await().atMost(Duration.ofSeconds(10)).until(() -> {
                relay.pollOnce();
                return jdbc.sql("SELECT min(attempts) FROM messaging.outbox_event WHERE published_at IS NULL"
                        + " AND (message_group_id, id) IN (SELECT message_group_id, min(id) FROM"
                        + " messaging.outbox_event GROUP BY message_group_id)").query(Integer.class).single() >= 3;
            });

            assertThat(unpublished()).as("nothing lost while SQS is away").isEqualTo(15);
            assertThat(jdbc.sql("SELECT count(*) FROM messaging.outbox_event WHERE attempts > 0 AND published_at IS NULL"
                    + " AND id NOT IN (SELECT min(id) FROM messaging.outbox_event GROUP BY message_group_id)")
                    .query(Long.class).single()).as("only each group's head was tried (head-of-group)").isZero();

            SQS_PROXY.enable();
            await().atMost(Duration.ofSeconds(20)).until(() -> {
                relay.pollOnce();
                return unpublished() == 0;
            });

            List<Message> received = receiveCommands(15);
            Map<String, List<Integer>> byGroup = new LinkedHashMap<>();
            for (Message m : received) {
                byGroup.computeIfAbsent(group(m), g -> new ArrayList<>())
                        .add(Integer.parseInt(m.body().replaceAll("(?s).*\"seq\":\\s*(\\d+).*", "$1")));
            }
            assertThat(received).hasSize(15);
            assertThat(byGroup).hasSize(3).allSatisfy((g, seqs) -> assertThat(seqs).as(g)
                    .containsExactly(1, 2, 3, 4, 5));
        }
    }
}
