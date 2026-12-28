package dev.syncbridge.salesforce.adapter.pubsub;

import dev.syncbridge.salesforce.application.SalesforceTokenProvider;
import dev.syncbridge.salesforce.domain.SalesforceSession;
import io.grpc.CallCredentials;
import io.grpc.Metadata;
import io.grpc.Status;
import java.util.concurrent.Executor;

/** Pub/Sub API authentication headers {@code accesstoken}, {@code instanceurl}, {@code tenantid} (ADR-0009). */
final class SessionCredentials extends CallCredentials {

    static final Metadata.Key<String> ACCESS_TOKEN = Metadata.Key.of("accesstoken", Metadata.ASCII_STRING_MARSHALLER);
    static final Metadata.Key<String> INSTANCE_URL = Metadata.Key.of("instanceurl", Metadata.ASCII_STRING_MARSHALLER);
    static final Metadata.Key<String> TENANT_ID = Metadata.Key.of("tenantid", Metadata.ASCII_STRING_MARSHALLER);

    private final SalesforceSession session;

    SessionCredentials(SalesforceSession session) {
        this.session = session;
    }

    static SessionCredentials current(SalesforceTokenProvider tokens) {
        return new SessionCredentials(tokens.session());
    }

    SalesforceSession session() {
        return session;
    }

    @Override
    public void applyRequestMetadata(RequestInfo info, Executor executor, MetadataApplier applier) {
        try {
            Metadata headers = new Metadata();
            headers.put(ACCESS_TOKEN, session.accessToken());
            headers.put(INSTANCE_URL, session.instanceUrl());
            headers.put(TENANT_ID, session.orgId());
            applier.apply(headers);
        } catch (RuntimeException e) {
            applier.fail(Status.UNAUTHENTICATED.withDescription("no Salesforce session").withCause(e));
        }
    }
}
