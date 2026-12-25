package org.openmetadata.it.tests;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.micrometer.core.instrument.Metrics;
import java.io.IOException;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.flowable.bpmn.model.FieldExtension;
import org.flowable.bpmn.model.ServiceTask;
import org.flowable.engine.RepositoryService;
import org.flowable.engine.repository.ProcessDefinition;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.function.Executable;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.GlossaryTermTestFactory;
import org.openmetadata.it.factories.GlossaryTestFactory;
import org.openmetadata.it.factories.TableTestFactory;
import org.openmetadata.it.util.NoOutsideCallsUnderLock;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestLane;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.governance.CreateWorkflowDefinition;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.governance.workflows.WorkflowInstance;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;
import org.openmetadata.service.fernet.Fernet;
import org.openmetadata.service.governance.workflows.SinkEntityTypeRule;
import org.openmetadata.service.governance.workflows.Workflow;
import org.openmetadata.service.governance.workflows.WorkflowHandler;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.SinkTask;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.sink.SinkContext;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.sink.SinkProvider;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.sink.SinkProviderRegistry;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.sink.SinkResult;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.secrets.masker.PasswordEntityMasker;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.jdbi.JdbiUtils;

/**
 * Sink tasks of governance workflows: how a sink's secrets are stored, masked and guarded, which
 * entity types a Git sink takes, and how a run ends when its sink writes, fails or throws.
 *
 * <p>Runs alone because the tests register sink providers in the server's {@link
 * SinkProviderRegistry}, a singleton keyed by sink type: a Git provider before each test, and a
 * capturing, blocking, failing or throwing provider under the {@code webhook} type for the length
 * of a sink test. While one is registered it decides how every workflow with that sink type is
 * validated, deployed and run, whoever created the workflow, and a second registration of the same
 * type would replace it. The registry has no per-test scope.
 */
@Tag(TestLane.SERIAL)
@ExtendWith({TestNamespaceExtension.class, NoOutsideCallsUnderLock.class})
public class WorkflowSinkTaskIT extends BaseWorkflowDefinitionIT {

  /** OSS has no Git provider; advertise its capability without constructing a destination client. */
  @BeforeEach
  void registerGitProvider() {
    SinkProviderRegistry.getInstance()
        .register(
            "git",
            new SinkProviderRegistry.SinkProviderFactory() {
              @Override
              public Set<String> excludedEntityTypes() {
                return Set.of(Entity.QUERY);
              }

              @Override
              public SinkProvider create(Object config) {
                throw new UnsupportedOperationException(
                    "These tests never execute the Git provider");
              }
            });
  }

  /**
   * Deletes the test's workflows while the Git provider they were created with is still
   * registered, then unregisters it.
   */
  @AfterEach
  void unregisterGitProvider() {
    cleanupCreatedWorkflows();
    SinkProviderRegistry.getInstance().unregister("git");
  }

  @Test
  void test_sinkTaskCredentialsAreMaskedInResponses(TestNamespace ns) throws Exception {
    assertTrue(
        Fernet.getInstance().isKeyDefined(), "the test server must encrypt sink secrets at rest");
    OpenMetadataClient client = SdkClients.adminClient();
    String workflowName = ns.prefix("gitSinkMasking");
    String rawToken = "ghp_itRawToken_%s".formatted(UUID.randomUUID());
    String rotatedToken = "ghp_itRotatedToken_%s".formatted(UUID.randomUUID());
    String privateKey = "itRawPrivateKey_%s".formatted(UUID.randomUUID());
    String passphrase = "itRawPassphrase_%s".formatted(UUID.randomUUID());
    String mask = PasswordEntityMasker.PASSWORD_MASK;
    List<String> plaintexts = List.of(rawToken, rotatedToken, privateKey, passphrase);
    long createdFrom = System.currentTimeMillis();

    String createResponse =
        executeWorkflowRequest(
            client,
            HttpMethod.POST,
            BASE_PATH,
            buildGitSinkWorkflowRequest(workflowName, rawToken, privateKey, passphrase));
    JsonNode created = MAPPER.readTree(createResponse);
    trackWorkflowFromJson(created);
    String workflowId = created.get("id").asText();
    assertEquals(mask, gitSinkToken(created));
    assertNoSecretOrCiphertext(createResponse, plaintexts);
    JsonNode storedOnCreate =
        assertSinkSecretsStoredEncrypted(workflowId, rawToken, privateKey, passphrase, plaintexts);

    List<String> readResponses =
        List.of(
            executeWorkflowRequest(client, HttpMethod.GET, BASE_PATH + "/" + workflowId, null),
            executeWorkflowRequest(
                client, HttpMethod.GET, BASE_PATH + "/name/" + workflowName, null),
            client
                .getHttpClient()
                .executeForString(
                    HttpMethod.GET,
                    BASE_PATH,
                    null,
                    RequestOptions.builder().queryParam("limit", "1000").build()));
    readResponses.forEach(response -> assertNoSecretOrCiphertext(response, plaintexts));

    Map<String, Object> maskedUpdate = buildGitSinkWorkflowRequest(workflowName, mask, mask, mask);
    maskedUpdate.put("description", "Masked token sent back");
    String maskedUpdateResponse =
        executeWorkflowRequest(client, HttpMethod.PUT, BASE_PATH, maskedUpdate);
    assertNoSecretOrCiphertext(maskedUpdateResponse, plaintexts);
    assertEquals(
        storedOnCreate,
        assertSinkSecretsStoredEncrypted(workflowId, rawToken, privateKey, passphrase, plaintexts),
        "sending the mask back keeps the stored ciphertext");
    assertDeployedTokenEncrypted(workflowName, rawToken, plaintexts);

    String rotateResponse =
        executeWorkflowRequest(
            client,
            HttpMethod.PUT,
            BASE_PATH,
            buildGitSinkWorkflowRequest(workflowName, rotatedToken, mask, mask));
    assertNoSecretOrCiphertext(rotateResponse, plaintexts);
    assertSinkSecretsStoredEncrypted(workflowId, rotatedToken, privateKey, passphrase, plaintexts);
    assertDeployedTokenEncrypted(workflowName, rotatedToken, plaintexts);

    String versions =
        executeWorkflowRequest(
            client, HttpMethod.GET, BASE_PATH + "/" + workflowId + "/versions", null);
    assertNoSecretOrCiphertext(versions, plaintexts);
    String rotatedVersion = MAPPER.readTree(rotateResponse).get("version").asText();
    List.of(
            executeWorkflowRequest(
                client,
                HttpMethod.GET,
                "%s/%s/versions/%s".formatted(BASE_PATH, workflowId, created.get("version")),
                null),
            executeWorkflowRequest(
                client,
                HttpMethod.GET,
                "%s/%s/versions/%s".formatted(BASE_PATH, workflowId, rotatedVersion),
                null),
            aiContextJson(client, "%s/%s/context".formatted(BASE_PATH, workflowId)),
            aiContextJson(client, "%s/name/%s/context".formatted(BASE_PATH, workflowName)))
        .forEach(response -> assertNoSecretOrCiphertext(response, plaintexts));
    assertHistoryMasked(client, workflowId, createdFrom, plaintexts);
    List<String> storedVersions = storedVersionJson(workflowId);
    assertFalse(storedVersions.isEmpty(), "the updates must have stored version snapshots");
    storedVersions.forEach(version -> assertNoSecret(version, plaintexts));
  }

  /**
   * A copy or move patch reads the value at its {@code from} location, which the authorization of
   * its target path does not cover: copying a sink secret into the description needs EditAll, not
   * EditDescription.
   */
  @Test
  void test_sinkSecretCopyOrMovePatchNeedsEditAll(TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    OpenMetadataClient nonAdmin = user3().client();
    String workflowName = ns.prefix("gitSinkPatchFrom");
    String token = "ghp_itPatchFromToken_%s".formatted(UUID.randomUUID());
    JsonNode created =
        MAPPER.readTree(
            executeWorkflowRequest(
                admin,
                HttpMethod.POST,
                BASE_PATH,
                buildGitSinkWorkflowRequest(workflowName, token, "itKey", "itPassphrase")));
    trackWorkflowFromJson(created);
    String workflowPath = "%s/%s".formatted(BASE_PATH, created.get("id").asText());
    String tokenPath =
        "/nodes/%d/config/sinkConfig/credentials/token".formatted(gitSinkIndex(created));

    String described =
        executeWorkflowRequest(
            nonAdmin,
            HttpMethod.PATCH,
            workflowPath,
            MAPPER.readTree(
                """
                [{"op": "replace", "path": "/description", "value": "edited by a non-admin user"}]
                """));
    assertEquals(
        "edited by a non-admin user", MAPPER.readTree(described).get("description").asText());

    for (String operation : List.of("copy", "move")) {
      JsonNode patch =
          MAPPER.readTree(
              """
              [{"op": "%s", "from": "%s", "path": "/description"}]
              """
                  .formatted(operation, tokenPath));
      OpenMetadataException forbidden =
          assertThrows(
              OpenMetadataException.class,
              () -> executeWorkflowRequest(nonAdmin, HttpMethod.PATCH, workflowPath, patch));
      assertEquals(403, forbidden.getStatusCode(), operation);
    }

    String stored = storedDefinitionJson(created.get("id").asText());
    assertDecryptsTo(
        token,
        gitSinkNode(JsonUtils.readTree(stored))
            .at("/config/sinkConfig/credentials/token")
            .asText());
    assertFalse(stored.contains(token), "plaintext secret");
  }

  /**
   * Fernet ciphertext is randomized, so encrypting a re-sent secret again would change the stored
   * definition on every PUT. A PUT carrying the secrets the definition already holds, as an SDK or
   * IaC client sends them, keeps the stored ciphertext: no new version, no redeploy.
   */
  @Test
  void test_sinkSecretSentAgainInPlaintextChangesNothing(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    String workflowName = ns.prefix("gitSinkSameSecret");
    Map<String, Object> request =
        buildGitSinkWorkflowRequest(
            workflowName,
            "ghp_itSameToken_%s".formatted(UUID.randomUUID()),
            "itSameKey_%s".formatted(UUID.randomUUID()),
            "itSamePassphrase_%s".formatted(UUID.randomUUID()));
    JsonNode created =
        MAPPER.readTree(executeWorkflowRequest(client, HttpMethod.PUT, BASE_PATH, request));
    trackWorkflowFromJson(created);
    String workflowId = created.get("id").asText();
    JsonNode storedSinkConfig = storedGitSinkConfig(workflowId);
    String deployedProcessDefinition = latestProcessDefinitionId(workflowName);

    for (int attempt = 1; attempt <= 2; attempt++) {
      JsonNode sentAgain =
          MAPPER.readTree(executeWorkflowRequest(client, HttpMethod.PUT, BASE_PATH, request));

      assertEquals(
          created.get("version"), sentAgain.get("version"), "attempt %d".formatted(attempt));
      assertEquals(storedSinkConfig, storedGitSinkConfig(workflowId));
      assertEquals(deployedProcessDefinition, latestProcessDefinitionId(workflowName));
    }
  }

  /**
   * Only the server encrypts sink secrets. A request may carry ciphertext only where it is the value
   * already stored for that node and field, as a definition read back unmasked from storage does;
   * ciphertext taken from another workflow, or sent on create, is rejected.
   */
  @Test
  void test_sinkSecretCiphertextFromARequestIsRejectedUnlessStored(TestNamespace ns)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    String sourceName = ns.prefix("gitSinkCiphertextSource");
    String targetName = ns.prefix("gitSinkCiphertextTarget");
    String targetToken = "ghp_itTargetToken_%s".formatted(UUID.randomUUID());
    String mask = PasswordEntityMasker.PASSWORD_MASK;
    JsonNode source =
        MAPPER.readTree(
            executeWorkflowRequest(
                client,
                HttpMethod.POST,
                BASE_PATH,
                buildGitSinkWorkflowRequest(
                    sourceName,
                    "ghp_itSourceToken_%s".formatted(UUID.randomUUID()),
                    "itKey",
                    "itPassphrase")));
    trackWorkflowFromJson(source);
    JsonNode target =
        MAPPER.readTree(
            executeWorkflowRequest(
                client,
                HttpMethod.POST,
                BASE_PATH,
                buildGitSinkWorkflowRequest(targetName, targetToken, "itKey", "itPassphrase")));
    trackWorkflowFromJson(target);
    String sourceCiphertext = storedGitToken(source.get("id").asText());
    String targetCiphertext = storedGitToken(target.get("id").asText());

    assertEncryptedValueRejected(
        () ->
            executeWorkflowRequest(
                client,
                HttpMethod.PUT,
                BASE_PATH,
                buildGitSinkWorkflowRequest(targetName, sourceCiphertext, mask, mask)));
    assertEncryptedValueRejected(
        () ->
            executeWorkflowRequest(
                client,
                HttpMethod.POST,
                BASE_PATH,
                buildGitSinkWorkflowRequest(
                    ns.prefix("gitSinkCiphertextCreate"), sourceCiphertext, "itKey", "itPass")));
    assertEquals(targetCiphertext, storedGitToken(target.get("id").asText()));

    Map<String, Object> storedValueSentBack =
        buildGitSinkWorkflowRequest(targetName, targetCiphertext, mask, mask);
    storedValueSentBack.put("description", "Stored ciphertext sent back");
    executeWorkflowRequest(client, HttpMethod.PUT, BASE_PATH, storedValueSentBack);
    assertDecryptsTo(targetToken, storedGitToken(target.get("id").asText()));
  }

  /**
   * A stored secret that is still plaintext, as one stored without a Fernet key is, can be a short
   * word that also names the user editing the definition. Only a copy or move patch can read a
   * stored secret into another field, so only such a patch is checked for one.
   */
  @Test
  void test_sinkSecretShortPlaintextDoesNotBlockUnrelatedEdits(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    JsonNode created =
        MAPPER.readTree(
            executeWorkflowRequest(
                client,
                HttpMethod.POST,
                BASE_PATH,
                buildGitSinkWorkflowRequest(
                    ns.prefix("gitSinkShortSecret"), "ghp_itShortSecret", "itKey", "itPass")));
    trackWorkflowFromJson(created);
    String workflowPath = "%s/%s".formatted(BASE_PATH, created.get("id").asText());
    storeGitTokenUnencrypted(created, created.get("updatedBy").asText());

    OpenMetadataException copied =
        assertThrows(
            OpenMetadataException.class,
            () ->
                executeWorkflowRequest(
                    client,
                    HttpMethod.PATCH,
                    workflowPath,
                    MAPPER.readTree(
                        """
                        [{"op": "copy", "from": "%s", "path": "/description"}]
                        """
                            .formatted(
                                "/nodes/%d/config/sinkConfig/credentials/token"
                                    .formatted(gitSinkIndex(created))))));
    assertEquals(400, copied.getStatusCode());
    assertTrue(
        copied.getMessage().contains("cannot be copied or moved out of its field"),
        copied.getMessage());
    assertTrue(copied.getMessage().contains("'/description'"), copied.getMessage());

    JsonNode described =
        MAPPER.readTree(
            executeWorkflowRequest(
                client,
                HttpMethod.PATCH,
                workflowPath,
                MAPPER.readTree(
                    """
                    [{"op": "replace", "path": "/description", "value": "edited again"}]
                    """)));
    assertEquals("edited again", described.get("description").asText());
  }

  /**
   * A trigger filter that cannot be parsed, as the legacy JSON-encoded empty string, fails open: the
   * workflow still fires. Such a filter admits every glossary term on the server, so this check
   * lives in this run-alone class and the workflow is deleted before the test ends.
   */
  @Test
  void test_EventTriggerFilterThatCannotBeParsedFailsOpen(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = GlossaryTestFactory.createSimple(ns);
    String workflowName = "failOpenFilter" + ns.uniqueShortId();
    String ownTermsOnly =
        JsonUtils.pojoToJson(
            Map.of(
                "!",
                Map.of(
                    "in",
                    List.of(
                        glossary.getFullyQualifiedName(), Map.of("var", "fullyQualifiedName")))));
    ObjectNode workflow =
        (ObjectNode)
            MAPPER.readTree(
                """
                {
                  "name": "%s",
                  "description": "Marks each glossary term it fires for",
                  "trigger": {
                    "type": "eventBasedEntity",
                    "config": {
                      "entityTypes": ["glossaryTerm"],
                      "events": ["Created"],
                      "exclude": ["reviewers"],
                      "filter": %s
                    },
                    "output": ["relatedEntity", "updatedBy"]
                  },
                  "nodes": [
                    {"type": "startEvent", "subType": "startEvent", "name": "start"},
                    {
                      "type": "automatedTask",
                      "subType": "setEntityAttributeTask",
                      "name": "MarkTriggered",
                      "config": {"fieldName": "displayName", "fieldValue": "[TRIGGERED]"},
                      "input": ["relatedEntity", "updatedBy"],
                      "inputNamespaceMap": {"relatedEntity": "global", "updatedBy": "global"},
                      "output": []
                    },
                    {"type": "endEvent", "subType": "endEvent", "name": "end"}
                  ],
                  "edges": [
                    {"from": "start", "to": "MarkTriggered"},
                    {"from": "MarkTriggered", "to": "end"}
                  ],
                  "config": {"storeStageStatus": false}
                }
                """
                    .formatted(
                        workflowName,
                        JsonUtils.pojoToJson(Map.of(Entity.GLOSSARY_TERM, ownTermsOnly))));
    JsonNode created =
        MAPPER.readTree(
            executeWorkflowRequest(
                client,
                HttpMethod.POST,
                BASE_PATH,
                MAPPER.treeToValue(workflow, CreateWorkflowDefinition.class)));
    trackWorkflowFromJson(created);
    try {
      waitForWorkflowDeployment(client, workflowName);
      executeWorkflowRequest(
          client,
          HttpMethod.PATCH,
          "%s/%s".formatted(BASE_PATH, created.get("id").asText()),
          MAPPER.readTree(
              """
              [{"op": "replace", "path": "/trigger/config/filter",
                "value": {"glossaryTerm": "\\"\\""}}]
              """));

      GlossaryTerm term = GlossaryTermTestFactory.createWithName(ns, glossary, "failOpenTerm");

      await("glossary term " + term.getName() + " marked by the fail-open workflow")
          .atMost(Duration.ofSeconds(60))
          .pollInterval(Duration.ofSeconds(1))
          .untilAsserted(
              () ->
                  assertTrue(
                      String.valueOf(client.glossaryTerms().get(term.getId()).getDisplayName())
                          .startsWith("[TRIGGERED]")));
    } finally {
      hardDeleteWorkflow(client, created.get("id").asText());
    }
  }

  /** Query entities are not synced to a Git sink: creating a Git-sink workflow over them fails. */
  @Test
  void test_gitSinkWorkflowTriggeredByQueriesIsRejected(TestNamespace ns) throws Exception {
    CreateWorkflowDefinition overQueries =
        MAPPER.readValue(
            GIT_SINK_WORKFLOW.formatted(ns.prefix("gitSinkQueries"), Entity.QUERY),
            CreateWorkflowDefinition.class);

    OpenMetadataException rejected =
        assertThrows(
            OpenMetadataException.class,
            () ->
                executeWorkflowRequest(
                    SdkClients.adminClient(), HttpMethod.POST, BASE_PATH, overQueries));

    assertEquals(400, rejected.getStatusCode());
    assertTrue(
        rejected.getMessage().contains(SinkEntityTypeRule.rejectionMessage(Set.of(Entity.QUERY))),
        rejected.getMessage());
  }

  /**
   * The Git-sink query rule applies to new definitions and to updates of the graph or trigger. A
   * stored definition that breaks it, as one saved before the rule existed does, still takes an
   * edit of anything else, and keeps being refused an edit of its nodes until it is fixed.
   */
  @Test
  void test_gitSinkStoredOverQueriesTakesEditsOutsideItsGraph(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    JsonNode created =
        MAPPER.readTree(
            executeWorkflowRequest(
                client,
                HttpMethod.POST,
                BASE_PATH,
                MAPPER.readValue(
                    GIT_SINK_WORKFLOW.formatted(ns.prefix("gitSinkStoredQueries"), Entity.TABLE),
                    CreateWorkflowDefinition.class)));
    trackWorkflowFromJson(created);
    String workflowPath = "%s/%s".formatted(BASE_PATH, created.get("id").asText());
    storeTriggerEntityTypes(created, Entity.QUERY);

    JsonNode described =
        MAPPER.readTree(
            executeWorkflowRequest(
                client,
                HttpMethod.PATCH,
                workflowPath,
                MAPPER.readTree(
                    """
                    [{"op": "replace", "path": "/description", "value": "still runs over queries"}]
                    """)));
    assertEquals("still runs over queries", described.get("description").asText());

    OpenMetadataException rejected =
        assertThrows(
            OpenMetadataException.class,
            () ->
                executeWorkflowRequest(
                    client,
                    HttpMethod.PATCH,
                    workflowPath,
                    MAPPER.readTree(
                        """
                        [{"op": "replace", "path": "/nodes/%d/displayName", "value": "Renamed"}]
                        """
                            .formatted(gitSinkIndex(created)))));
    assertEquals(400, rejected.getStatusCode());
    assertTrue(
        rejected.getMessage().contains(SinkEntityTypeRule.rejectionMessage(Set.of(Entity.QUERY))),
        rejected.getMessage());
  }

  private JsonNode storedGitSinkConfig(String workflowId) {
    return gitSinkNode(JsonUtils.readTree(storedDefinitionJson(workflowId)))
        .at("/config/sinkConfig");
  }

  /** Rewrites the stored Git token as plaintext, as a definition stored without a Fernet key. */
  private void storeGitTokenUnencrypted(JsonNode workflow, String token) {
    JsonNode stored = JsonUtils.readTree(storedDefinitionJson(workflow.get("id").asText()));
    // The credentials of a sink config are a JSON object.
    if (gitSinkNode(stored).at("/config/sinkConfig/credentials")
        instanceof ObjectNode credentials) {
      credentials.put("token", token);
    }
    storeDefinitionJson(workflow, stored);
  }

  /** Rewrites the stored trigger's entity types, bypassing the rules a write would apply. */
  private void storeTriggerEntityTypes(JsonNode workflow, String entityType) {
    JsonNode stored = JsonUtils.readTree(storedDefinitionJson(workflow.get("id").asText()));
    // The trigger config of a periodic batch workflow is a JSON object.
    if (stored.at("/trigger/config") instanceof ObjectNode triggerConfig) {
      triggerConfig.putArray("entityTypes").add(entityType);
    }
    storeDefinitionJson(workflow, stored);
  }

  /**
   * Writes a definition row directly. The tests run in-process with the server, and dropping the
   * cached entry makes the next request read the row as written.
   */
  private static void storeDefinitionJson(JsonNode workflow, JsonNode definition) {
    UUID id = UUID.fromString(workflow.get("id").asText());
    String fqn = workflow.get("fullyQualifiedName").asText();
    Entity.getCollectionDAO().workflowDefinitionDAO().update(id, fqn, definition.toString());
    EntityRepository.invalidateCacheForEntity(Entity.WORKFLOW_DEFINITION, id, fqn);
  }

  private static void assertEncryptedValueRejected(Executable request) {
    OpenMetadataException rejected = assertThrows(OpenMetadataException.class, request);
    assertEquals(400, rejected.getStatusCode());
    assertTrue(
        rejected.getMessage().contains("encrypted values cannot be supplied"),
        rejected.getMessage());
  }

  private String storedGitToken(String workflowId) {
    return gitSinkNode(JsonUtils.readTree(storedDefinitionJson(workflowId)))
        .at("/config/sinkConfig/credentials/token")
        .asText();
  }

  private static int gitSinkIndex(JsonNode workflow) {
    JsonNode nodes = workflow.get("nodes");
    return IntStream.range(0, nodes.size())
        .filter(i -> "gitSink".equals(nodes.get(i).path("name").asText()))
        .findFirst()
        .orElseThrow();
  }

  private static String aiContextJson(OpenMetadataClient client, String path) {
    return client
        .getHttpClient()
        .executeForString(
            HttpMethod.GET,
            path,
            null,
            RequestOptions.builder().queryParam("format", "json").build());
  }

  /**
   * Walks every page of the version history from {@code startTs} until now, asserting none holds a
   * sink secret and that the workflow's own versions are among them.
   */
  private static void assertHistoryMasked(
      OpenMetadataClient client, String workflowId, long startTs, List<String> plaintexts)
      throws Exception {
    String endTs = String.valueOf(System.currentTimeMillis());
    boolean workflowListed = false;
    String after = null;
    do {
      RequestOptions.Builder options =
          RequestOptions.builder()
              .queryParam("startTs", String.valueOf(startTs))
              .queryParam("endTs", endTs)
              .queryParam("limit", "500");
      if (after != null) {
        options.queryParam("after", after);
      }
      String page =
          client
              .getHttpClient()
              .executeForString(HttpMethod.GET, BASE_PATH + "/history", null, options.build());
      assertNoSecretOrCiphertext(page, plaintexts);
      JsonNode history = MAPPER.readTree(page);
      for (JsonNode version : history.path("data")) {
        workflowListed |= workflowId.equals(version.path("id").asText());
      }
      after = history.path("paging").path("after").textValue();
    } while (after != null);
    assertTrue(workflowListed, "the workflow's versions must be in the history window");
  }

  private static String workflowVersionPattern() {
    return "%s.%%".formatted(EntityUtil.getVersionExtensionPrefix(Entity.WORKFLOW_DEFINITION));
  }

  private String storedDefinitionJson(String workflowId) {
    return Entity.getJdbi()
        .withHandle(
            handle ->
                handle
                    .createQuery(STORED_WORKFLOW_DEFINITION_SQL)
                    .bind("id", workflowId)
                    .mapTo(String.class)
                    .one());
  }

  private static final String STORED_WORKFLOW_DEFINITION_SQL =
      "SELECT json FROM workflow_definition_entity WHERE id = :id";

  private static final String STORED_WORKFLOW_VERSIONS_SQL =
      "SELECT json FROM entity_extension WHERE id = :id AND extension LIKE :extensionPattern";

  /** Asserts the stored sink secrets are ciphertext of the given values and returns them. */
  private JsonNode assertSinkSecretsStoredEncrypted(
      String workflowId,
      String token,
      String privateKey,
      String passphrase,
      List<String> plaintexts) {
    String stored = storedDefinitionJson(workflowId);
    assertNoSecret(stored, plaintexts);
    JsonNode sinkConfig = gitSinkNode(JsonUtils.readTree(stored)).at("/config/sinkConfig");
    assertDecryptsTo(token, sinkConfig.at("/credentials/token").asText());
    assertDecryptsTo(privateKey, sinkConfig.at("/signingKey/privateKey").asText());
    assertDecryptsTo(passphrase, sinkConfig.at("/signingKey/passphrase").asText());
    return sinkConfig;
  }

  private List<String> storedVersionJson(String workflowId) {
    return Entity.getJdbi()
        .withHandle(
            handle ->
                handle
                    .createQuery(STORED_WORKFLOW_VERSIONS_SQL)
                    .bind("id", workflowId)
                    .bind("extensionPattern", workflowVersionPattern())
                    .mapTo(String.class)
                    .list());
  }

  private void assertDeployedTokenEncrypted(
      String workflowName, String token, List<String> plaintexts) {
    String deployed = deployedSinkConfig(workflowName);
    assertNoSecret(deployed, plaintexts);
    assertDecryptsTo(token, JsonUtils.readTree(deployed).at("/credentials/token").asText());
  }

  private static void assertDecryptsTo(String plaintext, String stored) {
    assertTrue(Fernet.isTokenized(stored), "a sink secret is stored as Fernet ciphertext");
    assertEquals(plaintext, Fernet.getInstance().decrypt(stored));
  }

  private static void assertNoSecret(String json, List<String> plaintexts) {
    plaintexts.forEach(plaintext -> assertFalse(json.contains(plaintext), "plaintext secret"));
  }

  private static void assertNoSecretOrCiphertext(String response, List<String> plaintexts) {
    assertNoSecret(response, plaintexts);
    assertFalse(response.contains(Fernet.FERNET_PREFIX), "ciphertext in a response");
  }

  /**
   * Terminates a periodic-batch instance while its batch sink is writing. The sink job is held by
   * this server's async executor, so the process is not deleted: terminate answers 202 with a stop
   * request, the sink stops before its next sub-batch, and the instance then ends on its own as
   * FAILURE with the termination reason and no Flowable runtime rows left.
   *
   * <p>OSS registers no sink provider, and {@code sinkType} is a closed enum, so the test registers
   * a provider that blocks inside its first sub-batch under the {@code webhook} type for the
   * duration of the test, through the same {@link SinkProviderRegistry} Collate registers its Git
   * sink with. It needs the server running in this JVM, as the other tests reading Flowable do.
   */
  @Test
  void test_terminatePeriodicBatchWorkflowInstanceWhileItsSinkJobIsExecuting() throws Exception {
    SinkProviderRegistry registry = SinkProviderRegistry.getInstance();
    assertFalse(
        registry.isRegistered(BLOCKING_SINK_TYPE),
        "the test replaces the %s sink provider and could not restore it"
            .formatted(BLOCKING_SINK_TYPE));
    BlockingSink sink = new BlockingSink();
    registry.register(BLOCKING_SINK_TYPE, config -> sink);
    try {
      terminateWhileSinkWrites(sink);
    } finally {
      sink.release();
      registry.unregister(BLOCKING_SINK_TYPE);
    }
  }

  private void terminateWhileSinkWrites(BlockingSink sink) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    var tags = createClassificationWithTags(client, "sinkTag", 3);
    String workflowName = periodicWorkflowName("tSink");
    createPeriodicTagWorkflow(
        client, workflowName, tags.getFirst().getClassification().getId(), BLOCKING_SINK_NODES);
    client.workflowDefinitions().trigger(workflowName);
    await("sink to start writing its first sub-batch")
        .atMost(Duration.ofMinutes(2))
        .pollInterval(Duration.ofMillis(500))
        .until(sink::isWriting);

    String workflowInstanceId = triggerRootInstance(workflowName).getBusinessKey();
    List<String> processInstanceIds = processInstanceIdsForBusinessKey(workflowInstanceId);
    HttpResponse<String> accepted = terminate(workflowInstanceId, "sink running");
    assertEquals(202, accepted.statusCode(), accepted.body());
    assertEquals(
        WorkflowInstance.WorkflowStatus.RUNNING.value(),
        MAPPER.readTree(accepted.body()).get("status").asText());
    sink.release();

    await("stopped instance to end as FAILURE with no runtime rows")
        .atMost(Duration.ofMinutes(2))
        .pollInterval(Duration.ofSeconds(1))
        .untilAsserted(
            () -> {
              JsonNode instance = workflowInstance(client, workflowName, workflowInstanceId);
              assertEquals(
                  WorkflowInstance.WorkflowStatus.FAILURE.value(),
                  instance.path("status").asText());
              assertTrue(
                  instance.path("exception").asText().endsWith("sink running"),
                  instance.toString());
              assertTrue(processInstanceIdsForBusinessKey(workflowInstanceId).isEmpty());
              processInstanceIds.forEach(this::assertNoRuntimeRowsRemain);
            });
    assertEquals(1, sink.subBatchesWritten(), "the sink stops before its next sub-batch");
  }

  /**
   * Engine jobs take their connections from the engine's pool, never from the pool API requests
   * use. Several periodic batches hold their sink job open at once; while they wait, the engine
   * pool lends at least one connection per job and the request pool stays below that. The class
   * runs in the serial lane, so no other test borrows from either pool meanwhile.
   */
  @Test
  void test_engineJobsHoldingTheirTransactionsLeaveTheRequestPoolFree() throws Exception {
    int jobs = 4;
    SinkProviderRegistry registry = SinkProviderRegistry.getInstance();
    assertFalse(
        registry.isRegistered(BLOCKING_SINK_TYPE),
        "the test replaces the %s sink provider and could not restore it"
            .formatted(BLOCKING_SINK_TYPE));
    BlockingSink sink = new BlockingSink(jobs);
    registry.register(BLOCKING_SINK_TYPE, config -> sink);
    try {
      OpenMetadataClient client = SdkClients.adminClient();
      List<String> workflowNames = new ArrayList<>();
      for (int i = 0; i < jobs; i++) {
        String workflowName = periodicWorkflowName("tPool");
        createPeriodicTagWorkflow(
            client,
            workflowName,
            createClassificationWithTags(client, "poolTag", 1)
                .getFirst()
                .getClassification()
                .getId(),
            BLOCKING_SINK_NODES);
        workflowNames.add(workflowName);
      }
      workflowNames.forEach(client.workflowDefinitions()::trigger);
      await("every sink job to be writing at once")
          .atMost(Duration.ofMinutes(2))
          .pollInterval(Duration.ofMillis(500))
          .until(sink::isWriting);

      assertTrue(
          activeConnections("flowable-runtime-pool") >= jobs,
          "each waiting job holds a connection of the engine pool");
      await("the request pool to lend fewer connections than there are waiting jobs")
          .during(Duration.ofSeconds(1))
          .atMost(Duration.ofSeconds(3))
          .pollInterval(Duration.ofMillis(200))
          .until(() -> activeConnections(JdbiUtils.REQUEST_POOL) < jobs);

      sink.release();
      await("every periodic batch to finish")
          .atMost(Duration.ofMinutes(2))
          .pollInterval(Duration.ofSeconds(1))
          .untilAsserted(
              () -> {
                for (String name : workflowNames) {
                  assertEquals(
                      WorkflowInstance.WorkflowStatus.FINISHED.value(),
                      onlyWorkflowInstance(client, name).path("status").asText());
                }
              });
    } finally {
      sink.release();
      registry.unregister(BLOCKING_SINK_TYPE);
    }
  }

  /** Connections the named pool of the server in this JVM has lent out right now. */
  private static double activeConnections(String pool) {
    return Metrics.globalRegistry
        .get("hikaricp.connections.active")
        .tag("pool", pool)
        .gauge()
        .value();
  }

  /**
   * A periodic batch whose condition matches only some tags of the batch. The workflow writes with
   * a batch sink, so its main process runs once for the whole batch: the condition has to evaluate
   * every tag of it, and the sink has to receive exactly the tags that matched, none of the others.
   * The test registers a capturing provider under the {@code webhook} type, as the termination test
   * does.
   */
  @Test
  void test_batchSinkReceivesOnlyTheEntitiesItsConditionMatches() throws Exception {
    SinkProviderRegistry registry = SinkProviderRegistry.getInstance();
    assertFalse(
        registry.isRegistered(BLOCKING_SINK_TYPE),
        "the test replaces the %s sink provider and could not restore it"
            .formatted(BLOCKING_SINK_TYPE));
    CapturingSink sink = new CapturingSink();
    registry.register(BLOCKING_SINK_TYPE, config -> sink);
    try {
      Set<String> goldTags = syncGoldTags("tCond");
      assertEquals(goldTags, Set.copyOf(sink.writtenFqns()));
      assertEquals(goldTags.size(), sink.writtenFqns().size(), "each tag is written once");
    } finally {
      registry.unregister(BLOCKING_SINK_TYPE);
    }
  }

  /**
   * A batch sink whose provider fails an entity writes it again after a timer, in a pass of its
   * own, and the run finishes once it is written.
   */
  @Test
  void test_batchSinkWritesTheEntitiesItFailedAgainAfterATimer() throws Exception {
    SinkProviderRegistry registry = SinkProviderRegistry.getInstance();
    assertFalse(
        registry.isRegistered(BLOCKING_SINK_TYPE),
        "the test replaces the %s sink provider and could not restore it"
            .formatted(BLOCKING_SINK_TYPE));
    FailsFirstWriteSink sink = new FailsFirstWriteSink();
    registry.register(BLOCKING_SINK_TYPE, config -> sink);
    try {
      Set<String> goldTags = syncGoldTags("tRetry");
      assertEquals(goldTags, Set.copyOf(sink.writtenFqns()));
      assertEquals(2 * goldTags.size(), sink.writtenFqns().size(), "each tag is written twice");
    } finally {
      registry.unregister(BLOCKING_SINK_TYPE);
    }
  }

  /** Runs a periodic batch over five tags whose sink takes the two gold ones; returns those. */
  private Set<String> syncGoldTags(String workflowSuffix) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    var tags =
        createClassificationWithTags(
            client, "batchTag", List.of("silver", "gold", "bronze", "gold", "silver"));
    String workflowName = periodicWorkflowName(workflowSuffix);
    createPeriodicTagWorkflow(
        client, workflowName, tags.getFirst().getClassification().getId(), GOLD_TAGS_TO_SINK_NODES);
    client.workflowDefinitions().trigger(workflowName);

    await("periodic batch to finish")
        .atMost(Duration.ofMinutes(2))
        .pollInterval(Duration.ofSeconds(1))
        .untilAsserted(
            () ->
                assertEquals(
                    WorkflowInstance.WorkflowStatus.FINISHED.value(),
                    onlyWorkflowInstance(client, workflowName).path("status").asText()));

    Set<String> goldTags =
        tags.stream()
            .filter(tag -> "gold".equals(tag.getDescription()))
            .map(EntityInterface::getFullyQualifiedName)
            .collect(Collectors.toSet());
    assertEquals(2, goldTags.size());
    return goldTags;
  }

  /**
   * A batch sink that reports failure, in a workflow with no failure branch, ends the
   * periodic-batch instance as FAILURE. The workflow stores no stage status and the main workflow
   * runs as a multi-instance call activity of the trigger, so the sink's failure reaches the
   * instance only through that call activity's output mapping.
   */
  @Test
  void test_sinkFailureEndsThePeriodicBatchInstanceAsFailure() throws Exception {
    withSink(
        new FailingSink(),
        sink -> {
          OpenMetadataClient client = SdkClients.adminClient();
          var tags = createClassificationWithTags(client, "failTag", 3);
          String workflowName = periodicWorkflowName("tFail");
          createPeriodicWorkflow(
              client,
              workflowName,
              new BatchScope(
                  Entity.TAG, "classification.id", tags.getFirst().getClassification().getId()),
              BLOCKING_SINK_NODES);
          client.workflowDefinitions().trigger(workflowName);

          JsonNode instance = awaitOnlyInstanceEnded(client, workflowName);
          assertEquals(
              WorkflowInstance.WorkflowStatus.FAILURE.value(),
              instance.path("status").asText(),
              instance.toString());
          assertEquals(fullyQualifiedNames(tags), Set.copyOf(sink.attemptedFqns()));
        });
  }

  /**
   * A sink that reports failure, in an event-based workflow with no failure branch, ends the
   * instance the entity's update started as FAILURE. The workflow stores no stage status, so the
   * failure reaches the instance only through the trigger's call-activity output mapping. It is
   * deleted before its sink
   * provider is unregistered, so it never runs without one.
   */
  @Test
  void test_sinkFailureEndsTheEventBasedInstanceAsFailure() throws Exception {
    withSink(
        new FailingSink(),
        sink -> {
          OpenMetadataClient client = SdkClients.adminClient();
          var tag = createClassificationWithTags(client, "evtFailTag", 1).getFirst();

          JsonNode instance =
              endedInstanceOfRunOnTagUpdate(
                  client, tag, periodicWorkflowName("tEvtFail"), EVENT_SINK_NODES);

          assertEquals(
              WorkflowInstance.WorkflowStatus.FAILURE.value(),
              instance.path("status").asText(),
              instance.toString());
          assertEquals(List.of(tag.getFullyQualifiedName()), sink.attemptedFqns());
        });
  }

  /**
   * A branch that throws ends its run at the Error end event, which ends the run's other branches:
   * the branch already waiting at the join no longer keeps the process, and the instance, RUNNING
   * forever. The thrown exception reaches the trigger through its call activity.
   */
  @Test
  void test_sinkExceptionInOneForkBranchEndsTheEventBasedInstance() throws Exception {
    withSink(
        new ThrowingSink(),
        sink -> {
          OpenMetadataClient client = SdkClients.adminClient();
          var tag = createClassificationWithTags(client, "evtForkTag", 1).getFirst();

          JsonNode instance =
              endedInstanceOfRunOnTagUpdate(
                  client, tag, periodicWorkflowName("tEvtFork"), FORKED_SINK_NODES);

          assertEquals(
              WorkflowInstance.WorkflowStatus.EXCEPTION.value(),
              instance.path("status").asText(),
              instance.toString());
          assertEquals(List.of(tag.getFullyQualifiedName()), sink.attemptedFqns());
        });
  }

  /**
   * In a periodic batch the main workflow runs once per entity, as a multi-instance call activity.
   * A branch that throws ends only its own entity's run, so the sink is still reached for every
   * entity of the batch and the instance ends as FAILURE.
   */
  @Test
  void test_sinkExceptionInOneForkBranchEndsThePeriodicBatchInstance() throws Exception {
    withSink(
        new ThrowingSink(),
        sink -> {
          OpenMetadataClient client = SdkClients.adminClient();
          var tags = createClassificationWithTags(client, "forkTag", 3);
          String workflowName = periodicWorkflowName("tFork");
          createPeriodicWorkflow(
              client,
              workflowName,
              new BatchScope(
                  Entity.TAG, "classification.id", tags.getFirst().getClassification().getId()),
              FORKED_SINK_NODES);
          client.workflowDefinitions().trigger(workflowName);

          JsonNode instance =
              awaitRunGone(client, workflowName, awaitOnlyInstanceEnded(client, workflowName));
          // A periodic-batch trigger reads the sink's persisted failure flag, not the exception.
          assertEquals(
              WorkflowInstance.WorkflowStatus.FAILURE.value(),
              instance.path("status").asText(),
              instance.toString());
          assertEquals(fullyQualifiedNames(tags), Set.copyOf(sink.attemptedFqns()));
        });
  }

  /**
   * Waits until Flowable holds no process of {@code instance}, and returns the instance as stored
   * then. A failed job attempt records a status while Flowable retries the job, so the stored
   * status alone does not show that the run has stopped.
   */
  private JsonNode awaitRunGone(OpenMetadataClient client, String workflowName, JsonNode instance)
      throws IOException {
    String instanceId = instance.path("id").asText();
    await("the processes of instance %s to end".formatted(instanceId))
        .atMost(Duration.ofMinutes(3))
        .pollInterval(Duration.ofSeconds(1))
        .until(
            () ->
                WorkflowHandler.getInstance()
                        .getRuntimeService()
                        .createProcessInstanceQuery()
                        .processInstanceBusinessKey(instanceId)
                        .count()
                    == 0);
    return workflowInstances(client, workflowName).get(0);
  }

  /**
   * Creates an event-based workflow that only {@code tag} starts, updates the tag and returns the
   * instance the update started once it has ended. The workflow is deleted before the caller's
   * sink provider is unregistered, so it never runs without one.
   */
  private JsonNode endedInstanceOfRunOnTagUpdate(
      OpenMetadataClient client, EntityInterface<?> tag, String workflowName, String nodesAndEdges)
      throws Exception {
    JsonNode created = createEventWorkflow(client, tag, workflowName, nodesAndEdges);
    try {
      describe(client, tag, "updated to start the workflow");
      return awaitRunGone(
          client,
          workflowName,
          awaitInstanceEndedFor(client, workflowName, tag.getFullyQualifiedName()));
    } finally {
      hardDeleteWorkflow(client, created.get("id").asText());
    }
  }

  private JsonNode createEventWorkflow(
      OpenMetadataClient client, EntityInterface<?> tag, String workflowName, String nodesAndEdges)
      throws Exception {
    JsonNode created =
        MAPPER.readTree(
            executeWorkflowRequest(
                client,
                HttpMethod.POST,
                BASE_PATH,
                MAPPER.readValue(
                    EVENT_TAG_WORKFLOW.formatted(
                        workflowName, filterAdmittingOnly(tag), nodesAndEdges),
                    CreateWorkflowDefinition.class)));
    trackWorkflowFromJson(created);
    waitForWorkflowDeployment(client, workflowName);
    return created;
  }

  private static void describe(
      OpenMetadataClient client, EntityInterface<?> tag, String description) throws Exception {
    client
        .tags()
        .patch(
            tag.getId(),
            MAPPER.readTree(
                "[{\"op\":\"replace\",\"path\":\"/description\",\"value\":\"%s\"}]"
                    .formatted(description)));
  }

  /**
   * A sink that is still writing holds no lock on its entity or on the run's rows: an edit and a
   * hard delete of the entity go through while it waits for its destination.
   */
  @Test
  void test_anEntityIsEditedAndDeletedWhileItsSinkIsWriting() throws Exception {
    withSink(
        new BlockingSink(),
        sink -> {
          OpenMetadataClient client = SdkClients.adminClient();
          EntityInterface<?> tag = createClassificationWithTags(client, "busyTag", 1).getFirst();
          JsonNode workflow =
              createEventWorkflow(client, tag, periodicWorkflowName("tBusy"), EVENT_SINK_NODES);
          try {
            describe(client, tag, "starts the workflow");
            await("the sink to start writing")
                .atMost(Duration.ofMinutes(2))
                .pollInterval(Duration.ofMillis(500))
                .until(sink::isWriting);

            describe(client, tag, "edited while the sink writes");
            executeWorkflowRequest(
                client,
                HttpMethod.DELETE,
                "/v1/tags/%s?hardDelete=true&recursive=true".formatted(tag.getId()),
                null);

            assertEquals(0, sink.subBatchesWritten(), "the sink is still in its one write");
          } finally {
            sink.release();
            hardDeleteWorkflow(client, workflow.get("id").asText());
          }
        });
  }

  /**
   * A batch action after a sink runs in a job of the main workflow, whose run names the batch's
   * first entity. The threads that write the batch lock each entity, so the job must not hold one.
   */
  @Test
  void test_aBatchActionAfterASinkUpdatesEveryEntityOfTheBatch(TestNamespace ns) throws Exception {
    withSink(
        new CapturingSink(),
        sink -> {
          OpenMetadataClient client = SdkClients.adminClient();
          List<Table> tables = indexedTables(client, ns, "afterSink");
          JsonNode instance =
              endedInstanceOfBatch(client, tables, "tAfterSink", SINK_THEN_SET_DESCRIPTION_NODES);

          assertEquals(
              WorkflowInstance.WorkflowStatus.FINISHED.value(),
              instance.path("status").asText(),
              instance.toString());
          for (Table table : tables) {
            assertEquals(
                BATCH_DESCRIPTION,
                client.tables().get(table.getId().toString()).getDescription(),
                table.getName());
          }
        });
  }

  /** A batch action that fails on every entity ends the run at once: the sink after it never runs. */
  @Test
  void test_aBatchActionThatFailsOnEveryEntityEndsTheRun(TestNamespace ns) throws Exception {
    withSink(
        new CapturingSink(),
        sink -> {
          OpenMetadataClient client = SdkClients.adminClient();
          List<Table> tables = indexedTables(client, ns, "allFail");
          JsonNode instance =
              endedInstanceOfBatch(client, tables, "tAllFail", FAILING_ACTION_THEN_SINK_NODES);

          assertEquals(
              WorkflowInstance.WorkflowStatus.FAILURE.value(),
              instance.path("status").asText(),
              instance.toString());
          assertEquals(List.of(), sink.writtenFqns());
        });
  }

  private List<Table> indexedTables(OpenMetadataClient client, TestNamespace ns, String name) {
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    List<Table> tables =
        IntStream.range(0, 3)
            .mapToObj(
                i ->
                    TableTestFactory.createWithName(
                        ns, schema.getFullyQualifiedName(), "%s%d".formatted(name, i)))
            .toList();
    tables.forEach(
        table ->
            waitForEntityIndexedInSearch(
                client, "table_search_index", table.getFullyQualifiedName()));
    return tables;
  }

  /** Runs a periodic workflow once over the schema of {@code tables} and waits for its end. */
  private JsonNode endedInstanceOfBatch(
      OpenMetadataClient client, List<Table> tables, String name, String nodesAndEdges)
      throws Exception {
    String workflowName = periodicWorkflowName(name);
    createPeriodicWorkflow(
        client,
        workflowName,
        new BatchScope(
            Entity.TABLE, "databaseSchema.id", tables.getFirst().getDatabaseSchema().getId()),
        nodesAndEdges);
    client.workflowDefinitions().trigger(workflowName);
    return awaitOnlyInstanceEnded(client, workflowName);
  }

  /**
   * A batch sink makes a periodic batch run its main workflow once per batch, so every action node
   * acts on each entity of the batch: the set-attribute node sets the description of every table
   * and the certification node certifies every table.
   */
  @Test
  void test_batchSetAttributeAndCertificationUpdateEveryEntityOfTheBatch(TestNamespace ns)
      throws Exception {
    withSink(
        new CapturingSink(),
        sink -> {
          OpenMetadataClient client = SdkClients.adminClient();
          List<Table> tables = indexedTables(client, ns, "batchTable");
          JsonNode instance =
              endedInstanceOfBatch(client, tables, "tSetCert", SET_DESCRIPTION_AND_CERTIFY_NODES);

          assertEquals(
              WorkflowInstance.WorkflowStatus.FINISHED.value(),
              instance.path("status").asText(),
              instance.toString());
          for (Table table : tables) {
            Table updated = client.tables().get(table.getId().toString(), "certification");
            assertEquals(BATCH_DESCRIPTION, updated.getDescription(), table.getName());
            assertNotNull(updated.getCertification(), table.getName());
            assertEquals(GOLD_CERTIFICATION, updated.getCertification().getTagLabel().getTagFQN());
            // The certification is the run's last write; governance-bot as its impersonator is what
            // keeps the event consumer from starting the table's workflows again for it.
            assertEquals("governance-bot", updated.getImpersonatedBy(), table.getName());
          }
          assertEquals(fullyQualifiedNames(tables), Set.copyOf(sink.writtenFqns()));
        });
  }

  /**
   * In a periodic batch run once per batch, the rollback node restores every glossary term of the
   * batch to its last approved version, and the glossary-status node then sets the status of every
   * term. The terms have no reviewers, so each is approved at creation; the description edited
   * afterwards is the change the rollback undoes.
   */
  @Test
  void test_batchRollbackAndGlossaryStatusActOnEveryTermOfTheBatch(TestNamespace ns)
      throws Exception {
    withSink(
        new CapturingSink(),
        sink -> {
          OpenMetadataClient client = SdkClients.adminClient();
          Glossary glossary = GlossaryTestFactory.createSimple(ns);
          List<GlossaryTerm> terms =
              IntStream.range(0, 3)
                  .mapToObj(
                      i ->
                          GlossaryTermTestFactory.createWithName(
                              ns, glossary, "batchTerm%d".formatted(i)))
                  .toList();
          terms.forEach(
              term -> assertEquals(EntityStatus.APPROVED, term.getEntityStatus(), term.getName()));
          for (GlossaryTerm term : terms) {
            client
                .glossaryTerms()
                .patch(
                    term.getId(),
                    MAPPER.readTree(
                        "[{\"op\":\"replace\",\"path\":\"/description\",\"value\":\"edited after approval\"}]"));
            waitForEntityIndexedInSearch(
                client, "glossary_term_search_index", term.getFullyQualifiedName());
          }
          String workflowName = periodicWorkflowName("tRollback");
          createPeriodicWorkflow(
              client,
              workflowName,
              new BatchScope(Entity.GLOSSARY_TERM, "glossary.id", glossary.getId()),
              ROLLBACK_AND_DEPRECATE_NODES);
          client.workflowDefinitions().trigger(workflowName);

          JsonNode instance = awaitOnlyInstanceEnded(client, workflowName);
          assertEquals(
              WorkflowInstance.WorkflowStatus.FINISHED.value(),
              instance.path("status").asText(),
              instance.toString());
          for (GlossaryTerm term : terms) {
            GlossaryTerm updated = client.glossaryTerms().get(term.getId().toString());
            assertEquals(term.getDescription(), updated.getDescription(), term.getName());
            assertEquals(EntityStatus.DEPRECATED, updated.getEntityStatus(), term.getName());
          }
          assertEquals(fullyQualifiedNames(terms), Set.copyOf(sink.writtenFqns()));
        });
  }

  private Map<String, Object> buildGitSinkWorkflowRequest(
      String name, String token, String privateKey, String passphrase) {
    Map<String, Object> sinkConfig = new HashMap<>();
    sinkConfig.put("repositoryUrl", "https://github.com/open-metadata/sink-masking-it.git");
    sinkConfig.put("credentials", Map.of("type", "token", "token", token));
    sinkConfig.put("signingKey", Map.of("privateKey", privateKey, "passphrase", passphrase));
    Map<String, Object> sinkNode = new HashMap<>();
    sinkNode.put("type", "automatedTask");
    sinkNode.put("subType", "sinkTask");
    sinkNode.put("name", "gitSink");
    sinkNode.put("config", Map.of("sinkType", "git", "sinkConfig", sinkConfig));

    Map<String, Object> request = buildMinimalWorkflowRequest(name);
    List<Object> nodes = new ArrayList<>((List<?>) request.get("nodes"));
    nodes.add(sinkNode);
    request.put("nodes", nodes);
    request.put(
        "edges",
        List.of(Map.of("from", "start", "to", "gitSink"), Map.of("from", "gitSink", "to", "end")));
    return request;
  }

  /** A never-scheduled periodic batch writing to a Git sink; takes the name and entity type. */
  private static final String GIT_SINK_WORKFLOW =
      """
      {
        "name": "%s",
        "displayName": "Git Sink Entity Types",
        "description": "Periodic batch writing to a Git sink",
        "trigger": {
          "type": "periodicBatchEntity",
          "config": {
            "entityTypes": ["%s"],
            "schedule": {"scheduleTimeline": "None"},
            "batchSize": 10,
            "filters": "{}"
          },
          "output": ["relatedEntity", "updatedBy"]
        },
        "nodes": [
          {"name": "start", "displayName": "Start", "type": "startEvent", "subType": "startEvent"},
          {
            "name": "gitSink",
            "displayName": "Git Sink",
            "type": "automatedTask",
            "subType": "sinkTask",
            "config": {
              "sinkType": "git",
              "sinkConfig": {
                "repositoryUrl": "https://github.com/open-metadata/sink-entity-types-it.git",
                "credentials": {"type": "token", "token": "ghp_itGitSinkEntityTypes"}
              },
              "batchMode": true
            }
          },
          {"name": "end", "displayName": "End", "type": "endEvent", "subType": "endEvent"}
        ],
        "edges": [{"from": "start", "to": "gitSink"}, {"from": "gitSink", "to": "end"}],
        "config": {"storeStageStatus": false}
      }
      """;

  /** A main workflow whose only work is a batch sink of the {@link #BLOCKING_SINK_TYPE} type. */
  private static final String BLOCKING_SINK_NODES =
      """
      "nodes": [
        {"name": "start", "displayName": "Start", "type": "startEvent", "subType": "startEvent"},
        {
          "name": "blockingSink",
          "displayName": "Blocking Sink",
          "type": "automatedTask",
          "subType": "sinkTask",
          "config": {
            "sinkType": "%s",
            "sinkConfig": {"endpoint": "http://127.0.0.1:9/unused"},
            "batchMode": true
          }
        },
        {"name": "end", "displayName": "End", "type": "endEvent", "subType": "endEvent"}
      ],
      "edges": [
        {"from": "start", "to": "blockingSink"},
        {"from": "blockingSink", "to": "end"}
      ]"""
          .formatted(BLOCKING_SINK_TYPE);

  /** Sends the tags described {@code gold} to a batch sink and ends the others. */
  private static final String GOLD_TAGS_TO_SINK_NODES =
      """
      "nodes": [
        {"name": "start", "displayName": "Start", "type": "startEvent", "subType": "startEvent"},
        {
          "name": "isGold",
          "displayName": "Is Gold",
          "type": "automatedTask",
          "subType": "checkEntityAttributesTask",
          "config": {"rules": "{\\"==\\":[{\\"var\\":\\"description\\"},\\"gold\\"]}"},
          "inputNamespaceMap": {"relatedEntity": "global"}
        },
        {
          "name": "goldSink",
          "displayName": "Gold Sink",
          "type": "automatedTask",
          "subType": "sinkTask",
          "config": {
            "sinkType": "%1$s",
            "sinkConfig": {"endpoint": "http://127.0.0.1:9/unused"},
            "batchMode": true
          }
        },
        {"name": "end", "displayName": "End", "type": "endEvent", "subType": "endEvent"},
        {"name": "notGold", "displayName": "Not Gold", "type": "endEvent", "subType": "endEvent"}
      ],
      "edges": [
        {"from": "start", "to": "isGold"},
        {"from": "isGold", "to": "goldSink", "condition": "true"},
        {"from": "isGold", "to": "notGold", "condition": "false"},
        {"from": "goldSink", "to": "end"}
      ]"""
          .formatted(BLOCKING_SINK_TYPE);

  /** Fails each entity the first time it is asked to write it, and asks for one retry. */
  private static final class FailsFirstWriteSink implements SinkProvider {
    private final Queue<String> written = new ConcurrentLinkedQueue<>();

    List<String> writtenFqns() {
      return List.copyOf(written);
    }

    @Override
    public String getSinkType() {
      return BLOCKING_SINK_TYPE;
    }

    @Override
    public SinkResult write(SinkContext context, EntityInterface<?> entity) {
      return writeBatch(context, List.of(entity));
    }

    @Override
    public SinkResult writeBatch(SinkContext context, List<EntityInterface<?>> entities) {
      List<SinkResult.SinkError> errors =
          entities.stream()
              .map(EntityInterface::getFullyQualifiedName)
              .filter(fqn -> !written.contains(fqn))
              .map(fqn -> SinkResult.SinkError.builder().entityFqn(fqn).build())
              .toList();
      entities.forEach(entity -> written.add(entity.getFullyQualifiedName()));
      return SinkResult.builder()
          .success(errors.isEmpty())
          .syncedCount(entities.size() - errors.size())
          .failedCount(errors.size())
          .errors(errors)
          .build();
    }

    @Override
    public boolean supportsBatch() {
      return true;
    }

    @Override
    public RetryPolicy retryPolicy() {
      return new RetryPolicy(1, 1);
    }

    @Override
    public void close() {
      // Shared across the test's runs; nothing to release.
    }
  }

  /** Records the fully qualified name of every entity the sink is asked to write. */
  private static final class CapturingSink implements SinkProvider {
    private final Queue<String> written = new ConcurrentLinkedQueue<>();

    List<String> writtenFqns() {
      return List.copyOf(written);
    }

    @Override
    public String getSinkType() {
      return BLOCKING_SINK_TYPE;
    }

    @Override
    public SinkResult write(SinkContext context, EntityInterface<?> entity) {
      return writeBatch(context, List.of(entity));
    }

    @Override
    public SinkResult writeBatch(SinkContext context, List<EntityInterface<?>> entities) {
      List<String> fqns = entities.stream().map(EntityInterface::getFullyQualifiedName).toList();
      written.addAll(fqns);
      return SinkResult.builder()
          .success(true)
          .syncedCount(entities.size())
          .syncedEntities(fqns)
          .build();
    }

    @Override
    public boolean supportsBatch() {
      return true;
    }

    @Override
    public void close() {
      // Shared across the test's runs; nothing to release.
    }
  }

  /**
   * Writes one entity per sub-batch and blocks inside the first until released, so a job of the
   * workflow is executing while the test terminates it. The wait is bounded so a failed test never
   * holds the server's async executor thread.
   */
  private static final class BlockingSink implements SinkProvider {
    private static final Duration MAX_BLOCK = Duration.ofMinutes(3);
    private final CountDownLatch writing;
    private final CountDownLatch released = new CountDownLatch(1);
    private final AtomicInteger subBatchesWritten = new AtomicInteger();

    BlockingSink() {
      this(1);
    }

    BlockingSink(int writers) {
      writing = new CountDownLatch(writers);
    }

    boolean isWriting() {
      return writing.getCount() == 0;
    }

    void release() {
      released.countDown();
    }

    int subBatchesWritten() {
      return subBatchesWritten.get();
    }

    @Override
    public String getSinkType() {
      return BLOCKING_SINK_TYPE;
    }

    @Override
    public SinkResult write(SinkContext context, EntityInterface<?> entity) {
      return writeBatch(context, List.of(entity));
    }

    @Override
    public SinkResult writeBatch(SinkContext context, List<EntityInterface<?>> entities) {
      writing.countDown();
      try {
        released.await(MAX_BLOCK.toMillis(), TimeUnit.MILLISECONDS);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
      subBatchesWritten.incrementAndGet();
      return SinkResult.builder()
          .success(true)
          .syncedCount(entities.size())
          .syncedEntities(entities.stream().map(EntityInterface::getFullyQualifiedName).toList())
          .build();
    }

    @Override
    public boolean supportsBatch() {
      return true;
    }

    @Override
    public int nextBatchSize() {
      return 1;
    }

    @Override
    public void close() {
      // Shared across the test's runs; nothing to release.
    }
  }

  private static final String BATCH_DESCRIPTION = "Set by a batch workflow";

  private static final String GOLD_CERTIFICATION = "Certification.Gold";

  /** Sets the description of every entity of the batch, certifies it, and sends it to a sink. */
  private static final String SET_DESCRIPTION_AND_CERTIFY_NODES =
      """
      "nodes": [
        {"name": "start", "displayName": "Start", "type": "startEvent", "subType": "startEvent"},
        {
          "name": "setDescription",
          "displayName": "Set Description",
          "type": "automatedTask",
          "subType": "setEntityAttributeTask",
          "config": {"fieldName": "description", "fieldValue": "%1$s"},
          "inputNamespaceMap": {"relatedEntity": "global"}
        },
        {
          "name": "certify",
          "displayName": "Certify",
          "type": "automatedTask",
          "subType": "setEntityCertificationTask",
          "config": {"certification": "%2$s"},
          "inputNamespaceMap": {"relatedEntity": "global"}
        },
        {
          "name": "batchSink",
          "displayName": "Batch Sink",
          "type": "automatedTask",
          "subType": "sinkTask",
          "config": {
            "sinkType": "%3$s",
            "sinkConfig": {"endpoint": "http://127.0.0.1:9/unused"},
            "batchMode": true
          }
        },
        {"name": "end", "displayName": "End", "type": "endEvent", "subType": "endEvent"}
      ],
      "edges": [
        {"from": "start", "to": "setDescription"},
        {"from": "setDescription", "to": "certify"},
        {"from": "certify", "to": "batchSink"},
        {"from": "batchSink", "to": "end"}
      ]"""
          .formatted(BATCH_DESCRIPTION, GOLD_CERTIFICATION, BLOCKING_SINK_TYPE);

  /** One action and one batch sink, in the order the edges name them. */
  private static final String ACTION_AND_BATCH_SINK_NODES =
      """
      "nodes": [
        {"name": "start", "displayName": "Start", "type": "startEvent", "subType": "startEvent"},
        {
          "name": "setField",
          "displayName": "Set Field",
          "type": "automatedTask",
          "subType": "setEntityAttributeTask",
          "config": {"fieldName": "%1$s", "fieldValue": "%2$s"},
          "inputNamespaceMap": {"relatedEntity": "global"}
        },
        {
          "name": "batchSink",
          "displayName": "Batch Sink",
          "type": "automatedTask",
          "subType": "sinkTask",
          "config": {
            "sinkType": "%3$s",
            "sinkConfig": {"endpoint": "http://127.0.0.1:9/unused"},
            "batchMode": true
          }
        },
        {"name": "end", "displayName": "End", "type": "endEvent", "subType": "endEvent"}
      ],
      "edges": [
        {"from": "start", "to": "%4$s"},
        {"from": "%4$s", "to": "%5$s"},
        {"from": "%5$s", "to": "end"}
      ]""";

  private static final String SINK_THEN_SET_DESCRIPTION_NODES =
      ACTION_AND_BATCH_SINK_NODES.formatted(
          "description", BATCH_DESCRIPTION, BLOCKING_SINK_TYPE, "batchSink", "setField");

  /** No entity has the field the action sets, so it fails on each. */
  private static final String FAILING_ACTION_THEN_SINK_NODES =
      ACTION_AND_BATCH_SINK_NODES.formatted(
          "unknownField", BATCH_DESCRIPTION, BLOCKING_SINK_TYPE, "setField", "batchSink");

  /** Rolls every glossary term of the batch back, deprecates it, and sends it to a sink. */
  private static final String ROLLBACK_AND_DEPRECATE_NODES =
      """
      "nodes": [
        {"name": "start", "displayName": "Start", "type": "startEvent", "subType": "startEvent"},
        {
          "name": "rollback",
          "displayName": "Rollback",
          "type": "automatedTask",
          "subType": "rollbackEntityTask",
          "config": {},
          "inputNamespaceMap": {"relatedEntity": "global"}
        },
        {
          "name": "deprecate",
          "displayName": "Deprecate",
          "type": "automatedTask",
          "subType": "setGlossaryTermStatusTask",
          "config": {"glossaryTermStatus": "Deprecated"},
          "inputNamespaceMap": {"relatedEntity": "global"}
        },
        {
          "name": "batchSink",
          "displayName": "Batch Sink",
          "type": "automatedTask",
          "subType": "sinkTask",
          "config": {
            "sinkType": "%s",
            "sinkConfig": {"endpoint": "http://127.0.0.1:9/unused"},
            "batchMode": true
          }
        },
        {"name": "end", "displayName": "End", "type": "endEvent", "subType": "endEvent"}
      ],
      "edges": [
        {"from": "start", "to": "rollback"},
        {"from": "rollback", "to": "deprecate"},
        {"from": "deprecate", "to": "batchSink"},
        {"from": "batchSink", "to": "end"}
      ]"""
          .formatted(BLOCKING_SINK_TYPE);

  /** Sends the entity to a per-entity sink, with no failure branch. */
  private static final String EVENT_SINK_NODES =
      """
      "nodes": [
        {"name": "start", "displayName": "Start", "type": "startEvent", "subType": "startEvent"},
        {
          "name": "eventSink",
          "displayName": "Event Sink",
          "type": "automatedTask",
          "subType": "sinkTask",
          "config": {
            "sinkType": "%s",
            "sinkConfig": {"endpoint": "http://127.0.0.1:9/unused"},
            "batchMode": false
          },
          "inputNamespaceMap": {"relatedEntity": "global"}
        },
        {"name": "end", "displayName": "End", "type": "endEvent", "subType": "endEvent"}
      ],
      "edges": [{"from": "start", "to": "eventSink"}, {"from": "eventSink", "to": "end"}]"""
          .formatted(BLOCKING_SINK_TYPE);

  /**
   * Forks the run into a per-entity sink and a completeness score, then joins them. The score has
   * no conditional edge, so it reaches the join whatever the sink does, and it writes nothing, so
   * it starts no further run.
   */
  private static final String FORKED_SINK_NODES =
      """
      "nodes": [
        {"name": "start", "displayName": "Start", "type": "startEvent", "subType": "startEvent"},
        {"name": "fork", "displayName": "Fork", "type": "gateway", "subType": "parallelGateway"},
        {
          "name": "forkedSink",
          "displayName": "Forked Sink",
          "type": "automatedTask",
          "subType": "sinkTask",
          "config": {
            "sinkType": "%s",
            "sinkConfig": {"endpoint": "http://127.0.0.1:9/unused"},
            "batchMode": false
          },
          "inputNamespaceMap": {"relatedEntity": "global"}
        },
        {
          "name": "score",
          "displayName": "Score",
          "type": "automatedTask",
          "subType": "dataCompletenessTask",
          "config": {
            "fieldsToCheck": ["description"],
            "qualityBands": [{"name": "any", "minimumScore": 0}]
          },
          "inputNamespaceMap": {"relatedEntity": "global"}
        },
        {"name": "join", "displayName": "Join", "type": "gateway", "subType": "parallelGateway"},
        {"name": "end", "displayName": "End", "type": "endEvent", "subType": "endEvent"}
      ],
      "edges": [
        {"from": "start", "to": "fork"},
        {"from": "fork", "to": "forkedSink"},
        {"from": "fork", "to": "score"},
        {"from": "forkedSink", "to": "join"},
        {"from": "score", "to": "join"},
        {"from": "join", "to": "end"}
      ]"""
          .formatted(BLOCKING_SINK_TYPE);

  @FunctionalInterface
  private interface SinkScenario<S extends SinkProvider> {
    void run(S sink) throws Exception;
  }

  /**
   * Runs the scenario with {@code sink} registered under the {@link #BLOCKING_SINK_TYPE} type,
   * which OSS registers no provider for, and unregisters it afterwards.
   */
  private static <S extends SinkProvider> void withSink(S sink, SinkScenario<S> scenario)
      throws Exception {
    SinkProviderRegistry registry = SinkProviderRegistry.getInstance();
    assertFalse(
        registry.isRegistered(BLOCKING_SINK_TYPE),
        "the test replaces the %s sink provider and could not restore it"
            .formatted(BLOCKING_SINK_TYPE));
    registry.register(BLOCKING_SINK_TYPE, config -> sink);
    try {
      scenario.run(sink);
    } finally {
      registry.unregister(BLOCKING_SINK_TYPE);
    }
  }

  private void hardDeleteWorkflow(OpenMetadataClient client, String workflowId) {
    executeWorkflowRequest(
        client,
        HttpMethod.DELETE,
        "%s/%s?hardDelete=true&recursive=true".formatted(BASE_PATH, workflowId),
        null);
    createdWorkflows.values().remove(workflowId);
  }

  private static Set<String> fullyQualifiedNames(List<? extends EntityInterface<?>> entities) {
    return entities.stream()
        .map(EntityInterface::getFullyQualifiedName)
        .collect(Collectors.toSet());
  }

  /**
   * Throws on every write, as a sink whose destination cannot be reached does, and again when its
   * step asks how to retry, which no write catches, so the step itself throws.
   */
  private static final class ThrowingSink implements SinkProvider {
    private final Queue<String> attempted = new ConcurrentLinkedQueue<>();

    List<String> attemptedFqns() {
      return List.copyOf(attempted);
    }

    @Override
    public String getSinkType() {
      return BLOCKING_SINK_TYPE;
    }

    @Override
    public SinkResult write(SinkContext context, EntityInterface<?> entity) {
      return writeBatch(context, List.of(entity));
    }

    @Override
    public SinkResult writeBatch(SinkContext context, List<EntityInterface<?>> entities) {
      entities.stream().map(EntityInterface::getFullyQualifiedName).forEach(attempted::add);
      throw new IllegalStateException("the destination cannot be reached");
    }

    @Override
    public RetryPolicy retryPolicy() {
      throw new IllegalStateException("the sink provider is broken");
    }

    @Override
    public boolean supportsBatch() {
      return true;
    }

    @Override
    public void close() {
      // Shared across the test's runs; nothing to release.
    }
  }

  /** Reports every write as failed, as a sink whose destination refuses the entities does. */
  private static final class FailingSink implements SinkProvider {
    private final Queue<String> attempted = new ConcurrentLinkedQueue<>();

    List<String> attemptedFqns() {
      return List.copyOf(attempted);
    }

    @Override
    public String getSinkType() {
      return BLOCKING_SINK_TYPE;
    }

    @Override
    public SinkResult write(SinkContext context, EntityInterface<?> entity) {
      return writeBatch(context, List.of(entity));
    }

    @Override
    public SinkResult writeBatch(SinkContext context, List<EntityInterface<?>> entities) {
      List<String> fqns = entities.stream().map(EntityInterface::getFullyQualifiedName).toList();
      attempted.addAll(fqns);
      return SinkResult.builder()
          .success(false)
          .failedCount(entities.size())
          .errors(
              fqns.stream()
                  .map(
                      fqn ->
                          SinkResult.SinkError.builder()
                              .entityFqn(fqn)
                              .errorMessage("the destination refused the entity")
                              .build())
                  .toList())
          .build();
    }

    @Override
    public boolean supportsBatch() {
      return true;
    }

    @Override
    public void close() {
      // Shared across the test's runs; nothing to release.
    }
  }

  private String gitSinkToken(JsonNode workflow) {
    return gitSinkNode(workflow).at("/config/sinkConfig/credentials/token").asText();
  }

  /** The node inside {@code workflow} itself, so edits to it change the workflow document. */
  private static JsonNode gitSinkNode(JsonNode workflow) {
    JsonNode nodes = workflow.get("nodes");
    return IntStream.range(0, nodes.size())
        .mapToObj(nodes::get)
        .filter(node -> "gitSink".equals(node.path("name").asText()))
        .findFirst()
        .orElseThrow();
  }

  private String deployedSinkConfig(String workflowFqn) {
    RepositoryService repositoryService = WorkflowHandler.getInstance().getRepositoryService();
    ProcessDefinition processDefinition =
        repositoryService
            .createProcessDefinitionQuery()
            .processDefinitionKey(workflowFqn)
            .latestVersion()
            .singleResult();
    ServiceTask executeSink =
        (ServiceTask)
            repositoryService
                .getBpmnModel(processDefinition.getId())
                .getFlowElement(
                    Workflow.getFlowableElementId("gitSink", SinkTask.EXECUTE_SINK_ELEMENT));
    return executeSink.getFieldExtensions().stream()
        .filter(field -> SinkTask.SINK_CONFIG_FIELD.equals(field.getFieldName()))
        .map(FieldExtension::getStringValue)
        .findFirst()
        .orElseThrow();
  }
}
