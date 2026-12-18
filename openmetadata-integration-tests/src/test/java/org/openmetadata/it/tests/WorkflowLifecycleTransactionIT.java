package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.TableTestFactory;
import org.openmetadata.it.util.OssTestServer;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.governance.CreateWorkflowDefinition;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.TaskCategory;
import org.openmetadata.schema.type.TaskEntityType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.workflows.WorkflowHandler;
import org.openmetadata.service.jdbi3.TaskRepository;
import org.openmetadata.service.jdbi3.WorkflowDefinitionRepository;

/**
 * A write that changes a workflow in the engine commits it in the OpenMetadata transaction
 * (ADR:2026-12-16-workflow-commands-commit-in-the-om-transaction): the definition's deploy, delete
 * and suspend, and the run a workflow-managed task starts when it is created. Each write runs
 * inside an enclosing transaction that is rolled back, and must leave the engine as it found it.
 */
@ExtendWith(TestNamespaceExtension.class)
class WorkflowLifecycleTransactionIT {
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final String MATCH_ANY = "{\"and\":[{\"!!\":{\"var\":\"name\"}}]}";
  private static final String MATCH_NONE = "{\"and\":[{\"!\":{\"var\":\"name\"}}]}";

  @BeforeEach
  void requireEmbeddedServer() {
    assumeFalse(OssTestServer.isExternalMode(), "Writes through the server's repositories");
  }

  @Test
  void aRolledBackUpdateKeepsTheDeployedVersion(TestNamespace ns) throws Exception {
    final WorkflowDefinition created = create(ns.prefix("rolledBackUpdate"));
    try {
      final int version = deployedVersion(created);
      final WorkflowDefinition changed = withRule(stored(created), MATCH_NONE);

      rollBack(() -> repository().createOrUpdate(null, changed, "admin"));
      assertEquals(version, deployedVersion(created));
      assertTrue(JsonUtils.pojoToJson(stored(created)).contains(ruleJson(MATCH_ANY)));

      repository().createOrUpdate(null, changed, "admin");
      assertEquals(version + 1, deployedVersion(created));
    } finally {
      delete(created);
    }
  }

  @Test
  void aRolledBackHardDeleteKeepsTheDefinitionDeployed(TestNamespace ns) throws Exception {
    final WorkflowDefinition created = create(ns.prefix("rolledBackDelete"));
    try {
      final int version = deployedVersion(created);

      rollBack(() -> repository().deleteInternal("admin", created.getId(), true, true));
      assertNotNull(stored(created));
      assertEquals(version, deployedVersion(created));
    } finally {
      delete(created);
    }
  }

  @Test
  void aRolledBackSuspendLeavesTheWorkflowActive(TestNamespace ns) throws Exception {
    final WorkflowDefinition created = create(ns.prefix("rolledBackSuspend"));
    try {
      rollBack(() -> repository().suspendWorkflow(stored(created)));
      assertFalse(Boolean.TRUE.equals(stored(created).getSuspended()));
      assertFalse(handler().isMainWorkflowSuspended(created.getName()));

      repository().suspendWorkflow(stored(created));
      assertTrue(stored(created).getSuspended());
      assertTrue(handler().isMainWorkflowSuspended(created.getName()));
    } finally {
      delete(created);
    }
  }

  @Test
  void aRolledBackTaskCreationStartsNoRun(TestNamespace ns) {
    final Table table =
        TableTestFactory.createSimple(
            ns, DatabaseSchemaTestFactory.createSimple(ns).getFullyQualifiedName());
    final TaskRepository tasks = (TaskRepository) Entity.getEntityRepository(Entity.TASK);

    final Task rolledBack = suggestion(ns, table);
    rollBack(() -> tasks.create(null, rolledBack));
    assertNull(storedTask(rolledBack.getId()));
    assertEquals(0, runsOf(rolledBack.getId()));

    final Task created = ns.trackRoot(Entity.TASK, tasks.create(null, suggestion(ns, table)));
    assertNotNull(storedTask(created.getId()));
    assertTrue(runsOf(created.getId()) > 0);
  }

  private static void rollBack(Runnable write) {
    assertThrows(
        IllegalStateException.class,
        () ->
            repository()
                .executeInTransaction(
                    () -> {
                      write.run();
                      throw new IllegalStateException("Roll back the enclosing transaction");
                    }));
  }

  private static Task suggestion(TestNamespace ns, Table table) {
    return new Task()
        .withId(UUID.randomUUID())
        .withName(ns.prefix("suggestion-" + UUID.randomUUID()))
        .withCategory(TaskCategory.MetadataUpdate)
        .withType(TaskEntityType.Suggestion)
        .withAbout(table.getEntityReference())
        .withAssignees(
            List.of(SdkClients.adminClient().users().getByName("admin").getEntityReference()))
        .withPayload(
            Map.of(
                "suggestionType", "Description",
                "fieldPath", "description",
                "suggestedValue", "suggested",
                "source", "Agent",
                "confidence", 85.0))
        .withCreatedBy(SdkClients.adminClient().users().getByName("admin").getEntityReference())
        .withCreatedAt(System.currentTimeMillis())
        .withUpdatedBy("admin")
        .withUpdatedAt(System.currentTimeMillis());
  }

  private static String storedTask(UUID id) {
    final var rows = Entity.getCollectionDAO().taskDAO();
    return rows.findById(rows.getTableName(), id, "");
  }

  /** The task's id is the business key of the run its creation starts. */
  private static long runsOf(UUID taskId) {
    return handler()
        .getRuntimeService()
        .createProcessInstanceQuery()
        .processInstanceBusinessKey(taskId.toString())
        .count();
  }

  private static WorkflowHandler handler() {
    return WorkflowHandler.getInstance();
  }

  private static WorkflowDefinitionRepository repository() {
    return (WorkflowDefinitionRepository) Entity.getEntityRepository(Entity.WORKFLOW_DEFINITION);
  }

  private static WorkflowDefinition stored(WorkflowDefinition workflow) {
    return repository().findByName(workflow.getName(), Include.NON_DELETED, false);
  }

  private static int deployedVersion(WorkflowDefinition workflow) {
    return handler()
        .getRepositoryService()
        .createProcessDefinitionQuery()
        .processDefinitionKey(workflow.getFullyQualifiedName())
        .latestVersion()
        .singleResult()
        .getVersion();
  }

  private static WorkflowDefinition withRule(WorkflowDefinition workflow, String rule)
      throws Exception {
    return JsonUtils.readValue(
        JsonUtils.pojoToJson(workflow).replace(ruleJson(MATCH_ANY), ruleJson(rule)),
        WorkflowDefinition.class);
  }

  private static String ruleJson(String rule) throws Exception {
    return MAPPER.writeValueAsString(rule);
  }

  private static WorkflowDefinition create(String name) throws Exception {
    return SdkClients.adminClient()
        .workflowDefinitions()
        .create(MAPPER.readValue(workflowJson(name), CreateWorkflowDefinition.class));
  }

  private static void delete(WorkflowDefinition workflow) throws Exception {
    SdkClients.adminClient()
        .workflowDefinitions()
        .delete(workflow.getId().toString(), Map.of("hardDelete", "true", "recursive", "true"));
  }

  /** A periodic batch that is never scheduled, so it never runs against other suites. */
  private static String workflowJson(String name) throws Exception {
    return """
        {"name": "%s", "description": "lifecycle transaction",
         "config": {"storeStageStatus": false},
         "trigger": {"type": "periodicBatchEntity",
                     "config": {"entityTypes": ["table"], "schedule": {"scheduleTimeline": "None"},
                                "batchSize": 10, "filters": "{}"},
                     "output": ["relatedEntity", "updatedBy"]},
         "nodes": [
           {"name": "start", "type": "startEvent", "subType": "startEvent"},
           {"name": "check", "type": "automatedTask", "subType": "checkEntityAttributesTask",
            "config": {"rules": %s}, "inputNamespaceMap": {"relatedEntity": "global"}},
           {"name": "matched", "type": "endEvent", "subType": "endEvent"},
           {"name": "unmatched", "type": "endEvent", "subType": "endEvent"}
         ],
         "edges": [
           {"from": "start", "to": "check"},
           {"from": "check", "to": "matched", "condition": "true"},
           {"from": "check", "to": "unmatched", "condition": "false"}
         ]}
        """
        .formatted(name, ruleJson(MATCH_ANY));
  }
}
