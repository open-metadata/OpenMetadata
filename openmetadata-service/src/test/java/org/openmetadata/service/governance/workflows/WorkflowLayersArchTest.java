/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.openmetadata.service.governance.workflows;

import static com.tngtech.archunit.base.DescribedPredicate.not;
import static com.tngtech.archunit.core.domain.JavaCall.Predicates.target;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.assignableTo;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.belongToAnyOf;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAPackage;
import static com.tngtech.archunit.core.domain.properties.HasName.Predicates.nameMatching;
import static com.tngtech.archunit.core.domain.properties.HasOwner.Predicates.With.owner;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;
import org.flowable.engine.delegate.JavaDelegate;
import org.jdbi.v3.core.Handle;
import org.openmetadata.sdk.PipelineServiceClientInterface;
import org.openmetadata.service.governance.approval.ChangeRequestService;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.createAndRunIngestionPipeline.RunIngestionPipelineDelegate;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.createAndRunIngestionPipeline.RunIngestionPipelineImpl;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.impl.ApplyRecognizerFeedbackImpl;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.impl.CheckEntityAttributesImpl;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.impl.RejectRecognizerFeedbackImpl;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.runApp.RunAppDelegate;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.runApp.RunAppImpl;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.sink.SinkProvider;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.sink.SinkTaskDelegate;
import org.openmetadata.service.governance.workflows.elements.nodes.userTask.CreateTask;
import org.openmetadata.service.governance.workflows.elements.triggers.impl.FilterEntityImpl;
import org.openmetadata.service.jdbi3.AISkillRepository;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.ContextMemoryRepository;
import org.openmetadata.service.jdbi3.EntityDAO;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.GlossaryTermPendingLabels;
import org.openmetadata.service.jdbi3.LLMModelRepository;
import org.openmetadata.service.jdbi3.OntologyReleaseRepository;
import org.openmetadata.service.jdbi3.SystemRepository;
import org.openmetadata.service.jdbi3.TestCaseResolutionStatusRepository;
import org.openmetadata.service.jdbi3.TestCaseResultRepository;
import org.openmetadata.service.jdbi3.WorkflowDefinitionRepository;
import org.openmetadata.service.jdbi3.WorkflowInstanceRepository;
import org.openmetadata.service.jdbi3.WorkflowInstanceStateRepository;
import org.openmetadata.service.tasks.TaskAssigneeCleanup;
import org.openmetadata.service.tasks.TaskWorkflowHandler;

/**
 * Keeps the workflow layers apart: the rows layer (jdbi3) does not reach up into workflows, a use
 * case names a target and a decision and leaves the SQL to the layers below, and only {@link
 * LockPlan} takes a task or subject row lock, so every such lock follows the one lock order.
 *
 * <p>Each allowlist below is the baseline of classes that broke a rule before it existed. It only
 * shrinks: a class leaves it once it is changed to follow the rule, and no class joins it.
 */
@AnalyzeClasses(
    packages = "org.openmetadata.service",
    importOptions = ImportOption.DoNotIncludeTests.class)
class WorkflowLayersArchTest {
  private static final String JDBI3 = "org.openmetadata.service.jdbi3..";
  private static final String WORKFLOWS = "org.openmetadata.service.governance.workflows..";
  private static final String NODES = "org.openmetadata.service.governance.workflows.elements..";

  private static final DescribedPredicate<JavaClass> ROWS_REACHING_WORKFLOWS =
      belongToAnyOf(
          AISkillRepository.class,
          ContextMemoryRepository.class,
          EntityRepository.class,
          GlossaryTermPendingLabels.class,
          LLMModelRepository.class,
          OntologyReleaseRepository.class,
          SystemRepository.class,
          TestCaseResolutionStatusRepository.class,
          TestCaseResultRepository.class,
          WorkflowDefinitionRepository.class,
          WorkflowInstanceRepository.class,
          WorkflowInstanceStateRepository.class);

  private static final DescribedPredicate<JavaClass> USE_CASES =
      resideInAPackage(NODES)
          .or(belongToAnyOf(TaskWorkflowHandler.class, WorkflowInstanceTerminator.class))
          .as("use cases");

  private static final DescribedPredicate<JavaClass> USE_CASES_WITH_SQL =
      belongToAnyOf(
          ApplyRecognizerFeedbackImpl.class,
          CheckEntityAttributesImpl.class,
          RejectRecognizerFeedbackImpl.class,
          RunAppImpl.class,
          CreateTask.class,
          FilterEntityImpl.class,
          TaskWorkflowHandler.class);

  private static final DescribedPredicate<JavaClass> ROWS =
      assignableTo(Handle.class)
          .or(assignableTo(CollectionDAO.class))
          .or(assignableTo(EntityDAO.class))
          .as("a Handle or a DAO");

  // OntologyReviewReconciler locks its workflow definition's row, which is neither a task nor a
  // subject. The others lock and read a row in one statement and keep that read's filter.
  private static final DescribedPredicate<JavaClass> ROW_LOCKS_OUTSIDE_THE_PLAN =
      belongToAnyOf(
          OntologyReviewReconciler.class,
          AIAssetApprovalWorkflow.class,
          RegistryReviewNotes.class,
          ChangeRequestService.class,
          TaskAssigneeCleanup.class);

  @ArchTest
  static final ArchRule rowsDoNotDependOnWorkflows =
      noClasses()
          .that()
          .resideInAPackage(JDBI3)
          .and(not(ROWS_REACHING_WORKFLOWS))
          .should()
          .dependOnClassesThat()
          .resideInAPackage(WORKFLOWS)
          .because(
              "jdbi3 reaches workflows only through interfaces it owns, such as TaskWriteHooks");

  @ArchTest
  static final ArchRule useCasesLeaveTheSqlToTheLayersBelow =
      noClasses()
          .that(USE_CASES)
          .and(not(USE_CASES_WITH_SQL))
          .should()
          .dependOnClassesThat(ROWS)
          .because("a use case names a target and a decision; WorkflowUnit reads and locks rows");

  @ArchTest
  static final ArchRule onlyTheLockPlanTakesWorkflowRowLocks =
      noClasses()
          .that(not(belongToAnyOf(LockPlan.class)))
          .should()
          .callMethodWhere(
              target(owner(assignableTo(WorkflowRows.class)))
                  .and(target(nameMatching("lockSubjects|lockExistingSubjects|lockTasks"))))
          .because("the lock plan takes subjects before tasks, each once per unit");

  @ArchTest
  static final ArchRule workflowsLockRowsOnlyThroughTheirRows =
      noClasses()
          .that()
          .resideInAnyPackage(
              WORKFLOWS,
              "org.openmetadata.service.governance.approval..",
              "org.openmetadata.service.tasks..")
          .and(not(assignableTo(WorkflowRows.class)))
          .and(not(ROW_LOCKS_OUTSIDE_THE_PLAN))
          .should()
          .callMethodWhere(
              target(owner(assignableTo(EntityDAO.class)))
                  .and(target(nameMatching("findJsonByIdForUpdate|lockIdsForUpdate"))))
          .because("a task or subject row is locked through WorkflowUnit");

  @ArchTest
  static final ArchRule listenersAreNotSteps =
      noClasses()
          .that()
          .resideInAPackage(WORKFLOWS)
          .and()
          .haveSimpleNameEndingWith("Listener")
          .should()
          .implement(JavaDelegate.class)
          .because("StepSavepoints would open a second savepoint around each listener call");

  @ArchTest
  static final ArchRule onlyRunStepsHoldThePipelineServiceClient =
      noClasses()
          .that()
          .resideInAPackage(WORKFLOWS)
          .and(
              not(
                  belongToAnyOf(
                      WorkflowHandler.class,
                      RunIngestionPipelineDelegate.class,
                      RunIngestionPipelineImpl.class,
                      RunAppDelegate.class,
                      RunAppImpl.class)))
          .should()
          .dependOnClassesThat()
          .areAssignableTo(PipelineServiceClientInterface.class)
          .because("a call to another system belongs in an OutsideStep, which holds no locks");

  @ArchTest
  static final ArchRule onlyTheSinkStepWritesToASink =
      noClasses()
          .that(not(belongToAnyOf(SinkTaskDelegate.class)))
          .and(not(assignableTo(SinkProvider.class)))
          .should()
          .callMethodWhere(
              target(owner(assignableTo(SinkProvider.class)))
                  .and(target(nameMatching("write|writeBatch|finishBatch"))))
          .because("a call to another system belongs in an OutsideStep, which holds no locks");
}
