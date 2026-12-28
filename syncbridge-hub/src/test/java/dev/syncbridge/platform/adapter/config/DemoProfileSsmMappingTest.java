package dev.syncbridge.platform.adapter.config;

import static org.assertj.core.api.Assertions.assertThat;

import dev.syncbridge.salesforce.adapter.config.SalesforceProperties;
import dev.syncbridge.sync.adapter.config.SyncProperties;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;

/**
 * ADR-0017: in AWS every setting comes from SSM {@code /syncbridge/demo/*}, which Spring Cloud AWS imports as
 * {@code <folder>.<name>}; the {@code demo} profile must map each one onto the property the code reads (FC-40).
 */
class DemoProfileSsmMappingTest {

    private static final Pattern SSM_PARAMETER = Pattern.compile("\"([a-z]+/[a-z0-9-]+)\"\\s*=\\s*\"(?:Secure)?String\"");

    @Test // FC-40: the first AWS login found the four Salesforce values in SSM but none of them reached the hub
    void theSalesforceValuesInSsmReachTheJwtBearerLogin() throws IOException {
        StandardEnvironment env = demoEnvironment(Map.of("salesforce.consumer-key", "3MVG9-synthetic",
                "salesforce.username", "integration@example.invalid", "salesforce.private-key-pem",
                "-----BEGIN PRIVATE KEY-----\nAAAA\n-----END PRIVATE KEY-----", "salesforce.login-url",
                "https://test.salesforce.com"));

        SalesforceProperties sf = Binder.get(env).bindOrCreate("syncbridge.salesforce", SalesforceProperties.class);

        assertThat(sf.clientId()).isEqualTo("3MVG9-synthetic");
        assertThat(sf.username()).isEqualTo("integration@example.invalid");
        assertThat(sf.privateKeyPem()).startsWith("-----BEGIN PRIVATE KEY-----");
        assertThat(sf.loginUrl()).isEqualTo("https://test.salesforce.com");
    }

    @Test // FC-40: before docs/19 §5 step 10 the values may be absent; the hub still starts and the mint says why
    void missingSalesforceValuesLeaveTheLoginUnsetInsteadOfStoppingStartup() throws IOException {
        SalesforceProperties sf = Binder.get(demoEnvironment(Map.of()))
                .bindOrCreate("syncbridge.salesforce", SalesforceProperties.class);

        assertThat(sf.clientId()).isBlank();
        assertThat(sf.privateKeyPem()).isBlank();
        assertThat(sf.loginUrl()).isEqualTo("https://login.salesforce.com");
    }

    // FC-40: a parameter Terraform creates but nobody reads is a value the operator sets for nothing. The hub and mock
    // ERP read theirs through the demo profile; the console's (C09 §2) are read on the host by the deploy's `ssmv`.
    @Test
    void everySsmParameterTerraformCreatesIsReadByAnApplication() throws IOException {
        String terraform = Files.readString(Path.of("..", "infra", "terraform", "modules", "ssm", "main.tf"));
        String configs = Files.readString(Path.of("src", "main", "resources", "application.yaml"))
                + Files.readString(Path.of("..", "mock-erp", "src", "main", "resources", "application.yaml"));
        String deploy = Files.readString(Path.of("..", ".github", "workflows", "deploy.yml"));
        Matcher m = SSM_PARAMETER.matcher(terraform);
        int found = 0;
        while (m.find()) {
            found++;
            String parameter = m.group(1);
            if (parameter.startsWith("console/")) {
                assertThat(deploy).as("SSM %s read by the console rollout", parameter)
                        .containsPattern("ssmv " + Pattern.quote(parameter) + "[) ]");
            } else {
                assertThat(configs).as("SSM %s", parameter).contains("${" + parameter.replace('/', '.'));
            }
        }
        assertThat(found).as("parameters parsed from the ssm module").isGreaterThanOrEqualTo(21);
    }

    @Test // FC-41: the first ERP price on AWS would have been quarantined MAPPING_MISSING, the ID was never supplied
    void theStandardPricebookIdInSsmReachesThePriceWrites() throws IOException {
        StandardEnvironment env = demoEnvironment(Map.of("salesforce.standard-pricebook-id", "01s000000000001AAA"));

        SyncProperties sync = Binder.get(env).bindOrCreate("syncbridge.sync", SyncProperties.class);

        assertThat(sync.standardPricebookId()).isEqualTo("01s000000000001AAA");
        assertThat(sync.multiCurrency()).isFalse();
    }

    @Test // FC-41: a parameter OpenTofu created but nobody set yet must read as missing, not as a Salesforce ID
    void aPricebookParameterStillHoldingThePlaceholderCountsAsUnset() throws IOException {
        StandardEnvironment env = demoEnvironment(Map.of("salesforce.standard-pricebook-id",
                "placeholder-set-with-aws-cli"));

        SyncProperties sync = Binder.get(env).bindOrCreate("syncbridge.sync", SyncProperties.class);

        assertThat(sync.standardPricebookId()).isNull();
    }

    @Test // FC-41: a demo-profile reference to an SSM value that Terraform never creates can only ever be empty
    void everySsmValueTheDemoProfileReadsIsCreatedByTerraform() throws IOException {
        String terraform = Files.readString(Path.of("..", "infra", "terraform", "modules", "ssm", "main.tf"));
        Set<String> created = new HashSet<>();
        Matcher t = SSM_PARAMETER.matcher(terraform);
        while (t.find()) {
            created.add(t.group(1).replace('/', '.'));
        }
        String demo = Files.readString(Path.of("src", "main", "resources", "application.yaml"))
                .split("on-profile: demo", 2)[1].split("\n---", 2)[0];
        Matcher ref = Pattern.compile("\\$\\{((?:salesforce|opsapi|db|erp)\\.[a-z0-9-]+)").matcher(demo);
        int found = 0;
        while (ref.find()) {
            found++;
            assertThat(created).as("SSM value %s read by the demo profile", ref.group(1)).contains(ref.group(1));
        }
        assertThat(found).as("SSM references in the demo profile").isGreaterThanOrEqualTo(10);
    }

    /** The {@code demo} document of the real application.yaml over a stand-in for the SSM import. */
    private static StandardEnvironment demoEnvironment(Map<String, Object> ssm) throws IOException {
        List<PropertySource<?>> documents = new YamlPropertySourceLoader().load("application",
                new ClassPathResource("application.yaml"));
        PropertySource<?> demo = documents.stream()
                .filter(d -> "demo".equals(d.getProperty("spring.config.activate.on-profile")))
                .findFirst().orElseThrow();
        StandardEnvironment env = new StandardEnvironment();
        env.getPropertySources().addFirst(new MapPropertySource("ssm", ssm));
        env.getPropertySources().addLast(demo);
        return env;
    }
}
