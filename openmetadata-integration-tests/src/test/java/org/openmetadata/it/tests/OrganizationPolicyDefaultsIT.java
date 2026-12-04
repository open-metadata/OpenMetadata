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

package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.function.Executable;
import org.openmetadata.it.auth.JwtAuthProvider;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.GlossaryTestFactory;
import org.openmetadata.it.factories.TableTestFactory;
import org.openmetadata.it.factories.UserTestFactory;
import org.openmetadata.it.tests.mcp.McpTestBase;
import org.openmetadata.it.tests.mcp.McpTestUtils;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.ai.CreateMcpServer;
import org.openmetadata.schema.api.data.CreateMetric;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.domains.CreateDomain.DomainType;
import org.openmetadata.schema.api.events.CreateEventSubscription;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.services.CreateMcpService;
import org.openmetadata.schema.api.services.ingestionPipelines.CreateIngestionPipeline;
import org.openmetadata.schema.api.tasks.CreateTask;
import org.openmetadata.schema.api.tasks.ResolveTask;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.ai.McpServer;
import org.openmetadata.schema.entity.ai.McpServerType;
import org.openmetadata.schema.entity.ai.McpTransportType;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.Metric;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.events.AlertType;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.entity.events.SubscriptionDestination;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.services.ingestionPipelines.AirflowConfig;
import org.openmetadata.schema.entity.services.ingestionPipelines.IngestionPipeline;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineType;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.metadataIngestion.DatabaseServiceMetadataPipeline;
import org.openmetadata.schema.metadataIngestion.SourceConfig;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.OwnershipUpdatePayload;
import org.openmetadata.schema.type.Permission;
import org.openmetadata.schema.type.ResourceDescriptor;
import org.openmetadata.schema.type.ResourcePermission;
import org.openmetadata.schema.type.TaskCategory;
import org.openmetadata.schema.type.TaskEntityType;
import org.openmetadata.schema.type.TaskResolutionType;
import org.openmetadata.schema.type.Webhook;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpClient;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;

/**
 * The default Organization Policy lets anyone set the owner of an unowned data asset discovered
 * from a source system, and of nothing else; admins and Data Stewards assign the owners of other
 * items. ADR:2026-12-02-only-data-assets-can-be-claimed-by-default
 */
@ExtendWith(TestNamespaceExtension.class)
class OrganizationPolicyDefaultsIT extends McpTestBase {
  private static final RequestOptions JSON_PATCH =
      RequestOptions.builder().header("Content-Type", "application/json-patch+json").build();
  private static final String MCP_SERVICE = "organization-policy-defaults-mcp";
  private static final String CLAIM_RULE = "OrganizationPolicy-NoOwner-Rule";
  private static final String DENIED = "Authorization error";

  /** Types patch_entity hands to their own REST PATCH API before checking the caller. */
  private static final Set<String> OWN_PATCH_API =
      Set.of(Entity.TEAM, Entity.EVENT_SUBSCRIPTION, Entity.APPLICATION, Entity.INGESTION_PIPELINE);

  /** An item the claim is tried on: its REST path, and the entity type and FQN MCP addresses. */
  private record Item(String entityType, String path, String fqn) {}

  @BeforeAll
  static void setUp() throws Exception {
    initAuth();
    admin()
        .executeForString(
            HttpMethod.PUT,
            "/v1/services/mcpServices",
            new CreateMcpService()
                .withName(MCP_SERVICE)
                .withServiceType(CreateMcpService.McpServiceType.Mcp),
            RequestOptions.builder().build());
  }

  @Test
  void aUserWithNoRoleClaimsUnownedDataAssets(TestNamespace ns) {
    final User user = UserTestFactory.createUser(ns, "assetClaimer");
    for (Item item : dataAssets(ns)) {
      assertUnowned(item);
      setOwner(clientFor(user), item.path(), user);
      assertEquals(List.of(user.getId()), ownerIds(item), item.path());
    }
  }

  @Test
  void aUserWithNoRoleCannotClaimOtherUnownedItems(TestNamespace ns) {
    final User user = UserTestFactory.createUser(ns, "itemClaimer");
    for (Item item : otherItems(ns)) {
      assertUnowned(item);
      assertEquals(403, statusOf(() -> setOwner(clientFor(user), item.path(), user)), item.path());
      assertUnowned(item);
    }
  }

  @Test
  void theMcpPatchToolGivesTheSameResults(TestNamespace ns) throws Exception {
    final User user = UserTestFactory.createUser(ns, "mcpClaimer");
    for (Item item : dataAssets(ns)) {
      final JsonNode result = mcpSetOwner(user, item);
      assertFalse(result.path("isError").asBoolean(), item.path() + ": " + result);
      assertEquals(List.of(user.getId()), ownerIds(item), item.path());
    }
    for (Item item : patchedByTheMcpTool(otherItems(ns))) {
      final JsonNode result = mcpSetOwner(user, item);
      assertTrue(result.path("isError").asBoolean(), item.path() + ": " + result);
      assertTrue(result.toString().contains(DENIED), item.path() + ": " + result);
      assertUnowned(item);
    }
  }

  @Test
  void anOwnershipTaskTheUserResolvesGivesTheSameResults(TestNamespace ns) {
    final User user = UserTestFactory.createUser(ns, "taskResolver");
    final Item table = item(Entity.TABLE, "/v1/tables/", table(ns));
    approveOwnershipTask(ns, user, table);
    assertEquals(List.of(user.getId()), ownerIds(table));

    for (Item item :
        List.of(organizationPolicy(), item(Entity.GLOSSARY, "/v1/glossaries/", glossary(ns)))) {
      final Task task = ownershipTask(ns, user, item);
      assertEquals(
          403, statusOf(() -> resolve(clientFor(user), task, TaskResolutionType.Approved)));
      assertUnowned(item);
      resolve(admin(), task, TaskResolutionType.Rejected);
    }
  }

  @Test
  void permissionsShowWhereTheUserMaySetAnOwner(TestNamespace ns) {
    final User user = UserTestFactory.createUser(ns, "permissionReader");
    final Table table = table(ns);

    assertEquals(
        Permission.Access.ALLOW, editOwners(user, "/v1/permissions/table/" + table.getId()));
    assertEquals(
        Permission.Access.NOT_ALLOW,
        editOwners(user, "/v1/permissions/policy/name/OrganizationPolicy"));
    // A policy this test made, so the answer does not depend on who owns the seeded one.
    assertEquals(
        Permission.Access.NOT_ALLOW,
        editOwners(user, "/v1/permissions/policy/" + policy(ns).getId()));
  }

  @Test
  void everyClaimableTypeIsARegisteredResourceWithEditOwners() {
    final Rule claimRule =
        SdkClients.adminClient().policies().getByName("OrganizationPolicy").getRules().stream()
            .filter(rule -> CLAIM_RULE.equals(rule.getName()))
            .findFirst()
            .orElseThrow();
    final Set<String> withEditOwners = new TreeSet<>();
    for (ResourceDescriptor descriptor :
        admin()
            .execute(HttpMethod.GET, "/v1/policies/resources", null, ResourceDescriptorList.class)
            .getData()) {
      if (descriptor.getOperations().contains(MetadataOperation.EDIT_OWNERS)) {
        withEditOwners.add(descriptor.getName());
      }
    }
    final Set<String> missing = new TreeSet<>(claimRule.getResources());
    missing.removeAll(withEditOwners);
    assertEquals(Set.of(), missing);
  }

  @Test
  void adminsAndDataStewardsAssignOwners(TestNamespace ns) {
    final User owner = UserTestFactory.createUser(ns, "assignedOwner");
    final Item glossary = item(Entity.GLOSSARY, "/v1/glossaries/", glossary(ns));
    final Item policy = item(Entity.POLICY, "/v1/policies/", policy(ns));
    final Item stewardGlossary = item(Entity.GLOSSARY, "/v1/glossaries/", glossary(ns));
    setOwner(admin(), glossary.path(), owner);
    setOwner(admin(), policy.path(), owner);
    setOwner(dataSteward(ns), stewardGlossary.path(), owner);
    for (Item item : List.of(glossary, policy, stewardGlossary)) {
      assertEquals(List.of(owner.getId()), ownerIds(item), item.path());
    }
  }

  @Test
  void anOwnerKeepsEditingWhatTheyOwn(TestNamespace ns) {
    final User owner = UserTestFactory.createUser(ns, "existingOwner");
    final Item glossary = item(Entity.GLOSSARY, "/v1/glossaries/", glossary(ns));
    final Item table = item(Entity.TABLE, "/v1/tables/", table(ns));
    for (Item item : List.of(glossary, table)) {
      setOwner(admin(), item.path(), owner);
      final String describe =
          JsonUtils.pojoToJson(
              List.of(Map.of("op", "add", "path", "/description", "value", "Kept by its owner")));
      clientFor(owner).executeForString(HttpMethod.PATCH, item.path(), describe, JSON_PATCH);
    }
  }

  // ---------------------------------------------------------------- items

  private static List<Item> dataAssets(final TestNamespace ns) {
    return List.of(
        item(Entity.TABLE, "/v1/tables/", table(ns)),
        item(Entity.METRIC, "/v1/metrics/", metric(ns)),
        item(Entity.MCP_SERVER, "/v1/mcpServers/", mcpServer(ns)));
  }

  private static List<Item> otherItems(final TestNamespace ns) {
    final DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    return List.of(
        organizationPolicy(),
        seeded(Entity.TEAM, "/v1/teams/", "Organization"),
        seeded(Entity.EVENT_SUBSCRIPTION, "/v1/events/subscriptions/", "ActivityFeedAlert"),
        item(Entity.EVENT_SUBSCRIPTION, "/v1/events/subscriptions/", alert(ns)),
        seeded(Entity.APPLICATION, "/v1/apps/", "SearchIndexingApplication"),
        seeded(
            Entity.WORKFLOW_DEFINITION,
            "/v1/governance/workflowDefinitions/",
            "GlossaryTermApprovalWorkflow"),
        item(Entity.GLOSSARY, "/v1/glossaries/", glossary(ns)),
        item(Entity.DOMAIN, "/v1/domains/", domain(ns)),
        item(Entity.DATABASE_SERVICE, "/v1/services/databaseServices/", service),
        item(
            Entity.INGESTION_PIPELINE,
            "/v1/services/ingestionPipelines/",
            ingestionPipeline(ns, service)));
  }

  private static Item organizationPolicy() {
    return seeded(Entity.POLICY, "/v1/policies/", "OrganizationPolicy");
  }

  private static Item item(final String entityType, final String collection, final Object entity) {
    final JsonNode node = JsonUtils.valueToTree(entity);
    return new Item(
        entityType, collection + node.get("id").asText(), node.get("fullyQualifiedName").asText());
  }

  /** An item the server seeds, found by name. */
  private static Item seeded(final String entityType, final String collection, final String name) {
    final JsonNode node =
        JsonUtils.readTree(
            admin().executeForString(HttpMethod.GET, collection + "name/" + name, null));
    return new Item(
        entityType, collection + node.get("id").asText(), node.get("fullyQualifiedName").asText());
  }

  private static Table table(final TestNamespace ns) {
    final DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    return TableTestFactory.createSimple(
        ns, DatabaseSchemaTestFactory.createSimple(ns, service).getFullyQualifiedName());
  }

  private static Metric metric(final TestNamespace ns) {
    return SdkClients.adminClient()
        .metrics()
        .create(
            new CreateMetric()
                .withName(ns.prefix("metric" + shortId()))
                .withDescription("A metric nobody owns"));
  }

  private static McpServer mcpServer(final TestNamespace ns) {
    final CreateMcpServer create =
        new CreateMcpServer()
            .withName(ns.prefix("mcpServer" + shortId()))
            .withService(MCP_SERVICE)
            .withServerType(McpServerType.DataAccess)
            .withTransportType(McpTransportType.Stdio);
    return admin().execute(HttpMethod.POST, "/v1/mcpServers", create, McpServer.class);
  }

  private static Glossary glossary(final TestNamespace ns) {
    return GlossaryTestFactory.createWithName(ns, "glossary" + shortId());
  }

  private static Domain domain(final TestNamespace ns) {
    return SdkClients.adminClient()
        .domains()
        .create(
            new CreateDomain()
                .withName(ns.prefix("domain" + shortId()))
                .withDomainType(DomainType.AGGREGATE)
                .withDescription("A domain nobody owns"));
  }

  private static EventSubscription alert(final TestNamespace ns) {
    final SubscriptionDestination webhook =
        new SubscriptionDestination()
            .withId(UUID.randomUUID())
            .withType(SubscriptionDestination.SubscriptionType.WEBHOOK)
            .withCategory(SubscriptionDestination.SubscriptionCategory.EXTERNAL)
            .withConfig(
                new Webhook()
                    .withEndpoint(URI.create("http://localhost:8585/api/v1/test/webhook/test")));
    return SdkClients.adminClient()
        .eventSubscriptions()
        .create(
            new CreateEventSubscription()
                .withName(ns.prefix("alert" + shortId()))
                .withDescription("An alert an admin created")
                .withAlertType(AlertType.NOTIFICATION)
                .withResources(List.of("all"))
                .withEnabled(false)
                .withDestinations(List.of(webhook)));
  }

  private static IngestionPipeline ingestionPipeline(
      final TestNamespace ns, final DatabaseService service) {
    return SdkClients.adminClient()
        .ingestionPipelines()
        .create(
            new CreateIngestionPipeline()
                .withName(ns.prefix("ingestion" + shortId()))
                .withPipelineType(PipelineType.METADATA)
                .withService(service.getEntityReference())
                .withSourceConfig(
                    new SourceConfig().withConfig(new DatabaseServiceMetadataPipeline()))
                .withAirflowConfig(new AirflowConfig().withStartDate(new Date())));
  }

  private static Policy policy(final TestNamespace ns) {
    final Rule rule =
        new Rule()
            .withName("viewTables")
            .withEffect(Rule.Effect.ALLOW)
            .withResources(List.of(Entity.TABLE))
            .withOperations(List.of(MetadataOperation.VIEW_BASIC));
    return ns.trackRoot(
        Entity.POLICY,
        admin()
            .execute(
                HttpMethod.POST,
                "/v1/policies",
                new CreatePolicy()
                    .withName(ns.prefix("policy" + shortId()))
                    .withRules(List.of(rule)),
                Policy.class));
  }

  // ---------------------------------------------------------------- ways to write

  private static void setOwner(final HttpClient client, final String path, final User owner) {
    final Map<String, Object> reference = Map.of("id", owner.getId().toString(), "type", "user");
    final String patch =
        JsonUtils.pojoToJson(
            List.of(Map.of("op", "add", "path", "/owners", "value", List.of(reference))));
    client.executeForString(HttpMethod.PATCH, path, patch, JSON_PATCH);
  }

  /** The items patch_entity patches itself; the REST test covers the others. */
  private static List<Item> patchedByTheMcpTool(final List<Item> items) {
    return items.stream().filter(item -> !OWN_PATCH_API.contains(item.entityType())).toList();
  }

  private JsonNode mcpSetOwner(final User user, final Item item) throws Exception {
    final Map<String, Object> reference = new LinkedHashMap<>();
    reference.put("id", user.getId().toString());
    reference.put("type", "user");
    final String patch =
        JsonUtils.pojoToJson(
            List.of(Map.of("op", "add", "path", "/owners", "value", List.of(reference))));
    final String token =
        "Bearer "
            + JwtAuthProvider.tokenFor(user.getEmail(), user.getEmail(), new String[] {}, 3600);
    return executeMcpRequest(
            McpTestUtils.createPatchEntityToolCall(item.entityType(), item.fqn(), patch), token)
        .path("result");
  }

  private static void approveOwnershipTask(
      final TestNamespace ns, final User user, final Item item) {
    resolve(clientFor(user), ownershipTask(ns, user, item), TaskResolutionType.Approved);
  }

  /** An admin files a task asking to make {@code user} the owner, and assigns it to them. */
  private static Task ownershipTask(final TestNamespace ns, final User user, final Item item) {
    final CreateTask create =
        new CreateTask()
            .withName(ns.prefix("ownership" + shortId()))
            .withDescription("Set the owner")
            .withCategory(TaskCategory.MetadataUpdate)
            .withType(TaskEntityType.OwnershipUpdate)
            .withAbout(TaskResourceIT.entityLink(item.entityType(), item.fqn()))
            .withAssignees(List.of(user.getFullyQualifiedName()))
            .withPayload(
                new OwnershipUpdatePayload()
                    .withCurrentOwners(List.of())
                    .withNewOwners(List.of(user.getEntityReference()))
                    .withReason("Set the owner"));
    final Task task = SdkClients.adminClient().tasks().create(create);
    TaskResourceIT.awaitTaskReadyForWorkflowResolution(task.getId());
    return task;
  }

  private static void resolve(
      final HttpClient client, final Task task, final TaskResolutionType resolution) {
    client.execute(
        HttpMethod.POST,
        "/v1/tasks/" + task.getId() + "/resolve",
        new ResolveTask().withResolutionType(resolution).withComment(resolution.value()),
        Task.class);
  }

  // ---------------------------------------------------------------- reading back

  private static void assertUnowned(final Item item) {
    assertEquals(List.of(), ownerIds(item), item.path() + " must start unowned");
  }

  private static List<UUID> ownerIds(final Item item) {
    final JsonNode owners =
        JsonUtils.readTree(
                admin()
                    .executeForString(
                        HttpMethod.GET,
                        item.path(),
                        null,
                        RequestOptions.builder().queryParam("fields", "owners").build()))
            .path("owners");
    return JsonUtils.convertValue(owners, EntityReferenceList.class).stream()
        .map(EntityReference::getId)
        .toList();
  }

  private static Permission.Access editOwners(final User user, final String path) {
    final ResourcePermission permission =
        clientFor(user).execute(HttpMethod.GET, path, null, ResourcePermission.class);
    return permission.getPermissions().stream()
        .filter(p -> p.getOperation() == MetadataOperation.EDIT_OWNERS)
        .map(Permission::getAccess)
        .findFirst()
        .orElseThrow();
  }

  private static int statusOf(final Executable request) {
    return assertThrows(OpenMetadataException.class, request).getStatusCode();
  }

  // ---------------------------------------------------------------- callers

  /** A user of its own with the seeded DataSteward role. */
  private static HttpClient dataSteward(final TestNamespace ns) {
    final String name = "steward_" + shortId();
    final CreateUser create =
        new CreateUser()
            .withName(name)
            .withEmail(name + "@test.om.org")
            .withRoles(List.of(SdkClients.adminClient().roles().getByName("DataSteward").getId()));
    final User steward = ns.trackRoot(Entity.USER, SdkClients.adminClient().users().create(create));
    return clientFor(steward);
  }

  private static HttpClient clientFor(final User user) {
    return SdkClients.createClient(user.getName(), user.getEmail(), new String[] {})
        .getHttpClient();
  }

  private static HttpClient admin() {
    return SdkClients.adminClient().getHttpClient();
  }

  private static String shortId() {
    return UUID.randomUUID().toString().substring(0, 8);
  }

  static class ResourceDescriptorList extends ResultList<ResourceDescriptor> {}

  static class EntityReferenceList extends ArrayList<EntityReference> {}
}
