package dev.syncbridge.salesforce.adapter.pubsub;

import static dev.syncbridge.fixtures.FakePubSub.ACCOUNT_CHANNEL;
import static dev.syncbridge.fixtures.FakePubSub.ORDER_CHANNEL;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.syncbridge.fixtures.FakePubSub;
import dev.syncbridge.fixtures.MutableClock;
import dev.syncbridge.ingest.port.ChangeStream;
import dev.syncbridge.ingest.port.ChangeStreamHandler;
import dev.syncbridge.ingest.port.ReplayId;
import dev.syncbridge.ingest.port.StartPosition;
import dev.syncbridge.ingest.port.StreamEvent;
import dev.syncbridge.platform.api.ClockPort;
import dev.syncbridge.platform.domain.ErrorCode;
import dev.syncbridge.platform.domain.SyncBridgeException;
import dev.syncbridge.salesforce.application.SalesforceTokenProvider;
import dev.syncbridge.salesforce.domain.SalesforceSession;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** T-2.4: the Pub/Sub client against the gRPC fake replaying the synthetic recordings (docs/12 §2.2, §6). */
class PubSubClientIT {

    static final Duration WAIT = Duration.ofSeconds(5);
    final JsonMapper json = JsonMapper.builder().build();
    final FakePubSub fake = new FakePubSub();
    final AtomicInteger mints = new AtomicInteger();
    final MutableClock clock = new MutableClock(Instant.parse("2026-12-12T09:41:00Z"));
    final SalesforceTokenProvider tokens = new SalesforceTokenProvider(
            () -> new SalesforceSession("token-" + mints.incrementAndGet(), "https://northwind.example.my.salesforce.com",
                    "00DJ0000000NwTrMAK", clock.instant()),
            new ClockPort() {
                @Override
                public Instant now() {
                    return clock.instant();
                }

                @Override
                public Instant databaseNow() {
                    return clock.instant();
                }
            }, Duration.ofMinutes(60), List.of(), d -> { }, new SimpleMeterRegistry());
    final PubSubChangeStreams streams = new PubSubChangeStreams(fake.channel(), tokens);
    final Recorder recorder = new Recorder();

    @AfterEach
    void close() {
        fake.close();
    }

    @Test
    void replaysRecordedOrderEventsAndDecodesTheSnapshot() { // TS-001 input, MSG-22
        streams.subscribe(ORDER_CHANNEL, StartPosition.earliest(), 100, recorder);

        await().atMost(WAIT).until(() -> recorder.events.size() == 2);
        StreamEvent first = recorder.events.getFirst();
        assertThat(first.eventId()).isEqualTo("9f1c2a7e-0b5d-4e57-8a61-2c3d4e5f6a01");
        assertThat(FakePubSub.replayValue(first.replayId().bytes())).isEqualTo(1001);
        JsonNode payload = json.readTree(first.payloadJson());
        assertThat(payload.path("Opportunity_Id__c").asString()).isEqualTo("006J000000NwTrAIAV");
        JsonNode snapshot = json.readTree(payload.path("Snapshot_Json__c").asString());
        assertThat(snapshot.path("opportunity").path("amountMinor").asLong()).isEqualTo(13_220_000L);
        assertThat(snapshot.path("lines")).hasSize(2);
        assertThat(FakePubSub.replayValue(recorder.latest.getLast().bytes())).isEqualTo(1002);
    }

    @Test
    void decodesCdcHeaderWithSeveralRecordIds() { // docs/12 §2.3 explode input, MSG-20
        streams.subscribe(ACCOUNT_CHANNEL, StartPosition.earliest(), 100, recorder);

        await().atMost(WAIT).until(() -> recorder.events.size() == 4);
        JsonNode header = json.readTree(recorder.events.get(2).payloadJson()).path("ChangeEventHeader");
        assertThat(header.path("changeType").asString()).isEqualTo("UPDATE");
        assertThat(header.path("recordIds")).hasSize(2);
        JsonNode created = json.readTree(recorder.events.getFirst().payloadJson());
        assertThat(created.path("ShippingAddress").path("CountryCode").asString()).isEqualTo("IN");
    }

    @Test
    void deliversOnlyWhatWasRequested() { // docs/12 §2.2 flow control
        ChangeStream stream = streams.subscribe(ACCOUNT_CHANNEL, StartPosition.earliest(), 1, recorder);
        await().atMost(WAIT).until(() -> recorder.events.size() == 1);
        assertThat(recorder.events).hasSize(1);

        stream.request(2);
        await().atMost(WAIT).until(() -> recorder.events.size() == 3);
        stream.request(10);
        await().atMost(WAIT).until(() -> recorder.events.size() == 4);
        assertThat(recorder.events.stream().map(e -> FakePubSub.replayValue(e.replayId().bytes())))
                .containsExactly(2001L, 2002L, 2003L, 2004L);
    }

    @Test
    void resumesAfterAStoredReplayIdAndFetchesEachSchemaOnce() {
        streams.subscribe(ACCOUNT_CHANNEL, StartPosition.after(ReplayId.of(FakePubSub.replayId(2002))), 100, recorder);

        await().atMost(WAIT).until(() -> recorder.events.size() == 2);
        assertThat(recorder.events.getFirst().eventId()).isEqualTo("5b7e8c90-1a2b-4c3d-8e9f-000000002003");
        assertThat(fake.getSchemaCalls()).isEqualTo(1);
    }

    @Test
    void latestStartsAtTheEndAndKeepAliveReportsThePosition() { // docs/12 §2.2 idle channels
        streams.subscribe(ACCOUNT_CHANNEL, StartPosition.latest(), 100, recorder);
        await().atMost(WAIT).until(() -> fake.openStreams() == 1);

        fake.keepAlive(ACCOUNT_CHANNEL);
        await().atMost(WAIT).until(() -> recorder.keepAlives.size() == 1);
        assertThat(FakePubSub.replayValue(recorder.keepAlives.getFirst().bytes())).isEqualTo(2004);
        assertThat(recorder.events).isEmpty();

        fake.publish(ACCOUNT_CHANNEL, 2005, "5b7e8c90-1a2b-4c3d-8e9f-000000002005", """
                {"ChangeEventHeader":{"entityName":"Account","recordIds":["001J000000NwTrAIAQ"],"changeType":"UPDATE",
                 "changeOrigin":"com/salesforce/api/soap/66.0;client=SalesforceUI","transactionKey":"t-5",
                 "sequenceNumber":1,"commitTimestamp":1765540000000,"commitNumber":11000005,
                 "commitUser":"005J0000004AbCdIAK","nulledFields":[],"diffFields":[],"changedFields":["Name"]},
                 "Name":"Northwind Traders Ltd"}""");
        await().atMost(WAIT).until(() -> recorder.events.size() == 1);
    }

    @Test
    void changedFieldBitmapsReachTheHubAsFieldNames() { // FC-47: the org sends ["0xC00000","5-0x09"]
        streams.subscribe(ACCOUNT_CHANNEL, StartPosition.latest(), 100, recorder);
        await().atMost(WAIT).until(() -> fake.openStreams() == 1);

        fake.publish(ACCOUNT_CHANNEL, 2005, "5b7e8c90-1a2b-4c3d-8e9f-000000002005", """
                {"ChangeEventHeader":{"entityName":"Account","recordIds":["001J000000NwTrAIAQ"],"changeType":"UPDATE",
                 "changeOrigin":"com/salesforce/api/soap/66.0","transactionKey":"t-5","sequenceNumber":1,
                 "commitTimestamp":1765540000000,"commitNumber":11000005,"commitUser":"005J0000004AbCdIAK",
                 "nulledFields":["2-0x02"],"diffFields":[],"changedFields":["0x10","2-0x0B"]},
                 "ShippingAddress":{"Street":"45 Demo Logistics Park","PostalCode":"411014"}}""");
        await().atMost(WAIT).until(() -> recorder.events.size() == 1);

        JsonNode header = json.readTree(recorder.events.getFirst().payloadJson()).path("ChangeEventHeader");
        assertThat(header.path("changedFields").valueStream().map(JsonNode::asString)).containsExactly(
                "LastModifiedDate", "ShippingAddress.Street", "ShippingAddress.City", "ShippingAddress.PostalCode");
        assertThat(header.path("nulledFields").valueStream().map(JsonNode::asString))
                .containsExactly("ShippingAddress.City");
    }

    @Test
    void expiredReplayIdIsReportedAsReplayInvalid() { // FC-11 input (TS-111 needs the backfill of T-5.5), FR-04
        fake.retainFrom(2003);

        streams.subscribe(ACCOUNT_CHANNEL, StartPosition.after(ReplayId.of(FakePubSub.replayId(2001))), 100, recorder);

        await().atMost(WAIT).until(() -> recorder.failures.size() == 1);
        assertThat(recorder.failures.getFirst().code()).isEqualTo(ErrorCode.SF_REPLAY_INVALID);
    }

    @Test
    void rejectedTokenIsDroppedSoTheReconnectUsesAFreshOne() { // FC-18 for Pub/Sub, docs/12 §2.2
        fake.rejectToken("token-1");

        streams.subscribe(ACCOUNT_CHANNEL, StartPosition.earliest(), 100, recorder);
        await().atMost(WAIT).until(() -> recorder.failures.size() == 1);
        assertThat(recorder.failures.getFirst().code()).isEqualTo(ErrorCode.SF_AUTH);

        streams.subscribe(ACCOUNT_CHANNEL, StartPosition.earliest(), 100, recorder);
        await().atMost(WAIT).until(() -> recorder.events.size() == 4);
        assertThat(mints).hasValue(2);
        assertThat(fake.lastHeader("accesstoken")).isEqualTo("token-2");
        assertThat(fake.lastHeader("tenantid")).isEqualTo("00DJ0000000NwTrMAK");
    }

    @Test
    void droppedStreamIsReportedAsRetryable() { // FC-12 input
        fake.dropStreamsAfter(3);

        streams.subscribe(ACCOUNT_CHANNEL, StartPosition.earliest(), 100, recorder);

        await().atMost(WAIT).until(() -> recorder.failures.size() == 1);
        assertThat(recorder.events).hasSize(3);
        assertThat(recorder.failures.getFirst().code()).isEqualTo(ErrorCode.SF_5XX);
        assertThat(recorder.failures.getFirst().errorClass().retryable()).isTrue();
    }

    @Test
    void undecodablePayloadIsDeliveredAsPoisonWithItsPosition() { // docs/13 §3.1 POISON
        fake.publishGarbage(ACCOUNT_CHANNEL, 2005, "5b7e8c90-1a2b-4c3d-8e9f-000000002005");

        streams.subscribe(ACCOUNT_CHANNEL, StartPosition.after(ReplayId.of(FakePubSub.replayId(2004))), 100, recorder);

        await().atMost(WAIT).until(() -> recorder.events.size() == 1);
        StreamEvent poison = recorder.events.getFirst();
        assertThat(poison.decoded()).isFalse();
        assertThat(poison.decodeError()).startsWith("DESERIALIZATION_FAILED");
        assertThat(recorder.failures).isEmpty();
    }

    @Test
    void cancelStopsDelivery() {
        ChangeStream stream = streams.subscribe(ACCOUNT_CHANNEL, StartPosition.earliest(), 1, recorder);
        await().atMost(WAIT).until(() -> recorder.events.size() == 1);

        stream.cancel();
        await().atMost(WAIT).until(() -> fake.openStreams() == 0);
        assertThat(recorder.failures).isEmpty();
    }

    static final class Recorder implements ChangeStreamHandler {
        final List<StreamEvent> events = new CopyOnWriteArrayList<>();
        final List<ReplayId> latest = new CopyOnWriteArrayList<>();
        final List<ReplayId> keepAlives = new CopyOnWriteArrayList<>();
        final List<SyncBridgeException> failures = new CopyOnWriteArrayList<>();

        @Override
        public void onEvents(List<StreamEvent> batch, ReplayId latestId) {
            events.addAll(batch);
            latest.add(latestId);
        }

        @Override
        public void onKeepAlive(ReplayId latestId) {
            keepAlives.add(latestId);
        }

        @Override
        public void onFailure(SyncBridgeException failure) {
            failures.add(failure);
        }
    }
}
