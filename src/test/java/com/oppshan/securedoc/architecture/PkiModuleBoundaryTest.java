package com.oppshan.securedoc.architecture;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

import java.io.Serializable;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

/**
 * Keeps the pki module separable, so it can later move into its own
 * service: the app reaches it only through {@code pki.api}, and the module
 * depends on nothing in the app.
 */
@AnalyzeClasses(packages = "com.oppshan.securedoc", importOptions = ImportOption.DoNotIncludeTests.class)
class PkiModuleBoundaryTest {

    private static final String[] APP_PACKAGES = {
            "com.oppshan.securedoc.model..",
            "com.oppshan.securedoc.dto..",
            "com.oppshan.securedoc.service..",
            "com.oppshan.securedoc.bean..",
            "com.oppshan.securedoc.web..",
            "com.oppshan.securedoc.repository..",
            "com.oppshan.securedoc.exception..",
            "com.oppshan.securedoc.common..",
    };

    @ArchTest
    static final ArchRule pkiDependsOnNoAppPackage = noClasses()
            .that().resideInAPackage("com.oppshan.securedoc.pki..")
            .should().dependOnClassesThat().resideInAnyPackage(APP_PACKAGES)
            .because("the pki module must be movable into its own service");

    @ArchTest
    static final ArchRule appUsesOnlyPkiApi = noClasses()
            .that().resideOutsideOfPackage("com.oppshan.securedoc.pki..")
            .should().dependOnClassesThat().resideInAPackage("com.oppshan.securedoc.pki.internal..")
            .because("the app reaches the pki module only through pki.api");

    @ArchTest
    static final ArchRule apiDependsNotOnInternal = noClasses()
            .that().resideInAPackage("com.oppshan.securedoc.pki.api..")
            .should().dependOnClassesThat().resideInAPackage("com.oppshan.securedoc.pki.internal..")
            .because("pki.api is the contract and must not leak implementation types");

    @ArchTest
    static final ArchRule apiRecordsAreSerializable = classes()
            .that().resideInAPackage("com.oppshan.securedoc.pki.api..")
            .and().areAssignableTo(Record.class)
            .should().implement(Serializable.class)
            .because("API values cross the boundary and are held in view-scoped beans");
}
