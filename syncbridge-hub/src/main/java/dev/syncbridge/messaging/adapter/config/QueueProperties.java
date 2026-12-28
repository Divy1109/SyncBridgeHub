package dev.syncbridge.messaging.adapter.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** FIFO queue names of ADR-0003 (QUE-01–QUE-04). */
@ConfigurationProperties("syncbridge.queues")
public record QueueProperties(
        @DefaultValue("syncbridge-erp-commands.fifo") String erpCommands,
        @DefaultValue("syncbridge-erp-events.fifo") String erpEvents,
        @DefaultValue("syncbridge-erp-commands-dlq.fifo") String erpCommandsDlq,
        @DefaultValue("syncbridge-erp-events-dlq.fifo") String erpEventsDlq) {
}
