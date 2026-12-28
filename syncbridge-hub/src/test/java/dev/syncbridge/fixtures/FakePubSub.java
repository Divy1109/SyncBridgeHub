package dev.syncbridge.fixtures;

import com.google.protobuf.ByteString;
import com.salesforce.eventbus.protobuf.ConsumerEvent;
import com.salesforce.eventbus.protobuf.FetchRequest;
import com.salesforce.eventbus.protobuf.FetchResponse;
import com.salesforce.eventbus.protobuf.ProducerEvent;
import com.salesforce.eventbus.protobuf.PubSubGrpc;
import com.salesforce.eventbus.protobuf.ReplayPreset;
import com.salesforce.eventbus.protobuf.SchemaInfo;
import com.salesforce.eventbus.protobuf.SchemaRequest;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.Server;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.ServerInterceptors;
import io.grpc.Status;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.stub.ServerCallStreamObserver;
import io.grpc.stub.StreamObserver;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.avro.Schema;
import org.apache.avro.generic.GenericData;
import org.apache.avro.generic.GenericDatumWriter;
import org.apache.avro.generic.GenericRecord;
import org.apache.avro.io.BinaryEncoder;
import org.apache.avro.io.EncoderFactory;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * In-process gRPC fake of the Salesforce Pub/Sub API (ADR-0015) that replays the synthetic recordings in
 * {@code src/test/resources/recorded/}. It honours replay presets, {@code num_requested} flow control and
 * {@code GetSchema}, checks the auth headers, and injects the failures of docs/17 §4: dropped streams (FC-12),
 * duplicate deliveries (FC-07), expired replay IDs (FC-02), rejected tokens (FC-18), keep-alives.
 */
public final class FakePubSub implements AutoCloseable {

    public static final String ORDER_CHANNEL = "/event/SB_Order_Submitted__e";
    public static final String ACCOUNT_CHANNEL = "/data/AccountChangeEvent";
    public static final String OPPORTUNITY_CHANNEL = "/data/OpportunityChangeEvent";
    static final Metadata.Key<String> ACCESS_TOKEN = Metadata.Key.of("accesstoken", Metadata.ASCII_STRING_MARSHALLER);
    static final Metadata.Key<String> INSTANCE_URL = Metadata.Key.of("instanceurl", Metadata.ASCII_STRING_MARSHALLER);
    static final Metadata.Key<String> TENANT_ID = Metadata.Key.of("tenantid", Metadata.ASCII_STRING_MARSHALLER);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** One stored event. */
    public record Recorded(long replayId, String eventId, byte[] payload) {
    }

    private record Topic(String name, String schemaId, Schema schema, List<Recorded> events) {
    }

    private final Map<String, Topic> topics = new ConcurrentHashMap<>();
    private final Map<String, Schema> schemasById = new ConcurrentHashMap<>();
    private final List<Sub> subscriptions = new CopyOnWriteArrayList<>();
    private final Set<String> rejectedTokens = ConcurrentHashMap.newKeySet();
    private final AtomicInteger getSchemaCalls = new AtomicInteger();
    private final AtomicInteger subscribeCalls = new AtomicInteger();
    private final AtomicReference<@Nullable Metadata> lastHeaders = new AtomicReference<>();
    private final AtomicReference<@Nullable Status> failNextSubscribe = new AtomicReference<>();
    private volatile int dropAfterEvents = -1;
    private volatile boolean duplicateDeliveries;
    private volatile long oldestRetained = 0;
    private volatile int maxPerResponse = 25;
    private volatile boolean ignoreReplayIdOnce;
    private final String name = InProcessServerBuilder.generateName();
    private final Server server;
    private final ManagedChannel channel;

    public FakePubSub() {
        loadTopic(ORDER_CHANNEL, "SB_Order_Submitted__e", "order-submitted.jsonl");
        loadTopic(ACCOUNT_CHANNEL, "AccountChangeEvent", "account-changes.jsonl");
        loadTopic(OPPORTUNITY_CHANNEL, "OpportunityChangeEvent", "opportunity-changes.jsonl");
        try {
            server = InProcessServerBuilder.forName(name)
                    .addService(ServerInterceptors.intercept(new Service(), new AuthCheck())).build().start();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        channel = InProcessChannelBuilder.forName(name).build();
    }

    public ManagedChannel channel() {
        return channel;
    }

    // ---- recorded data --------------------------------------------------------------------------------------

    public List<Recorded> events(String topic) {
        return List.copyOf(topic(topic).events());
    }

    public static byte[] replayId(long value) {
        return ByteBuffer.allocate(Long.BYTES).putLong(value).array();
    }

    public static long replayValue(byte[] replayId) {
        return replayId.length == Long.BYTES ? ByteBuffer.wrap(replayId).getLong() : -1;
    }

    /** Appends events to a topic (generated load) and delivers them to open subscriptions with demand. */
    public void publish(String topic, long replayId, String eventId, String payloadJson) {
        Topic t = topic(topic);
        t.events().add(new Recorded(replayId, eventId, encode(t.schema(), JSON.readTree(payloadJson))));
        subscriptions.stream().filter(s -> s.topic.equals(topic)).forEach(Sub::deliver);
    }

    /** Appends a payload that does not match the schema (POISON). */
    public void publishGarbage(String topic, long replayId, String eventId) {
        topic(topic).events().add(new Recorded(replayId, eventId, new byte[] {(byte) 0xff, 1, 2}));
        subscriptions.stream().filter(s -> s.topic.equals(topic)).forEach(Sub::deliver);
    }

    // ---- fault injection ------------------------------------------------------------------------------------

    /** FC-12: every open and future stream is closed with UNAVAILABLE after it delivered {@code n} events. */
    public void dropStreamsAfter(int n) {
        dropAfterEvents = n;
    }

    /** FC-07: every event is sent twice. */
    public void duplicateDeliveries(boolean on) {
        duplicateDeliveries = on;
    }

    /** FC-02: replay IDs older than {@code replayId} are outside retention and rejected. */
    public void retainFrom(long replayId) {
        oldestRetained = replayId;
    }

    public void failNextSubscribe(Status status) {
        failNextSubscribe.set(status);
    }

    /** FC-18: calls with this access token are rejected with UNAUTHENTICATED. */
    public void rejectToken(String token) {
        rejectedTokens.add(token);
    }

    /** At-least-once redelivery: the next CUSTOM subscription starts from the oldest retained event (FC-03). */
    public void redeliverFromStartOnNextSubscribe() {
        ignoreReplayIdOnce = true;
    }

    public void maxEventsPerResponse(int n) {
        maxPerResponse = n;
    }

    /** Sends an empty response (keep-alive) carrying the topic's latest replay ID to every open stream on it. */
    public void keepAlive(String topic) {
        subscriptions.stream().filter(s -> s.topic.equals(topic)).forEach(Sub::keepAlive);
    }

    /** Ends every open stream as Salesforce does on maintenance. */
    public void closeAllStreams(Status status) {
        subscriptions.forEach(s -> s.fail(status));
    }

    // ---- observations ---------------------------------------------------------------------------------------

    public int getSchemaCalls() {
        return getSchemaCalls.get();
    }

    public int subscribeCalls() {
        return subscribeCalls.get();
    }

    public int openStreams() {
        return (int) subscriptions.stream().filter(s -> !s.done).count();
    }

    public @Nullable String lastHeader(String key) {
        Metadata m = lastHeaders.get();
        return m == null ? null : m.get(Metadata.Key.of(key, Metadata.ASCII_STRING_MARSHALLER));
    }

    @Override
    public void close() {
        channel.shutdownNow();
        server.shutdownNow();
    }

    // ---- implementation -------------------------------------------------------------------------------------

    private Topic topic(String name) {
        return Objects.requireNonNull(topics.get(name), () -> "unknown topic " + name);
    }

    private void loadTopic(String topic, String schemaName, String eventsFile) {
        Schema schema = new Schema.Parser().parse(resource("recorded/schemas/" + schemaName + ".avsc"));
        String schemaId = schemaName + "-v1";
        schemasById.put(schemaId, schema);
        List<Recorded> events = new CopyOnWriteArrayList<>();
        for (String line : resource("recorded/events/" + eventsFile).split("\n")) {
            if (line.isBlank()) {
                continue;
            }
            JsonNode n = JSON.readTree(line);
            events.add(new Recorded(n.path("replayId").asLong(), n.path("eventId").asString(),
                    encode(schema, n.path("payload"))));
        }
        topics.put(topic, new Topic(topic, schemaId, schema, events));
    }

    private static String resource(String path) {
        try (var in = FakePubSub.class.getClassLoader().getResourceAsStream(path)) {
            Objects.requireNonNull(in, path);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static byte[] encode(Schema schema, JsonNode json) {
        try {
            GenericRecord record = (GenericRecord) toAvro(schema, json);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            BinaryEncoder enc = EncoderFactory.get().binaryEncoder(out, null);
            new GenericDatumWriter<GenericRecord>(schema).write(record, enc);
            enc.flush();
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static @Nullable Object toAvro(Schema s, @Nullable JsonNode n) {
        return switch (s.getType()) {
            case UNION -> {
                if (n == null || n.isMissingNode() || n.isNull()) {
                    yield null;
                }
                Schema branch = s.getTypes().stream().filter(t -> t.getType() != Schema.Type.NULL).findFirst()
                        .orElseThrow();
                yield toAvro(branch, n);
            }
            case RECORD -> {
                GenericData.Record r = new GenericData.Record(s);
                for (Schema.Field f : s.getFields()) {
                    JsonNode child = n == null ? null : n.get(f.name());
                    r.put(f.name(), child == null && f.hasDefaultValue() ? null : toAvro(f.schema(), child));
                }
                yield r;
            }
            case ARRAY -> {
                List<Object> list = new ArrayList<>();
                if (n != null) {
                    n.forEach(e -> list.add(toAvro(s.getElementType(), e)));
                }
                yield list;
            }
            case ENUM -> new GenericData.EnumSymbol(s, Objects.requireNonNull(n).asString());
            case STRING -> Objects.requireNonNull(n).asString();
            case LONG -> Objects.requireNonNull(n).asLong();
            case INT -> Objects.requireNonNull(n).asInt();
            case DOUBLE -> Objects.requireNonNull(n).asDouble();
            case BOOLEAN -> Objects.requireNonNull(n).asBoolean();
            default -> throw new IllegalArgumentException("unsupported Avro type in recordings: " + s.getType());
        };
    }

    private final class AuthCheck implements ServerInterceptor {
        @Override
        public <Q, A> ServerCall.Listener<Q> interceptCall(ServerCall<Q, A> call, Metadata headers,
                                                          ServerCallHandler<Q, A> next) {
            lastHeaders.set(headers);
            String token = headers.get(ACCESS_TOKEN);
            if (token == null || headers.get(INSTANCE_URL) == null || headers.get(TENANT_ID) == null) {
                call.close(Status.UNAUTHENTICATED.withDescription("missing auth headers"), new Metadata());
                return new ServerCall.Listener<>() { };
            }
            if (rejectedTokens.contains(token)) {
                call.close(Status.UNAUTHENTICATED.withDescription("token expired"), new Metadata());
                return new ServerCall.Listener<>() { };
            }
            return next.startCall(call, headers);
        }
    }

    private final class Service extends PubSubGrpc.PubSubImplBase {
        @Override
        public void getSchema(SchemaRequest request, StreamObserver<SchemaInfo> obs) {
            getSchemaCalls.incrementAndGet();
            Schema schema = schemasById.get(request.getSchemaId());
            if (schema == null) {
                obs.onError(Status.NOT_FOUND.withDescription("schema " + request.getSchemaId()).asRuntimeException());
                return;
            }
            obs.onNext(SchemaInfo.newBuilder().setSchemaId(request.getSchemaId()).setSchemaJson(schema.toString())
                    .build());
            obs.onCompleted();
        }

        @Override
        public StreamObserver<FetchRequest> subscribe(StreamObserver<FetchResponse> responses) {
            subscribeCalls.incrementAndGet();
            Sub sub = new Sub((ServerCallStreamObserver<FetchResponse>) responses);
            Status fail = failNextSubscribe.getAndSet(null);
            if (fail != null) {
                sub.fail(fail);
            }
            return sub;
        }
    }

    private final class Sub implements StreamObserver<FetchRequest> {
        private final ServerCallStreamObserver<FetchResponse> out;
        private String topic = "";
        private int cursor;
        private int pending;
        private int delivered;
        private volatile boolean done;

        Sub(ServerCallStreamObserver<FetchResponse> out) {
            this.out = out;
            out.setOnCancelHandler(() -> done = true);
        }

        @Override
        public synchronized void onNext(FetchRequest req) {
            if (done) {
                return;
            }
            if (topic.isEmpty()) {
                if (!topics.containsKey(req.getTopicName())) {
                    fail(Status.NOT_FOUND.withDescription("topic " + req.getTopicName()));
                    return;
                }
                topic = req.getTopicName();
                List<Recorded> events = topic(topic).events();
                if (req.getReplayPreset() == ReplayPreset.EARLIEST) {
                    cursor = indexAfter(events, oldestRetained - 1);
                } else if (req.getReplayPreset() == ReplayPreset.CUSTOM) {
                    long after = replayValue(req.getReplayId().toByteArray());
                    if (ignoreReplayIdOnce) {
                        ignoreReplayIdOnce = false;
                        after = Math.max(oldestRetained - 1, 0);
                    } else if (after < oldestRetained - 1 || after < 0) {
                        fail(Status.INVALID_ARGUMENT.withDescription(
                                "The Replay ID validation failed. Ensure the Replay ID is valid."));
                        return;
                    }
                    cursor = indexAfter(events, after);
                } else {
                    cursor = events.size();
                }
                subscriptions.add(this);
            }
            pending += req.getNumRequested();
            deliver();
        }

        private int indexAfter(List<Recorded> events, long replayId) {
            int i = 0;
            while (i < events.size() && events.get(i).replayId() <= replayId) {
                i++;
            }
            return i;
        }

        synchronized void deliver() {
            List<Recorded> events = topic(topic).events();
            while (!done && pending > 0 && cursor < events.size()) {
                FetchResponse.Builder batch = FetchResponse.newBuilder();
                int inBatch = 0;
                while (pending > 0 && cursor < events.size() && inBatch < maxPerResponse) {
                    if (dropAfterEvents >= 0 && delivered >= dropAfterEvents) {
                        if (inBatch > 0) {
                            send(batch);
                        }
                        fail(Status.UNAVAILABLE.withDescription("stream reset by fake after " + delivered + " events"));
                        return;
                    }
                    Recorded r = events.get(cursor++);
                    ConsumerEvent e = event(r);
                    batch.addEvents(e);
                    if (duplicateDeliveries) {
                        batch.addEvents(e);
                    }
                    batch.setLatestReplayId(ByteString.copyFrom(replayId(r.replayId())));
                    pending--;
                    delivered++;
                    inBatch++;
                }
                send(batch);
            }
        }

        synchronized void keepAlive() {
            List<Recorded> events = topic(topic).events();
            long latest = events.isEmpty() ? 0 : events.getLast().replayId();
            send(FetchResponse.newBuilder().setLatestReplayId(ByteString.copyFrom(replayId(latest))));
        }

        private ConsumerEvent event(Recorded r) {
            return ConsumerEvent.newBuilder().setReplayId(ByteString.copyFrom(replayId(r.replayId())))
                    .setEvent(ProducerEvent.newBuilder().setId(r.eventId()).setSchemaId(topic(topic).schemaId())
                            .setPayload(ByteString.copyFrom(r.payload()))).build();
        }

        private void send(FetchResponse.Builder b) {
            if (!done) {
                out.onNext(b.setPendingNumRequested(pending).build());
            }
        }

        synchronized void fail(Status status) {
            if (!done) {
                done = true;
                subscriptions.remove(this);
                out.onError(status.asRuntimeException());
            }
        }

        @Override
        public void onError(Throwable t) {
            done = true;
            subscriptions.remove(this);
        }

        @Override
        public synchronized void onCompleted() {
            if (!done) {
                done = true;
                subscriptions.remove(this);
                out.onCompleted();
            }
        }
    }

    /** Iterates replay values of a topic, for assertions. */
    public List<Long> replayValues(String topic) {
        List<Long> out = new ArrayList<>();
        for (Iterator<Recorded> it = topic(topic).events().iterator(); it.hasNext(); ) {
            out.add(it.next().replayId());
        }
        return out;
    }
}
