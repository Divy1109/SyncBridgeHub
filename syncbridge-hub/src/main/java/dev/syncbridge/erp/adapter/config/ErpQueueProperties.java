package dev.syncbridge.erp.adapter.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** The command queue and its DLQ (QUE-01, QUE-02; ADR-0003), read from the shared {@code syncbridge.queues} keys. */
@ConfigurationProperties("syncbridge.queues")
public record ErpQueueProperties(
        @DefaultValue("syncbridge-erp-commands.fifo") String erpCommands,
        @DefaultValue("syncbridge-erp-commands-dlq.fifo") String erpCommandsDlq,
        @DefaultValue("syncbridge-erp-events.fifo") String erpEvents,
        @DefaultValue("syncbridge-erp-events-dlq.fifo") String erpEventsDlq) {
}
