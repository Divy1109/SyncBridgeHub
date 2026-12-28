package dev.syncbridge.salesforce.adapter.pubsub;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import org.apache.avro.Schema;
import org.junit.jupiter.api.Test;

/** FC-47: Pub/Sub sends changedFields, diffFields and nulledFields as bitmaps over the schema's field positions. */
class ChangedFieldBitmapsTest {

    // fields: 0 ChangeEventHeader, 1 Name, 2 ShippingAddress (Street, City, State, PostalCode, Country, StateCode,
    // CountryCode), 3 SB_ERP_Customer_Id__c, 4 LastModifiedDate
    final Schema account = schema("/recorded/schemas/AccountChangeEvent.avsc");

    @Test
    void aTopLevelBitmapNamesTheFieldsAtItsSetBits() { // FC-47
        assertThat(ChangedFieldBitmaps.names(account, List.of("0x12"))).containsExactly("Name", "LastModifiedDate");
    }

    @Test
    void aCompoundBitmapNamesTheChangedPartsOfTheCompoundField() { // FC-47, as the org sent "5-0x09"
        assertThat(ChangedFieldBitmaps.names(account, List.of("0x10", "2-0x09")))
                .containsExactly("LastModifiedDate", "ShippingAddress.Street", "ShippingAddress.PostalCode");
    }

    @Test
    void entriesThatAreAlreadyNamesAreKept() {
        assertThat(ChangedFieldBitmaps.names(account, List.of("Name", "ShippingAddress.City")))
                .containsExactly("Name", "ShippingAddress.City");
    }

    @Test
    void aBitBeyondTheSchemaIsRefusedSoTheEventIsQuarantined() { // a schema mismatch must not drop a change
        assertThatThrownBy(() -> ChangedFieldBitmaps.names(account, List.of("0x40")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("bit 6");
        assertThatThrownBy(() -> ChangedFieldBitmaps.names(account, List.of("1-0x01")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("not a compound field");
    }

    private static Schema schema(String resource) {
        try (InputStream in = ChangedFieldBitmapsTest.class.getResourceAsStream(resource)) {
            return new Schema.Parser().parse(in);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
