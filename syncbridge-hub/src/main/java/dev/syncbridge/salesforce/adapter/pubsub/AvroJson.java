package dev.syncbridge.salesforce.adapter.pubsub;

import java.io.IOException;
import org.apache.avro.Schema;
import org.apache.avro.generic.GenericData;
import org.apache.avro.generic.GenericDatumReader;
import org.apache.avro.generic.GenericRecord;
import org.apache.avro.io.DecoderFactory;

/** Decodes an Avro binary payload and renders it as JSON text (unions unwrapped, bytes as strings). */
final class AvroJson {

    private AvroJson() {
    }

    static GenericRecord decode(Schema schema, byte[] payload) throws IOException {
        return new GenericDatumReader<GenericRecord>(schema).read(null,
                DecoderFactory.get().binaryDecoder(payload, null));
    }

    static String toJson(GenericRecord record) {
        return GenericData.get().toString(record);
    }
}
