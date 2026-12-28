package dev.syncbridge.fixtures;

import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** {@link AbstractOrderPathIT} with the ERP stubbed in WireMock ({@code "erp"}); S4 failure tests use the fake ERP. */
public abstract class AbstractOrderIT extends AbstractOrderPathIT {

    @DynamicPropertySource
    static void erpUrl(DynamicPropertyRegistry r) {
        r.add("syncbridge.erp.base-url", () -> TestWireMock.baseUrl("erp") + "/erp/v1");
    }
}
