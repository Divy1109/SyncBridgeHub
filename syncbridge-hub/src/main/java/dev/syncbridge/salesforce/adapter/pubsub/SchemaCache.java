package dev.syncbridge.salesforce.adapter.pubsub;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.salesforce.eventbus.protobuf.PubSubGrpc;
import com.salesforce.eventbus.protobuf.SchemaRequest;
import java.util.function.Supplier;
import org.apache.avro.Schema;

/**
 * Avro schemas by schema ID, fetched with {@code GetSchema} once per ID and kept for the life of the process
 * (docs/12 §2.2; schemas are immutable per ID, so no expiry — ADR-0019 allows it).
 */
public class SchemaCache {

    private final Supplier<PubSubGrpc.PubSubBlockingStub> stub;
    private final Cache<String, Schema> schemas = Caffeine.newBuilder().maximumSize(1_000).build();

    public SchemaCache(Supplier<PubSubGrpc.PubSubBlockingStub> stub) {
        this.stub = stub;
    }

    /** Fetched outside the cache's compute: a blocking call there would pin the carrier thread (docs/18 §5). */
    public Schema get(String schemaId) {
        Schema known = schemas.getIfPresent(schemaId);
        if (known != null) {
            return known;
        }
        Schema fetched = new Schema.Parser().parse(
                stub.get().getSchema(SchemaRequest.newBuilder().setSchemaId(schemaId).build()).getSchemaJson());
        return schemas.asMap().merge(schemaId, fetched, (first, second) -> first);
    }
}
