package dev.syncbridge;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Entry point of the SyncBridge hub (ADR-0001: one deployable, roles by profile). */
@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
public class SyncBridgeApplication {

    public static void main(String[] args) {
        SpringApplication.run(SyncBridgeApplication.class, args);
    }
}
