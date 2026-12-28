/**
 * CMP-07 sf-writer: queues Salesforce writes (ENT-08) with coalescing, sends them in few Composite calls, and tells the
 * requesters the outcome (WF-08). Owns {@code sfwriter.*}; depends on {@code platform} only. The Salesforce adapter
 * implements {@link dev.syncbridge.sfwriter.port.SalesforceWriteGateway}.
 */
@NullMarked
package dev.syncbridge.sfwriter;

import org.jspecify.annotations.NullMarked;
