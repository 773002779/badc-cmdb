package com.acme.cmdb.architecture;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.stream.Collectors;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Guards the module dependency direction of the modular monolith:
 * boot -> openapi -> {model, core, graph, discovery, security}; core -> model;
 * graph -> core; discovery -> {core, model}; security -> common.
 * cmdb-common is the shared leaf every module may use, but it may depend on no
 * other cmdb module.
 */
class ModuleDependenciesTest {

    private static final String ROOT = "com.acme.cmdb";
    private static final String COMMON = "com.acme.cmdb.common..";
    private static final String MODEL = "com.acme.cmdb.model..";
    private static final String CORE = "com.acme.cmdb.core..";
    private static final String GRAPH = "com.acme.cmdb.graph..";
    private static final String DISCOVERY = "com.acme.cmdb.discovery..";
    private static final String SERVICE_VIEW = "com.acme.cmdb.serviceview..";
    private static final String QUALITY = "com.acme.cmdb.quality..";
    private static final String API = "com.acme.cmdb.api..";
    private static final String SECURITY = "com.acme.cmdb.security..";

    private static final JavaClasses CLASSES = new ClassFileImporter()
            .withImportOption(new ImportOption.DoNotIncludeTests())
            .importPackages(ROOT);

    @Test
    void imports_classes_from_every_package_that_exists() {
        Set<String> packages = CLASSES.stream()
                .map(javaClass -> javaClass.getPackageName())
                .collect(Collectors.toSet());

        assertThat(packages).contains(
                ROOT,
                "com.acme.cmdb.common.audit",
                "com.acme.cmdb.common.error",
                "com.acme.cmdb.model.domain",
                "com.acme.cmdb.model.app",
                "com.acme.cmdb.model.infra",
                "com.acme.cmdb.core.domain",
                "com.acme.cmdb.core.app",
                "com.acme.cmdb.core.infra",
                "com.acme.cmdb.serviceview.app",
                "com.acme.cmdb.quality.domain",
                "com.acme.cmdb.quality.app",
                "com.acme.cmdb.quality.infra",
                "com.acme.cmdb.api",
                "com.acme.cmdb.api.dto",
                "com.acme.cmdb.test");
    }

    @Test
    void common_does_not_depend_on_any_other_module() {
        assertNoDependencyOn(new String[]{COMMON}, MODEL, CORE, GRAPH, DISCOVERY, API, SECURITY, ROOT);
    }

    @Test
    void model_depends_only_on_common() {
        assertNoDependencyOn(new String[]{MODEL}, CORE, GRAPH, DISCOVERY, API, SECURITY, ROOT);
    }

    @Test
    void core_depends_only_on_model_and_common() {
        assertNoDependencyOn(new String[]{CORE}, GRAPH, DISCOVERY, API, SECURITY, ROOT);
    }

    @Test
    void graph_depends_only_on_core_and_common() {
        assertNoDependencyOn(new String[]{GRAPH}, MODEL, DISCOVERY, API, SECURITY, ROOT);
    }

    @Test
    void discovery_depends_only_on_core_model_and_common() {
        assertNoDependencyOn(new String[]{DISCOVERY}, GRAPH, API, SECURITY, ROOT);
    }

    @Test
    void service_view_depends_only_on_core_and_common() {
        assertNoDependencyOn(new String[]{SERVICE_VIEW}, MODEL, GRAPH, DISCOVERY, API,
                SECURITY, ROOT);
    }

    @Test
    void quality_depends_only_on_core_and_common() {
        assertNoDependencyOn(new String[]{QUALITY}, MODEL, GRAPH, DISCOVERY, SERVICE_VIEW, API,
                SECURITY, ROOT);
    }

    @Test
    void api_depends_only_on_model_core_graph_discovery_security_and_common() {
        assertNoDependencyOn(new String[]{API}, ROOT);
    }

    @Test
    void security_depends_only_on_common() {
        assertNoDependencyOn(new String[]{SECURITY}, MODEL, CORE, GRAPH, DISCOVERY, API, ROOT);
    }

    @Test
    void boot_depends_only_on_api() {
        assertNoDependencyOn(new String[]{ROOT, "com.acme.cmdb.boot.."},
                MODEL, CORE, GRAPH, DISCOVERY, SECURITY, COMMON);
    }

    private static void assertNoDependencyOn(String[] ownPackages, String... forbiddenPackages) {
        noClasses()
                .that().resideInAnyPackage(ownPackages)
                .should().dependOnClassesThat().resideInAnyPackage(forbiddenPackages)
                .allowEmptyShould(true)
                .check(CLASSES);
    }
}