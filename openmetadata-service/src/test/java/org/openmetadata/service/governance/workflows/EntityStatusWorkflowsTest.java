package org.openmetadata.service.governance.workflows;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.google.common.util.concurrent.Uninterruptibles;
import java.io.IOException;
import java.io.InputStream;
import java.sql.Connection;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import org.jdbi.v3.core.Jdbi;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.openmetadata.schema.entity.data.Metric;
import org.openmetadata.schema.governance.workflows.LifecycleConfiguration;
import org.openmetadata.schema.governance.workflows.LifecycleTransition;
import org.openmetadata.schema.governance.workflows.LifecycleTransitionTrigger;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.WorkflowDefinitionRepository;
import org.openmetadata.service.resources.settings.SettingsSnapshotTransactionHandler;
import org.openmetadata.service.util.PostCommitActionQueue;

class EntityStatusWorkflowsTest {
  private static final Predicate<String> ANY_CONDITIONS = conditions -> true;
  private static final String METRIC_APPROVAL_WORKFLOW =
      "/json/data/governance/workflows/MetricApprovalWorkflow.json";
  private static final Set<String> APPROVAL_STEPS =
      Set.of("userApprovalTask", "rollbackEntityTask");
  private static final String EXCLUDED_METRIC = "internal_metric";

  @Test
  void approvalWorkflowOwnsTheStageOfTheTypeItStartsOn() throws IOException {
    WorkflowDefinition workflow = workflow(metricApprovalWorkflow());

    assertTrue(EntityStatusWorkflows.ownsStage(workflow));
    assertTrue(EntityStatusWorkflows.startsOn(workflow, Entity.METRIC));
    assertFalse(EntityStatusWorkflows.startsOn(workflow, Entity.TABLE));
  }

  @Test
  void anEnforceWorkflowsApprovalPublishesTheHeldChangeAndOwnsNoStage() throws IOException {
    ObjectNode json = metricApprovalWorkflow();
    ArrayNode nodes = (ArrayNode) json.get("nodes");
    ArrayNode approvalOnly = nodes.arrayNode();
    for (JsonNode node : nodes) {
      if (!"setEntityAttributeTask".equals(node.path("subType").asText())) {
        approvalOnly.add(node);
      }
    }
    json.set("nodes", approvalOnly);
    ((ObjectNode) json.path("trigger").path("config")).put("approvalMode", "Enforce");

    assertFalse(EntityStatusWorkflows.ownsStage(workflow(json)));
    ((ObjectNode) json.path("trigger").path("config")).put("approvalMode", "Default");
    assertTrue(EntityStatusWorkflows.ownsStage(workflow(json)));
  }

  @Test
  void suspendedWorkflowOwnsNoStage() throws IOException {
    WorkflowDefinition workflow = workflow(metricApprovalWorkflow()).withSuspended(true);

    assertFalse(EntityStatusWorkflows.ownsStage(workflow));
  }

  @Test
  void workflowThatNeverSetsTheStageOwnsNone() throws IOException {
    ObjectNode json = metricApprovalWorkflow();
    ArrayNode nodes = (ArrayNode) json.get("nodes");
    ArrayNode withoutStageSteps = nodes.arrayNode();
    for (JsonNode node : nodes) {
      if (!APPROVAL_STEPS.contains(node.path("subType").asText())) {
        if (node.has("config") && node.get("config").has("fieldName")) {
          ((ObjectNode) node.get("config")).put("fieldName", "description");
        }
        withoutStageSteps.add(node);
      }
    }
    json.set("nodes", withoutStageSteps);

    assertFalse(EntityStatusWorkflows.ownsStage(workflow(json)));
  }

  @Test
  void deprecatedSingleEntityTypeTriggerStillCounts() throws IOException {
    ObjectNode json = metricApprovalWorkflow();
    ObjectNode config = (ObjectNode) json.get("trigger").get("config");
    config.remove("entityTypes");
    config.put("entityType", Entity.METRIC);

    assertTrue(EntityStatusWorkflows.startsOn(workflow(json), Entity.METRIC));
  }

  @Test
  void workflowDoesNotApplyToEntitiesItsTriggerFilterExcludes() throws IOException {
    ObjectNode json = metricApprovalWorkflow();
    ObjectNode filter = ((ObjectNode) json.get("trigger").get("config")).putObject("filter");
    filter.put(Entity.METRIC, "{\"==\":[{\"var\":\"name\"},\"" + EXCLUDED_METRIC + "\"]}");
    WorkflowDefinition workflow = workflow(json);

    assertFalse(
        EntityStatusWorkflows.appliesTo(
            workflow, Entity.METRIC, new Metric().withName(EXCLUDED_METRIC)));
    assertTrue(
        EntityStatusWorkflows.appliesTo(
            workflow, Entity.METRIC, new Metric().withName("weekly_active_users")));
  }

  @Test
  void onlyTheGovernanceBotChangesAStageAsTheWorkflow() {
    assertTrue(
        EntityStatusWorkflows.isWorkflowChange(
            new Metric().withUpdatedBy(WorkflowEventConsumer.GOVERNANCE_BOT)));
    assertTrue(
        EntityStatusWorkflows.isWorkflowChange(
            new Metric()
                .withUpdatedBy("alice")
                .withImpersonatedBy(WorkflowEventConsumer.GOVERNANCE_BOT)));
    assertFalse(EntityStatusWorkflows.isWorkflowChange(new Metric().withUpdatedBy("alice")));
  }

  @Test
  void aTransactionThatPredatesDeploymentCannotCacheTheOldWorkflowsForLaterRequests()
      throws Exception {
    Connection connection = mock(Connection.class);
    when(connection.getAutoCommit()).thenReturn(true);
    Jdbi jdbi = Jdbi.create(() -> connection);
    SettingsSnapshotTransactionHandler.install(jdbi);
    AtomicReference<String> visible = new AtomicReference<>("before deployment");
    var cache = new EntityStatusWorkflows.InvalidatingCache<>(Duration.ofMinutes(1), visible::get);

    jdbi.useTransaction(
        handle -> {
          // Another connection commits a deployment after this reader took its snapshot.
          cache.invalidate();
          assertEquals("before deployment", cache.get());
        });
    visible.set("after deployment");
    assertEquals("after deployment", cache.get());
  }

  @Test
  void aLoadStillRunningWhenTheWorkflowsChangeIsNeverServedAfterIt()
      throws InterruptedException, ExecutionException, TimeoutException {
    final CountDownLatch loading = new CountDownLatch(1);
    final CountDownLatch release = new CountDownLatch(1);
    final AtomicInteger loads = new AtomicInteger();
    final EntityStatusWorkflows.InvalidatingCache<String> cache =
        new EntityStatusWorkflows.InvalidatingCache<>(
            Duration.ofMinutes(1),
            () -> {
              if (loads.getAndIncrement() > 0) {
                return "after";
              }
              loading.countDown();
              Uninterruptibles.awaitUninterruptibly(release);
              return "before";
            });

    final CompletableFuture<String> inFlight = CompletableFuture.supplyAsync(cache::get);
    assertTrue(loading.await(5, SECONDS));
    cache.invalidate();
    release.countDown();

    assertEquals("before", inFlight.get(5, SECONDS));
    assertEquals("after", cache.get());
  }

  /**
   * A restore runs the workflow hooks inside its transaction. A stage write that loads the
   * workflows before the restore commits reads the workflow as still deleted; the restored workflow
   * must own the stage as soon as the restore commits.
   */
  @Test
  void aStageWorkflowRestoredInATransactionOwnsTheStageOnceItCommits() throws IOException {
    WorkflowDefinition workflow = workflow(metricApprovalWorkflow());
    AtomicReference<List<WorkflowDefinition>> stored = new AtomicReference<>(List.of());
    WorkflowDefinitionRepository repository = mock(WorkflowDefinitionRepository.class);
    WorkflowHandler handler = mock(WorkflowHandler.class);
    when(repository.listReadable()).thenAnswer(invocation -> stored.get());
    when(handler.isDeployed(any())).thenReturn(true);
    try (MockedStatic<Entity> entity = mockStatic(Entity.class);
        MockedStatic<WorkflowHandler> handlers = mockStatic(WorkflowHandler.class)) {
      entity
          .when(() -> Entity.getEntityRepository(Entity.WORKFLOW_DEFINITION))
          .thenReturn(repository);
      handlers.when(WorkflowHandler::isInitialized).thenReturn(true);
      handlers.when(WorkflowHandler::getInstance).thenReturn(handler);
      EntityStatusWorkflows.invalidate();
      PostCommitActionQueue.begin();
      try {
        EntityStatusWorkflows.invalidate();
        assertTrue(EntityStatusWorkflows.ACTIVE.owningStageOf(Entity.METRIC).isEmpty());
        stored.set(List.of(workflow));
        PostCommitActionQueue.run(PostCommitActionQueue.drain());
      } finally {
        PostCommitActionQueue.clear();
      }
      assertEquals(
          List.of(workflow.getName()),
          EntityStatusWorkflows.ACTIVE.owningStageOf(Entity.METRIC),
          "A restored workflow must own the stage once its restore is committed");
    } finally {
      EntityStatusWorkflows.invalidate();
    }
  }

  @Test
  void nothingOwnsAStageWhileTheWorkflowEngineIsDown() {
    EntityStatusWorkflows.invalidate();

    assertTrue(EntityStatusWorkflows.ACTIVE.owningStageOf(Entity.METRIC).isEmpty());
    assertTrue(
        EntityStatusWorkflows.ACTIVE
            .owningStageOf(Entity.METRIC, new Metric().withName("weekly"))
            .isEmpty());
  }

  @Test
  void aLifecyclePlaybookOwnsTheStageOnlyWhenItIsTheApplicableOwner() throws IOException {
    WorkflowDefinition approval = workflow(metricApprovalWorkflow()).withName("B_MetricApproval");
    WorkflowDefinition playbook = playbook("C_MetricLifecycle");
    Metric metric = new Metric().withName("weekly_active_users");

    assertTrue(EntityStatusWorkflows.playbookOwnsStage(List.of(playbook), Entity.METRIC, metric));
    assertFalse(EntityStatusWorkflows.playbookOwnsStage(List.of(approval), Entity.METRIC, metric));
    assertFalse(
        EntityStatusWorkflows.playbookOwnsStage(
            List.of(playbook, approval), Entity.METRIC, metric));
    assertTrue(
        EntityStatusWorkflows.playbookOwnsStage(
            List.of(approval, playbook("A_MetricLifecycle")), Entity.METRIC, metric));
    assertFalse(
        EntityStatusWorkflows.playbookOwnsStage(List.of(playbook), Entity.GLOSSARY_TERM, metric));
  }

  @Test
  void aPlaybookOwnsNoStageForEntitiesItsTriggerFilterExcludes() throws IOException {
    ObjectNode json = metricApprovalWorkflow();
    ((ObjectNode) json.get("trigger").get("config"))
        .putObject("filter")
        .put(Entity.METRIC, "{\"==\":[{\"var\":\"name\"},\"" + EXCLUDED_METRIC + "\"]}");
    WorkflowDefinition playbook = asPlaybook(workflow(json).withName("MetricLifecycle"));

    assertFalse(
        EntityStatusWorkflows.playbookOwnsStage(
            List.of(playbook), Entity.METRIC, new Metric().withName(EXCLUDED_METRIC)));
  }

  @Test
  void onlyWorkflowsThatSetTheStageInANodeWriteItThemselves() throws IOException {
    ObjectNode approvalOnly = metricApprovalWorkflow();
    ArrayNode nodes = (ArrayNode) approvalOnly.get("nodes");
    ArrayNode withoutSetSteps = nodes.arrayNode();
    for (JsonNode node : nodes) {
      if (!"setEntityAttributeTask".equals(node.path("subType").asText())) {
        withoutSetSteps.add(node);
      }
    }
    approvalOnly.set("nodes", withoutSetSteps);

    assertTrue(EntityStatusWorkflows.writesStageInANode(workflow(metricApprovalWorkflow())));
    assertFalse(EntityStatusWorkflows.writesStageInANode(workflow(approvalOnly)));
  }

  @Test
  void theStagesAUserCanRequestAreTheOnRequestTransitionsLeavingTheCurrentStage()
      throws IOException {
    WorkflowDefinition playbook = branchingPlaybook();

    assertEquals(
        List.of("Deprecated", "Rejected"),
        EntityStatusWorkflows.onRequestTargets(playbook, "In Review", ANY_CONDITIONS));
    assertEquals(
        List.of("Deprecated", "Draft"),
        EntityStatusWorkflows.onRequestTargets(playbook, "Rejected", ANY_CONDITIONS));
    assertEquals(
        List.of("Deprecated"),
        EntityStatusWorkflows.onRequestTargets(playbook, "Draft", ANY_CONDITIONS));
    assertEquals(
        List.of(), EntityStatusWorkflows.onRequestTargets(playbook, "Deprecated", ANY_CONDITIONS));
  }

  @Test
  void anOnRequestTransitionWhoseConditionsTheAssetDoesNotMeetIsNotOffered() throws IOException {
    WorkflowDefinition playbook = playbook("MetricLifecycle");
    String described = "{\"!!\":[{\"var\":\"description\"}]}";
    playbook
        .getConfig()
        .getLifecycle()
        .withTransitions(
            List.of(
                onRequest(EntityStatus.APPROVED, EntityStatus.IN_REVIEW).withConditions(described),
                onRequest(EntityStatus.DEPRECATED)));

    assertEquals(
        List.of("Deprecated"),
        EntityStatusWorkflows.onRequestTargets(playbook, "In Review", conditions -> false));
    assertEquals(
        List.of("Approved", "Deprecated"),
        EntityStatusWorkflows.onRequestTargets(playbook, "In Review", ANY_CONDITIONS));
    assertTrue(EntityStatusWorkflows.offersOnRequest(playbook, "In Review", "Approved"));
  }

  @Test
  void anOnRequestTransitionIsFoundOnlyFromTheStagesItLeaves() throws IOException {
    WorkflowDefinition playbook = branchingPlaybook();

    assertTrue(
        EntityStatusWorkflows.onRequestTransition(playbook, "In Review", "Rejected").isPresent());
    assertTrue(
        EntityStatusWorkflows.onRequestTransition(playbook, "Approved", "Rejected").isEmpty());
    assertTrue(EntityStatusWorkflows.onRequestTransition(playbook, "Draft", "Archived").isEmpty());
  }

  @Test
  void onlyTheLifecyclesTransitionsCountAsTransitionsNotItsOnboardingPath() throws IOException {
    WorkflowDefinition playbook = branchingPlaybook();

    assertTrue(EntityStatusWorkflows.makesTransition(playbook, "In Review", "Rejected"));
    assertTrue(EntityStatusWorkflows.makesTransition(playbook, "Approved", "Archived"));
    assertFalse(EntityStatusWorkflows.makesTransition(playbook, "Draft", "In Review"));
    assertFalse(EntityStatusWorkflows.makesTransition(playbook, "Archived", "Archived"));
  }

  @Test
  void noTransitionMovesAnAssetToUnprocessed() throws IOException {
    WorkflowDefinition playbook = playbook("MetricLifecycle");
    playbook
        .getConfig()
        .getLifecycle()
        .withTransitions(List.of(onRequest(EntityStatus.UNPROCESSED)));

    assertEquals(
        List.of(), EntityStatusWorkflows.onRequestTargets(playbook, "Approved", ANY_CONDITIONS));
    assertFalse(EntityStatusWorkflows.makesTransition(playbook, "Approved", "Unprocessed"));
  }

  @Test
  void aWorkflowWithoutLifecycleTransitionsHasNoRequestableStages() throws IOException {
    assertEquals(
        List.of(),
        EntityStatusWorkflows.onRequestTargets(
            playbook("MetricLifecycle"), "Draft", ANY_CONDITIONS));
    assertEquals(
        List.of(),
        EntityStatusWorkflows.onRequestTargets(
            workflow(metricApprovalWorkflow()), "Draft", ANY_CONDITIONS));
  }

  @Test
  void aStageChangeIsMatchedToTheTransitionsOfLifecyclesOnItsTypeAlone() throws IOException {
    final List<WorkflowDefinition> workflows =
        List.of(workflow(metricApprovalWorkflow()), branchingPlaybook());

    assertTrue(
        EntityStatusWorkflows.anyTransitionMoves(
            workflows, Entity.METRIC, "In Review", "Rejected"));
    assertFalse(
        EntityStatusWorkflows.anyTransitionMoves(workflows, Entity.METRIC, "Draft", "In Review"));
    assertFalse(
        EntityStatusWorkflows.anyTransitionMoves(workflows, Entity.TABLE, "In Review", "Rejected"));
    assertFalse(
        EntityStatusWorkflows.anyTransitionMoves(
            List.of(workflow(metricApprovalWorkflow())), Entity.METRIC, "In Review", "Rejected"));
  }

  // Any stage to Deprecated, In Review to Rejected, Rejected back to Draft and Approved to
  // Archived, each on request.
  private static WorkflowDefinition branchingPlaybook() throws IOException {
    WorkflowDefinition playbook = playbook("MetricLifecycle");
    playbook
        .getConfig()
        .getLifecycle()
        .withTransitions(
            List.of(
                onRequest(EntityStatus.DEPRECATED),
                onRequest(EntityStatus.REJECTED, EntityStatus.IN_REVIEW),
                onRequest(EntityStatus.DRAFT, EntityStatus.REJECTED),
                onRequest(EntityStatus.ARCHIVED, EntityStatus.APPROVED)));
    return playbook;
  }

  private static LifecycleTransition onRequest(EntityStatus to, EntityStatus... from) {
    return new LifecycleTransition()
        .withFrom(Set.of(from))
        .withTo(to)
        .withTrigger(LifecycleTransitionTrigger.ON_REQUEST);
  }

  private static WorkflowDefinition playbook(String name) throws IOException {
    return asPlaybook(workflow(metricApprovalWorkflow()).withName(name));
  }

  private static WorkflowDefinition asPlaybook(WorkflowDefinition workflow) {
    return workflow.withConfig(
        workflow
            .getConfig()
            .withLifecycle(
                new LifecycleConfiguration()
                    .withVersion(LifecycleConfiguration.Version._1)
                    .withEntityType(LifecycleConfiguration.EntityType.METRIC)
                    .withGates(List.of())));
  }

  private static ObjectNode metricApprovalWorkflow() throws IOException {
    try (InputStream in =
        EntityStatusWorkflowsTest.class.getResourceAsStream(METRIC_APPROVAL_WORKFLOW)) {
      return (ObjectNode) JsonUtils.readTree(new String(in.readAllBytes(), UTF_8));
    }
  }

  private static WorkflowDefinition workflow(ObjectNode json) {
    return JsonUtils.treeToValue(json, WorkflowDefinition.class);
  }
}
