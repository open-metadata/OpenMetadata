package org.openmetadata.service.governance.workflows.trigger;

import static com.tngtech.archunit.core.domain.JavaCall.Predicates.target;
import static com.tngtech.archunit.core.domain.properties.HasName.Predicates.name;
import static com.tngtech.archunit.core.domain.properties.HasOwner.Predicates.With.owner;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;
import org.openmetadata.service.Entity;

/** The trigger index answers from its snapshot: nothing on its query path reads storage. */
@AnalyzeClasses(
    packages = "org.openmetadata.service.governance.workflows.trigger",
    importOptions = ImportOption.DoNotIncludeTests.class)
class TriggerArchitectureTest {

  @ArchTest
  static final ArchRule theIndexReadsNothing =
      noClasses()
          .that()
          .haveSimpleNameStartingWith("TriggerIndex")
          .and()
          .doNotHaveSimpleName("TriggerIndexBuilder")
          .or()
          .haveSimpleName("TriggerEvent")
          .or()
          .haveSimpleName("TriggerCandidate")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage("org.jdbi..", "org.openmetadata.service.jdbi3..", "org.flowable..")
          .orShould()
          .callMethodWhere(target(owner(name(Entity.class.getName()))));
}
