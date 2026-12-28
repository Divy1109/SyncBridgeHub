package dev.syncbridge.erp.application;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** ERPAPI-11 to 16 items as reconciliation reads them (docs/12 §3.2). */
class HttpErpExportsTest {

    @Test // nested objects become dotted keys, numbers keep their exact text, arrays are left out
    void itemsAreFlattenedToText() {
        var item = JsonMapper.builder().build().readTree("""
                {"id":"SO-000123","totalMinor":13220000,"reservation":{"id":"R-000077","status":"HELD"},
                 "lines":[{"lineNo":1}],"customerId":null}""");
        assertThat(HttpErpExports.flatten(item)).containsEntry("id", "SO-000123")
                .containsEntry("totalMinor", "13220000").containsEntry("reservation.status", "HELD")
                .containsEntry("customerId", null).doesNotContainKey("lines");
    }
}
