package dev.syncbridge.spike;

import static org.assertj.core.api.Assertions.assertThat;

import com.google.protobuf.ByteString;
import com.salesforce.eventbus.protobuf.ConsumerEvent;
import com.salesforce.eventbus.protobuf.FetchRequest;
import com.salesforce.eventbus.protobuf.FetchResponse;
import com.salesforce.eventbus.protobuf.ProducerEvent;
import com.salesforce.eventbus.protobuf.PubSubGrpc;
import com.salesforce.eventbus.protobuf.SchemaInfo;
import com.salesforce.eventbus.protobuf.SchemaRequest;
import io.grpc.ManagedChannel;
import io.grpc.Server;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.stub.StreamObserver;
import java.io.ByteArrayOutputStream;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.apache.avro.Schema;
import org.apache.avro.generic.GenericData;
import org.apache.avro.generic.GenericDatumReader;
import org.apache.avro.generic.GenericDatumWriter;
import org.apache.avro.generic.GenericRecord;
import org.apache.avro.io.BinaryEncoder;
import org.apache.avro.io.DecoderFactory;
import org.apache.avro.io.EncoderFactory;
import org.junit.jupiter.api.Test;

/**
 * T-1.2 spike, check 4 (docs/09 §10): grpc-java stubs generated from the pinned Pub/Sub proto and Avro
 * decoding work on Java 21 with the Boot 4.2 classpath. Uses an in-process server, no network.
 */
class PubSubGrpcAvroSpikeTest {

    private static final String SCHEMA_JSON = """
            {"type":"record","name":"Spike","namespace":"spike","fields":[
              {"name":"Opportunity_Id__c","type":"string"},{"name":"Schema_Version__c","type":"double"}]}""";

    @Test
    void generatedStubsSubscribeAndAvroPayloadDecodes() throws Exception {
        Schema schema = new Schema.Parser().parse(SCHEMA_JSON);
        GenericRecord rec = new GenericData.Record(schema);
        rec.put("Opportunity_Id__c", "006J000000NwTrAIAV");
        rec.put("Schema_Version__c", 1.0d);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        BinaryEncoder enc = EncoderFactory.get().binaryEncoder(out, null);
        new GenericDatumWriter<GenericRecord>(schema).write(rec, enc);
        enc.flush();
        byte[] payload = out.toByteArray();

        String name = InProcessServerBuilder.generateName();
        Server server = InProcessServerBuilder.forName(name).directExecutor().addService(new PubSubGrpc.PubSubImplBase() {
            @Override
            public void getSchema(SchemaRequest request, StreamObserver<SchemaInfo> obs) {
                obs.onNext(SchemaInfo.newBuilder().setSchemaId(request.getSchemaId()).setSchemaJson(SCHEMA_JSON).build());
                obs.onCompleted();
            }

            @Override
            public StreamObserver<FetchRequest> subscribe(StreamObserver<FetchResponse> obs) {
                return new StreamObserver<>() {
                    @Override public void onNext(FetchRequest req) {
                        obs.onNext(FetchResponse.newBuilder().addEvents(ConsumerEvent.newBuilder()
                                .setReplayId(ByteString.copyFrom(new byte[] {0, 0, 1}))
                                .setEvent(ProducerEvent.newBuilder().setId("evt-1").setSchemaId("s1")
                                        .setPayload(ByteString.copyFrom(payload)))).build());
                    }
                    @Override public void onError(Throwable t) { }
                    @Override public void onCompleted() { obs.onCompleted(); }
                };
            }
        }).build().start();
        ManagedChannel channel = InProcessChannelBuilder.forName(name).directExecutor().build();
        try {
            CompletableFuture<FetchResponse> first = new CompletableFuture<>();
            StreamObserver<FetchRequest> requests = PubSubGrpc.newStub(channel).subscribe(new StreamObserver<>() {
                @Override public void onNext(FetchResponse value) { first.complete(value); }
                @Override public void onError(Throwable t) { first.completeExceptionally(t); }
                @Override public void onCompleted() { }
            });
            requests.onNext(FetchRequest.newBuilder().setTopicName("/event/SB_Order_Submitted__e").setNumRequested(1).build());
            FetchResponse resp = first.get(5, TimeUnit.SECONDS);
            requests.onCompleted();

            SchemaInfo info = PubSubGrpc.newBlockingStub(channel).getSchema(SchemaRequest.newBuilder().setSchemaId("s1").build());
            Schema fetched = new Schema.Parser().parse(info.getSchemaJson());
            GenericRecord decoded = new GenericDatumReader<GenericRecord>(fetched).read(null,
                    DecoderFactory.get().binaryDecoder(resp.getEvents(0).getEvent().getPayload().toByteArray(), null));
            assertThat(decoded.get("Opportunity_Id__c").toString()).isEqualTo("006J000000NwTrAIAV");
            assertThat(resp.getEvents(0).getReplayId().toByteArray()).containsExactly(0, 0, 1);
        } finally {
            channel.shutdownNow();
            server.shutdownNow();
        }
    }
}
