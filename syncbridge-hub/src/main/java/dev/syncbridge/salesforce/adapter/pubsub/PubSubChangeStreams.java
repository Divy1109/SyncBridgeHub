package dev.syncbridge.salesforce.adapter.pubsub;

import com.google.protobuf.ByteString;
import com.salesforce.eventbus.protobuf.ConsumerEvent;
import com.salesforce.eventbus.protobuf.FetchRequest;
import com.salesforce.eventbus.protobuf.FetchResponse;
import com.salesforce.eventbus.protobuf.PubSubGrpc;
import com.salesforce.eventbus.protobuf.ReplayPreset;
import dev.syncbridge.ingest.port.ChangeStream;
import dev.syncbridge.ingest.port.ChangeStreamHandler;
import dev.syncbridge.ingest.port.ChangeStreamPort;
import dev.syncbridge.ingest.port.ReplayId;
import dev.syncbridge.ingest.port.StartPosition;
import dev.syncbridge.ingest.port.StreamEvent;
import dev.syncbridge.platform.domain.ErrorCode;
import dev.syncbridge.platform.domain.SyncBridgeException;
import dev.syncbridge.salesforce.application.SalesforceTokenProvider;
import io.grpc.Channel;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.ClientCallStreamObserver;
import io.grpc.stub.ClientResponseObserver;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import org.apache.avro.generic.GenericRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * {@link ChangeStreamPort} over the Salesforce Pub/Sub API (CMP-10, docs/12 §2.2): one bidirectional
 * {@code Subscribe} stream per call, events decoded with the cached Avro schema, explicit flow control through
 * {@link ChangeStream#request}. Reconnect and back-off belong to the listener (T-2.5); this class reports how a
 * stream ended, already classified.
 */
public class PubSubChangeStreams implements ChangeStreamPort {

    private static final Logger log = LoggerFactory.getLogger(PubSubChangeStreams.class);
    private final Channel channel;
    private final SalesforceTokenProvider tokens;
    private final SchemaCache schemas;

    public PubSubChangeStreams(Channel channel, SalesforceTokenProvider tokens) {
        this.channel = channel;
        this.tokens = tokens;
        this.schemas = new SchemaCache(() -> PubSubGrpc.newBlockingStub(channel)
                .withCallCredentials(SessionCredentials.current(tokens)));
    }

    @Override
    public ChangeStream subscribe(String topic, StartPosition start, int initialRequest, ChangeStreamHandler handler) {
        SessionCredentials credentials = SessionCredentials.current(tokens);
        Stream stream = new Stream(topic, handler, credentials);
        PubSubGrpc.newStub(channel).withCallCredentials(credentials).subscribe(stream);
        FetchRequest.Builder first = FetchRequest.newBuilder().setTopicName(topic).setNumRequested(initialRequest);
        switch (start.kind()) {
            case LATEST -> first.setReplayPreset(ReplayPreset.LATEST);
            case EARLIEST -> first.setReplayPreset(ReplayPreset.EARLIEST);
            case CUSTOM -> first.setReplayPreset(ReplayPreset.CUSTOM)
                    .setReplayId(ByteString.copyFrom(start.replayId() == null ? new byte[0] : start.replayId().bytes()));
        }
        stream.send(first.build());
        return stream;
    }

    private final class Stream implements ClientResponseObserver<FetchRequest, FetchResponse>, ChangeStream {

        private final String topic;
        private final ChangeStreamHandler handler;
        private final SessionCredentials credentials;
        private final AtomicBoolean closed = new AtomicBoolean();
        private volatile ClientCallStreamObserver<FetchRequest> requests;

        Stream(String topic, ChangeStreamHandler handler, SessionCredentials credentials) {
            this.topic = topic;
            this.handler = handler;
            this.credentials = credentials;
        }

        @Override
        public void beforeStart(ClientCallStreamObserver<FetchRequest> requestStream) {
            this.requests = requestStream;
        }

        synchronized void send(FetchRequest request) {
            if (!closed.get()) {
                requests.onNext(request);
            }
        }

        @Override
        public void request(int n) {
            send(FetchRequest.newBuilder().setTopicName(topic).setNumRequested(n).build());
        }

        @Override
        public void cancel() {
            if (closed.compareAndSet(false, true)) {
                requests.cancel("cancelled by listener", null);
            }
        }

        @Override
        public void onNext(FetchResponse response) {
            if (closed.get()) {
                return;
            }
            ReplayId latest = ReplayId.of(response.getLatestReplayId().toByteArray());
            if (response.getEventsCount() == 0) {
                handler.onKeepAlive(latest);
                return;
            }
            List<StreamEvent> events = new ArrayList<>(response.getEventsCount());
            for (ConsumerEvent e : response.getEventsList()) {
                events.add(decode(e));
            }
            handler.onEvents(events, latest);
        }

        private StreamEvent decode(ConsumerEvent e) {
            String schemaId = e.getEvent().getSchemaId();
            ReplayId replayId = ReplayId.of(e.getReplayId().toByteArray());
            try {
                GenericRecord record = AvroJson.decode(schemas.get(schemaId), e.getEvent().getPayload().toByteArray());
                ChangedFieldBitmaps.decodeHeader(record); // FC-47
                String json = AvroJson.toJson(record);
                return new StreamEvent(topic, e.getEvent().getId(), replayId, schemaId, json, null);
            } catch (Exception decodeFailure) {
                log.warn("cannot decode event {} on {} (schema {}): {}", e.getEvent().getId(), topic, schemaId,
                        decodeFailure.toString());
                return new StreamEvent(topic, e.getEvent().getId(), replayId, schemaId, null,
                        ErrorCode.DESERIALIZATION_FAILED + ": " + decodeFailure.getMessage());
            }
        }

        @Override
        public void onError(Throwable t) {
            if (closed.getAndSet(true)) {
                return;
            }
            fail(classify(t));
        }

        @Override
        public void onCompleted() {
            if (!closed.getAndSet(true)) {
                fail(new SyncBridgeException(ErrorCode.SF_5XX, "server closed the stream on " + topic));
            }
        }

        private void fail(SyncBridgeException e) {
            log.warn("Pub/Sub stream on {} ended: {} {}", topic, e.code(), e.getMessage());
            handler.onFailure(e);
        }

        private SyncBridgeException classify(Throwable t) {
            Status status = t instanceof StatusRuntimeException s ? s.getStatus() : Status.fromThrowable(t);
            String description = status.getDescription() == null ? "" : status.getDescription();
            return switch (status.getCode()) {
                case UNAUTHENTICATED -> {
                    tokens.invalidate(credentials.session());
                    yield new SyncBridgeException(ErrorCode.SF_AUTH, "Pub/Sub rejected the token: " + description, t);
                }
                case INVALID_ARGUMENT, NOT_FOUND, FAILED_PRECONDITION ->
                        description.toLowerCase(Locale.ROOT).contains("replay")
                                ? new SyncBridgeException(ErrorCode.SF_REPLAY_INVALID, description, t)
                                : new SyncBridgeException(ErrorCode.SF_VALIDATION, status.getCode() + " " + description, t);
                case DEADLINE_EXCEEDED -> new SyncBridgeException(ErrorCode.SF_TIMEOUT, description, t);
                case RESOURCE_EXHAUSTED -> new SyncBridgeException(ErrorCode.SF_LIMIT_EXCEEDED, description, t);
                default -> new SyncBridgeException(ErrorCode.SF_5XX, status.getCode() + " " + description, t);
            };
        }
    }
}
