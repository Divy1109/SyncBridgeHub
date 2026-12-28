package dev.syncbridge.salesforce.adapter.config;

import dev.syncbridge.platform.api.ClockPort;
import dev.syncbridge.platform.api.LoopHeartbeats;
import dev.syncbridge.salesforce.adapter.http.JwtBearerTokenMinter;
import dev.syncbridge.salesforce.adapter.http.SalesforceRestClient;
import dev.syncbridge.platform.api.AuditLog;
import dev.syncbridge.platform.api.LeaseService;
import dev.syncbridge.salesforce.adapter.governor.GovernorRefresher;
import dev.syncbridge.salesforce.application.BudgetGovernor;
import dev.syncbridge.salesforce.application.SalesforceTokenProvider;
import dev.syncbridge.salesforce.domain.GovernorPolicy;
import dev.syncbridge.salesforce.port.ApiBudgetRepository;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.SmartLifecycle;
import dev.syncbridge.salesforce.port.ApiGovernor;
import dev.syncbridge.salesforce.port.TokenMinter;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.http.HttpClient;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

/** Wiring of the Salesforce connector (CMP-10). */
@Configuration(proxyBeanMethods = false)
class SalesforceConfiguration {

    @Bean
    HttpClient salesforceHttpClient(SalesforceProperties props) {
        return HttpClient.newBuilder().connectTimeout(props.connectTimeout())
                .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    @Bean
    TokenMinter salesforceTokenMinter(SalesforceProperties props, HttpClient salesforceHttpClient, JsonMapper json,
                                      ClockPort clock) {
        return new JwtBearerTokenMinter(props, salesforceHttpClient, json, clock);
    }

    @Bean
    SalesforceTokenProvider salesforceTokenProvider(TokenMinter minter, ClockPort clock, SalesforceProperties props,
                                                    MeterRegistry meters) {
        return new SalesforceTokenProvider(minter, clock, props.tokenMaxAge(), props.tokenRetryDelays(),
                SalesforceConfiguration::pause, meters);
    }

    @Bean
    ApiGovernor apiGovernor(ApiBudgetRepository budget, AuditLog audit, MeterRegistry meters, GovernorProperties p) {
        return new BudgetGovernor(budget, audit, meters, new BudgetGovernor.Settings(new GovernorPolicy(
                p.liveOnlyBelowPercent(), p.pauseBelowPercent(), p.resumeAbovePercent()), p.limitPause(),
                p.acquireWait()));
    }

    @Bean
    SalesforceRestClient salesforceRestClient(SalesforceTokenProvider tokens, ApiGovernor governor,
                                              HttpClient salesforceHttpClient, JsonMapper json,
                                              SalesforceProperties props) {
        return new SalesforceRestClient(tokens, governor, salesforceHttpClient, json, props.apiVersion(),
                props.readTimeout());
    }

    /** SOQL reads for backfill and gap fetches (WF-09). */
    @Bean
    dev.syncbridge.salesforce.adapter.http.SoqlQueryGateway salesforceQueries(SalesforceRestClient rest,
                                                                              SalesforceProperties props) {
        return new dev.syncbridge.salesforce.adapter.http.SoqlQueryGateway(rest, props.apiVersion());
    }

    @Bean
    dev.syncbridge.sfwriter.port.SalesforceWriteGateway salesforceWriteGateway(SalesforceRestClient rest,
                                                                              ApiGovernor governor) {
        return new dev.syncbridge.salesforce.adapter.http.CompositeWriteGateway(rest, governor);
    }

    /** Pub/Sub API channel (TLS); connects lazily on the first call, so a hub without the listener role never dials. */
    @Bean(destroyMethod = "shutdownNow")
    io.grpc.ManagedChannel pubSubChannel(SalesforceProperties props) {
        return io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder.forTarget(props.pubSubTarget())
                .useTransportSecurity().keepAliveTime(60, java.util.concurrent.TimeUnit.SECONDS)
                .maxInboundMessageSize(8 * 1024 * 1024).build();
    }

    @Bean
    dev.syncbridge.ingest.port.ChangeStreamPort changeStreamPort(io.grpc.ManagedChannel pubSubChannel,
                                                               SalesforceTokenProvider tokens) {
        return new dev.syncbridge.salesforce.adapter.pubsub.PubSubChangeStreams(pubSubChannel, tokens);
    }

    /** WF-16: DOWN when the token mint is refused for configuration reasons; UNKNOWN before the first mint. */
    @Bean
    HealthIndicator salesforceHealthIndicator(SalesforceTokenProvider tokens) {
        return () -> switch (tokens.state()) {
            case OK -> Health.up().build();
            case UNKNOWN -> Health.unknown().build();
            case FAILING -> Health.up().withDetail("token", "mint failing, retrying").build();
            case MISCONFIGURED -> Health.down().withDetail("token", "mint refused (RB-09)").build();
        };
    }

    private static void pause(java.time.Duration d) {
        try {
            Thread.sleep(d);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(name = "syncbridge.governor.refresh.enabled", havingValue = "true")
    static class RefreshConfiguration {

        @Bean
        GovernorRefresher governorRefresher(SalesforceRestClient rest, ApiGovernor governor, LeaseService leases,
                                            GovernorProperties p, MeterRegistry meters) {
            GovernorRefresher refresher = new GovernorRefresher(rest, governor, leases, p.refresh().leaseTtl());
            meters.gauge("syncbridge.sf.event.deliveries.used.percent", refresher,
                    GovernorRefresher::deliveriesUsedPercent);
            return refresher;
        }

        @Bean(destroyMethod = "shutdownNow")
        ScheduledExecutorService governorRefreshScheduler() {
            return Executors.newSingleThreadScheduledExecutor(Thread.ofVirtual().name("governor-refresh").factory());
        }

        @Bean
        SmartLifecycle governorRefreshLifecycle(GovernorRefresher refresher, ScheduledExecutorService
                governorRefreshScheduler, GovernorProperties p, LoopHeartbeats heartbeats) {
            return new SmartLifecycle() {
                private volatile ScheduledFuture<?> loop;

                @Override
                public boolean isAutoStartup() {
                    return p.refresh().autoStart();
                }

                @Override
                public void start() {
                    long ms = p.refresh().interval().toMillis();
                    loop = governorRefreshScheduler.scheduleWithFixedDelay(
                            heartbeats.beating("governor-refresh", refresher::tick), ms, ms, TimeUnit.MILLISECONDS);
                }

                @Override
                public void stop() {
                    if (loop != null) {
                        loop.cancel(false);
                        loop = null;
                    }
                }

                @Override
                public boolean isRunning() {
                    return loop != null;
                }
            };
        }
    }
}
