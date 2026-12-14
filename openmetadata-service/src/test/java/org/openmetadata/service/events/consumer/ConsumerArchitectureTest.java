package org.openmetadata.service.events.consumer;

import static com.tngtech.archunit.core.domain.JavaCall.Predicates.target;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.assignableTo;
import static com.tngtech.archunit.core.domain.properties.HasName.Predicates.name;
import static com.tngtech.archunit.core.domain.properties.HasOwner.Predicates.With.owner;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;
import java.util.Timer;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import org.openmetadata.service.Entity;
import org.openmetadata.service.OpenMetadataApplication;
import org.openmetadata.service.events.consumer.api.ChangeEventConsumer;
import org.openmetadata.service.events.consumer.runtime.port.PositionStore;
import org.openmetadata.service.governance.workflows.elements.triggers.PeriodicBatchEntityTrigger;
import org.openmetadata.service.jdbi3.AccessControlDAOs.ChangeEventDAO;
import org.openmetadata.service.jdbi3.KpiRepository;
import org.openmetadata.service.jdbi3.QuartzConnectionProvider;
import org.openmetadata.service.resources.apps.AppResource;
import org.openmetadata.service.resources.search.SearchResource;

/** The rules that keep the consumer contract, the runtime and the consumers apart. */
@AnalyzeClasses(
    packages = "org.openmetadata.service",
    importOptions = ImportOption.DoNotIncludeTests.class)
class ConsumerArchitectureTest {
  static final String CONSUMER = "org.openmetadata.service.events.consumer";
  static final String API = CONSUMER + ".api";
  static final String RUNTIME = CONSUMER + ".runtime";
  static final String STORE = RUNTIME + ".store";
  static final String METRICS = RUNTIME + ".metrics";
  static final String BOOTSTRAP = CONSUMER + ".bootstrap";
  static final String QUARTZ = "org.quartz..";
  static final String APPS = "org.openmetadata.service.apps..";
  static final String HEALTH_CHECK = "org.openmetadata.service.monitoring..";
  static final String AUDIT = "org.openmetadata.service.audit..";
  static final String WORKFLOW_TRIGGER = "org.openmetadata.service.governance.workflows.trigger..";
  static final String WORKFLOW_READ = "org.openmetadata.service.governance.workflows.read..";
  // While the Quartz alert scheduler still runs alerts, rule 5 holds for what runs on the runtime.
  static final String[] ON_THE_RUNTIME = {
    API + "..", RUNTIME + "..", BOOTSTRAP + "..", AUDIT, WORKFLOW_TRIGGER, WORKFLOW_READ
  };

  /** 1. Other distributions compile against the contract, so it depends on nothing of the server. */
  @ArchTest
  static final ArchRule theContractUsesOnlyTheJdkAndSchemaTypes =
      classes()
          .that()
          .resideInAPackage(API)
          .should()
          .onlyDependOnClassesThat()
          .resideInAnyPackage(API, "java..", "org.openmetadata.schema..");

  /** 2. The runtime reaches storage and metrics only through its ports and its listener. */
  @ArchTest
  static final ArchRule theRuntimeKnowsNoStorageMetricsSchedulerHttpOrFeature =
      noClasses()
          .that()
          .resideInAPackage(RUNTIME + "..")
          .and()
          .resideOutsideOfPackages(STORE + "..", METRICS + "..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "org.jdbi..",
              "io.micrometer..",
              QUARTZ,
              "jakarta.ws.rs..",
              "org.openmetadata.service.alerting..",
              "org.openmetadata.service.governance..");

  /** 3. Consumers and the rest of the server see the contract, never the runtime. */
  @ArchTest
  static final ArchRule onlyTheAssemblyAndTheServerStartNameTheRuntime =
      noClasses()
          .that()
          .resideOutsideOfPackages(RUNTIME + "..", BOOTSTRAP + "..")
          .and()
          .doNotBelongToAnyOf(OpenMetadataApplication.class)
          .should()
          .dependOnClassesThat()
          .resideInAPackage(RUNTIME + "..");

  /** 4. Only the store speaks SQL to the runtime's tables. */
  @ArchTest
  static final ArchRule onlyTheStoreUsesTheRuntimeSql =
      noClasses()
          .that()
          .resideOutsideOfPackage(STORE + "..")
          .should()
          .dependOnClassesThat()
          .haveFullyQualifiedName(STORE + ".ConsumerStoreDao");

  /** 4. A position moves only in a turn's fenced commit, through the runtime. */
  @ArchTest
  static final ArchRule positionsAreCommittedOnlyByTheRuntime =
      noClasses()
          .that()
          .resideOutsideOfPackages(RUNTIME, STORE + "..")
          .should()
          .callMethodWhere(
              target(owner(assignableTo(PositionStore.class))).and(target(name("commit"))));

  /**
   * 5. Quartz runs applications and the health check, with the server that starts them and the
   * endpoints that act on them. Nothing that reads change events uses it.
   */
  @ArchTest
  static final ArchRule onlyTheApplicationSchedulerAndTheHealthCheckUseQuartz =
      noClasses()
          .that()
          .resideOutsideOfPackages(APPS, HEALTH_CHECK)
          .and()
          .resideInAnyPackage(ON_THE_RUNTIME)
          .and()
          .doNotBelongToAnyOf(
              OpenMetadataApplication.class,
              AppResource.class,
              SearchResource.class,
              QuartzConnectionProvider.class,
              KpiRepository.class,
              PeriodicBatchEntityTrigger.class)
          .should()
          .dependOnClassesThat()
          .resideInAPackage(QUARTZ);

  /** 5. Ratchet at zero: no consumer, alert or workflow dispatch is a Quartz job. */
  @ArchTest
  static final ArchRule noQuartzJobRunsAConsumer =
      noClasses()
          .that()
          .resideOutsideOfPackages(APPS, HEALTH_CHECK)
          .should()
          .implement("org.quartz.Job");

  /** 5. Ratchet at zero: the consumer and alerting packages import nothing of Quartz. */
  @ArchTest
  static final ArchRule consumersAndAlertsImportNoQuartz =
      noClasses()
          .that()
          .resideInAnyPackage(
              API + "..",
              RUNTIME + "..",
              BOOTSTRAP + "..",
              AUDIT,
              WORKFLOW_TRIGGER,
              WORKFLOW_READ,
              "org.openmetadata.service.alerting..")
          .should()
          .dependOnClassesThat()
          .resideInAPackage(QUARTZ);

  /**
   * Ratchet at zero: a consumer runs no loop or queue of its own. The runtime gives it its turns;
   * a thread, an executor, a timer or a blocking queue in a consumer is a second driver.
   */
  @ArchTest
  static final ArchRule noConsumerRunsALoopOrQueueOfItsOwn =
      noClasses()
          .that()
          .areAssignableTo(ChangeEventConsumer.class)
          .should()
          .dependOnClassesThat()
          .belongToAnyOf(
              Thread.class,
              ExecutorService.class,
              Executors.class,
              ScheduledExecutorService.class,
              Timer.class,
              BlockingQueue.class);

  /**
   * Ratchet at zero: a consumer reads change events only through its turn, which the runtime's
   * log reader fills. The public listing of change events and an alert's diagnostics read them for
   * people, not to act on them, and stay outside this rule.
   */
  @ArchTest
  static final ArchRule consumersReadChangeEventsOnlyThroughTheirTurn =
      noClasses()
          .that()
          .areAssignableTo(ChangeEventConsumer.class)
          .should()
          .dependOnClassesThat()
          .areAssignableTo(ChangeEventDAO.class);

  /** 7. The contract and the runtime look nothing up: they are given what they use. */
  @ArchTest
  static final ArchRule theContractAndTheRuntimeLookNothingUp =
      noClasses()
          .that()
          .resideInAnyPackage(API + "..", RUNTIME + "..")
          .should()
          .dependOnClassesThat()
          .belongToAnyOf(Entity.class)
          .orShould()
          .callMethodWhere(target(name("getInstance")));
}
