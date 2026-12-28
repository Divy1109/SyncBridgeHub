package dev.syncbridge.mockerp;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Entry point of the mock ERP (CMP-12): a deliberately unreliable ERP with its own database. */
@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
public class MockErpApplication {

    public static void main(String[] args) {
        SpringApplication.run(MockErpApplication.class, args);
    }
}
