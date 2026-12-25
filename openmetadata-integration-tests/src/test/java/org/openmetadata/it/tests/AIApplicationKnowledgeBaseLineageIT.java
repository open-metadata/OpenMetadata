package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.auth.JwtAuthProvider;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.LLMModelTestFactory;
import org.openmetadata.it.factories.StorageServiceTestFactory;
import org.openmetadata.it.factories.TableTestFactory;
import org.openmetadata.it.tests.mcp.McpTestBase;
import org.openmetadata.it.tests.mcp.McpTestUtils;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.ServerCaches;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.ai.CreateAIApplication;
import org.openmetadata.schema.api.data.CreateContainer;
import org.openmetadata.schema.api.lineage.AddLineage;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.ai.AIApplication;
import org.openmetadata.schema.entity.ai.ApplicationType;
import org.openmetadata.schema.entity.ai.LLMModel;
import org.openmetadata.schema.entity.data.Container;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.Edge;
import org.openmetadata.schema.type.EntitiesEdge;
import org.openmetadata.schema.type.EntityLineage;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.LineageDetails;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.ForbiddenException;
import org.openmetadata.sdk.exceptions.InvalidRequestException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;

/**
 * The server keeps one lineage edge from every knowledge base an AI application lists into the
 * application, whichever client writes the application.
 * ADR:2026-12-09-the-server-draws-lineage-from-an-ai-applications-knowledge-bases
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
public class AIApplicationKnowledgeBaseLineageIT extends McpTestBase {

  private static final LineageDetails.Source SERVER_SOURCE =
      LineageDetails.Source.KNOWLEDGE_BASE_LINEAGE;
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final List<MetadataOperation> APPLICATION_OPERATIONS =
      List.of(MetadataOperation.CREATE, MetadataOperation.EDIT_ALL, MetadataOperation.VIEW_ALL);

  private final Deque<Runnable> fixtureCleanups = new ArrayDeque<>();

  @AfterEach
  void removeFixtures() {
    while (!fixtureCleanups.isEmpty()) {
      try {
        fixtureCleanups.pop().run();
      } catch (Exception ignored) {
        // Best-effort teardown so cleanup never hides the assertion result.
      }
    }
  }

  @Test
  void creatingAnApplicationDrawsAnEdgeFromEachKnowledgeBase(TestNamespace ns) {
    String schema = schema(ns);
    Table policies = table(ns, schema, "policies");
    Container documents = container(ns, "documents");

    AIApplication application =
        application(ns, "assistant", policies.getEntityReference(), documents.getEntityReference());

    assertEquals(
        Map.of(policies.getId(), SERVER_SOURCE, documents.getId(), SERVER_SOURCE),
        edgeSources(application));
  }

  @Test
  void edgesFollowKnowledgeBasesAddedAndRemovedByPatch(TestNamespace ns) {
    String schema = schema(ns);
    Table kept = table(ns, schema, "kept");
    Table removed = table(ns, schema, "removed");
    Table added = table(ns, schema, "added");
    AIApplication application =
        application(ns, "assistant", kept.getEntityReference(), removed.getEntityReference());

    setKnowledgeBases(application, kept, added);

    assertEquals(
        Map.of(kept.getId(), SERVER_SOURCE, added.getId(), SERVER_SOURCE),
        edgeSources(application));
  }

  @Test
  void edgesFollowKnowledgeBasesReplacedByPut(TestNamespace ns) throws Exception {
    String schema = schema(ns);
    Table before = table(ns, schema, "before");
    Table after = table(ns, schema, "after");
    AIApplication application = application(ns, "assistant", before.getEntityReference());

    CreateAIApplication replaced =
        create(application.getName()).withKnowledgeBases(List.of(after.getEntityReference()));
    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(HttpMethod.PUT, "/v1/aiApplications", replaced, null);

    assertEquals(Map.of(after.getId(), SERVER_SOURCE), edgeSources(application));
  }

  @Test
  void anEdgeAnotherWriterDrewIsNeitherReplacedNorRemoved(TestNamespace ns) {
    String schema = schema(ns);
    Table listed = table(ns, schema, "listed");
    Table drawn = table(ns, schema, "drawn");
    AIApplication application = application(ns, "assistant", listed.getEntityReference());
    addLineage(drawn, application, new LineageDetails().withDescription("drawn by hand"));

    setKnowledgeBases(application, listed, drawn);
    LineageDetails whileListed = details(application, drawn);
    setKnowledgeBases(application, listed);

    assertEquals(LineageDetails.Source.MANUAL, whileListed.getSource());
    assertEquals("drawn by hand", whileListed.getDescription());
    assertEquals(LineageDetails.Source.MANUAL, details(application, drawn).getSource());
  }

  @Test
  void aKnowledgeBaseThatDoesNotExistLeavesTheOthersTheirEdges(TestNamespace ns) {
    Table policies = table(ns, schema(ns), "policies");
    EntityReference missing = new EntityReference().withId(UUID.randomUUID()).withType("table");

    AIApplication application =
        application(ns, "assistant", missing, policies.getEntityReference());

    assertEquals(Map.of(policies.getId(), SERVER_SOURCE), edgeSources(application));
  }

  @Test
  void anApplicationMissingItsEdgeGetsItAtItsNextSave(TestNamespace ns) {
    Table policies = table(ns, schema(ns), "policies");
    AIApplication application = application(ns, "assistant", policies.getEntityReference());
    SdkClients.adminClient()
        .lineage()
        .deleteLineage(
            Entity.TABLE + ":" + policies.getId(),
            Entity.AI_APPLICATION + ":" + application.getId());
    assertEquals(Map.of(), edgeSources(application));

    AIApplication fetched =
        SdkClients.adminClient().aiApplications().get(application.getId().toString());
    fetched.setDescription("saved again with the same knowledge bases");
    SdkClients.adminClient().aiApplications().update(application.getId(), fetched);

    assertEquals(Map.of(policies.getId(), SERVER_SOURCE), edgeSources(application));
  }

  @Test
  void theApplicationsSearchLineageShowsItsKnowledgeBase(TestNamespace ns) {
    Table policies = table(ns, schema(ns), "searched");
    AIApplication application = application(ns, "assistant", policies.getEntityReference());
    OpenMetadataClient client = SdkClients.adminClient();
    RequestOptions options =
        RequestOptions.builder()
            .queryParam("fqn", application.getFullyQualifiedName())
            .queryParam("type", Entity.AI_APPLICATION)
            .queryParam("upstreamDepth", "1")
            .queryParam("downstreamDepth", "0")
            .build();

    Awaitility.await("the application's upstream search lineage holds its knowledge base")
        .atMost(Duration.ofSeconds(60))
        .ignoreExceptions()
        .until(() -> searchLineageNodes(client, options).has(policies.getFullyQualifiedName()));
  }

  @Test
  void creatingAnApplicationNeedsEditLineageOnItsKnowledgeBases(TestNamespace ns) {
    Table policies = table(ns, schema(ns), "policies");
    OpenMetadataClient caller = clientFor(ns, "creator", applicationRules(ns));

    assertThrows(
        ForbiddenException.class,
        () ->
            caller
                .aiApplications()
                .create(
                    create(ns.prefix("assistant"))
                        .withKnowledgeBases(List.of(policies.getEntityReference()))));
  }

  @Test
  void patchingInAKnowledgeBaseNeedsEditLineageOnIt(TestNamespace ns) {
    Table policies = table(ns, schema(ns), "policies");
    AIApplication application = application(ns, "assistant");
    OpenMetadataClient caller = clientFor(ns, "patcher", applicationRules(ns));

    AIApplication fetched = caller.aiApplications().get(application.getId().toString());
    fetched.setKnowledgeBases(List.of(policies.getEntityReference()));

    assertThrows(
        ForbiddenException.class,
        () -> caller.aiApplications().update(application.getId(), fetched));
    assertEquals(Map.of(), edgeSources(application));
  }

  @Test
  void puttingInAKnowledgeBaseNeedsEditLineageOnIt(TestNamespace ns) {
    Table policies = table(ns, schema(ns), "policies");
    AIApplication application = application(ns, "assistant");
    OpenMetadataClient caller = clientFor(ns, "putter", applicationRules(ns));
    CreateAIApplication replaced =
        create(application.getName()).withKnowledgeBases(List.of(policies.getEntityReference()));

    assertThrows(
        ForbiddenException.class,
        () ->
            caller
                .getHttpClient()
                .executeForString(HttpMethod.PUT, "/v1/aiApplications", replaced, null));
    assertEquals(Map.of(), edgeSources(application));
  }

  @Test
  void aCallerWithEditLineageOnTheKnowledgeBaseGetsTheEdge(TestNamespace ns) {
    Table policies = table(ns, schema(ns), "policies");
    List<Rule> rules = new ArrayList<>(applicationRules(ns));
    rules.add(rule(ns, "lineage", Entity.TABLE, List.of(MetadataOperation.EDIT_LINEAGE)));
    OpenMetadataClient caller = clientFor(ns, "lineager", rules);

    AIApplication application =
        caller
            .aiApplications()
            .create(
                create(ns.prefix("assistant"))
                    .withKnowledgeBases(List.of(policies.getEntityReference())));

    assertEquals(Map.of(policies.getId(), SERVER_SOURCE), edgeSources(application));
  }

  @Test
  void takingAKnowledgeBaseOffTheListNeedsNoEditLineage(TestNamespace ns) {
    Table policies = table(ns, schema(ns), "policies");
    AIApplication application = application(ns, "assistant", policies.getEntityReference());
    OpenMetadataClient caller = clientFor(ns, "remover", applicationRules(ns));

    AIApplication fetched = caller.aiApplications().get(application.getId().toString());
    fetched.setKnowledgeBases(List.of());
    caller.aiApplications().update(application.getId(), fetched);

    assertEquals(Map.of(), edgeSources(application));
  }

  @Test
  void patchingInAKnowledgeBaseByNameNeedsEditLineageOnIt(TestNamespace ns) {
    Table policies = table(ns, schema(ns), "policies");
    AIApplication application = application(ns, "assistant");
    OpenMetadataClient caller = clientFor(ns, "namepatcher", applicationRules(ns));
    String path =
        "/v1/aiApplications/name/"
            + URLEncoder.encode(application.getFullyQualifiedName(), StandardCharsets.UTF_8);

    assertThrows(
        ForbiddenException.class,
        () ->
            patch(
                caller,
                path,
                "[{\"op\":\"add\",\"path\":\"/knowledgeBases\",\"value\":[{\"id\":\""
                    + policies.getId()
                    + "\",\"type\":\"table\"}]}]"));
    assertEquals(Map.of(), edgeSources(application));
  }

  /** A listed ID given another type names another asset, so it needs EditLineage on that one. */
  @Test
  void retypingAListedKnowledgeBaseNeedsEditLineageOnTheAssetItNowNames(TestNamespace ns) {
    Table policies = table(ns, schema(ns), "policies");
    EntityReference mistyped =
        new EntityReference().withId(policies.getId()).withType(Entity.AI_APPLICATION);
    AIApplication application = application(ns, "assistant", mistyped);
    OpenMetadataClient caller = clientFor(ns, "retyper", applicationRules(ns));

    assertThrows(
        ForbiddenException.class,
        () ->
            patch(
                caller,
                "/v1/aiApplications/" + application.getId(),
                "[{\"op\":\"replace\",\"path\":\"/knowledgeBases/0/type\",\"value\":\"table\"}]"));
    assertEquals(Map.of(), edgeSources(application));
  }

  /** An added knowledge base with no type names no asset to authorize, so it is refused. */
  @Test
  void aKnowledgeBaseWithoutATypeIsRefused(TestNamespace ns) {
    Table policies = table(ns, schema(ns), "policies");
    AIApplication application = application(ns, "assistant");

    assertThrows(
        InvalidRequestException.class,
        () ->
            patch(
                SdkClients.adminClient(),
                "/v1/aiApplications/" + application.getId(),
                "[{\"op\":\"add\",\"path\":\"/knowledgeBases\",\"value\":[{\"id\":\""
                    + policies.getId()
                    + "\"}]}]"));
  }

  /** As PUT /v1/lineage, the edge needs EditLineage on its application end too. */
  @Test
  void aDenyOnEditLineageOfApplicationsRefusesTheirKnowledgeBases(TestNamespace ns) {
    Table policies = table(ns, schema(ns), "policies");
    List<Rule> rules = new ArrayList<>(applicationRules(ns));
    rules.add(rule(ns, "lineage", Entity.TABLE, List.of(MetadataOperation.EDIT_LINEAGE)));
    rules.add(
        rule(ns, "denyapp", Entity.AI_APPLICATION, List.of(MetadataOperation.EDIT_LINEAGE))
            .withEffect(Rule.Effect.DENY));
    OpenMetadataClient caller = clientFor(ns, "denied", rules);

    assertThrows(
        ForbiddenException.class,
        () ->
            caller
                .aiApplications()
                .create(
                    create(ns.prefix("assistant"))
                        .withKnowledgeBases(List.of(policies.getEntityReference()))));
  }

  /** Permission is checked first, so a refused caller gets no verdict on the entries it sent. */
  @Test
  void aDenyOnEditLineageOfApplicationsRefusesAnIncompleteKnowledgeBase(TestNamespace ns) {
    AIApplication application = application(ns, "assistant");
    List<Rule> rules = new ArrayList<>(applicationRules(ns));
    rules.add(
        rule(ns, "denyapp", Entity.AI_APPLICATION, List.of(MetadataOperation.EDIT_LINEAGE))
            .withEffect(Rule.Effect.DENY));
    OpenMetadataClient caller = clientFor(ns, "incomplete", rules);

    assertThrows(
        ForbiddenException.class,
        () ->
            patch(
                caller,
                "/v1/aiApplications/" + application.getId(),
                "[{\"op\":\"add\",\"path\":\"/knowledgeBases\",\"value\":[{\"id\":\""
                    + UUID.randomUUID()
                    + "\",\"type\":\"\"}]}]"));
  }

  /** As DELETE /v1/lineage, removing the edge needs EditLineage on the application end. */
  @Test
  void aDenyOnEditLineageOfApplicationsKeepsTheirKnowledgeBasesListed(TestNamespace ns) {
    Table policies = table(ns, schema(ns), "policies");
    AIApplication application = application(ns, "assistant", policies.getEntityReference());
    List<Rule> rules = new ArrayList<>(applicationRules(ns));
    rules.add(
        rule(ns, "denyapp", Entity.AI_APPLICATION, List.of(MetadataOperation.EDIT_LINEAGE))
            .withEffect(Rule.Effect.DENY));
    OpenMetadataClient caller = clientFor(ns, "keeper", rules);

    AIApplication fetched = caller.aiApplications().get(application.getId().toString());
    fetched.setKnowledgeBases(List.of());

    assertThrows(
        ForbiddenException.class,
        () -> caller.aiApplications().update(application.getId(), fetched));
    assertEquals(Map.of(policies.getId(), SERVER_SOURCE), edgeSources(application));
  }

  /** A PUT that omits the list keeps the stored one, so it changes no lineage to authorize. */
  @Test
  void aPutThatOmitsTheKnowledgeBasesKeepsThemWithoutEditLineage(TestNamespace ns)
      throws Exception {
    Table policies = table(ns, schema(ns), "policies");
    AIApplication application = application(ns, "assistant", policies.getEntityReference());
    List<Rule> rules = new ArrayList<>(applicationRules(ns));
    rules.add(
        rule(ns, "denyapp", Entity.AI_APPLICATION, List.of(MetadataOperation.EDIT_LINEAGE))
            .withEffect(Rule.Effect.DENY));
    OpenMetadataClient caller = clientFor(ns, "omitter", rules);

    caller
        .getHttpClient()
        .executeForString(
            HttpMethod.PUT,
            "/v1/aiApplications",
            create(application.getName()).withDescription("sent without the list"),
            null);

    assertEquals(Map.of(policies.getId(), SERVER_SOURCE), edgeSources(application));
  }

  /** A PATCH that removes the field takes every knowledge base off, unlike a PUT that omits it. */
  @Test
  void aPatchThatRemovesTheListNeedsEditLineageOnTheApplication(TestNamespace ns) {
    Table policies = table(ns, schema(ns), "policies");
    AIApplication application = application(ns, "assistant", policies.getEntityReference());
    List<Rule> rules = new ArrayList<>(applicationRules(ns));
    rules.add(
        rule(ns, "denyapp", Entity.AI_APPLICATION, List.of(MetadataOperation.EDIT_LINEAGE))
            .withEffect(Rule.Effect.DENY));
    OpenMetadataClient caller = clientFor(ns, "dropper", rules);

    assertThrows(
        ForbiddenException.class,
        () ->
            patch(
                caller,
                "/v1/aiApplications/" + application.getId(),
                "[{\"op\":\"remove\",\"path\":\"/knowledgeBases\"}]"));
    assertEquals(Map.of(policies.getId(), SERVER_SOURCE), edgeSources(application));
  }

  /** A failed {@code test} would tell a caller who may not view the application what it holds. */
  @Test
  void aCallerWithoutAccessCannotGuessAStoredValueThroughAKnowledgeBasePatch(TestNamespace ns) {
    AIApplication application =
        SdkClients.adminClient()
            .aiApplications()
            .create(create(ns.prefix("assistant")).withDescription("stored value"));
    Rule deny =
        rule(ns, "denyall", Entity.AI_APPLICATION, List.of(MetadataOperation.ALL))
            .withEffect(Rule.Effect.DENY);
    OpenMetadataClient caller = clientFor(ns, "guesser", List.of(deny));

    assertEquals(
        refusalOfAGuess(caller, application, "stored value"),
        refusalOfAGuess(caller, application, "wrong guess"));
  }

  private static String refusalOfAGuess(
      OpenMetadataClient caller, AIApplication application, String guess) {
    return assertThrows(
            ForbiddenException.class,
            () ->
                patch(
                    caller,
                    "/v1/aiApplications/" + application.getId(),
                    "[{\"op\":\"test\",\"path\":\"/description\",\"value\":\""
                        + guess
                        + "\"},{\"op\":\"add\",\"path\":\"/knowledgeBases\",\"value\":[]}]"))
        .getMessage();
  }

  /** The description edit passes, so the refusal is the EditLineage check, not a closed tool. */
  @Test
  void theMcpPatchToolNeedsEditLineageOnlyForKnowledgeBases(TestNamespace ns) throws Exception {
    Table policies = table(ns, schema(ns), "policies");
    AIApplication application = application(ns, "assistant");
    String caller = userFor(ns, "mcppatcher", applicationRules(ns));

    JsonNode described =
        mcpPatch(
            caller,
            application,
            List.of(Map.of("op", "add", "path", "/description", "value", "set by an agent")));
    JsonNode refused =
        mcpPatch(
            caller,
            application,
            List.of(
                Map.of("op", "add", "path", "/knowledgeBases", "value", List.of(ref(policies)))));

    assertFalse(described.path("isError").asBoolean(), described.toString());
    assertRefused(refused);
    AIApplication stored =
        SdkClients.adminClient().aiApplications().get(application.getId().toString());
    assertEquals("set by an agent", stored.getDescription());
    assertEquals(Map.of(), edgeSources(application));
  }

  @Test
  void theMcpCreateToolNeedsEditLineageOnTheKnowledgeBases(TestNamespace ns) throws Exception {
    Table policies = table(ns, schema(ns), "policies");
    LLMModel model = LLMModelTestFactory.createGPT(ns);
    String caller = userFor(ns, "mcpcreator", applicationRules(ns));

    JsonNode created = mcpCreate(caller, ns.prefix("unlinked"), model, List.of());
    JsonNode refused = mcpCreate(caller, ns.prefix("linked"), model, List.of(ref(policies)));

    assertFalse(created.path("isError").asBoolean(), created.toString());
    assertRefused(refused);
  }

  private static void assertRefused(JsonNode result) {
    assertTrue(result.path("isError").asBoolean(), result.toString());
    assertEquals(403, result.path("structuredContent").path("statusCode").asInt());
  }

  private static Map<String, String> ref(Table table) {
    return Map.of("id", table.getId().toString(), "type", Entity.TABLE);
  }

  private JsonNode mcpPatch(
      String email, AIApplication application, List<Map<String, Object>> operations)
      throws Exception {
    return callMcp(
        email,
        McpTestUtils.createPatchEntityToolCall(
            Entity.AI_APPLICATION,
            application.getFullyQualifiedName(),
            JsonUtils.pojoToJson(operations)));
  }

  private JsonNode mcpCreate(
      String email, String name, LLMModel model, List<Map<String, String>> knowledgeBases)
      throws Exception {
    Map<String, Object> configuration =
        Map.of(
            "model",
            Map.of("id", model.getId().toString(), "type", Entity.LLM_MODEL),
            "purpose",
            "Primary");
    return callMcp(
        email,
        McpTestUtils.createToolCallRequest(
            "create_entity",
            Map.of(
                "entityType",
                Entity.AI_APPLICATION,
                "name",
                name,
                "attributes",
                Map.of(
                    "applicationType",
                    "Chatbot",
                    "modelConfigurations",
                    List.of(configuration),
                    "knowledgeBases",
                    knowledgeBases))));
  }

  private JsonNode callMcp(String email, Map<String, Object> request) throws Exception {
    String token = "Bearer " + JwtAuthProvider.tokenFor(email, email, new String[] {}, 3600);
    return executeMcpRequest(request, token).path("result");
  }

  /** Only an entry a write adds must be complete, so one stored earlier blocks no other change. */
  @Test
  void anIncompleteKnowledgeBaseStoredEarlierBlocksNoOtherChange(TestNamespace ns) {
    Table policies = table(ns, schema(ns), "policies");
    AIApplication application = application(ns, "assistant");
    storeIncompleteKnowledgeBase(application);

    patch(
        SdkClients.adminClient(),
        "/v1/aiApplications/" + application.getId(),
        "[{\"op\":\"add\",\"path\":\"/knowledgeBases/-\",\"value\":{\"id\":\""
            + policies.getId()
            + "\",\"type\":\"table\"}}]");

    assertEquals(Map.of(policies.getId(), SERVER_SOURCE), edgeSources(application));
  }

  /** The API refuses such an entry, so only SQL can leave one, as a server before the rule did. */
  private static void storeIncompleteKnowledgeBase(AIApplication application) {
    String entry = "[{\"type\":\"table\",\"fullyQualifiedName\":\"legacy\"}]";
    String update =
        "mysql".equalsIgnoreCase(System.getProperty("databaseType", "postgres"))
            ? "UPDATE ai_application_entity SET json = JSON_SET(json, '$.knowledgeBases',"
                + " CAST(:entry AS JSON)) WHERE id = :id"
            : "UPDATE ai_application_entity SET json = jsonb_set(json, '{knowledgeBases}',"
                + " CAST(:entry AS jsonb)) WHERE id = :id";
    TestSuiteBootstrap.getJdbi()
        .useHandle(
            handle ->
                assertEquals(
                    1,
                    handle
                        .createUpdate(update)
                        .bind("entry", entry)
                        .bind("id", application.getId().toString())
                        .execute()));
    ServerCaches.evict(
        Entity.AI_APPLICATION, application.getId(), application.getFullyQualifiedName());
  }

  private static void patch(OpenMetadataClient client, String path, String patch) {
    client
        .getHttpClient()
        .execute(
            HttpMethod.PATCH,
            path,
            JsonUtils.readValue(patch, JsonNode.class),
            AIApplication.class);
  }

  private static List<Rule> applicationRules(TestNamespace ns) {
    return List.of(rule(ns, "apps", Entity.AI_APPLICATION, APPLICATION_OPERATIONS));
  }

  private static Rule rule(
      TestNamespace ns, String label, String resource, List<MetadataOperation> operations) {
    return new Rule()
        .withName(ns.shortPrefix() + label)
        .withResources(List.of(resource))
        .withOperations(operations)
        .withEffect(Rule.Effect.ALLOW);
  }

  private OpenMetadataClient clientFor(TestNamespace ns, String label, List<Rule> rules) {
    String email = userFor(ns, label, rules);
    return SdkClients.createClient(email, email, new String[] {});
  }

  /** A user holding only {@code rules} besides the defaults; returns the email to sign in with. */
  private String userFor(TestNamespace ns, String label, List<Rule> rules) {
    OpenMetadataClient admin = SdkClients.adminClient();
    String name = (ns.shortPrefix() + label).toLowerCase(Locale.ROOT);
    Policy policy =
        admin.policies().create(new CreatePolicy().withName(name + "_pol").withRules(rules));
    fixtureCleanups.push(() -> admin.policies().delete(policy.getId()));
    Role role =
        admin
            .roles()
            .create(
                new CreateRole()
                    .withName(name + "_role")
                    .withPolicies(List.of(policy.getFullyQualifiedName())));
    fixtureCleanups.push(() -> admin.roles().delete(role.getId()));
    String email = name + "_u@test.openmetadata.org";
    User user =
        admin
            .users()
            .create(
                new CreateUser()
                    .withName(name + "_u")
                    .withEmail(email)
                    .withRoles(List.of(role.getId())));
    fixtureCleanups.push(() -> admin.users().delete(user.getId()));
    return email;
  }

  private static JsonNode searchLineageNodes(OpenMetadataClient client, RequestOptions options)
      throws Exception {
    String response =
        client
            .getHttpClient()
            .executeForString(HttpMethod.GET, "/v1/lineage/getLineage", null, options);
    return MAPPER.readTree(response).path("nodes");
  }

  private static void setKnowledgeBases(AIApplication application, Table... knowledgeBases) {
    AIApplication fetched =
        SdkClients.adminClient().aiApplications().get(application.getId().toString());
    fetched.setKnowledgeBases(
        List.of(knowledgeBases).stream().map(Table::getEntityReference).toList());
    SdkClients.adminClient().aiApplications().update(application.getId(), fetched);
  }

  private static void addLineage(Table from, AIApplication to, LineageDetails details) {
    SdkClients.adminClient()
        .lineage()
        .addLineage(
            new AddLineage()
                .withEdge(
                    new EntitiesEdge()
                        .withFromEntity(from.getEntityReference())
                        .withToEntity(to.getEntityReference())
                        .withLineageDetails(details)));
  }

  private static Map<UUID, LineageDetails.Source> edgeSources(AIApplication application) {
    return edges(application).stream()
        .collect(
            Collectors.toMap(Edge::getFromEntity, edge -> edge.getLineageDetails().getSource()));
  }

  private static LineageDetails details(AIApplication application, Table knowledgeBase) {
    Edge edge =
        edges(application).stream()
            .filter(candidate -> candidate.getFromEntity().equals(knowledgeBase.getId()))
            .findFirst()
            .orElse(null);
    assertNotNull(edge, "an edge from the knowledge base to the application is expected");
    return edge.getLineageDetails();
  }

  private static List<Edge> edges(AIApplication application) {
    String lineage =
        SdkClients.adminClient()
            .lineage()
            .getEntityLineage(Entity.AI_APPLICATION, application.getId().toString(), "1", "0");
    return JsonUtils.readValue(lineage, EntityLineage.class).getUpstreamEdges();
  }

  private static String schema(TestNamespace ns) {
    return DatabaseSchemaTestFactory.createSimple(ns).getFullyQualifiedName();
  }

  private static Table table(TestNamespace ns, String schema, String name) {
    return TableTestFactory.createSimpleWithName(ns.prefix(name), ns, schema);
  }

  private static Container container(TestNamespace ns, String name) {
    return SdkClients.adminClient()
        .containers()
        .create(
            new CreateContainer()
                .withName(ns.prefix(name))
                .withService(StorageServiceTestFactory.createS3(ns).getFullyQualifiedName()));
  }

  private static CreateAIApplication create(String name) {
    return new CreateAIApplication().withName(name).withApplicationType(ApplicationType.Chatbot);
  }

  private static AIApplication application(
      TestNamespace ns, String name, EntityReference... knowledgeBases) {
    return SdkClients.adminClient()
        .aiApplications()
        .create(create(ns.prefix(name)).withKnowledgeBases(List.of(knowledgeBases)));
  }
}
