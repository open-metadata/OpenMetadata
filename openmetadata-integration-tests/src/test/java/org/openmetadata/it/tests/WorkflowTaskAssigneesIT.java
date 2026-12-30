package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.GlossaryTermTestFactory;
import org.openmetadata.it.factories.TableTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.data.CreateGlossary;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.governance.CreateWorkflowDefinition;
import org.openmetadata.schema.api.tasks.CreateTask;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.TaskCategory;
import org.openmetadata.schema.type.TaskEntityStatus;
import org.openmetadata.schema.type.TaskEntityType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.workflows.WorkflowHandler;
import org.openmetadata.service.resources.feeds.MessageParser;

@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
class WorkflowTaskAssigneesIT {
  @ParameterizedTest
  @ValueSource(strings = {"none", "wait"})
  void onlyExplicitWaitSuppressesOwnerFallback(final String strategy, final TestNamespace ns) {
    final var client = SdkClients.adminClient();
    final var owner = client.users().getByName("shared_user1").getEntityReference();
    final Domain domain =
        client
            .domains()
            .create(
                new CreateDomain()
                    .withName(ns.prefix("ownedDomain_" + strategy))
                    .withDescription("Owned domain for workflow assignee tests")
                    .withDomainType(CreateDomain.DomainType.AGGREGATE)
                    .withOwners(List.of(owner)));
    final var workflow =
        client.workflowDefinitions().create(workflow(ns.prefix("assignees_" + strategy), strategy));
    try {
      Awaitility.await()
          .atMost(Duration.ofSeconds(30))
          .until(
              () ->
                  Boolean.TRUE.equals(
                      client
                          .workflowDefinitions()
                          .get(workflow.getId().toString(), "deployed")
                          .getDeployed()));
      WorkflowHandler.getInstance()
          .triggerByKey(
              workflow.getName(),
              UUID.randomUUID().toString(),
              Map.of(
                  "global_relatedEntity",
                  new MessageParser.EntityLink("domain", domain.getFullyQualifiedName())
                      .getLinkString(),
                  "global_updatedBy",
                  "admin",
                  "taskEntityId",
                  UUID.randomUUID().toString()));
      Awaitility.await()
          .atMost(Duration.ofSeconds(30))
          .untilAsserted(() -> assertEquals(1, tasks(domain).size()));
      final Task task = JsonUtils.convertValue(tasks(domain).get(0), Task.class);

      assertNotNull(task.getWorkflowInstanceId());
      assertEquals(TaskEntityStatus.Open, task.getStatus());
      if ("wait".equals(strategy)) {
        assertEquals(false, task.getUseEntityOwnerFallback());
        assertTrue(task.getAssignees().isEmpty());
      } else {
        assertEquals(true, task.getUseEntityOwnerFallback());
        assertEquals(
            List.of(owner.getId()), task.getAssignees().stream().map(ref -> ref.getId()).toList());
      }
    } finally {
      final var deleteParams = Map.of("hardDelete", "true", "recursive", "true");
      client.workflowDefinitions().delete(workflow.getId().toString(), deleteParams);
      tasks(domain).forEach(task -> client.tasks().delete(task.get("id").asText(), deleteParams));
      client.domains().delete(domain.getId().toString(), deleteParams);
    }
  }

  @Test
  void aSuggestionOnAnUnownedTableGoesToItsServiceOwner(final TestNamespace ns) {
    final var client = SdkClients.adminClient();
    final var serviceOwner = client.users().getByName("shared_user1").getEntityReference();
    final DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    client
        .databaseServices()
        .update(service.getId().toString(), service.withOwners(List.of(serviceOwner)));
    final Table table = unownedTable(ns, service);

    assertEquals(
        List.of(serviceOwner.getId()), suggestionAssigneeIds(ns, table, SdkClients.adminClient()));
  }

  /**
   * Requested by a non-admin so the built-in admin is eligible; creating a platform admin here
   * would assign other tests' suggestions to it, and deleting it rewrites their tasks mid-resolve.
   */
  @Test
  void aSuggestionWithNoOwnerAnywhereGoesToTheAdmins(final TestNamespace ns) {
    final Table table = unownedTable(ns, DatabaseServiceTestFactory.createPostgres(ns));
    final UUID admin = SdkClients.adminClient().users().getByName("admin").getId();

    assertTrue(suggestionAssigneeIds(ns, table, SdkClients.user2Client()).contains(admin));
  }

  @Test
  void serviceAndDomainOwnersAsksTheServiceOwnersFirst(final TestNamespace ns) {
    final var client = SdkClients.adminClient();
    final EntityReference serviceOwner = user("shared_user1");
    final Domain domain = domain(ns, "svcFirst", List.of(user("shared_user3")));
    final Table table = unownedTable(ns, service(ns, List.of(serviceOwner), domain));

    assertEquals(
        List.of(serviceOwner.getId()),
        strategyAssigneeIds(ns, SERVICE_AND_DOMAIN_OWNERS, Entity.TABLE, table));
  }

  @Test
  void serviceAndDomainOwnersFallsBackToTheDomainOwners(final TestNamespace ns) {
    final EntityReference domainOwner = user("shared_user3");
    final Domain domain = domain(ns, "domFallback", List.of(domainOwner));
    final Table table = unownedTable(ns, service(ns, List.of(), domain));

    assertEquals(
        List.of(domainOwner.getId()),
        strategyAssigneeIds(ns, SERVICE_AND_DOMAIN_OWNERS, Entity.TABLE, table));
  }

  @Test
  void domainOwnersSkipsTheServiceOwners(final TestNamespace ns) {
    final EntityReference domainOwner = user("shared_user3");
    final Domain domain = domain(ns, "domOnly", List.of(domainOwner));
    final Table table = unownedTable(ns, service(ns, List.of(user("shared_user1")), domain));

    assertEquals(
        List.of(domainOwner.getId()), strategyAssigneeIds(ns, DOMAIN_OWNERS, Entity.TABLE, table));
  }

  @Test
  void domainOwnersFallsBackToTheAdminsWhenTheDomainHasNoOwner(final TestNamespace ns) {
    final EntityReference serviceOwner = user("shared_user1");
    final Domain domain = domain(ns, "domNoOwner", List.of());
    final Table table = unownedTable(ns, service(ns, List.of(serviceOwner), domain));
    final UUID admin = SdkClients.adminClient().users().getByName("admin").getId();

    final List<UUID> assignees = strategyAssigneeIds(ns, DOMAIN_OWNERS, Entity.TABLE, table);

    assertTrue(assignees.contains(admin));
    assertFalse(assignees.contains(serviceOwner.getId()));
  }

  @ParameterizedTest
  @ValueSource(strings = {SERVICE_AND_DOMAIN_OWNERS, DOMAIN_OWNERS})
  void aGlossaryTermGoesToItsDomainOwners(final String strategy, final TestNamespace ns) {
    final EntityReference domainOwner = user("shared_user3");
    final Domain domain = domain(ns, "glossary_" + strategy, List.of(domainOwner));
    final Glossary glossary =
        SdkClients.adminClient()
            .glossaries()
            .create(
                new CreateGlossary()
                    .withName(ns.prefix("glossary_" + strategy))
                    .withDescription("Glossary in an owned domain")
                    .withDomains(List.of(domain.getFullyQualifiedName())));
    final GlossaryTerm term = GlossaryTermTestFactory.createSimple(ns, glossary);

    assertEquals(
        List.of(domainOwner.getId()),
        strategyAssigneeIds(ns, strategy, Entity.GLOSSARY_TERM, term));
  }

  private static final String SERVICE_AND_DOMAIN_OWNERS = "serviceAndDomainOwners";
  private static final String DOMAIN_OWNERS = "domainOwners";
  // A requester who is not an admin, so the built-in admin stays eligible for the admin fallback.
  private static final String REQUESTER = "shared_user2";

  private static EntityReference user(final String name) {
    return SdkClients.adminClient().users().getByName(name).getEntityReference();
  }

  private static Domain domain(
      final TestNamespace ns, final String name, final List<EntityReference> owners) {
    return SdkClients.adminClient()
        .domains()
        .create(
            new CreateDomain()
                .withName(ns.prefix(name))
                .withDescription("Domain for owner fallback tests")
                .withDomainType(CreateDomain.DomainType.AGGREGATE)
                .withOwners(owners));
  }

  /** A service with these owners in this domain; its tables inherit the domain, not the owners. */
  private static DatabaseService service(
      final TestNamespace ns, final List<EntityReference> owners, final Domain domain) {
    final DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    return SdkClients.adminClient()
        .databaseServices()
        .update(
            service.getId().toString(),
            service.withOwners(owners).withDomains(List.of(domain.getEntityReference())));
  }

  /**
   * Assignees of the task a workflow whose only step asks no reviewers or owners, with {@code
   * strategy} when that finds no one, opens about {@code entity}.
   */
  private static List<UUID> strategyAssigneeIds(
      final TestNamespace ns,
      final String strategy,
      final String entityType,
      final EntityInterface<?> entity) {
    final var client = SdkClients.adminClient();
    final var workflow =
        client
            .workflowDefinitions()
            .create(workflow(ns.prefix("fallback_" + strategy + "_" + entityType), strategy));
    try {
      Awaitility.await()
          .atMost(Duration.ofSeconds(30))
          .until(
              () ->
                  Boolean.TRUE.equals(
                      client
                          .workflowDefinitions()
                          .get(workflow.getId().toString(), "deployed")
                          .getDeployed()));
      WorkflowHandler.getInstance()
          .triggerByKey(
              workflow.getName(),
              UUID.randomUUID().toString(),
              Map.of(
                  "global_relatedEntity",
                  new MessageParser.EntityLink(entityType, entity.getFullyQualifiedName())
                      .getLinkString(),
                  "global_updatedBy",
                  REQUESTER,
                  "taskEntityId",
                  UUID.randomUUID().toString()));
      Awaitility.await()
          .atMost(Duration.ofSeconds(30))
          .until(() -> taskOf(workflow.getId(), entity) != null);
      final Task task = JsonUtils.convertValue(taskOf(workflow.getId(), entity), Task.class);
      return task.getAssignees() == null
          ? List.of()
          : task.getAssignees().stream().map(EntityReference::getId).toList();
    } finally {
      final var deleteParams = Map.of("hardDelete", "true", "recursive", "true");
      final JsonNode task = taskOf(workflow.getId(), entity);
      client.workflowDefinitions().delete(workflow.getId().toString(), deleteParams);
      if (task != null) {
        client.tasks().delete(task.get("id").asText(), deleteParams);
      }
    }
  }

  private static JsonNode taskOf(final UUID workflowId, final EntityInterface<?> entity) {
    JsonNode found = null;
    for (final JsonNode task :
        JsonUtils.readTree(
                SdkClients.adminClient()
                    .getHttpClient()
                    .executeForString(
                        HttpMethod.GET,
                        "/v1/tasks?fields=assignees&aboutEntity=" + entity.getFullyQualifiedName(),
                        null))
            .get("data")) {
      if (workflowId.toString().equals(task.path("workflowDefinitionId").asText())) {
        found = task;
      }
    }
    return found;
  }

  private static Table unownedTable(final TestNamespace ns, final DatabaseService service) {
    final DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);
    return TableTestFactory.createSimple(ns, schema.getFullyQualifiedName());
  }

  /** Assignees of a suggestion on {@code table}, once the workflow has resolved them. */
  private static List<UUID> suggestionAssigneeIds(
      final TestNamespace ns, final Table table, final OpenMetadataClient requester) {
    final Task created =
        requester
            .tasks()
            .create(
                new CreateTask()
                    .withName(ns.prefix("suggestion"))
                    .withDescription("Suggested description")
                    .withCategory(TaskCategory.MetadataUpdate)
                    .withType(TaskEntityType.Suggestion)
                    .withAbout(
                        new MessageParser.EntityLink(Entity.TABLE, table.getFullyQualifiedName())
                            .getLinkString())
                    .withPayload(
                        Map.of(
                            "suggestionType", "Description",
                            "fieldPath", "description",
                            "suggestedValue", "Suggested by an agent",
                            "source", "Agent",
                            "confidence", 70.0)));
    try {
      Awaitility.await().atMost(Duration.ofSeconds(30)).until(() -> !assignees(created).isEmpty());
      return assignees(created);
    } finally {
      SdkClients.adminClient()
          .tasks()
          .delete(created.getId().toString(), Map.of("hardDelete", "true"));
    }
  }

  private static List<UUID> assignees(final Task task) {
    final List<EntityReference> assignees =
        SdkClients.adminClient().tasks().get(task.getId().toString(), "assignees").getAssignees();
    return assignees == null ? List.of() : assignees.stream().map(EntityReference::getId).toList();
  }

  private static JsonNode tasks(final Domain domain) {
    return JsonUtils.readTree(
            SdkClients.adminClient()
                .getHttpClient()
                .executeForString(
                    HttpMethod.GET,
                    "/v1/tasks?fields=assignees,about&aboutEntity="
                        + domain.getFullyQualifiedName(),
                    null))
        .get("data");
  }

  private static CreateWorkflowDefinition workflow(final String name, final String strategy) {
    return JsonUtils.readValue(
        """
        {
          "name":"%s", "description":"Workflow assignee regression",
          "trigger":{"type":"noOp","config":{},"output":[]},
          "nodes":[
            {"type":"startEvent","subType":"startEvent","name":"start"},
            {"type":"userTask","subType":"userApprovalTask","name":"review",
             "config":{"assignees":{"addReviewers":false,"addOwners":false,
               "emptyAssigneeStrategy":"%s"}},
             "inputNamespaceMap":{"relatedEntity":"global"}},
            {"type":"endEvent","subType":"endEvent","name":"end"}
          ],
          "edges":[{"from":"start","to":"review"},{"from":"review","to":"end","condition":"true"},
            {"from":"review","to":"end","condition":"false"}],
          "config":{"storeStageStatus":false}
        }
        """
            .formatted(name, strategy),
        CreateWorkflowDefinition.class);
  }
}
