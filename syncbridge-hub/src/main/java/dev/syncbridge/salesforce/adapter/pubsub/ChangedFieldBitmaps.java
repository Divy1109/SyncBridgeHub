package dev.syncbridge.salesforce.adapter.pubsub;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.avro.Schema;
import org.apache.avro.generic.GenericRecord;
import org.jspecify.annotations.Nullable;

/**
 * FC-47: the Pub/Sub API sends a change event header's {@code changedFields}, {@code diffFields} and
 * {@code nulledFields} as bitmaps over the event schema's field positions: {@code "0xC00000"} names top-level fields,
 * {@code "5-0x09"} names the parts of the compound field at position 5. This turns them into field names
 * ({@code "LastModifiedDate"}, {@code "ShippingAddress.Street"}) so the rest of the hub reads names (docs/12 §2.3).
 * Entries that are already names are kept; a bit the schema has no field for is refused, so the event is quarantined
 * instead of losing a change.
 */
final class ChangedFieldBitmaps {

    private static final Pattern TOP = Pattern.compile("0x([0-9A-Fa-f]+)");
    private static final Pattern NESTED = Pattern.compile("(\\d+)-0x([0-9A-Fa-f]+)");
    private static final List<String> HEADER_LISTS = List.of("changedFields", "diffFields", "nulledFields");

    private ChangedFieldBitmaps() {
    }

    /** Replaces the bitmaps in a change event's header by field names; other events are left as they are. */
    static void decodeHeader(GenericRecord event) {
        if (event.getSchema().getField("ChangeEventHeader") == null
                || !(event.get("ChangeEventHeader") instanceof GenericRecord header)) {
            return;
        }
        for (String list : HEADER_LISTS) {
            if (header.getSchema().getField(list) != null && header.get(list) instanceof Collection<?> entries) {
                header.put(list, names(event.getSchema(), entries));
            }
        }
    }

    static List<String> names(Schema schema, Collection<?> entries) {
        List<String> out = new ArrayList<>();
        for (Object entry : entries) {
            String e = String.valueOf(entry);
            Matcher top = TOP.matcher(e);
            Matcher nested = NESTED.matcher(e);
            if (top.matches()) {
                addSetBits(schema, new BigInteger(top.group(1), 16), "", e, out);
            } else if (nested.matches()) {
                Schema.Field parent = field(schema, Integer.parseInt(nested.group(1)), e);
                Schema compound = recordOf(parent.schema());
                if (compound == null) {
                    throw new IllegalArgumentException(parent.name() + " is not a compound field: " + e);
                }
                addSetBits(compound, new BigInteger(nested.group(2), 16), parent.name() + ".", e, out);
            } else {
                out.add(e);
            }
        }
        return out;
    }

    private static void addSetBits(Schema schema, BigInteger bits, String prefix, String entry, List<String> out) {
        for (int i = 0; i < bits.bitLength(); i++) {
            if (bits.testBit(i)) {
                out.add(prefix + field(schema, i, entry).name());
            }
        }
    }

    private static Schema.Field field(Schema schema, int position, String entry) {
        if (position >= schema.getFields().size()) {
            throw new IllegalArgumentException("bit " + position + " of " + entry + " is beyond the "
                    + schema.getFields().size() + " fields of " + schema.getName());
        }
        return schema.getFields().get(position);
    }

    private static @Nullable Schema recordOf(Schema s) {
        if (s.getType() == Schema.Type.RECORD) {
            return s;
        }
        if (s.getType() == Schema.Type.UNION) {
            return s.getTypes().stream().filter(t -> t.getType() == Schema.Type.RECORD).findFirst().orElse(null);
        }
        return null;
    }
}
