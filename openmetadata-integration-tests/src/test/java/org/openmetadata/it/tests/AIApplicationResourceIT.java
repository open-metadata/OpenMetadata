package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.util.ApiAssertions.assertBadRequest;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.json.Json;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.awaitility.Awaitility;
import org.jdbi.v3.core.Jdbi;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.bootstrap.SharedEntities;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.factories.LLMModelTestFactory;
import org.openmetadata.it.tests.search.SearchAssetFixtures;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.SearchDocs;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.ai.CreateAIApplication;
import org.openmetadata.schema.api.ai.CreateAISkill;
import org.openmetadata.schema.api.ai.CreateMcpServer;
import org.openmetadata.schema.api.ai.CreatePromptTemplate;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.services.CreateMcpService;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.ai.AIApplication;
import org.openmetadata.schema.entity.ai.AgentExecution;
import org.openmetadata.schema.entity.ai.ApplicationType;
import org.openmetadata.schema.entity.ai.ExecutionStatus;
import org.openmetadata.schema.entity.ai.LLMModel;
import org.openmetadata.schema.entity.ai.McpServer;
import org.openmetadata.schema.entity.ai.McpServerType;
import org.openmetadata.schema.entity.ai.ModelConfiguration;
import org.openmetadata.schema.entity.ai.ModelPurpose;
import org.openmetadata.schema.entity.ai.PromptTemplate;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.services.McpService;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.fluent.AIApplications;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.AIApplicationRepository;
import org.openmetadata.service.jdbi3.locator.ConnectionType;

/**
 * Integration tests for AIApplication entity using SDK fluent API.
 *
 * <p>Tests AIApplication creation, listing, retrieval by name, and update operations using the
 * fluent API pattern from org.openmetadata.sdk.fluent.AIApplications.
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
public class AIApplicationResourceIT {

  private static final String REGISTRY_INDICES =
      String.join(
          ",",
          Entity.AI_APPLICATION,
          Entity.LLM_MODEL,
          Entity.MCP_SERVER,
          Entity.PROMPT_TEMPLATE,
          Entity.AI_SKILL);

  @BeforeAll
  static void setup() {
    AIApplications.setDefaultClient(SdkClients.adminClient());
  }

  @Test
  void concurrentPatchesPreserveRemovedUpstreamApplication(final TestNamespace ns)
      throws Exception {
    final AIApplication upstream = draftApplication(ns, "upstream", List.of());
    final AIApplication app =
        draftApplication(ns, "downstream", List.of(upstream.getEntityReference()));
    final var repository =
        (AIApplicationRepository) Entity.getEntityRepository(Entity.AI_APPLICATION);
    final var secondPatch =
        repository.executeInTransaction(
            () -> {
              final var removed =
                  repository.patch(
                      null,
                      app.getId(),
                      "admin",
                      Json.createPatchBuilder().remove("/upstreamApplications").build(),
                      null);
              assertNull(removed.entity().getUpstreamApplications());
              // The competing PATCH reaches the database while this removal is still uncommitted.
              final var pending = CompletableFuture.supplyAsync(() -> editDisplayName(app));
              awaitBlockedWriters(List.of(pending));
              return pending;
            });
    assertEquals("Edited", secondPatch.get(60, TimeUnit.SECONDS).getDisplayName());
    final AIApplication stored =
        SdkClients.adminClient().aiApplications().get(app.getId().toString());
    assertNull(
        stored.getUpstreamApplications(),
        "the concurrent display name edit restored the upstream application");
    assertEquals("Edited", stored.getDisplayName());
  }

  @Test
  void groupedRegistryEditsSeeTheirOwnWritesAndDiscardRolledBackReads(TestNamespace ns) {
    final AIApplication app = draftApplication(ns, "transactionCache", List.of());
    final var repository =
        (AIApplicationRepository) Entity.getEntityRepository(Entity.AI_APPLICATION);
    final var fields = repository.getFields("");
    final String original =
        repository.get(null, app.getId(), fields, Include.NON_DELETED, true).getDescription();

    final var rollback =
        assertThrows(
            IllegalStateException.class,
            () ->
                repository.executeInTransaction(
                    () -> {
                      for (String description : List.of("first edit", "second edit")) {
                        repository.patch(
                            null,
                            app.getId(),
                            "admin",
                            Json.createPatchBuilder().add("/description", description).build(),
                            null);
                        assertEquals(
                            description,
                            repository
                                .getByName(
                                    null,
                                    app.getFullyQualifiedName(),
                                    fields,
                                    Include.NON_DELETED,
                                    true)
                                .getDescription());
                      }
                      assertEquals(
                          original,
                          CompletableFuture.supplyAsync(
                                  () ->
                                      repository
                                          .get(null, app.getId(), fields, Include.NON_DELETED, true)
                                          .getDescription())
                              .orTimeout(10, TimeUnit.SECONDS)
                              .join());
                      throw new IllegalStateException("roll back edits");
                    }));

    assertEquals("roll back edits", rollback.getMessage());
    assertEquals(
        original,
        repository.get(null, app.getId(), fields, Include.NON_DELETED, true).getDescription());
  }

  private static AIApplication draftApplication(
      final TestNamespace ns, final String label, final List<EntityReference> upstream) {
    final CreateAIApplication request =
        new CreateAIApplication()
            .withName(ns.prefix(label))
            .withApplicationType(ApplicationType.Agent)
            .withUpstreamApplications(upstream);
    final AIApplication app =
        SdkClients.adminClient()
            .getHttpClient()
            .execute(
                HttpMethod.POST, "/v1/aiApplications?asDraft=true", request, AIApplication.class);
    return ns.trackRoot(Entity.AI_APPLICATION, app);
  }

  private static AIApplication editDisplayName(final AIApplication app) {
    final var patch =
        JsonUtils.valueToTree(
            List.of(Map.of("op", "add", "path", "/displayName", "value", "Edited")));
    return SdkClients.adminClient()
        .getHttpClient()
        .execute(
            HttpMethod.PATCH,
            "/v1/aiApplications/name/" + app.getFullyQualifiedName(),
            patch,
            AIApplication.class);
  }

  private static void awaitBlockedWriters(List<? extends CompletableFuture<?>> writers) {
    final boolean mysql = TestSuiteBootstrap.getConnectionType() == ConnectionType.MYSQL;
    final var database = TestSuiteBootstrap.getDatabaseContainer();
    final Jdbi observer =
        mysql
            ? Jdbi.create(database.getJdbcUrl(), "root", database.getPassword())
            : TestSuiteBootstrap.getJdbi();
    final long holder =
        Entity.getCollectionDAO()
            .withHandle(
                h ->
                    h.createQuery(mysql ? "SELECT CONNECTION_ID()" : "SELECT pg_backend_pid()")
                        .mapTo(Long.class)
                        .one());
    // PostgreSQL queues a second row-lock waiter behind the first one. On MySQL the holder is found
    // by its table locks: InnoDB refreshes innodb_trx only after 100 ms without a read, so polling
    // it, here and in a concurrent test, can keep an old copy for good.
    final String blocked =
        mysql
            ? """
        SELECT COUNT(DISTINCT w.REQUESTING_ENGINE_TRANSACTION_ID)
        FROM performance_schema.data_lock_waits w
        JOIN performance_schema.data_locks l
          ON l.ENGINE_TRANSACTION_ID = w.BLOCKING_ENGINE_TRANSACTION_ID AND l.LOCK_TYPE = 'TABLE'
        JOIN performance_schema.threads t ON t.THREAD_ID = l.THREAD_ID
        WHERE t.PROCESSLIST_ID = :holder
        """
            : """
        WITH RECURSIVE waiting(pid) AS (
          SELECT CAST(:holder AS integer)
          UNION
          SELECT a.pid FROM pg_stat_activity a JOIN waiting w ON w.pid = ANY(pg_blocking_pids(a.pid))
        )
        SELECT count(*) - 1 FROM waiting
        """;
    Awaitility.await()
        .pollInterval(Duration.ofMillis(25))
        .atMost(Duration.ofSeconds(30))
        .until(
            () ->
                writers.stream().anyMatch(CompletableFuture::isDone)
                    || observer.withHandle(
                        h ->
                            h.createQuery(blocked).bind("holder", holder).mapTo(Integer.class).one()
                                >= writers.size()));
    writers.stream().filter(CompletableFuture::isDone).forEach(CompletableFuture::join);
    assertTrue(
        writers.stream().noneMatch(CompletableFuture::isDone),
        "writers must be waiting on the held lock");
  }

  @Test
  void registryDraftIsPersisted(TestNamespace ns) {
    final var http = SdkClients.adminClient().getHttpClient();
    final AIApplication created =
        http.execute(
            HttpMethod.POST,
            "/v1/aiApplications?asDraft=true",
            new CreateAIApplication()
                .withName(ns.prefix("registryDraft"))
                .withApplicationType(ApplicationType.Agent),
            AIApplication.class);
    assertEquals(EntityStatus.DRAFT, created.getEntityStatus());
    final AIApplication stored =
        http.execute(
            HttpMethod.GET, "/v1/aiApplications/" + created.getId(), null, AIApplication.class);
    assertEquals(EntityStatus.DRAFT, stored.getEntityStatus());
  }

  @Test
  void test_newAIApplicationStartsUnprocessed(TestNamespace ns) {
    AIApplication app =
        AIApplications.create()
            .name(ns.prefix("draftApp"))
            .withApplicationType(ApplicationType.Chatbot)
            .withDescription("AI Application with no registration status")
            .execute();

    assertEquals(EntityStatus.UNPROCESSED, app.getEntityStatus());
  }

  @Test
  void test_createAIApplication(TestNamespace ns) {
    AIApplication app =
        AIApplications.create()
            .name(ns.prefix("testApp"))
            .withApplicationType(ApplicationType.Chatbot)
            .withDescription("Test AI Application")
            .execute();

    assertNotNull(app);
    assertEquals(ns.prefix("testApp"), app.getName());
    assertEquals("Test AI Application", app.getDescription());
    assertNotNull(app.getId());
    assertNotNull(app.getFullyQualifiedName());
  }

  @Test
  void taggedApplicationIsSearchableAcrossRegistryAndExplore(final TestNamespace ns) {
    final var tag = SharedEntities.get().PII_SENSITIVE_TAG_LABEL;
    final var request =
        new CreateAIApplication()
            .withName("agent" + ns.uniqueShortId())
            .withApplicationType(ApplicationType.Agent)
            .withTags(List.of(tag));
    final var app =
        ns.trackRoot(
            Entity.AI_APPLICATION, SdkClients.adminClient().aiApplications().create(request));
    final String tagFilter =
        JsonUtils.pojoToJson(
            Map.of("query", Map.of("term", Map.of("classificationTags", tag.getTagFQN()))));
    awaitTaggedApplication(app, REGISTRY_INDICES, null, tag.getTagFQN());
    awaitTaggedApplication(app, SearchAssetFixtures.DATA_ASSET_INDEX, tagFilter, tag.getTagFQN());
    awaitTaggedApplication(app, Entity.AI_APPLICATION, null, tag.getTagFQN());
  }

  private static void awaitTaggedApplication(
      final AIApplication app, final String index, final String filter, final String tagFqn) {
    final var search =
        SdkClients.adminClient()
            .search()
            .query(app.getName())
            .index(index)
            .queryFilter(filter)
            .size(1);
    Awaitility.await("classified application in " + index)
        .pollInterval(Duration.ofMillis(500))
        .atMost(Duration.ofSeconds(60))
        .untilAsserted(
            () -> {
              final var hit = JsonUtils.readTree(search.execute()).at("/hits/hits/0/_source");
              assertEquals(app.getId().toString(), hit.path("id").asText());
              assertEquals(Entity.AI_APPLICATION, hit.path("entityType").asText());
              assertEquals(app.getApplicationType().value(), hit.path("applicationType").asText());
              assertTrue(SearchDocs.tagFqns(hit).contains(tagFqn));
            });
  }

  @Test
  void test_createAIApplicationPreservesModelAndMcpReferences(final TestNamespace ns) {
    final LLMModel model = LLMModelTestFactory.createGPT(ns);
    final String mcpServiceName = ns.prefix("aiApplicationMcpService");
    createMcpService(mcpServiceName);
    final McpServer mcpServer = createMcpServer(ns, mcpServiceName);
    final CreateAIApplication request = referencedApplication(ns, model, mcpServer);
    final AIApplication created = SdkClients.adminClient().aiApplications().create(request);
    final AIApplication fetched =
        SdkClients.adminClient().aiApplications().get(created.getId().toString());

    assertEquals(model.getId(), fetched.getModelConfigurations().getFirst().getModel().getId());
    assertEquals(model.getId(), fetched.getPrimaryModel().getId());
    assertEquals(mcpServer.getId(), fetched.getMcpServers().getFirst().getId());
  }

  @Test
  void consumersFollowApplicationDeclarations(final TestNamespace ns) {
    final var client = SdkClients.adminClient();
    final LLMModel model = LLMModelTestFactory.createGPT(ns);
    final String service = ns.prefix("useService");
    createMcpService(service);
    final McpServer server = createMcpServer(ns, service);
    final PromptTemplate prompt =
        client
            .promptTemplates()
            .create(
                new CreatePromptTemplate()
                    .withName(ns.prefix("usePrompt"))
                    .withTemplateContent("Summarize {{input}}"));
    final var request =
        referencedApplication(ns, model, server)
            .withPromptTemplates(List.of(prompt.getEntityReference()));
    final AIApplication app = client.aiApplications().create(request);
    final var skill =
        client
            .aiSkills()
            .create(
                new CreateAISkill()
                    .withName(ns.prefix("declaredLoader"))
                    .withInstructions("Read the prompt")
                    .withUsedByAgents(List.of(app.getEntityReference())));
    final String modelId = model.getId().toString();
    final String promptId = prompt.getId().toString();
    final String serverId = server.getId().toString();
    final var consumers = List.of(app.getId());

    assertEquals(consumers, ids(client.llmModels().get(modelId, "usedByAgents").getUsedByAgents()));
    assertEquals(
        consumers, ids(client.promptTemplates().get(promptId, "usedByAgents").getUsedByAgents()));
    assertEquals(
        consumers,
        ids(client.mcpServers().get(serverId, "usedByApplications").getUsedByApplications()));
    assertEquals(model.getVersion(), client.llmModels().get(modelId).getVersion());
    assertTrue(
        ids(client.llmModels().getVersion(modelId, model.getVersion()).getUsedByAgents())
            .isEmpty());

    client.promptTemplates().delete(prompt.getId());
    final var patched = editDisplayName(app);
    assertEquals("Edited", patched.getDisplayName());
    assertEquals(prompt.getId(), patched.getPromptTemplates().getFirst().getId());
    final var echoed =
        client
            .getHttpClient()
            .execute(
                HttpMethod.PUT,
                "/v1/aiApplications",
                request.withDescription("Retain the unavailable prompt"),
                AIApplication.class);
    assertEquals("Retain the unavailable prompt", echoed.getDescription());
    assertEquals(prompt.getId(), echoed.getPromptTemplates().getFirst().getId());
    final var newUse =
        new CreateAIApplication()
            .withName(ns.prefix("newConsumer"))
            .withApplicationType(ApplicationType.Agent)
            .withPromptTemplates(List.of(prompt.getEntityReference()));
    assertEquals(
        400,
        assertThrows(OpenMetadataException.class, () -> client.aiApplications().create(newUse))
            .getStatusCode());
    client.promptTemplates().restore(prompt.getId());
    assertEquals(
        consumers, ids(client.promptTemplates().get(promptId, "usedByAgents").getUsedByAgents()));

    client
        .aiApplications()
        .patch(
            app.getId(),
            JsonUtils.readTree(
                """
        [{"op":"remove","path":"/primaryModel"},{"op":"remove","path":"/promptTemplates"}]
        """));
    assertEquals(consumers, ids(client.llmModels().get(modelId, "usedByAgents").getUsedByAgents()));
    assertTrue(
        ids(client.promptTemplates().get(promptId, "usedByAgents").getUsedByAgents()).isEmpty());

    assertEquals(
        List.of(prompt.getId()),
        ids(
            client
                .aiApplications()
                .getVersion(app.getId(), app.getVersion())
                .getPromptTemplates()));
    assertEquals(
        consumers,
        ids(client.aiSkills().get(skill.getId().toString(), "usedByAgents").getUsedByAgents()));
    client.aiApplications().delete(app.getId());
    assertTrue(
        ids(client.mcpServers().get(serverId, "usedByApplications").getUsedByApplications())
            .isEmpty());
    client.aiApplications().restore(app.getId());
    assertEquals(
        consumers,
        ids(client.mcpServers().get(serverId, "usedByApplications").getUsedByApplications()));

    client
        .getHttpClient()
        .execute(
            HttpMethod.PUT,
            "/v1/aiApplications",
            request
                .withModelConfigurations(List.of())
                .withPrimaryModel(null)
                .withPromptTemplates(List.of()),
            AIApplication.class);
    assertTrue(ids(client.llmModels().get(modelId, "usedByAgents").getUsedByAgents()).isEmpty());
    client.aiApplications().delete(app.getId().toString(), Map.of("hardDelete", "true"));
    assertTrue(
        ids(client.mcpServers().get(serverId, "usedByApplications").getUsedByApplications())
            .isEmpty());
  }

  @Test
  void directModelAndServerConsumersSurviveApplicationEdits(final TestNamespace ns) {
    final var client = SdkClients.adminClient();
    final var model = LLMModelTestFactory.createGPT(ns);
    final var service = ns.prefix("directConsumerService");
    createMcpService(service);
    final var server = createMcpServer(ns, service);
    final var app = draftApplication(ns, "directConsumer", List.of());
    final var models = client.llmModels();
    final var servers = client.mcpServers();
    final var modelId = model.getId().toString();
    final var serverId = server.getId().toString();
    final var appRef = List.of(app.getEntityReference());
    final var expected = List.of(app.getId());
    models.patch(modelId, setField("usedByAgents", appRef));
    servers.patch(serverId, setField("usedByApplications", appRef));
    editDisplayName(app);
    assertEquals(expected, ids(models.get(modelId, "usedByAgents").getUsedByAgents()));
    assertEquals(
        expected, ids(servers.get(serverId, "usedByApplications").getUsedByApplications()));

    client
        .aiApplications()
        .patch(app.getId(), setField("primaryModel", model.getEntityReference()));
    assertEquals(expected, ids(models.get(modelId, "usedByAgents").getUsedByAgents()));
    assertBadRequest(
        () -> models.patch(modelId, setField("usedByAgents", List.of())),
        "Application-declared uses must be removed on the application");
    client
        .aiApplications()
        .patch(
            app.getId(),
            JsonUtils.readTree("""
        [{"op":"remove","path":"/primaryModel"}]
        """));
    assertEquals(expected, ids(models.get(modelId, "usedByAgents").getUsedByAgents()));

    final var missing =
        new EntityReference().withType(Entity.AI_APPLICATION).withId(UUID.randomUUID());
    for (final var invalid : List.of(model.getEntityReference(), missing)) {
      assertBadRequest(
          () -> models.patch(modelId, setField("usedByAgents", List.of(invalid))),
          "A direct consumer must be an existing application");
    }
    models.patch(modelId, setField("usedByAgents", List.of()));
    servers.patch(serverId, setField("usedByApplications", List.of()));
    assertTrue(ids(models.get(modelId, "usedByAgents").getUsedByAgents()).isEmpty());
    assertTrue(ids(servers.get(serverId, "usedByApplications").getUsedByApplications()).isEmpty());
  }

  @Test
  void concurrentRestrictedConsumerAppendsKeepBothVisibleAdditions(TestNamespace ns)
      throws Exception {
    final var admin = SdkClients.adminClient();
    final var hidden = draftApplication(ns, "hidden", List.of());
    admin
        .aiApplications()
        .patch(
            hidden.getId(), setField("tags", List.of(new TagLabel().withTagFQN("PII.Sensitive"))));
    final var visible = draftApplication(ns, "visible", List.of());
    final var first = draftApplication(ns, "first", List.of());
    final var second = draftApplication(ns, "second", List.of());
    final var model = LLMModelTestFactory.createGPT(ns);
    ns.trackRoot(Entity.LLM_SERVICE, model.getService().getId());
    final String id = model.getId().toString();
    admin
        .llmModels()
        .patch(
            id,
            setField(
                "usedByAgents",
                List.of(hidden.getEntityReference(), visible.getEntityReference())));
    final var editors = consumerEditors(ns);
    for (var editor : editors) {
      assertEquals(
          List.of(visible.getId()),
          ids(editor.llmModels().get(id, "usedByAgents").getUsedByAgents()));
    }
    final var repository = Entity.getEntityRepository(Entity.LLM_MODEL);
    final var appends =
        repository.executeInTransaction(
            () -> {
              repository.getDao().findJsonByIdForUpdate(model.getId(), Include.NON_DELETED);
              final var byId =
                  CompletableFuture.supplyAsync(
                      () ->
                          editors
                              .getFirst()
                              .llmModels()
                              .patch(id, setField("usedByAgents/-", first.getEntityReference())));
              final var byName =
                  CompletableFuture.supplyAsync(
                      () ->
                          editors
                              .getLast()
                              .getHttpClient()
                              .execute(
                                  HttpMethod.PATCH,
                                  "/v1/llmModels/name/" + model.getFullyQualifiedName(),
                                  setField("usedByAgents/-", second.getEntityReference()),
                                  LLMModel.class));
              final var writes = List.of(byId, byName);
              awaitBlockedWriters(writes);
              return writes;
            });
    for (var append : appends) {
      assertFalse(ids(append.get(60, TimeUnit.SECONDS).getUsedByAgents()).contains(hidden.getId()));
    }
    assertEquals(
        Set.of(first.getId(), second.getId(), hidden.getId(), visible.getId()),
        Set.copyOf(ids(admin.llmModels().get(id, "usedByAgents").getUsedByAgents())));
    final var models = editors.getFirst().llmModels();
    assertEquals(
        List.of(first.getId(), second.getId(), visible.getId()),
        ids(models.get(id, "usedByAgents").getUsedByAgents()));
    models.patch(
        id, JsonUtils.readTree("""
        [{"op":"remove","path":"/usedByAgents/1"}]
        """));
    assertEquals(
        Set.of(first.getId(), hidden.getId(), visible.getId()),
        Set.copyOf(ids(admin.llmModels().get(id, "usedByAgents").getUsedByAgents())));
  }

  private static List<OpenMetadataClient> consumerEditors(TestNamespace ns) {
    final var admin = SdkClients.adminClient();
    final var editModel =
        new Rule()
            .withName("editModel")
            .withResources(List.of(Entity.LLM_MODEL))
            .withOperations(List.of(MetadataOperation.EDIT_ALL))
            .withEffect(Rule.Effect.ALLOW);
    final var hideSensitive =
        new Rule()
            .withName("hideSensitiveApps")
            .withResources(List.of(Entity.AI_APPLICATION))
            .withOperations(List.of(MetadataOperation.VIEW_ALL, MetadataOperation.VIEW_BASIC))
            .withCondition("matchAnyTag('PII.Sensitive')")
            .withEffect(Rule.Effect.DENY);
    final var policy =
        ns.trackRoot(
            Entity.POLICY,
            admin
                .policies()
                .create(
                    new CreatePolicy()
                        .withName(ns.shortPrefix("consumerPolicy"))
                        .withRules(List.of(editModel, hideSensitive))));
    final var role =
        ns.trackRoot(
            Entity.ROLE,
            admin
                .roles()
                .create(
                    new CreateRole()
                        .withName(ns.shortPrefix("consumerRole"))
                        .withPolicies(List.of(policy.getFullyQualifiedName()))));
    return List.of("firstEditor", "secondEditor").stream()
        .map(ns::shortPrefix)
        .map(
            name -> {
              final var user =
                  ns.trackRoot(
                      Entity.USER,
                      admin
                          .users()
                          .create(
                              new CreateUser()
                                  .withName(name)
                                  .withEmail(name + "@test.org")
                                  .withRoles(List.of(role.getId()))));
              return SdkClients.createClient(user.getName(), user.getEmail(), new String[] {});
            })
        .toList();
  }

  private static JsonNode setField(final String field, final Object value) {
    return JsonUtils.valueToTree(List.of(Map.of("op", "add", "path", "/" + field, "value", value)));
  }

  @Test
  void unrelatedWritesRetainLegacyExternalModelConfigurations(final TestNamespace ns) {
    final var client = SdkClients.adminClient();
    final var apps = client.aiApplications();
    final var models = client.llmModels();
    final var model = LLMModelTestFactory.createGPT(ns);
    final var modelId = model.getId().toString();
    final var request =
        new CreateAIApplication()
            .withName(ns.prefix("legacyModel"))
            .withApplicationType(ApplicationType.Agent);
    final var app = ns.trackRoot(Entity.AI_APPLICATION, apps.create(request));
    final var external =
        new ModelConfiguration()
            .withModel(new EntityReference().withId(model.getId()).withType("externalModel"))
            .withPurpose(ModelPurpose.Reasoning);
    // Pre-upgrade rows could contain a provider-specific model type.
    Entity.getEntityRepository(Entity.AI_APPLICATION)
        .getDao()
        .update(app.withModelConfigurations(List.of(external)));
    assertEquals(List.of(external), editDisplayName(app).getModelConfigurations());
    request
        .withDescription("Still uses the external model")
        .withModelConfigurations(List.of(external));
    final var echoed =
        client
            .getHttpClient()
            .execute(HttpMethod.PUT, "/v1/aiApplications", request, AIApplication.class);
    assertEquals(List.of(external), echoed.getModelConfigurations());
    assertTrue(ids(models.get(modelId, "usedByAgents").getUsedByAgents()).isEmpty());

    final var changedPurpose = setField("modelConfigurations/0/purpose", "Fallback");
    assertBadRequest(
        () -> apps.patch(app.getId(), changedPurpose),
        "Editing the legacy declaration must revalidate it");
    assertBadRequest(
        () -> apps.create(request.withName(ns.prefix("newExternal"))),
        "A new application cannot declare an external type");
    request.withName(app.getName()).withModelConfigurations(List.of(external, external));
    assertBadRequest(
        () ->
            client
                .getHttpClient()
                .execute(HttpMethod.PUT, "/v1/aiApplications", request, AIApplication.class),
        "An existing external declaration cannot be duplicated");
    final var corrected =
        apps.patch(app.getId(), setField("modelConfigurations/0/model/type", Entity.LLM_MODEL));
    assertEquals(model.getId(), corrected.getModelConfigurations().getFirst().getModel().getId());
    assertEquals(List.of(app.getId()), ids(models.get(modelId, "usedByAgents").getUsedByAgents()));
  }

  @Test
  void stalePutCannotRestoreRemovedExternalModelConfiguration(TestNamespace ns) throws Exception {
    final var admin = SdkClients.adminClient();
    final var app = draftApplication(ns, "legacyEcho", List.of());
    final var external =
        new ModelConfiguration()
            .withModel(new EntityReference().withId(UUID.randomUUID()).withType("externalModel"))
            .withPurpose(ModelPurpose.Reasoning);
    final var request =
        new CreateAIApplication()
            .withName(app.getName())
            .withApplicationType(ApplicationType.Agent)
            .withDescription("Old echo")
            .withModelConfigurations(List.of(external));
    final var repository =
        (AIApplicationRepository) Entity.getEntityRepository(Entity.AI_APPLICATION);
    repository.getDao().update(app.withModelConfigurations(List.of(external)));
    final var stale =
        repository.executeInTransaction(
            () -> {
              repository.patch(
                  null,
                  app.getId(),
                  "admin",
                  Json.createPatchBuilder().remove("/modelConfigurations").build(),
                  null);
              final var pending =
                  CompletableFuture.supplyAsync(
                      () ->
                          assertBadRequest(
                              () ->
                                  admin
                                      .getHttpClient()
                                      .execute(
                                          HttpMethod.PUT,
                                          "/v1/aiApplications",
                                          request,
                                          AIApplication.class),
                              "A stale PUT cannot reintroduce a removed external model"));
              awaitBlockedWriters(List.of(pending));
              return pending;
            });
    assertTrue(stale.get(60, TimeUnit.SECONDS).getMessage().contains(Entity.LLM_MODEL));
    assertEquals(
        List.of(), admin.aiApplications().get(app.getId().toString()).getModelConfigurations());
  }

  @Test
  void putCanRetainAPermanentlyDeletedPrimaryModel(final TestNamespace ns) {
    final var client = SdkClients.adminClient();
    final var model = LLMModelTestFactory.createGPT(ns);
    final var request =
        new CreateAIApplication()
            .withName(ns.prefix("retainedModel"))
            .withApplicationType(ApplicationType.Agent)
            .withPrimaryModel(model.getFullyQualifiedName());
    final var app = ns.trackRoot(Entity.AI_APPLICATION, client.aiApplications().create(request));
    client.llmModels().delete(model.getId().toString(), Map.of("hardDelete", "true"));
    client
        .getHttpClient()
        .execute(
            HttpMethod.PUT,
            "/v1/aiApplications",
            request.withDisplayName("Updated"),
            AIApplication.class);
    final var saved = client.aiApplications().get(app.getId().toString());
    assertEquals("Updated", saved.getDisplayName());
    assertEquals(model.getId(), saved.getPrimaryModel().getId());
    assertEquals(
        404,
        assertThrows(
                OpenMetadataException.class,
                () -> client.aiApplications().create(request.withName(ns.prefix("newModelUse"))))
            .getStatusCode());
  }

  @Test
  void rejectsUndefinedConsumerReferences(final TestNamespace ns) {
    final var client = SdkClients.adminClient();
    final var prompt =
        client
            .promptTemplates()
            .create(
                new CreatePromptTemplate()
                    .withName(ns.prefix("rejectConsumer"))
                    .withTemplateContent("Test"));
    final var forged = new EntityReference().withId(UUID.randomUUID()).withType("aiApplication");
    final var patch =
        JsonUtils.valueToTree(
            List.of(Map.of("op", "add", "path", "/usedByAgents", "value", List.of(forged))));
    assertEquals(
        400,
        assertThrows(
                OpenMetadataException.class,
                () -> client.promptTemplates().patch(prompt.getId(), patch))
            .getStatusCode());
    assertEquals(
        400,
        assertThrows(
                OpenMetadataException.class,
                () ->
                    client
                        .getHttpClient()
                        .execute(
                            HttpMethod.POST,
                            "/v1/promptTemplates",
                            Map.of(
                                "name", ns.prefix("forgedConsumer"),
                                "templateContent", "Test",
                                "usedByAgents", List.of(forged)),
                            PromptTemplate.class))
            .getStatusCode());
    final var invalid =
        new CreateAIApplication()
            .withName(ns.prefix("invalidPrompt"))
            .withApplicationType(ApplicationType.Agent)
            .withPromptTemplates(List.of(forged.withType("promptTemplate")));
    assertEquals(
        400,
        assertThrows(OpenMetadataException.class, () -> client.aiApplications().create(invalid))
            .getStatusCode());
    invalid.setPromptTemplates(List.of(prompt.getEntityReference().withType("mcpServer")));
    assertEquals(
        400,
        assertThrows(OpenMetadataException.class, () -> client.aiApplications().create(invalid))
            .getStatusCode());
  }

  private static List<UUID> ids(final List<EntityReference> references) {
    return references == null
        ? List.of()
        : references.stream().map(EntityReference::getId).toList();
  }

  private static void createMcpService(final String serviceName) {
    SdkClients.adminClient()
        .getHttpClient()
        .execute(
            HttpMethod.PUT,
            "/v1/services/mcpServices",
            new CreateMcpService()
                .withName(serviceName)
                .withServiceType(CreateMcpService.McpServiceType.Mcp),
            McpService.class);
  }

  private static McpServer createMcpServer(final TestNamespace ns, final String serviceName) {
    return SdkClients.adminClient()
        .mcpServers()
        .create(
            new CreateMcpServer()
                .withName(ns.prefix("claimsTools"))
                .withService(serviceName)
                .withServerType(McpServerType.DataAccess));
  }

  private static CreateAIApplication referencedApplication(
      final TestNamespace ns, final LLMModel model, final McpServer mcpServer) {
    final ModelConfiguration primaryConfiguration =
        new ModelConfiguration()
            .withModel(model.getEntityReference())
            .withPurpose(ModelPurpose.Primary);
    return new CreateAIApplication()
        .withName(ns.prefix("claimsCopilot"))
        .withApplicationType(ApplicationType.Copilot)
        .withModelConfigurations(List.of(primaryConfiguration))
        .withPrimaryModel(model.getFullyQualifiedName())
        .withMcpServers(List.of(mcpServer.getEntityReference()));
  }

  @Test
  void test_createAIApplicationWithDisplayName(TestNamespace ns) {
    AIApplication app =
        AIApplications.create()
            .name(ns.prefix("displayNameApp"))
            .withApplicationType(ApplicationType.Agent)
            .withDisplayName("My Display Name")
            .withDescription("App with display name")
            .now();

    assertNotNull(app);
    assertEquals("My Display Name", app.getDisplayName());
  }

  @Test
  void test_getAIApplicationById(TestNamespace ns) {
    AIApplication created =
        AIApplications.create()
            .name(ns.prefix("getByIdApp"))
            .withApplicationType(ApplicationType.Copilot)
            .withDescription("App for get by id test")
            .execute();

    AIApplication fetched = AIApplications.get(created.getId().toString());

    assertNotNull(fetched);
    assertEquals(created.getId(), fetched.getId());
    assertEquals(created.getName(), fetched.getName());
  }

  @Test
  void test_getAIApplicationByName(TestNamespace ns) {
    AIApplication created =
        AIApplications.create()
            .name(ns.prefix("getByNameApp"))
            .withApplicationType(ApplicationType.Assistant)
            .withDescription("App for get by name test")
            .execute();

    AIApplication fetched = AIApplications.getByName(created.getFullyQualifiedName());

    assertNotNull(fetched);
    assertEquals(created.getId(), fetched.getId());
    assertEquals(created.getFullyQualifiedName(), fetched.getFullyQualifiedName());
  }

  @Test
  void test_findAIApplication(TestNamespace ns) {
    AIApplication created =
        AIApplications.create()
            .name(ns.prefix("findApp"))
            .withApplicationType(ApplicationType.RAG)
            .withDescription("App for find test")
            .execute();

    AIApplication fetched = AIApplications.find(created.getId()).fetch().get();

    assertNotNull(fetched);
    assertEquals(created.getId(), fetched.getId());
  }

  @Test
  void test_findAIApplicationByName(TestNamespace ns) {
    AIApplication created =
        AIApplications.create()
            .name(ns.prefix("findByNameApp"))
            .withApplicationType(ApplicationType.CodeGenerator)
            .withDescription("App for find by name test")
            .execute();

    AIApplication fetched = AIApplications.findByName(created.getFullyQualifiedName()).get();

    assertNotNull(fetched);
    assertEquals(created.getFullyQualifiedName(), fetched.getFullyQualifiedName());
  }

  @Test
  void test_listAIApplications(TestNamespace ns) {
    AIApplications.create()
        .name(ns.prefix("listApp1"))
        .withApplicationType(ApplicationType.DataAnalyst)
        .withDescription("First app for list test")
        .execute();

    AIApplications.create()
        .name(ns.prefix("listApp2"))
        .withApplicationType(ApplicationType.DataAnalyst)
        .withDescription("Second app for list test")
        .execute();

    AIApplications.create()
        .name(ns.prefix("listApp3"))
        .withApplicationType(ApplicationType.DataAnalyst)
        .withDescription("Third app for list test")
        .execute();

    List<AIApplications.FluentAIApplication> apps = AIApplications.list().limit(100).fetch();

    assertNotNull(apps);
    assertTrue(apps.size() >= 3);
  }

  @Test
  void test_listAIApplicationsWithLimit(TestNamespace ns) {
    AIApplications.create()
        .name(ns.prefix("limitApp1"))
        .withApplicationType(ApplicationType.AutomationBot)
        .withDescription("App 1 for limit test")
        .execute();

    AIApplications.create()
        .name(ns.prefix("limitApp2"))
        .withApplicationType(ApplicationType.AutomationBot)
        .withDescription("App 2 for limit test")
        .execute();

    List<AIApplications.FluentAIApplication> apps = AIApplications.list().limit(1).fetch();

    assertNotNull(apps);
    assertTrue(apps.size() >= 1);
  }

  @Test
  void test_updateAIApplicationDescription(TestNamespace ns) {
    AIApplication created =
        AIApplications.create()
            .name(ns.prefix("updateDescApp"))
            .withApplicationType(ApplicationType.MultiAgent)
            .withDescription("Initial description")
            .execute();

    AIApplication updated =
        AIApplications.find(created.getId())
            .fetch()
            .withDescription("Updated description")
            .save()
            .get();

    assertEquals("Updated description", updated.getDescription());
  }

  @Test
  void test_updateAIApplicationDisplayName(TestNamespace ns) {
    AIApplication created =
        AIApplications.create()
            .name(ns.prefix("updateDisplayApp"))
            .withApplicationType(ApplicationType.Custom)
            .withDisplayName("Initial Display")
            .withDescription("App for display name update")
            .execute();

    AIApplication updated =
        AIApplications.find(created.getId())
            .fetch()
            .withDisplayName("Updated Display")
            .save()
            .get();

    assertEquals("Updated Display", updated.getDisplayName());
  }

  @Test
  void test_deleteAIApplication(TestNamespace ns) {
    AIApplication created =
        AIApplications.create()
            .name(ns.prefix("deleteApp"))
            .withApplicationType(ApplicationType.Chatbot)
            .withDescription("App to delete")
            .execute();

    AIApplications.find(created.getId()).delete().confirm();

    assertThrows(
        Exception.class,
        () -> AIApplications.get(created.getId().toString()),
        "Deleted AI application should not be retrievable");
  }

  @Test
  void test_deleteAIApplicationPermanently(TestNamespace ns) {
    AIApplication created =
        AIApplications.create()
            .name(ns.prefix("hardDeleteApp"))
            .withApplicationType(ApplicationType.Agent)
            .withDescription("App to hard delete")
            .execute();

    AIApplications.find(created.getId()).delete().permanently().confirm();

    assertThrows(
        Exception.class,
        () -> AIApplications.get(created.getId().toString()),
        "Hard deleted AI application should not be retrievable");
  }

  @Test
  void test_recursiveHardDeleteCascadesPastAgentExecutionChildren(TestNamespace ns)
      throws Exception {
    AIApplication app =
        AIApplications.create()
            .name(ns.prefix("agentExecCascadeApp"))
            .withApplicationType(ApplicationType.Chatbot)
            .withDescription("App for agent-execution cascade delete test")
            .execute();

    // Writes an AI_APPLICATION --CONTAINS--> agentExecution row. agentExecution is a time-series
    // entity (registered in ENTITY_TS_REPOSITORY_MAP, not ENTITY_REPOSITORY_MAP), so the bulk
    // hard-delete cascade used to throw EntityRepositoryNotFound the moment it walked CONTAINS
    // children of an AI Application.
    AgentExecution execution =
        new AgentExecution()
            .withAgent(app.getEntityReference())
            .withAgentId(app.getId())
            .withTimestamp(System.currentTimeMillis())
            .withStatus(ExecutionStatus.Success)
            .withInput("cascade-delete test")
            .withOutput("cascade-delete test");
    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.POST, "/v1/agentExecutions", execution, RequestOptions.builder().build());

    String appId = app.getId().toString();
    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.DELETE,
            "/v1/aiApplications/" + appId,
            null,
            RequestOptions.builder()
                .queryParam("recursive", "true")
                .queryParam("hardDelete", "true")
                .build());

    assertThrows(
        Exception.class,
        () -> AIApplications.get(appId),
        "AI Application should be deleted along with its agent-execution children");
  }

  @Test
  void test_findAIApplicationWithFields(TestNamespace ns) {
    AIApplication created =
        AIApplications.create()
            .name(ns.prefix("fieldsApp"))
            .withApplicationType(ApplicationType.Copilot)
            .withDescription("App for fields test")
            .execute();

    AIApplication fetched =
        AIApplications.find(created.getId()).includeOwners().includeTags().fetch().get();

    assertNotNull(fetched);
    assertEquals(created.getId(), fetched.getId());
  }

  @Test
  void test_findAIApplicationIncludeAll(TestNamespace ns) {
    AIApplication created =
        AIApplications.create()
            .name(ns.prefix("includeAllApp"))
            .withApplicationType(ApplicationType.Assistant)
            .withDescription("App for include all test")
            .execute();

    AIApplication fetched = AIApplications.find(created.getId()).includeAll().fetch().get();

    assertNotNull(fetched);
    assertEquals(created.getId(), fetched.getId());
  }

  @Test
  void test_listAIApplicationsForEach(TestNamespace ns) {
    AIApplications.create()
        .name(ns.prefix("forEachApp1"))
        .withApplicationType(ApplicationType.RAG)
        .withDescription("App 1 for forEach test")
        .execute();

    AIApplications.create()
        .name(ns.prefix("forEachApp2"))
        .withApplicationType(ApplicationType.RAG)
        .withDescription("App 2 for forEach test")
        .execute();

    final int[] count = {0};
    AIApplications.list()
        .limit(100)
        .forEach(
            app -> {
              assertNotNull(app);
              count[0]++;
            });

    assertTrue(count[0] >= 2);
  }

  @Test
  void test_updateAIApplicationMultipleFields(TestNamespace ns) {
    AIApplication created =
        AIApplications.create()
            .name(ns.prefix("multiUpdateApp"))
            .withApplicationType(ApplicationType.CodeGenerator)
            .withDescription("Initial description")
            .withDisplayName("Initial Display")
            .execute();

    AIApplication updated =
        AIApplications.find(created.getId())
            .fetch()
            .withDescription("Updated description")
            .withDisplayName("Updated Display")
            .save()
            .get();

    assertEquals("Updated description", updated.getDescription());
    assertEquals("Updated Display", updated.getDisplayName());
    assertTrue(updated.getVersion() > created.getVersion());
  }

  @Test
  void test_AIApplicationVersioning(TestNamespace ns) {
    AIApplication created =
        AIApplications.create()
            .name(ns.prefix("versionApp"))
            .withApplicationType(ApplicationType.DataAnalyst)
            .withDescription("Initial version")
            .execute();

    assertEquals(0.1, created.getVersion(), 0.001);

    AIApplication updated =
        AIApplications.find(created.getId())
            .fetch()
            .withDescription("Updated version")
            .save()
            .get();

    assertEquals(0.2, updated.getVersion(), 0.001);
  }
}
