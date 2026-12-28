package dev.syncbridge.recon.port;

import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * SOQL reads for reconciliation (WF-11), implemented by the Salesforce adapter on the REPAIR lane (ADR-0011). Rows come
 * back flattened, relationship fields as dotted keys ({@code Account.Name}, {@code Product2.ProductCode}), every
 * value as text; all pages are read.
 */
public interface SalesforceRecords {

    List<Map<String, @Nullable String>> queryAll(String soql);
}
