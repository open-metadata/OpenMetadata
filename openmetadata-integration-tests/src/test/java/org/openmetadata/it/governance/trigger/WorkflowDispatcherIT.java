package org.openmetadata.it.governance.trigger;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.flowable.engine.HistoryService;
import org.flowable.engine.history.HistoricProcessInstance;
import org.flowable.variable.api.history.HistoricVariableInstance;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.TableTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.governance.CreateWorkflowDefinition;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.workflows.WorkflowHandler;
import org.openmetadata.service.governance.workflows.elements.TriggerFactory;

/**
 * The workflow dispatcher as the only path that starts event-based workflows: a workflow deployed
 * just before an entity is written still starts for it, and an entity's changes start their runs
 * in the order they were made.
 */
@ExtendWith(TestNamespaceExtension.class)
class WorkflowDispatcherIT {
  private static final Duration STARTS_WITHIN = Duration.ofSeconds(90);
  private static final String TRIGGERING_VERSION = "global_triggeringVersion";

  @Test
  void aWorkflowDeployedJustBeforeAWriteStartsForIt(TestNamespace ns) {
    String tableName = "deployed_then_written_" + UUID.randomUUID().toString().substring(0, 8);
    WorkflowDefinition workflow = workflowOnTablesNamed(ns, tableName);
    String schema = schema(ns);

    TableTestFactory.createWithName(ns, schema, tableName);

    awaitRuns(workflow, 1);
  }

  @Test
  void anEntitysChangesStartTheirRunsInTheOrderTheyWereMade(TestNamespace ns) {
    String tableName = "changed_in_order_" + UUID.randomUUID().toString().substring(0, 8);
    WorkflowDefinition workflow = workflowOnTablesNamed(ns, tableName);
    Table table = TableTestFactory.createWithName(ns, schema(ns), tableName);
    describe(table, "first change");
    describe(table, "second change");

    List<Double> versions = triggeringVersions(awaitRuns(workflow, 3));

    assertEquals(versions.stream().sorted().toList(), versions, "runs started in event order");
  }

  private static String schema(TestNamespace ns) {
    return DatabaseSchemaTestFactory.createSimple(ns, DatabaseServiceTestFactory.createPostgres(ns))
        .getFullyQualifiedName();
  }

  // A workflow on tables whose filter excludes every table but the one this test names, so other
  // tests' tables start nothing. The table factory prefixes the name with the namespace, so the
  // filter names the table by its prefixed name.
  private static WorkflowDefinition workflowOnTablesNamed(TestNamespace ns, String tableName) {
    String name = "dispatched" + UUID.randomUUID().toString().substring(0, 8);
    String json =
        """
        {"name":"%s",
         "description":"Started by the workflow dispatcher.",
         "trigger":{"type":"eventBasedEntity",
           "config":{"entityTypes":["table"],"events":["Created","Updated"],"exclude":[],
                     "filter":{"table":"{\\"!=\\":[{\\"var\\":\\"name\\"},\\"%s\\"]}"}},
           "output":["relatedEntity","updatedBy"]},
         "nodes":[{"type":"startEvent","subType":"startEvent","name":"Start"},
                  {"type":"endEvent","subType":"endEvent","name":"End"}],
         "edges":[{"from":"Start","to":"End"}]}
        """
            .formatted(name, ns.prefix(tableName));
    return ns.trackRoot(
        Entity.WORKFLOW_DEFINITION,
        SdkClients.adminClient()
            .workflowDefinitions()
            .create(JsonUtils.readValue(json, CreateWorkflowDefinition.class)));
  }

  private static void describe(Table table, String description) {
    JsonNode patch =
        JsonUtils.readTree(
            "[{\"op\":\"add\",\"path\":\"/description\",\"value\":\"" + description + "\"}]");
    SdkClients.adminClient().tables().patch(table.getId().toString(), patch);
  }

  // The trigger runs the dispatcher started, oldest first.
  private static List<HistoricProcessInstance> awaitRuns(WorkflowDefinition workflow, int count) {
    String triggerKey = TriggerFactory.getTriggerWorkflowId(workflow.getFullyQualifiedName());
    Awaitility.await("runs of " + workflow.getName())
        .atMost(STARTS_WITHIN)
        .pollInterval(Duration.ofSeconds(1))
        .until(() -> runsOf(triggerKey).size() >= count);
    List<HistoricProcessInstance> runs = runsOf(triggerKey);
    assertEquals(count, runs.size(), "one run per change");
    return runs;
  }

  private static List<HistoricProcessInstance> runsOf(String triggerKey) {
    return history()
        .createHistoricProcessInstanceQuery()
        .processDefinitionKey(triggerKey)
        .orderByProcessInstanceStartTime()
        .asc()
        .list();
  }

  private static List<Double> triggeringVersions(List<HistoricProcessInstance> runs) {
    return runs.stream()
        .map(
            run ->
                history()
                    .createHistoricVariableInstanceQuery()
                    .processInstanceId(run.getId())
                    .variableName(TRIGGERING_VERSION)
                    .singleResult())
        .map(HistoricVariableInstance::getValue)
        .map(value -> Double.valueOf(String.valueOf(value)))
        .toList();
  }

  private static HistoryService history() {
    return WorkflowHandler.getInstance().getProcessEngineConfiguration().getHistoryService();
  }
}
