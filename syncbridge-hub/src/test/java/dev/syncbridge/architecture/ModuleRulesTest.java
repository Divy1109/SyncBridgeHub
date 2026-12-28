package dev.syncbridge.architecture;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/**
 * ADR-0018 rule groups 1, 2, 3, 5, 6 and the transaction rule of docs/18 §5 as executable checks. Rule group 4 (SQL
 * ownership) is in {@link SqlSchemaOwnershipTest}. Every rule group selects at least one class (asserted), so a rule
 * cannot pass by matching nothing; per-module rules for modules that have no classes yet are skipped and start
 * applying as soon as the module's first class exists.
 */
class ModuleRulesTest {

    static final String ROOT = "dev.syncbridge";
    static final List<String> MODULES = List.of("platform", "ingest", "sync", "saga", "messaging", "erp", "sfwriter",
            "salesforce", "recon", "ops");

    /** docs/07 §5.1: which modules each module may depend on (platform is allowed for everyone). */
    static final Map<String, Set<String>> ALLOWED = Map.of(
            "platform", Set.of(),
            "ingest", Set.of("messaging"),
            "messaging", Set.of(),
            "sync", Set.of("messaging", "saga", "erp", "sfwriter"),
            "saga", Set.of("messaging", "erp", "sfwriter"),
            "erp", Set.of("messaging"),
            "sfwriter", Set.of(),
            "salesforce", Set.of("ingest", "sfwriter", "recon"),
            "recon", Set.of("sync", "erp", "sfwriter", "messaging"),
            "ops", Set.of("ingest", "sync", "saga", "messaging", "erp", "sfwriter", "salesforce", "recon"));

    static JavaClasses classes;

    @BeforeAll
    static void importClasses() {
        classes = new ClassFileImporter().withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages(ROOT);
    }

    static boolean moduleHasClasses(String module) {
        return classes.stream().anyMatch(c -> c.getPackageName().startsWith(ROOT + "." + module));
    }

    // ---- Rule group 1: module dependency graph, no cycles, nothing depends on ops -------------------------------

    @TestFactory
    Stream<DynamicTest> rule1_modulesDependOnlyOnAllowedModules() {
        List<DynamicTest> tests = new ArrayList<>();
        for (String m : MODULES) {
            if (!moduleHasClasses(m)) {
                continue;
            }
            List<String> forbidden = MODULES.stream().filter(o -> !o.equals(m) && !o.equals("platform"))
                    .filter(o -> !ALLOWED.get(m).contains(o)).map(o -> ROOT + "." + o + "..").toList();
            if (forbidden.isEmpty()) {
                continue;
            }
            tests.add(DynamicTest.dynamicTest(m, () -> noClasses().that().resideInAPackage(ROOT + "." + m + "..")
                    .should().dependOnClassesThat().resideInAnyPackage(forbidden.toArray(String[]::new))
                    .because("docs/07 §5.1 module dependency rules").check(classes)));
        }
        assertSomeRule(tests);
        return tests.stream();
    }

    @Test
    void rule1_platformUsesNoModule() {
        noClasses().that().resideInAPackage(ROOT + ".platform..").should().dependOnClassesThat()
                .resideInAnyPackage(MODULES.stream().filter(m -> !m.equals("platform")).map(m -> ROOT + "." + m + "..")
                        .toArray(String[]::new))
                .check(classes);
    }

    @Test
    void rule1_modulesAreFreeOfCycles() {
        slices().matching(ROOT + ".(*)..").should().beFreeOfCycles().allowEmptyShould(false).check(classes);
    }

    @Test
    void rule1_nothingDependsOnOps() {
        noClasses().that().resideOutsideOfPackage(ROOT + ".ops..").should().dependOnClassesThat()
                .resideInAPackage(ROOT + ".ops..").check(classes);
    }

    // ---- Rule group 2: other modules use only api, port (and platform's shared domain types) --------------------

    @TestFactory
    Stream<DynamicTest> rule2_crossModuleAccessOnlyThroughApiAndPort() {
        List<DynamicTest> tests = new ArrayList<>();
        for (String m : MODULES) {
            String internals = ROOT + "." + m;
            ArchRule rule;
            if (m.equals("platform")) {
                // Shared kernel: modules may use platform.api and platform.domain (error codes, Money, FlowId).
                rule = noClasses().that().resideOutsideOfPackage(internals + "..").should().dependOnClassesThat()
                        .resideInAnyPackage(internals + ".application..", internals + ".port..", internals + ".adapter..");
            } else {
                rule = noClasses().that().resideOutsideOfPackage(internals + "..").should().dependOnClassesThat()
                        .resideInAnyPackage(internals + ".application..", internals + ".domain..", internals + ".adapter..");
            }
            tests.add(DynamicTest.dynamicTest(m, () -> rule.because("ADR-0018 rule 2").check(classes)));
        }
        return tests.stream();
    }

    @Test
    void rule2_salesforceUsesOnlyPortsOfIngestSfwriterRecon() {
        if (!moduleHasClasses("salesforce")) {
            return;
        }
        noClasses().that().resideInAPackage(ROOT + ".salesforce..").should().dependOnClassesThat()
                .resideInAnyPackage(ROOT + ".ingest.api..", ROOT + ".sfwriter.api..", ROOT + ".recon.api..")
                .because("docs/07 §5.1: salesforce may use port packages only").check(classes);
    }

    // ---- Rule group 3: layering inside a module ---------------------------------------------------------------

    @Test
    void rule3_domainIsFrameworkFree() {
        classes().that().resideInAPackage(ROOT + "..domain..").should().onlyDependOnClassesThat()
                .resideInAnyPackage("java..", ROOT + ".platform.domain..", ROOT + ".*.domain..", "org.jspecify..")
                .because("ADR-0018 rule 3: domain depends only on the JDK and platform.domain").check(classes);
    }

    @Test
    void rule3_domainDependsOnNoOtherModuleDomain() {
        for (String m : MODULES) {
            if (m.equals("platform") || !moduleHasClasses(m + ".domain")) {
                continue; // applies as soon as the module has a domain package
            }
            noClasses().that().resideInAPackage(ROOT + "." + m + ".domain..").should().dependOnClassesThat()
                    .resideInAnyPackage(MODULES.stream().filter(o -> !o.equals(m) && !o.equals("platform"))
                            .map(o -> ROOT + "." + o + "..").toArray(String[]::new))
                    .check(classes);
        }
    }

    @Test
    void rule3_applicationDoesNotUseAdapters() {
        noClasses().that().resideInAPackage(ROOT + "..application..").should().dependOnClassesThat()
                .resideInAPackage(ROOT + "..adapter..").check(classes);
    }

    @Test
    void rule3_jdbcOnlyInPersistenceAdapters() {
        noClasses().that().resideOutsideOfPackage(ROOT + "..adapter.persistence..").should().dependOnClassesThat()
                .resideInAnyPackage("org.springframework.jdbc..", "java.sql..")
                .because("ADR-0018 rule 4: JdbcClient lives only in <module>.adapter.persistence").check(classes);
    }

    // ---- Rule group 5: only the salesforce module talks to Salesforce ------------------------------------------

    @Test
    void rule5_onlySalesforceModuleUsesSalesforceClientLibraries() {
        noClasses().that().resideOutsideOfPackages(ROOT + ".salesforce..").and().resideInAPackage(ROOT + "..")
                .should().dependOnClassesThat().resideInAnyPackage("com.salesforce..", "io.grpc..", "org.apache.avro..")
                .because("ADR-0018 rule 5").check(classes);
    }

    // ---- Rule group 6: time only through the Clock port --------------------------------------------------------

    @Test
    void rule6_noDirectSystemTimeOutsidePlatform() {
        noClasses().that().resideOutsideOfPackage(ROOT + ".platform..").should()
                .callMethod(java.time.Instant.class, "now")
                .orShould().callMethod(java.time.LocalDateTime.class, "now")
                .orShould().callMethod(java.time.OffsetDateTime.class, "now")
                .orShould().callMethod(java.time.ZonedDateTime.class, "now")
                .orShould().callMethod(System.class, "currentTimeMillis")
                .orShould().callMethod(java.time.Clock.class, "systemUTC")
                .because("CR-09: use ClockPort").check(classes);
    }

    // ---- docs/18 §5: transactions only in application services; no clients in transactional classes -------------

    @Test
    void transactionalOnlyInApplicationPackages() {
        noClasses().that().resideOutsideOfPackage(ROOT + "..application..").should()
                .beAnnotatedWith(org.springframework.transaction.annotation.Transactional.class)
                .check(classes);
        com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noMethods().that().areDeclaredInClassesThat()
                .resideOutsideOfPackage(ROOT + "..application..").should()
                .beAnnotatedWith(org.springframework.transaction.annotation.Transactional.class).check(classes);
    }

    @Test
    void transactionalClassesHoldNoHttpOrSqsClients() {
        classes().that().resideInAPackage(ROOT + "..application..").and()
                .containAnyMethodsThat(com.tngtech.archunit.core.domain.properties.CanBeAnnotated.Predicates
                        .annotatedWith(org.springframework.transaction.annotation.Transactional.class))
                .should().onlyDependOnClassesThat().resideOutsideOfPackages("software.amazon.awssdk..",
                        "io.awspring..", "java.net.http..", "org.springframework.web.client..", "io.grpc..")
                .allowEmptyShould(false)
                .because("CR-07: no external call inside a transaction").check(classes);
    }

    private static void assertSomeRule(List<DynamicTest> tests) {
        if (tests.isEmpty()) {
            throw new AssertionError("Rule group selected no module");
        }
    }

    @Test
    void everyRuleGroupSelectsClasses() {
        Set<String> present = MODULES.stream().filter(ModuleRulesTest::moduleHasClasses).collect(Collectors.toSet());
        org.assertj.core.api.Assertions.assertThat(present).contains("platform");
        org.assertj.core.api.Assertions.assertThat(classes.stream().filter(c -> c.getPackageName().contains(".domain")))
                .isNotEmpty();
        org.assertj.core.api.Assertions.assertThat(classes.stream()
                .filter(c -> c.getPackageName().contains(".adapter.persistence"))).isNotEmpty();
    }
}
