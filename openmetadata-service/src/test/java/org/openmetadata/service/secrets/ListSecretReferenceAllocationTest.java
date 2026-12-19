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

package org.openmetadata.service.secrets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.azure.core.exception.HttpResponseException;
import com.azure.core.http.HttpResponse;
import com.azure.core.util.polling.SyncPoller;
import com.azure.security.keyvault.secrets.SecretClient;
import com.azure.security.keyvault.secrets.models.KeyVaultSecret;
import com.macasaet.fernet.Key;
import io.kubernetes.client.openapi.ApiException;
import io.kubernetes.client.openapi.apis.CoreV1Api;
import io.kubernetes.client.openapi.models.V1ObjectMeta;
import io.kubernetes.client.openapi.models.V1Secret;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.HandleCallback;
import org.jdbi.v3.core.HandleConsumer;
import org.jdbi.v3.core.result.ResultIterable;
import org.jdbi.v3.core.statement.Query;
import org.jdbi.v3.sqlobject.transaction.TransactionalCallback;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentMatchers;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.services.CreateMcpService.McpServiceType;
import org.openmetadata.schema.entity.services.McpService;
import org.openmetadata.schema.entity.services.ServiceType;
import org.openmetadata.schema.security.secrets.Parameters;
import org.openmetadata.schema.security.secrets.SecretsManagerProvider;
import org.openmetadata.schema.services.connections.mcp.McpConnection;
import org.openmetadata.schema.services.connections.mcp.McpServerConfig;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.SecretsManagerException;
import org.openmetadata.service.fernet.Fernet;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.CoreRelationshipDAOs.EntityExtensionDAO;
import org.openmetadata.service.jdbi3.EntityDAO;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.ServiceEntityRepository;
import org.openmetadata.service.secrets.masker.EntityMasker;
import org.openmetadata.service.secrets.masker.EntityMaskerFactory;
import org.openmetadata.service.secrets.masker.PasswordEntityMasker;
import org.openmetadata.service.util.PostCommitActionQueue;

/**
 * Edge cases for reference-based secret id allocation on list elements: failed saves, batch
 * updates, provider-specific naming/limits/soft-delete, canonical ARN/case matching, DB manager,
 * prepare path, refused values, and user-supplied references.
 */
@Isolated("swaps the process-wide secrets manager and repository registry")
class ListSecretReferenceAllocationTest {
  private static final String FERNET_KEY = "mFNuF9gyyS4zNItmwvFq8wAf9TUFnNwj6m6pW1P5RjE=";
  private static final String CLUSTER = "openmetadata";
  private static final String SERVICE = "mcp-edge";
  private static final String LEFT_SERVER = "fixture-left";
  private static final String RIGHT_SERVER = "fixture-right";
  private static final String LEFT_REFERENCE = SecretsManager.SECRET_FIELD_PREFIX + "stored-left";
  private static final String RIGHT_REFERENCE = SecretsManager.SECRET_FIELD_PREFIX + "stored-right";
  private static final String SHARED_SLOT = "fixture-shared-slot";

  private SecretsManager originalManager;
  private List<Key> originalKeys;
  private Map<String, Class<? extends EntityInterface<?>>> originalEntityClasses;

  @BeforeEach
  void setUp() {
    originalManager = SecretsManagerFactory.getSecretsManager();
    originalKeys = Fernet.getInstance().getCachedKeys();
    originalEntityClasses = new HashMap<>(EntityInterface.ENTITY_TYPE_TO_CLASS_MAP);
    Fernet.getInstance().setFernetKey(FERNET_KEY);
  }

  @AfterEach
  void tearDown() {
    SecretsManagerFactory.setSecretsManager(originalManager);
    Fernet.getInstance()
        .setFernetKey(
            originalKeys == null
                ? null
                : originalKeys.stream().map(Key::serialise).collect(Collectors.joining(",")));
    Entity.cleanup();
    Entity.setCollectionDAO(null);
    // registerEntity also writes the JVM-wide class registry, which Entity.cleanup() keeps.
    EntityInterface.ENTITY_TYPE_TO_CLASS_MAP.clear();
    EntityInterface.ENTITY_TYPE_TO_CLASS_MAP.putAll(originalEntityClasses);
  }

  @Test
  void failedRepositorySaveAfterSwapAndEditLeavesCommittedCredentialsIntact() {
    InMemorySecretsManager vault = inMemoryVault();
    SecretsManagerFactory.setSecretsManager(vault);
    AtomicReference<String> committedJson = new AtomicReference<>();
    CollectionDAO.McpServiceDAO dao = mockMcpDao(committedJson);
    McpTestRepository repository = new McpTestRepository(dao);

    UUID id = UUID.randomUUID();
    McpService created =
        mcpService(id, List.of(server("alpha", "alpha-key"), server("beta", "beta-key")));
    repository.storeEntity(created, false);

    McpConnection afterCreate =
        configOf(JsonUtils.readValue(committedJson.get(), McpService.class));
    McpService swapped =
        mcpService(
            id,
            List.of(
                copy(afterCreate.getServers().get(0)).withName("beta"),
                copy(afterCreate.getServers().get(1)).withName("alpha")));
    repository.storeEntity(swapped, true);

    McpConnection afterSwap = configOf(JsonUtils.readValue(committedJson.get(), McpService.class));
    doThrow(new IllegalStateException("DB write failed"))
        .when(dao)
        .update(any(UUID.class), anyString(), anyString());

    McpService failedEdit =
        mcpService(
            id,
            List.of(
                copy(afterSwap.getServers().get(0)).withApiKey("new-beta-key"),
                copy(afterSwap.getServers().get(1)).withApiKey("new-alpha-key")));
    assertThrows(IllegalStateException.class, () -> repository.storeEntity(failedEdit, true));

    // Committed service still resolves both servers to their pre-failure credentials.
    McpConnection stillCommitted =
        configOf(JsonUtils.readValue(committedJson.get(), McpService.class));
    assertEquals("alpha-key", resolveKey(vault, stillCommitted, "beta"));
    assertEquals("beta-key", resolveKey(vault, stillCommitted, "alpha"));
  }

  @Test
  void failedBatchUpdateLeavesEarlierServiceCredentialsIntact() {
    InMemorySecretsManager vault = inMemoryVault();
    SecretsManagerFactory.setSecretsManager(vault);
    Map<UUID, String> committedById = new HashMap<>();
    CollectionDAO.McpServiceDAO dao = mockBatchMcpDao(committedById);
    McpTestRepository repository = new McpTestRepository(dao);

    UUID firstId = UUID.randomUUID();
    UUID secondId = UUID.randomUUID();
    McpService first = mcpService(firstId, "svc-one", List.of(server("alpha", "first-alpha")));
    McpService second = mcpService(secondId, "svc-two", List.of(server("alpha", "second-alpha")));
    repository.storeEntity(first, false);
    repository.storeEntity(second, false);

    McpConnection firstStored =
        configOf(JsonUtils.readValue(committedById.get(firstId), McpService.class));
    McpService firstRenamed =
        mcpService(
            firstId,
            "svc-one",
            List.of(copy(firstStored.getServers().getFirst()).withName("beta")));
    repository.storeEntity(firstRenamed, true);

    McpConnection firstAfterRename =
        configOf(JsonUtils.readValue(committedById.get(firstId), McpService.class));
    McpService firstUpdate =
        mcpService(
            firstId,
            "svc-one",
            List.of(
                copy(firstAfterRename.getServers().getFirst()).withApiKey("new-beta"),
                server("alpha", "new-alpha")));
    McpService secondInvalid =
        mcpService(
            secondId,
            "svc-two",
            List.of(server("alpha", ExternalSecretsManager.NULL_SECRET_STRING)));

    assertThrows(
        SecretsManagerException.class,
        () -> repository.updateManyPublic(List.of(firstUpdate, secondInvalid)));

    McpConnection stillCommitted =
        configOf(JsonUtils.readValue(committedById.get(firstId), McpService.class));
    assertEquals("first-alpha", resolveKey(vault, stillCommitted, "beta"));
  }

  @Test
  void directFourArgCallWithoutOriginalStillProtectsIncomingReferences() {
    InMemorySecretsManager vault = inMemoryVault();
    McpConnection created =
        (McpConnection)
            vault.encryptServiceConnectionConfig(
                new McpConnection().withServers(List.of(server("alpha", "alpha-key"))),
                "Mcp",
                SERVICE,
                ServiceType.MCP);
    McpConnection updated =
        (McpConnection)
            vault.encryptServiceConnectionConfig(
                new McpConnection()
                    .withServers(
                        List.of(
                            copy(created.getServers().getFirst()).withName("beta"),
                            server("alpha", "new-alpha-key"))),
                "Mcp",
                SERVICE,
                ServiceType.MCP);

    assertEquals("alpha-key", resolveKey(vault, updated, "beta"));
    assertEquals("new-alpha-key", resolveKey(vault, updated, "alpha"));

    // A direct caller has no ownership ledger for suffixed references.
    String freshSecretName =
        referenceOf(updated, "alpha").substring(SecretsManager.SECRET_FIELD_PREFIX.length());
    assertTrue(vault.getSecretsMap().containsKey(freshSecretName));
    vault.deleteSecretsFromServiceConnectionConfig(updated, "Mcp", SERVICE, ServiceType.MCP);
    assertTrue(vault.getSecretsMap().containsKey(freshSecretName));
  }

  @ParameterizedTest
  @ValueSource(strings = {"replacement", ""})
  void changingAFreshShapedUserReferenceLeavesItsSecretUntouched(String newValue) {
    InMemorySecretsManager vault = inMemoryVault();
    SecretsManagerFactory.setSecretsManager(vault);
    String userSecretName =
        vault.buildSecretId(true, ServiceType.MCP.value(), SERVICE, "servers", "alpha", "apikey")
            + "/abcdefghijklm";
    vault.upsertSecret(userSecretName, "user-owned");
    AtomicReference<String> committedJson = new AtomicReference<>();
    McpTestRepository repository = new McpTestRepository(mockMcpDao(committedJson));
    UUID id = UUID.randomUUID();
    repository.storeEntity(
        mcpService(
            id, List.of(server("alpha", SecretsManager.SECRET_FIELD_PREFIX + userSecretName))),
        false);

    repository.storeEntity(mcpService(id, List.of(server("alpha", newValue))), true);

    McpConnection stored = configOf(JsonUtils.readValue(committedJson.get(), McpService.class));
    if (newValue.isEmpty()) {
      assertNull(referenceOf(stored, "alpha"));
    } else {
      assertEquals(newValue, resolveKey(vault, stored, "alpha"));
    }
    assertEquals("user-owned", vault.getSecretsMap().get(userSecretName));
  }

  @Test
  void legacyHardDeleteDoesNotAdoptAFreshShapedUserReference() {
    InMemorySecretsManager vault = inMemoryVault();
    String root = vault.buildSecretId(true, ServiceType.MCP.value(), SERVICE);
    String userSecretName = root + "/servers/alpha/apikey/abcdefghijklm";
    vault.upsertSecret(userSecretName, "user-owned");
    McpConnection config =
        new McpConnection()
            .withServers(
                List.of(server("alpha", SecretsManager.SECRET_FIELD_PREFIX + userSecretName)));
    SecretMapOwnership ownership = new SecretMapOwnership(mockExtensionDao(), vault);

    ownership.removeOwner(UUID.randomUUID(), vault.secretInventory(config, root));
    ownership.clean(root);

    assertEquals(Map.of(userSecretName, "user-owned"), vault.getSecretsMap());
  }

  @Test
  void refusedNullPlaceholderRejectsBeforeAnyVaultWriteOrDelete() {
    InMemorySecretsManager vault = inMemoryVault();
    McpConnection created =
        (McpConnection)
            vault.encryptServiceConnectionConfig(
                new McpConnection()
                    .withServers(List.of(server("alpha", "alpha-key"), server("beta", "beta-key"))),
                "Mcp",
                SERVICE,
                ServiceType.MCP);
    Map<String, String> snapshot = Map.copyOf(vault.getSecretsMap());

    McpConnection invalid =
        new McpConnection()
            .withServers(
                List.of(
                    copy(created.getServers().get(0)).withApiKey(""),
                    copy(created.getServers().get(1))
                        .withApiKey(ExternalSecretsManager.NULL_SECRET_STRING)));

    SecretsManagerException refused =
        assertThrows(
            SecretsManagerException.class,
            () ->
                vault.encryptServiceConnectionConfig(
                    invalid, created, "Mcp", SERVICE, ServiceType.MCP));

    assertEquals(400, refused.getResponse().getStatus());
    assertEquals(snapshot, vault.getSecretsMap());
  }

  @Test
  void clearingNewServerReusingOldNameDoesNotDeleteRenamedServersSecret() {
    InMemorySecretsManager vault = inMemoryVault();
    McpConnection created =
        (McpConnection)
            vault.encryptServiceConnectionConfig(
                new McpConnection().withServers(List.of(server("alpha", "alpha-key"))),
                "Mcp",
                SERVICE,
                ServiceType.MCP);
    McpConnection renamed =
        (McpConnection)
            vault.encryptServiceConnectionConfig(
                new McpConnection()
                    .withServers(List.of(copy(created.getServers().getFirst()).withName("beta"))),
                created,
                "Mcp",
                SERVICE,
                ServiceType.MCP);

    McpConnection addedCleared =
        (McpConnection)
            vault.encryptServiceConnectionConfig(
                new McpConnection()
                    .withServers(
                        List.of(copy(renamed.getServers().getFirst()), server("alpha", ""))),
                renamed,
                "Mcp",
                SERVICE,
                ServiceType.MCP);

    assertEquals("alpha-key", resolveKey(vault, addedCleared, "beta"));
    assertNull(
        addedCleared.getServers().stream()
            .filter(server -> "alpha".equals(server.getName()))
            .findFirst()
            .orElseThrow()
            .getApiKey());
  }

  @Test
  void userSuppliedExternalReferenceIsNeverOverwrittenOrDeleted() {
    InMemorySecretsManager vault = inMemoryVault();
    String root = vault.buildSecretId(true, ServiceType.MCP.value(), SERVICE);
    String canonicalAlphaId = root + "/servers/alpha/apikey";
    vault.upsertSecret(canonicalAlphaId, "user-owned-secret");

    EntityExtensionDAO extDao = mockExtensionDao();
    SecretMapOwnership ownership = new SecretMapOwnership(extDao, vault);
    UUID owner = UUID.randomUUID();

    // Beta holds a user-supplied reference sitting right at alpha's default path.
    McpConnection initialInput =
        new McpConnection()
            .withServers(
                List.of(server("beta", SecretsManager.SECRET_FIELD_PREFIX + canonicalAlphaId)));
    SecretsManager.SecretInventory initInv = vault.secretInventory(initialInput, root);
    McpConnection initialStored =
        (McpConnection)
            vault.encryptServiceConnectionConfig(
                JsonUtils.deepCopy(initialInput, McpConnection.class),
                null,
                "Mcp",
                SERVICE,
                ServiceType.MCP);
    ownership.recordWrite(owner, null, initInv, vault.secretInventory(initialStored, root));

    // Adding alpha with a plaintext key must not overwrite beta's user-owned secret and must not
    // claim ownership of canonicalAlphaId.
    McpConnection secondInput =
        new McpConnection()
            .withServers(
                List.of(
                    copy(initialStored.getServers().getFirst()),
                    server("alpha", "alpha-managed-key")));
    SecretsManager.SecretInventory secondInv = vault.secretInventory(secondInput, root);
    McpConnection secondStored =
        (McpConnection)
            vault.encryptServiceConnectionConfig(
                JsonUtils.deepCopy(secondInput, McpConnection.class),
                initialStored,
                "Mcp",
                SERVICE,
                ServiceType.MCP);
    ownership.recordWrite(
        owner,
        vault.secretInventory(initialStored, root),
        secondInv,
        vault.secretInventory(secondStored, root));

    assertEquals("user-owned-secret", resolveKey(vault, secondStored, "beta"));
    assertEquals("alpha-managed-key", resolveKey(vault, secondStored, "alpha"));

    // Hard delete deletes alpha's fresh managed secret, leaving user-owned secret untouched.
    ownership.removeOwner(owner, vault.secretInventory(secondStored, root));
    ownership.clean(root);
    assertEquals(Map.of(canonicalAlphaId, "user-owned-secret"), vault.getSecretsMap());
  }

  @Test
  void azureDashSeparatorCaseInsensitivitySoftDeleteAndMaxLengthAreHandled() {
    Parameters params = new Parameters();
    params.setAdditionalProperty("vaultName", "test-vault");
    params.setAdditionalProperty("tenantId", "test-tenant");
    params.setAdditionalProperty("clientId", "test-client");
    params.setAdditionalProperty("clientSecret", "test-secret");
    AzureKVSecretsManager azure =
        AzureKVSecretsManager.getInstance(
            new SecretsManager.SecretsConfig(CLUSTER, "prefix", List.of(), params));
    SoftDeletingAzureClient fakeAzure = new SoftDeletingAzureClient();
    azure.setClient(fakeAzure.client);

    // 1. Rename + uppercase spelling + reuse old name with '-' separator.
    McpConnection created =
        (McpConnection)
            azure.encryptServiceConnectionConfig(
                new McpConnection().withServers(List.of(server("alpha", "k1"))),
                null,
                "Mcp",
                SERVICE,
                ServiceType.MCP);
    String alphaRefUpper =
        SecretsManager.SECRET_FIELD_PREFIX
            + referenceOf(created, "alpha")
                .substring(SecretsManager.SECRET_FIELD_PREFIX.length())
                .toUpperCase(Locale.ROOT);
    McpConnection renamedUpper =
        new McpConnection().withServers(List.of(server("beta", alphaRefUpper)));
    McpConnection reused =
        (McpConnection)
            azure.encryptServiceConnectionConfig(
                new McpConnection()
                    .withServers(List.of(server("beta", alphaRefUpper), server("alpha", "k2"))),
                renamedUpper,
                "Mcp",
                SERVICE,
                ServiceType.MCP);
    String betaRef = referenceOf(reused, "beta");
    String alphaFreshRef = referenceOf(reused, "alpha");
    assertNotEquals(
        azure.canonicalSecretName(betaRef.substring(SecretsManager.SECRET_FIELD_PREFIX.length())),
        azure.canonicalSecretName(
            alphaFreshRef.substring(SecretsManager.SECRET_FIELD_PREFIX.length())));
    assertEquals("k1", azure.getSecretValue(betaRef));
    assertEquals("k2", azure.getSecretValue(alphaFreshRef));

    // 2. Soft-deleted name (HTTP 409) falls back to a fresh id automatically.
    McpConnection gammaCreated =
        (McpConnection)
            azure.encryptServiceConnectionConfig(
                new McpConnection().withServers(List.of(server("gamma", "g1"))),
                null,
                "Mcp",
                SERVICE,
                ServiceType.MCP);
    McpConnection gammaCleared =
        (McpConnection)
            azure.encryptServiceConnectionConfig(
                new McpConnection().withServers(List.of(server("gamma", ""))),
                gammaCreated,
                "Mcp",
                SERVICE,
                ServiceType.MCP);
    McpConnection gammaRecreated =
        (McpConnection)
            azure.encryptServiceConnectionConfig(
                new McpConnection().withServers(List.of(server("gamma", "g2"))),
                gammaCleared,
                "Mcp",
                SERVICE,
                ServiceType.MCP);
    String gammaRef = referenceOf(gammaRecreated, "gamma");
    assertNotEquals(referenceOf(gammaCreated, "gamma"), gammaRef);
    assertEquals("g2", azure.getSecretValue(gammaRef));

    // 3. Long server name near Azure's 127-char limit uses compact fallback without exceeding 127.
    String longName = "s".repeat(80);
    McpConnection longCreated =
        (McpConnection)
            azure.encryptServiceConnectionConfig(
                new McpConnection().withServers(List.of(server(longName, "long-1"))),
                null,
                "Mcp",
                SERVICE,
                ServiceType.MCP);
    McpConnection longReused =
        (McpConnection)
            azure.encryptServiceConnectionConfig(
                new McpConnection()
                    .withServers(
                        List.of(
                            copy(longCreated.getServers().getFirst()).withName("other"),
                            server(longName, "long-2"))),
                longCreated,
                "Mcp",
                SERVICE,
                ServiceType.MCP);
    String longFreshName =
        referenceOf(longReused, longName).substring(SecretsManager.SECRET_FIELD_PREFIX.length());
    assertTrue(longFreshName.length() <= azure.maxSecretIdLength());
    assertEquals("long-1", azure.getSecretValue(referenceOf(longReused, "other")));
    assertEquals("long-2", azure.getSecretValue(referenceOf(longReused, longName)));
  }

  @Test
  void awsArnReferenceAndUnderscoreGcpStyleSeparatorsPreventOverwrite() {
    // AWS ARN spelling still matches canonical secret name and blocks overwrite.
    InMemorySecretsManager awsStyle =
        new InMemorySecretsManager(
            new SecretsManager.SecretsConfig(CLUSTER, "prefix", List.of(), null)) {
          private final Pattern arn =
              Pattern.compile(
                  "^arn:aws:secretsmanager:[^:]+:[^:]+:secret:(.+?)(-[A-Za-z0-9]{6})?$");

          @Override
          protected String canonicalSecretName(String secretName) {
            var matcher = arn.matcher(secretName);
            return matcher.matches() ? matcher.group(1) : secretName;
          }
        };
    McpConnection created =
        (McpConnection)
            awsStyle.encryptServiceConnectionConfig(
                new McpConnection().withServers(List.of(server("alpha", "k1"))),
                null,
                "Mcp",
                SERVICE,
                ServiceType.MCP);
    String rawId =
        referenceOf(created, "alpha").substring(SecretsManager.SECRET_FIELD_PREFIX.length());
    String arnRef =
        SecretsManager.SECRET_FIELD_PREFIX
            + "arn:aws:secretsmanager:us-east-1:123456789012:secret:"
            + rawId
            + "-AbCdEf";
    McpConnection reused =
        (McpConnection)
            awsStyle.encryptServiceConnectionConfig(
                new McpConnection()
                    .withServers(List.of(server("beta", arnRef), server("alpha", "k2"))),
                new McpConnection().withServers(List.of(server("beta", arnRef))),
                "Mcp",
                SERVICE,
                ServiceType.MCP);
    assertEquals("k1", awsStyle.getSecretsMap().get(rawId));
    assertEquals("k2", resolveKey(awsStyle, reused, "alpha"));

    // Underscore separator (GCP style) with max-length cap.
    InMemorySecretsManager gcpStyle =
        new InMemorySecretsManager(
            new SecretsManager.SecretsConfig(CLUSTER, "prefix", List.of(), null)) {
          @Override
          protected SecretsIdConfig builSecretsIdConfig() {
            return new SecretsIdConfig("_", Boolean.FALSE, "", Pattern.compile("[^A-Za-z0-9_]"));
          }

          @Override
          protected int maxSecretIdLength() {
            return 255;
          }
        };
    McpConnection gcpCreated =
        (McpConnection)
            gcpStyle.encryptServiceConnectionConfig(
                new McpConnection().withServers(List.of(server("alpha", "gcp-1"))),
                null,
                "Mcp",
                SERVICE,
                ServiceType.MCP);
    McpConnection gcpReused =
        (McpConnection)
            gcpStyle.encryptServiceConnectionConfig(
                new McpConnection()
                    .withServers(
                        List.of(
                            copy(gcpCreated.getServers().getFirst()).withName("beta"),
                            server("alpha", "gcp-2"))),
                gcpCreated,
                "Mcp",
                SERVICE,
                ServiceType.MCP);
    assertEquals("gcp-1", resolveKey(gcpStyle, gcpReused, "beta"));
    assertEquals("gcp-2", resolveKey(gcpStyle, gcpReused, "alpha"));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void kubernetesRejectsWritesToAmbiguousSlotsBeforeProviderAccess(boolean update) {
    final KubernetesValidationFixture fixture = kubernetesValidationFixture();
    final McpConnection original =
        update ? fixtureConnection(LEFT_REFERENCE, RIGHT_REFERENCE) : null;
    final McpConnection incoming = fixtureConnection("fixture-value", RIGHT_REFERENCE);

    assertRejectedBeforeProviderAccess(fixture, incoming, original);
  }

  @ParameterizedTest
  @NullAndEmptySource
  void kubernetesRejectsClearingAmbiguousSlotsBeforeProviderAccess(String clearValue) {
    final KubernetesValidationFixture fixture = kubernetesValidationFixture();
    final McpConnection original = fixtureConnection(LEFT_REFERENCE, RIGHT_REFERENCE);
    final McpConnection incoming = fixtureConnection(clearValue, RIGHT_REFERENCE);

    assertRejectedBeforeProviderAccess(fixture, incoming, original);
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void kubernetesAllowsAlreadyAbsentCredentialsInAmbiguousSlots(boolean update) {
    final KubernetesValidationFixture fixture = kubernetesValidationFixture();
    final McpConnection original = update ? fixtureConnection(null, null) : null;
    final McpConnection incoming = fixtureConnection(null, null);
    incoming.getServers().getFirst().setUrl("https://edited.example.com/mcp");

    validateFixtureServiceWrite(fixture, incoming, original);
    final McpConnection encrypted = encryptFixtureConnection(fixture, incoming, original);

    assertNull(referenceOf(encrypted, LEFT_SERVER));
    assertNull(referenceOf(encrypted, RIGHT_SERVER));
    verifyNoInteractions(fixture.api());
  }

  @Test
  void kubernetesAllowsAnAbsentCredentialBesideAnUnchangedSavedReference() {
    final KubernetesValidationFixture fixture = kubernetesValidationFixture();
    final McpConnection original = fixtureConnection(null, RIGHT_REFERENCE);
    final McpConnection incoming = fixtureConnection(null, RIGHT_REFERENCE);
    incoming.getServers().getFirst().setUrl("https://edited.example.com/mcp");

    validateFixtureServiceWrite(fixture, incoming, original);
    final McpConnection encrypted = encryptFixtureConnection(fixture, incoming, original);

    assertNull(referenceOf(encrypted, LEFT_SERVER));
    assertEquals(RIGHT_REFERENCE, referenceOf(encrypted, RIGHT_SERVER));
    verifyNoInteractions(fixture.api());
  }

  @Test
  void kubernetesKeepsMaskedCredentialsInAmbiguousSlots() {
    final KubernetesValidationFixture fixture = kubernetesValidationFixture();
    final McpConnection original = fixtureConnection(LEFT_REFERENCE, RIGHT_REFERENCE);
    final McpConnection masked =
        fixtureConnection(PasswordEntityMasker.PASSWORD_MASK, PasswordEntityMasker.PASSWORD_MASK);
    final EntityMasker previousMasker = EntityMaskerFactory.getEntityMasker();
    try {
      final Object restored =
          EntityMaskerFactory.createEntityMasker()
              .unmaskServiceConnectionConfig(masked, original, "Mcp", ServiceType.MCP);
      final McpConnection preserved = encryptFixtureConnection(fixture, restored, original);

      assertEquals(LEFT_REFERENCE, referenceOf(preserved, LEFT_SERVER));
      assertEquals(RIGHT_REFERENCE, referenceOf(preserved, RIGHT_SERVER));
      verifyNoInteractions(fixture.api());
    } finally {
      EntityMaskerFactory.setEntityMasker(previousMasker);
    }
  }

  @Test
  void hardDeleteRemovesEveryTrackedWriteFromAnAmbiguousInventory() {
    final InMemorySecretsManager vault = inMemoryVault();
    final SecretMapOwnership ownership = new SecretMapOwnership(mockExtensionDao(), vault);
    final String root = vault.buildSecretId(true, ServiceType.MCP.value(), SERVICE);
    final UUID owner = UUID.randomUUID();
    final SecretMapOwnership.WriteContext<Object> write =
        SecretMapOwnership.WriteContext.untracked(null);
    vault.encryptServiceConnectionConfigForWrite(
        fixtureConnection("fixture-value-left", "fixture-value-right"),
        "Mcp",
        SERVICE,
        ServiceType.MCP,
        write);
    assertEquals(2, vault.getSecretsMap().size());

    final String borrowed = root + "/borrowed";
    final Set<String> references = new HashSet<>(vault.getSecretsMap().keySet());
    references.add(borrowed);
    vault.upsertSecret(borrowed, "fixture-borrowed");
    final SecretsManager.SecretInventory stored =
        new SecretsManager.SecretInventory(
            root,
            Set.of(),
            Set.of(),
            Set.of(),
            Set.of(),
            references,
            Map.of(SHARED_SLOT, references));

    ownership.recordWrite(owner, null, stored, write);
    ownership.removeOwner(owner, stored);
    ownership.clean(root);

    assertEquals(Map.of(borrowed, "fixture-borrowed"), vault.getSecretsMap());
  }

  private static void assertRejectedBeforeProviderAccess(
      KubernetesValidationFixture fixture, McpConnection incoming, McpConnection original) {
    final SecretsManagerException preflightRejection =
        assertThrows(
            SecretsManagerException.class,
            () -> validateFixtureServiceWrite(fixture, incoming, original));
    assertEquals(400, preflightRejection.getResponse().getStatus());

    final SecretsManagerException rejected =
        assertThrows(
            SecretsManagerException.class,
            () -> encryptFixtureConnection(fixture, incoming, original));
    assertEquals(400, rejected.getResponse().getStatus());
    assertTrue(rejected.getMessage().contains("Shorten or rename"));
    verifyNoInteractions(fixture.api());
  }

  private static void validateFixtureServiceWrite(
      KubernetesValidationFixture fixture, McpConnection incoming, McpConnection original) {
    final UUID id = UUID.randomUUID();
    fixture
        .manager()
        .validateServiceSecretWrite(
            mcpService(id, incoming.getServers()),
            original == null ? null : mcpService(id, original.getServers()),
            ServiceType.MCP);
  }

  private static McpConnection encryptFixtureConnection(
      KubernetesValidationFixture fixture, Object incoming, McpConnection original) {
    return (McpConnection)
        fixture
            .manager()
            .encryptServiceConnectionConfig(incoming, original, "Mcp", SERVICE, ServiceType.MCP);
  }

  private static McpConnection fixtureConnection(String leftValue, String rightValue) {
    return new McpConnection()
        .withServers(List.of(server(LEFT_SERVER, leftValue), server(RIGHT_SERVER, rightValue)));
  }

  private static KubernetesValidationFixture kubernetesValidationFixture() {
    final Parameters params = new Parameters();
    params.setAdditionalProperty("skipInit", "true");
    final KubernetesSecretsManager manager =
        spy(
            KubernetesSecretsManager.getInstance(
                new SecretsManager.SecretsConfig(CLUSTER, "prefix", List.of(), params)));
    final CoreV1Api api = mock(CoreV1Api.class);
    manager.setApiClient(api);
    final String root = manager.buildSecretId(true, ServiceType.MCP.value(), SERVICE);
    final String sharedElement = manager.buildSecretId(false, root, "servers", SHARED_SLOT);
    doReturn(sharedElement).when(manager).buildSecretId(false, root, "servers", LEFT_SERVER);
    doReturn(sharedElement).when(manager).buildSecretId(false, root, "servers", RIGHT_SERVER);
    return new KubernetesValidationFixture(manager, api);
  }

  private record KubernetesValidationFixture(KubernetesSecretsManager manager, CoreV1Api api) {}

  @Test
  void kubernetesLongServerNameUsesCompactFreshIdWithoutTruncatingSuffix() throws Exception {
    Parameters params = new Parameters();
    params.setAdditionalProperty("skipInit", "true");
    KubernetesSecretsManager k8s =
        KubernetesSecretsManager.getInstance(
            new SecretsManager.SecretsConfig(CLUSTER, "prefix", List.of(), params));
    Map<String, String> k8sStore = new HashMap<>();
    CoreV1Api api = mock(CoreV1Api.class);
    k8s.setApiClient(api);
    k8s.setNamespace("default");

    when(api.readNamespacedSecret(anyString(), anyString()))
        .thenAnswer(
            call -> {
              String name = call.getArgument(0);
              CoreV1Api.APIreadNamespacedSecretRequest req =
                  mock(CoreV1Api.APIreadNamespacedSecretRequest.class);
              when(req.execute())
                  .thenAnswer(
                      unused -> {
                        String val = k8sStore.get(name);
                        if (val == null) {
                          throw new io.kubernetes.client.openapi.ApiException(404, "not found");
                        }
                        return new V1Secret()
                            .data(Map.of("value", val.getBytes(StandardCharsets.UTF_8)));
                      });
              return req;
            });
    when(api.createNamespacedSecret(anyString(), any(V1Secret.class)))
        .thenAnswer(
            call -> {
              V1Secret secret = call.getArgument(1);
              CoreV1Api.APIcreateNamespacedSecretRequest req =
                  mock(CoreV1Api.APIcreateNamespacedSecretRequest.class);
              when(req.execute())
                  .thenAnswer(
                      unused -> {
                        k8sStore.put(
                            secret.getMetadata().getName(),
                            new String(secret.getData().get("value"), StandardCharsets.UTF_8));
                        return secret;
                      });
              return req;
            });

    String longName = "k".repeat(210);
    McpConnection created =
        (McpConnection)
            k8s.encryptServiceConnectionConfig(
                new McpConnection().withServers(List.of(server(longName, "k8s-1"))),
                null,
                "Mcp",
                SERVICE,
                ServiceType.MCP);
    McpConnection reused =
        (McpConnection)
            k8s.encryptServiceConnectionConfig(
                new McpConnection()
                    .withServers(
                        List.of(
                            copy(created.getServers().getFirst()).withName("other"),
                            server(longName, "k8s-2"))),
                created,
                "Mcp",
                SERVICE,
                ServiceType.MCP);
    String otherRef = referenceOf(reused, "other");
    String freshRef = referenceOf(reused, longName);
    String freshName = freshRef.substring(SecretsManager.SECRET_FIELD_PREFIX.length());
    assertNotEquals(otherRef, freshRef);
    assertTrue(freshName.length() <= k8s.maxSecretIdLength());
    assertEquals("k8s-1", k8s.getSecretValue(otherRef));
    assertEquals("k8s-2", k8s.getSecretValue(freshRef));
  }

  @Test
  void kubernetesRollbackPreservesLegacyCollidingCredentialsWhenOneMemberIsRemoved()
      throws Exception {
    Map<String, String> k8sStore = new HashMap<>();
    KubernetesSecretsManager k8s = mockKubernetesSecretsManager(k8sStore);

    SecretsManagerFactory.setSecretsManager(k8s);
    // Two distinct server names whose long prefixes truncate to the same 253-char Kubernetes name
    // without being hashed by ReflectionUtil (their cleaned names stay distinct).
    String alphaServer = "s".repeat(220) + "alpha";
    String betaServer = "s".repeat(220) + "beta";
    String root = k8s.buildSecretId(true, ServiceType.MCP.value(), SERVICE);
    String sharedSlot =
        k8s.buildSecretId(false, k8s.buildSecretId(false, root, "servers", alphaServer), "apikey");
    assertEquals(
        sharedSlot,
        k8s.buildSecretId(false, k8s.buildSecretId(false, root, "servers", betaServer), "apikey"));
    String freshSlot =
        k8s.buildSecretId(
            false, root, k8s.compactFieldTag(sharedSlot), SecretKeyEncoding.freshSuffix());

    // Case 1: legacy config with [freshSlot, sharedSlot]; removing betaServer and changing or
    // clearing alphaServer must not overwrite or delete sharedSlot before commit.
    k8sStore.put(freshSlot, "alpha-original");
    k8sStore.put(sharedSlot, "beta-original");
    UUID id = UUID.randomUUID();
    McpService legacy =
        mcpService(
            id,
            List.of(
                server(alphaServer, SecretsManager.SECRET_FIELD_PREFIX + freshSlot),
                server(betaServer, SecretsManager.SECRET_FIELD_PREFIX + sharedSlot)));
    AtomicReference<String> committedJson = new AtomicReference<>(JsonUtils.pojoToJson(legacy));
    CollectionDAO.McpServiceDAO dao = mockMcpDao(committedJson);
    McpTestRepository repository = new McpTestRepository(dao);
    doThrow(new IllegalStateException("DB write failed"))
        .when(dao)
        .update(any(UUID.class), anyString(), anyString());

    McpService editSurvivor = mcpService(id, List.of(server(alphaServer, "alpha-replacement")));
    assertThrows(IllegalStateException.class, () -> repository.storeEntity(editSurvivor, true));

    McpConnection afterEditRollback =
        configOf(JsonUtils.readValue(committedJson.get(), McpService.class));
    assertEquals(
        SecretsManager.SECRET_FIELD_PREFIX + freshSlot,
        referenceOf(afterEditRollback, alphaServer));
    assertEquals(
        SecretsManager.SECRET_FIELD_PREFIX + sharedSlot,
        referenceOf(afterEditRollback, betaServer));
    assertEquals(
        Map.of(freshSlot, "alpha-original", sharedSlot, "beta-original"),
        k8sStore,
        "Edit rollback must delete the staged secret and preserve both legacy Kubernetes secrets");

    McpService clearSurvivor = mcpService(id, List.of(server(alphaServer, "")));
    assertThrows(IllegalStateException.class, () -> repository.storeEntity(clearSurvivor, true));

    McpConnection afterClearRollback =
        configOf(JsonUtils.readValue(committedJson.get(), McpService.class));
    assertEquals(
        SecretsManager.SECRET_FIELD_PREFIX + freshSlot,
        referenceOf(afterClearRollback, alphaServer));
    assertEquals(
        SecretsManager.SECRET_FIELD_PREFIX + sharedSlot,
        referenceOf(afterClearRollback, betaServer));
    assertEquals(
        Map.of(freshSlot, "alpha-original", sharedSlot, "beta-original"),
        k8sStore,
        "Clear rollback must preserve both legacy Kubernetes secrets and their values");

    // Case 2: both legacy members point to sharedSlot; removing one and editing or clearing the
    // survivor must stage/defer rather than mutating or deleting sharedSlot before commit.
    k8sStore.clear();
    k8sStore.put(sharedSlot, "shared-legacy-value");
    McpService sharedLegacy =
        mcpService(
            id,
            List.of(
                server(alphaServer, SecretsManager.SECRET_FIELD_PREFIX + sharedSlot),
                server(betaServer, SecretsManager.SECRET_FIELD_PREFIX + sharedSlot)));
    committedJson.set(JsonUtils.pojoToJson(sharedLegacy));

    McpService editSharedSurvivor =
        mcpService(id, List.of(server(alphaServer, "shared-replacement")));
    assertThrows(
        IllegalStateException.class, () -> repository.storeEntity(editSharedSurvivor, true));

    McpConnection afterSharedEditRollback =
        configOf(JsonUtils.readValue(committedJson.get(), McpService.class));
    assertEquals(
        SecretsManager.SECRET_FIELD_PREFIX + sharedSlot,
        referenceOf(afterSharedEditRollback, alphaServer));
    assertEquals(
        SecretsManager.SECRET_FIELD_PREFIX + sharedSlot,
        referenceOf(afterSharedEditRollback, betaServer));
    assertEquals(
        Map.of(sharedSlot, "shared-legacy-value"),
        k8sStore,
        "Edit rollback must preserve the shared legacy Kubernetes secret value");

    McpService clearSharedSurvivor = mcpService(id, List.of(server(alphaServer, "")));
    assertThrows(
        IllegalStateException.class, () -> repository.storeEntity(clearSharedSurvivor, true));
    assertEquals(
        Map.of(sharedSlot, "shared-legacy-value"),
        k8sStore,
        "Clear rollback must preserve the shared legacy Kubernetes secret value");

    // Case 3: reverse order [sharedSlot, freshSlot]; removing betaServer and editing/clearing
    // alphaServer must also stage/defer so rollback preserves both saved references and values.
    k8sStore.clear();
    k8sStore.put(sharedSlot, "alpha-default");
    k8sStore.put(freshSlot, "beta-fresh");
    McpService reverseLegacy =
        mcpService(
            id,
            List.of(
                server(alphaServer, SecretsManager.SECRET_FIELD_PREFIX + sharedSlot),
                server(betaServer, SecretsManager.SECRET_FIELD_PREFIX + freshSlot)));
    committedJson.set(JsonUtils.pojoToJson(reverseLegacy));

    McpService reverseEdit =
        mcpService(id, List.of(server(alphaServer, "alpha-reverse-replacement")));
    assertThrows(IllegalStateException.class, () -> repository.storeEntity(reverseEdit, true));
    McpConnection afterReverseEditRollback =
        configOf(JsonUtils.readValue(committedJson.get(), McpService.class));
    assertEquals(
        SecretsManager.SECRET_FIELD_PREFIX + sharedSlot,
        referenceOf(afterReverseEditRollback, alphaServer));
    assertEquals(
        SecretsManager.SECRET_FIELD_PREFIX + freshSlot,
        referenceOf(afterReverseEditRollback, betaServer));
    assertEquals(
        Map.of(sharedSlot, "alpha-default", freshSlot, "beta-fresh"),
        k8sStore,
        "Reverse-order edit rollback must preserve both legacy Kubernetes secrets");

    McpService reverseClear = mcpService(id, List.of(server(alphaServer, "")));
    assertThrows(IllegalStateException.class, () -> repository.storeEntity(reverseClear, true));
    assertEquals(
        Map.of(sharedSlot, "alpha-default", freshSlot, "beta-fresh"),
        k8sStore,
        "Reverse-order clear rollback must preserve both legacy Kubernetes secrets");

    // Case 4: when the save succeeds, the surviving member points to its new staged secret and
    // post-commit cleanup retires the unreferenced legacy deterministic key.
    CollectionDAO.McpServiceDAO succeedingDao = mockMcpDao(committedJson);
    McpTestRepository succeedingRepo = new McpTestRepository(succeedingDao);
    McpService committedUpdate =
        mcpService(id, List.of(server(alphaServer, "alpha-committed-replacement")));
    succeedingRepo.storeEntity(committedUpdate, true);
    McpConnection afterCommit =
        configOf(JsonUtils.readValue(committedJson.get(), McpService.class));
    assertEquals(1, afterCommit.getServers().size());
    assertEquals("alpha-committed-replacement", resolveKey(k8s, afterCommit, alphaServer));
    assertNotEquals(
        SecretsManager.SECRET_FIELD_PREFIX + sharedSlot, referenceOf(afterCommit, alphaServer));
    assertFalse(
        k8sStore.containsKey(sharedSlot),
        "Committed staged replacement must retire the old unreferenced Kubernetes secret");

    // Case 5: successful clear of two colliding entries retains the shared secret while another
    // server still references it, and removes the old Kubernetes key once that last reference goes.
    k8sStore.clear();
    k8sStore.put(sharedSlot, "shared-legacy-value");
    McpService sharedWithAlias =
        mcpService(
            id,
            List.of(
                server(alphaServer, SecretsManager.SECRET_FIELD_PREFIX + sharedSlot),
                server(betaServer, SecretsManager.SECRET_FIELD_PREFIX + sharedSlot),
                server("gamma", SecretsManager.SECRET_FIELD_PREFIX + sharedSlot)));
    committedJson.set(JsonUtils.pojoToJson(sharedWithAlias));
    CollectionDAO.McpServiceDAO clearAliasDao = mockMcpDao(committedJson);
    McpTestRepository clearAliasRepo = new McpTestRepository(clearAliasDao);

    clearAliasRepo.storeEntity(
        mcpService(
            id,
            List.of(
                server(alphaServer, ""),
                server("gamma", SecretsManager.SECRET_FIELD_PREFIX + sharedSlot))),
        true);
    McpConnection afterFirstClear =
        configOf(JsonUtils.readValue(committedJson.get(), McpService.class));
    assertNull(referenceOf(afterFirstClear, alphaServer));
    assertEquals("shared-legacy-value", resolveKey(k8s, afterFirstClear, "gamma"));
    assertEquals(
        Map.of(sharedSlot, "shared-legacy-value"),
        k8sStore,
        "Clearing one colliding survivor must keep the shared Kubernetes key while gamma references it");

    clearAliasRepo.storeEntity(
        mcpService(id, List.of(server(alphaServer, null), server("gamma", ""))), true);
    McpConnection afterLastClear =
        configOf(JsonUtils.readValue(committedJson.get(), McpService.class));
    assertNull(referenceOf(afterLastClear, "gamma"));
    assertFalse(
        k8sStore.containsKey(sharedSlot),
        "Removing the last reference must retire the old shared Kubernetes secret");

    // Case 6: direct successful clear (both empty string and unset null) when removing one
    // colliding entry and clearing the survivor removes the old Kubernetes key after commit.
    for (String clearValue : Arrays.asList("", null)) {
      k8sStore.clear();
      k8sStore.put(sharedSlot, "shared-legacy-value");
      committedJson.set(JsonUtils.pojoToJson(sharedLegacy));
      CollectionDAO.McpServiceDAO directClearDao = mockMcpDao(committedJson);
      McpTestRepository directClearRepo = new McpTestRepository(directClearDao);

      directClearRepo.storeEntity(mcpService(id, List.of(server(alphaServer, clearValue))), true);
      McpConnection afterDirectClear =
          configOf(JsonUtils.readValue(committedJson.get(), McpService.class));
      assertEquals(1, afterDirectClear.getServers().size());
      assertNull(referenceOf(afterDirectClear, alphaServer));
      assertFalse(
          k8sStore.containsKey(sharedSlot),
          "Committed clear must retire the old shared Kubernetes key once no reference remains");
    }
  }

  @Test
  void kubernetesDeferredClearChecksCrossServiceReferencesBeforeDeleting() throws Exception {
    final Map<String, String> k8sStore = new HashMap<>();
    final KubernetesSecretsManager k8s = mockKubernetesSecretsManager(k8sStore);
    SecretsManagerFactory.setSecretsManager(k8s);

    final String alphaServer = "s".repeat(220) + "alpha";
    final String betaServer = "s".repeat(220) + "beta";
    final String ownerRoot = k8s.buildSecretId(true, ServiceType.MCP.value(), SERVICE);
    final String sharedSlot =
        k8s.buildSecretId(
            false, k8s.buildSecretId(false, ownerRoot, "servers", alphaServer), "apikey");
    final String userExternal = "user-managed-k8s-secret";
    k8sStore.put(sharedSlot, "shared-cross-service-value");
    k8sStore.put(userExternal, "user-owned-value");

    final UUID ownerId = UUID.randomUUID();
    final UUID readerId = UUID.randomUUID();
    final UUID userOwnerId = UUID.randomUUID();
    final Map<UUID, String> committedById = new HashMap<>();
    committedById.put(
        ownerId,
        JsonUtils.pojoToJson(
            mcpService(
                ownerId,
                SERVICE,
                List.of(
                    server(alphaServer, SecretsManager.SECRET_FIELD_PREFIX + sharedSlot),
                    server(betaServer, SecretsManager.SECRET_FIELD_PREFIX + sharedSlot)))));
    committedById.put(
        readerId,
        JsonUtils.pojoToJson(
            mcpService(
                readerId,
                "mcp-reader",
                List.of(server("reader", SecretsManager.SECRET_FIELD_PREFIX + sharedSlot)))));

    final CollectionDAO.McpServiceDAO dao = mockScanningMcpDao(committedById);
    final McpTestRepository repository = new McpTestRepository(dao);
    registerEmptyRepositoriesForReferenceScan();

    // Clearing the colliding survivor while another service references sharedSlot must keep it.
    repository.storeEntity(mcpService(ownerId, SERVICE, List.of(server(alphaServer, ""))), true);
    final McpConnection ownerAfterClear =
        configOf(JsonUtils.readValue(committedById.get(ownerId), McpService.class));
    assertNull(referenceOf(ownerAfterClear, alphaServer));
    assertEquals(
        "shared-cross-service-value",
        k8sStore.get(sharedSlot),
        "Cross-service reference must protect the retired Kubernetes key until released");

    // Re-adding a plaintext secret on alphaServer while readerId still holds the deferred
    // sharedSlot must stage a fresh key instead of overwriting readerId's live secret.
    repository.storeEntity(
        mcpService(ownerId, SERVICE, List.of(server(alphaServer, "alpha-readded-value"))), true);
    final McpConnection ownerAfterReadd =
        configOf(JsonUtils.readValue(committedById.get(ownerId), McpService.class));
    final String readdedRef = referenceOf(ownerAfterReadd, alphaServer);
    assertNotEquals(SecretsManager.SECRET_FIELD_PREFIX + sharedSlot, readdedRef);
    assertEquals("alpha-readded-value", resolveKey(k8s, ownerAfterReadd, alphaServer));
    assertEquals(
        "shared-cross-service-value",
        k8sStore.get(sharedSlot),
        "Writing a new value to a cleared slot must not overwrite a deferred key held by another service");

    // Once the other service releases the last reference, post-commit cleanup retires sharedSlot
    // while keeping alphaServer's fresh secret intact.
    repository.storeEntity(mcpService(readerId, "mcp-reader", List.of(server("reader", ""))), true);
    final McpConnection readerAfterClear =
        configOf(JsonUtils.readValue(committedById.get(readerId), McpService.class));
    assertNull(referenceOf(readerAfterClear, "reader"));
    assertFalse(
        k8sStore.containsKey(sharedSlot),
        "Releasing the last cross-service reference must retire the old Kubernetes key");
    assertEquals("alpha-readded-value", resolveKey(k8s, ownerAfterReadd, alphaServer));

    // A user-supplied secret at a cleared colliding slot must never be deleted.
    repository.storeEntity(
        mcpService(
            userOwnerId,
            "mcp-user",
            List.of(
                server(alphaServer, SecretsManager.SECRET_FIELD_PREFIX + userExternal),
                server(betaServer, SecretsManager.SECRET_FIELD_PREFIX + userExternal))),
        false);
    repository.storeEntity(
        mcpService(userOwnerId, "mcp-user", List.of(server(alphaServer, ""))), true);
    assertEquals(
        "user-owned-value",
        k8sStore.get(userExternal),
        "Clearing a colliding entry holding a user-supplied secret must leave it untouched");
  }

  @Test
  void kubernetesTrackedEmptyClearDefersDeletionForRollbackUnownedAndCrossServiceRefs()
      throws Exception {
    final Map<String, String> k8sStore = new HashMap<>();
    final KubernetesSecretsManager k8s = mockKubernetesSecretsManager(k8sStore);
    SecretsManagerFactory.setSecretsManager(k8s);

    final Map<UUID, String> committedById = new HashMap<>();
    final CollectionDAO.McpServiceDAO dao = mockScanningMcpDao(committedById);
    final McpTestRepository repository = new McpTestRepository(dao);
    registerEmptyRepositoriesForReferenceScan();

    // 1. Tracked empty clear on a non-colliding field must keep the committed secret on rollback.
    final UUID rollbackId = UUID.randomUUID();
    repository.storeEntity(
        mcpService(rollbackId, "mcp-rollback-solo", List.of(server("solo", "solo-initial"))),
        false);
    final String rollbackRef =
        referenceOf(
            configOf(JsonUtils.readValue(committedById.get(rollbackId), McpService.class)), "solo");
    final String rollbackKey = rollbackRef.substring(SecretsManager.SECRET_FIELD_PREFIX.length());
    assertEquals("solo-initial", k8sStore.get(rollbackKey));

    doThrow(new IllegalStateException("DB write failed"))
        .when(dao)
        .update(eq(rollbackId), anyString(), anyString());
    assertThrows(
        IllegalStateException.class,
        () ->
            repository.storeEntity(
                mcpService(rollbackId, "mcp-rollback-solo", List.of(server("solo", ""))), true));
    assertEquals(
        "solo-initial",
        k8sStore.get(rollbackKey),
        "Rolled-back empty clear on a non-colliding list field must keep the committed secret");

    // 2. Tracked empty clear must never delete a user-supplied secret sitting at the default id.
    final UUID userDefaultId = UUID.randomUUID();
    final String userService = "mcp-user-default";
    final String userRoot = k8s.buildSecretId(true, ServiceType.MCP.value(), userService);
    final String userDefaultKey =
        k8s.buildSecretId(false, k8s.buildSecretId(false, userRoot, "servers", "solo"), "apikey");
    k8sStore.put(userDefaultKey, "user-supplied-at-default");
    repository.storeEntity(
        mcpService(
            userDefaultId,
            userService,
            List.of(server("solo", SecretsManager.SECRET_FIELD_PREFIX + userDefaultKey))),
        false);
    repository.storeEntity(
        mcpService(userDefaultId, userService, List.of(server("solo", ""))), true);
    assertEquals(
        "user-supplied-at-default",
        k8sStore.get(userDefaultKey),
        "Empty clear must not delete an unowned user-supplied secret at the default list id");

    // 3. Tracked empty clear on a non-colliding owned secret referenced by another service must
    // defer deletion until the other service releases it.
    final UUID ownerId = UUID.randomUUID();
    final UUID readerId = UUID.randomUUID();
    repository.storeEntity(
        mcpService(ownerId, "mcp-shared-solo", List.of(server("solo", "shared-solo-value"))),
        false);
    final String sharedRef =
        referenceOf(
            configOf(JsonUtils.readValue(committedById.get(ownerId), McpService.class)), "solo");
    final String sharedKey = sharedRef.substring(SecretsManager.SECRET_FIELD_PREFIX.length());
    repository.storeEntity(
        mcpService(readerId, "mcp-shared-reader", List.of(server("reader", sharedRef))), false);

    repository.storeEntity(
        mcpService(ownerId, "mcp-shared-solo", List.of(server("solo", ""))), true);
    assertEquals(
        "shared-solo-value",
        k8sStore.get(sharedKey),
        "Non-colliding empty clear must retain a secret still referenced by another service");

    repository.storeEntity(
        mcpService(readerId, "mcp-shared-reader", List.of(server("reader", ""))), true);
    assertFalse(
        k8sStore.containsKey(sharedKey),
        "Releasing the last cross-service reference must retire the deferred non-colliding secret");
  }

  @Test
  void kubernetesPendingCleanupKeysStayExternallyHeldBeforePostCommitCleanRuns() throws Exception {
    final Map<String, String> k8sStore = new HashMap<>();
    final KubernetesSecretsManager k8s = mockKubernetesSecretsManager(k8sStore);
    SecretsManagerFactory.setSecretsManager(k8s);

    final Map<UUID, String> committedById = new HashMap<>();
    final CollectionDAO.McpServiceDAO dao = mockScanningMcpDao(committedById);
    final McpTestRepository repository = new McpTestRepository(dao);
    registerEmptyRepositoriesForReferenceScan();

    // 1. Clear + re-add before post-commit cleanup runs while another service still holds the key.
    final UUID ownerId = UUID.randomUUID();
    final UUID readerId = UUID.randomUUID();
    final String ownerName = "mcp-pending-clear";
    repository.storeEntity(
        mcpService(ownerId, ownerName, List.of(server("alpha", "shared-before-clean"))), false);
    final String sharedRef =
        referenceOf(
            configOf(JsonUtils.readValue(committedById.get(ownerId), McpService.class)), "alpha");
    final String sharedKey = sharedRef.substring(SecretsManager.SECRET_FIELD_PREFIX.length());
    repository.storeEntity(
        mcpService(readerId, "mcp-pending-clear-reader", List.of(server("reader", sharedRef))),
        false);

    final List<Runnable> deferredClearActions;
    PostCommitActionQueue.begin();
    try {
      repository.storeEntity(mcpService(ownerId, ownerName, List.of(server("alpha", ""))), true);
      repository.storeEntity(
          mcpService(ownerId, ownerName, List.of(server("alpha", "readded-before-clean"))), true);
      deferredClearActions = PostCommitActionQueue.drain();
    } finally {
      PostCommitActionQueue.clear();
    }

    final McpConnection ownerAfterReadd =
        configOf(JsonUtils.readValue(committedById.get(ownerId), McpService.class));
    assertNotEquals(
        sharedRef,
        referenceOf(ownerAfterReadd, "alpha"),
        "Re-adding before post-commit cleanup runs must stage a fresh key instead of overwriting");
    assertEquals(
        "shared-before-clean",
        k8sStore.get(sharedKey),
        "Cross-service secret must remain untouched when owner re-adds before cleanup");
    assertEquals("readded-before-clean", resolveKey(k8s, ownerAfterReadd, "alpha"));

    PostCommitActionQueue.run(deferredClearActions);
    assertEquals(
        "shared-before-clean",
        k8sStore.get(sharedKey),
        "Running delayed cleanup must still defer deletion while another service holds the key");
    assertEquals("readded-before-clean", resolveKey(k8s, ownerAfterReadd, "alpha"));

    repository.storeEntity(
        mcpService(readerId, "mcp-pending-clear-reader", List.of(server("reader", ""))), true);
    assertFalse(
        k8sStore.containsKey(sharedKey),
        "Releasing the last cross-service reference must retire the previously pending key");
    assertEquals("readded-before-clean", resolveKey(k8s, ownerAfterReadd, "alpha"));

    // 2. Hard-delete (removeOwner) + same-name recreate before post-commit cleanup runs while
    // another service still holds the deleted owner's key.
    final UUID deletedOwnerId = UUID.randomUUID();
    final UUID recreatedOwnerId = UUID.randomUUID();
    final UUID recreateReaderId = UUID.randomUUID();
    final String recreatedName = "mcp-pending-recreate";
    repository.storeEntity(
        mcpService(
            deletedOwnerId, recreatedName, List.of(server("alpha", "deleted-owner-shared-key"))),
        false);
    final McpService deletedOwner =
        JsonUtils.readValue(committedById.get(deletedOwnerId), McpService.class);
    final String deletedRef = referenceOf(configOf(deletedOwner), "alpha");
    final String deletedKey = deletedRef.substring(SecretsManager.SECRET_FIELD_PREFIX.length());
    repository.storeEntity(
        mcpService(
            recreateReaderId, "mcp-pending-recreate-reader", List.of(server("reader", deletedRef))),
        false);

    // Commit removeOwner without running clean yet, mirroring the window between the two
    // transactions in ServiceEntityRepository.scheduleSecretDeletion.
    committedById.remove(deletedOwnerId);
    final SecretsManager.SecretInventory deletedInventory =
        k8s.secretInventory(deletedOwner, ServiceType.MCP);
    new SecretMapOwnership(Entity.getCollectionDAO().entityExtensionDAO(), k8s)
        .removeOwner(deletedOwnerId, deletedInventory);

    final List<Runnable> deferredRecreateActions;
    PostCommitActionQueue.begin();
    try {
      repository.storeEntity(
          mcpService(
              recreatedOwnerId, recreatedName, List.of(server("alpha", "recreated-before-clean"))),
          false);
      deferredRecreateActions = PostCommitActionQueue.drain();
    } finally {
      PostCommitActionQueue.clear();
    }

    final McpConnection recreatedAfterCreate =
        configOf(JsonUtils.readValue(committedById.get(recreatedOwnerId), McpService.class));
    assertNotEquals(
        deletedRef,
        referenceOf(recreatedAfterCreate, "alpha"),
        "Recreating a same-name service before cleanup runs must stage a fresh key");
    assertEquals(
        "deleted-owner-shared-key",
        k8sStore.get(deletedKey),
        "Cross-service secret must remain untouched when a same-name service is recreated early");
    assertEquals("recreated-before-clean", resolveKey(k8s, recreatedAfterCreate, "alpha"));

    PostCommitActionQueue.run(deferredRecreateActions);
    assertEquals("deleted-owner-shared-key", k8sStore.get(deletedKey));
    assertEquals("recreated-before-clean", resolveKey(k8s, recreatedAfterCreate, "alpha"));

    repository.storeEntity(
        mcpService(recreateReaderId, "mcp-pending-recreate-reader", List.of(server("reader", ""))),
        true);
    assertFalse(
        k8sStore.containsKey(deletedKey),
        "Releasing the cross-service reference must retire the deleted owner's pending key");
    assertEquals("recreated-before-clean", resolveKey(k8s, recreatedAfterCreate, "alpha"));
  }

  @Test
  void databaseSecretsManagerAndPreparePathStayUnaffected() {
    DBSecretsManager db =
        DBSecretsManager.getInstance(
            SecretsManagerProvider.DB,
            new SecretsManager.SecretsConfig(CLUSTER, null, List.of(), null));
    McpConnection dbCreated =
        (McpConnection)
            db.encryptServiceConnectionConfig(
                new McpConnection().withServers(List.of(server("alpha", "db-1"))),
                null,
                "Mcp",
                SERVICE,
                ServiceType.MCP);
    McpConnection dbReused =
        (McpConnection)
            db.encryptServiceConnectionConfig(
                new McpConnection()
                    .withServers(
                        List.of(
                            copy(dbCreated.getServers().getFirst()).withName("beta"),
                            server("alpha", "db-2"))),
                dbCreated,
                "Mcp",
                SERVICE,
                ServiceType.MCP);
    assertEquals("db-1", referenceOf(dbReused, "beta"));
    assertEquals("db-2", referenceOf(dbReused, "alpha"));

    InMemorySecretsManager vault = inMemoryVault();
    McpConnection prepared =
        (McpConnection)
            vault.prepareServiceConnectionConfig(
                new McpConnection()
                    .withServers(
                        List.of(
                            server(
                                "beta", "secret:/openmetadata/mcp/mcp-edge/servers/alpha/apikey"),
                            server("alpha", "staged-key"))),
                "Mcp",
                SERVICE,
                ServiceType.MCP);
    assertTrue(vault.getSecretsMap().isEmpty());
    assertEquals("staged-key", referenceOf(prepared, "alpha"));
  }

  private static InMemorySecretsManager inMemoryVault() {
    return new InMemorySecretsManager(
        new SecretsManager.SecretsConfig(CLUSTER, null, List.of(), null));
  }

  private static McpServerConfig server(String name, String apiKey) {
    return new McpServerConfig()
        .withName(name)
        .withUrl("https://" + name + ".example.com/mcp")
        .withApiKey(apiKey);
  }

  private static McpServerConfig copy(McpServerConfig server) {
    return JsonUtils.deepCopy(server, McpServerConfig.class);
  }

  private static McpService mcpService(UUID id, List<McpServerConfig> servers) {
    return mcpService(id, SERVICE, servers);
  }

  private static McpService mcpService(UUID id, String name, List<McpServerConfig> servers) {
    return new McpService()
        .withId(id)
        .withName(name)
        .withFullyQualifiedName(name)
        .withServiceType(McpServiceType.Mcp)
        .withConnection(
            new org.openmetadata.schema.type.McpConnection()
                .withConfig(new McpConnection().withServers(servers)));
  }

  private static McpConnection configOf(McpService service) {
    return JsonUtils.convertValue(service.getConnection().getConfig(), McpConnection.class);
  }

  private static String referenceOf(McpConnection connection, String name) {
    String apiKey =
        connection.getServers().stream()
            .filter(server -> name.equals(server.getName()))
            .findFirst()
            .orElseThrow()
            .getApiKey();
    return Fernet.isTokenized(apiKey) ? Fernet.getInstance().decrypt(apiKey) : apiKey;
  }

  private static String resolveKey(
      ExternalSecretsManager vault, McpConnection connection, String name) {
    return vault.getSecretValue(referenceOf(connection, name));
  }

  private static EntityExtensionDAO mockExtensionDao() {
    EntityExtensionDAO dao = mock(EntityExtensionDAO.class);
    Map<UUID, String> rows = new HashMap<>();
    when(dao.getExtension(any(), anyString())).thenAnswer(call -> rows.get(call.getArgument(0)));
    when(dao.getExtensionForUpdate(any(), anyString()))
        .thenAnswer(call -> rows.get(call.getArgument(0)));
    doAnswer(
            call -> {
              rows.put(call.getArgument(0), call.getArgument(3));
              return null;
            })
        .when(dao)
        .insert(any(), anyString(), anyString(), anyString());
    doAnswer(
            call -> {
              rows.remove(call.getArgument(0));
              return null;
            })
        .when(dao)
        .delete(any(), anyString());
    return dao;
  }

  private static CollectionDAO.McpServiceDAO mockMcpDao(AtomicReference<String> committedJson) {
    CollectionDAO collection = mockCollectionDao();
    CollectionDAO.McpServiceDAO dao = mock(CollectionDAO.McpServiceDAO.class);
    when(dao.getEntityClass()).thenReturn(McpService.class);
    when(dao.getTableName()).thenReturn("mcp_service_entity");
    when(dao.getNameHashColumn()).thenReturn("nameHash");
    when(dao.findJsonByIdForUpdate(any(UUID.class), any())).thenAnswer(call -> committedJson.get());
    doAnswer(
            call -> {
              committedJson.set(call.getArgument(3));
              return null;
            })
        .when(dao)
        .insert(anyString(), anyString(), anyString(), anyString());
    doAnswer(
            call -> {
              committedJson.set(call.getArgument(2));
              return null;
            })
        .when(dao)
        .update(any(UUID.class), anyString(), anyString());
    Entity.setCollectionDAO(collection);
    return dao;
  }

  private static KubernetesSecretsManager mockKubernetesSecretsManager(Map<String, String> k8sStore)
      throws Exception {
    final Parameters params = new Parameters();
    params.setAdditionalProperty("skipInit", "true");
    final KubernetesSecretsManager k8s =
        KubernetesSecretsManager.getInstance(
            new SecretsManager.SecretsConfig(CLUSTER, "prefix", List.of(), params));
    final CoreV1Api api = mock(CoreV1Api.class);
    k8s.setApiClient(api);
    k8s.setNamespace("default");
    when(api.readNamespacedSecret(anyString(), anyString()))
        .thenAnswer(
            call -> {
              String name = call.getArgument(0);
              CoreV1Api.APIreadNamespacedSecretRequest req =
                  mock(CoreV1Api.APIreadNamespacedSecretRequest.class);
              when(req.execute())
                  .thenAnswer(
                      unused -> {
                        String val = k8sStore.get(name);
                        if (val == null) {
                          throw new ApiException(404, "not found");
                        }
                        return new V1Secret()
                            .metadata(new V1ObjectMeta().name(name))
                            .data(Map.of("value", val.getBytes(StandardCharsets.UTF_8)));
                      });
              return req;
            });
    when(api.createNamespacedSecret(anyString(), any(V1Secret.class)))
        .thenAnswer(
            call -> {
              V1Secret secret = call.getArgument(1);
              CoreV1Api.APIcreateNamespacedSecretRequest req =
                  mock(CoreV1Api.APIcreateNamespacedSecretRequest.class);
              when(req.execute())
                  .thenAnswer(
                      unused -> {
                        k8sStore.put(
                            secret.getMetadata().getName(),
                            new String(secret.getData().get("value"), StandardCharsets.UTF_8));
                        return secret;
                      });
              return req;
            });
    when(api.replaceNamespacedSecret(anyString(), anyString(), any(V1Secret.class)))
        .thenAnswer(
            call -> {
              String name = call.getArgument(0);
              V1Secret secret = call.getArgument(2);
              CoreV1Api.APIreplaceNamespacedSecretRequest req =
                  mock(CoreV1Api.APIreplaceNamespacedSecretRequest.class);
              when(req.execute())
                  .thenAnswer(
                      unused -> {
                        k8sStore.put(
                            name,
                            new String(secret.getData().get("value"), StandardCharsets.UTF_8));
                        return secret;
                      });
              return req;
            });
    when(api.deleteNamespacedSecret(anyString(), anyString()))
        .thenAnswer(
            call -> {
              String name = call.getArgument(0);
              CoreV1Api.APIdeleteNamespacedSecretRequest req =
                  mock(CoreV1Api.APIdeleteNamespacedSecretRequest.class);
              when(req.execute())
                  .thenAnswer(
                      unused -> {
                        k8sStore.remove(name);
                        return null;
                      });
              return req;
            });
    return k8s;
  }

  @SuppressWarnings("unchecked")
  private static CollectionDAO.McpServiceDAO mockScanningMcpDao(Map<UUID, String> committedById) {
    final EntityExtensionDAO extensionDao = mockExtensionDao();
    final Handle scanHandle = mock(Handle.class);
    when(scanHandle.createQuery(anyString()))
        .thenAnswer(
            ignored -> {
              AtomicReference<String> table = new AtomicReference<>("");
              AtomicReference<String> after = new AtomicReference<>("");
              Query query = mock(Query.class);
              ResultIterable<String> iterable = mock(ResultIterable.class);
              when(query.define(eq("table"), anyString()))
                  .thenAnswer(
                      call -> {
                        table.set(call.getArgument(1));
                        return query;
                      });
              when(query.bind(eq("after"), anyString()))
                  .thenAnswer(
                      call -> {
                        after.set(call.getArgument(1));
                        return query;
                      });
              when(query.bind(eq("limit"), anyInt())).thenReturn(query);
              when(query.mapTo(String.class)).thenReturn(iterable);
              when(iterable.list())
                  .thenAnswer(
                      listCall -> {
                        if (!"mcp_service_entity".equals(table.get())) {
                          return List.of();
                        }
                        return committedById.entrySet().stream()
                            .filter(entry -> entry.getKey().toString().compareTo(after.get()) > 0)
                            .sorted(Map.Entry.comparingByKey(Comparator.comparing(UUID::toString)))
                            .map(Map.Entry::getValue)
                            .toList();
                      });
              return query;
            });
    doAnswer(
            invocation -> {
              invocation.<HandleConsumer<RuntimeException>>getArgument(0).useHandle(scanHandle);
              return null;
            })
        .when(extensionDao)
        .useHandle(any());
    final CollectionDAO collection = mockCollectionDao(extensionDao);
    final CollectionDAO.McpServiceDAO dao = mockMcpServiceDao(committedById);
    Entity.setCollectionDAO(collection);
    return dao;
  }

  @SuppressWarnings("unchecked")
  private static void registerEmptyRepositoriesForReferenceScan() {
    final List<String> emptyTypes = new ArrayList<>(Entity.getServiceEntityTypes());
    emptyTypes.remove(Entity.MCP_SERVICE);
    emptyTypes.add(Entity.INGESTION_PIPELINE);
    emptyTypes.add(Entity.WORKFLOW);
    for (String entityType : emptyTypes) {
      EntityRepository<EntityInterface<?>> emptyRepo = mock(EntityRepository.class);
      EntityDAO<EntityInterface<?>> emptyDao = mock(EntityDAO.class);
      when(emptyDao.getTableName()).thenReturn(entityType + "_entity");
      when(emptyRepo.getDao()).thenReturn(emptyDao);
      Entity.registerEntity(
          (Class<EntityInterface<?>>) (Class<?>) EntityInterface.class, entityType, emptyRepo);
    }
  }

  private static CollectionDAO.McpServiceDAO mockMcpServiceDao(Map<UUID, String> committedById) {
    final CollectionDAO.McpServiceDAO dao = mock(CollectionDAO.McpServiceDAO.class);
    when(dao.getEntityClass()).thenReturn(McpService.class);
    when(dao.getTableName()).thenReturn("mcp_service_entity");
    when(dao.getNameHashColumn()).thenReturn("nameHash");
    when(dao.findJsonByIdForUpdate(any(UUID.class), any()))
        .thenAnswer(call -> committedById.get(call.getArgument(0)));
    doAnswer(
            call -> {
              String json = call.getArgument(3);
              McpService saved = JsonUtils.readValue(json, McpService.class);
              committedById.put(saved.getId(), json);
              return null;
            })
        .when(dao)
        .insert(anyString(), anyString(), anyString(), anyString());
    doAnswer(
            call -> {
              committedById.put(call.getArgument(0), call.getArgument(2));
              return null;
            })
        .when(dao)
        .update(any(UUID.class), anyString(), anyString());
    doAnswer(
            call -> {
              List<String> jsons = call.getArgument(4);
              for (String json : jsons) {
                McpService saved = JsonUtils.readValue(json, McpService.class);
                committedById.put(saved.getId(), json);
              }
              return null;
            })
        .when(dao)
        .updateMany(anyString(), anyString(), anyList(), anyList(), anyList());
    return dao;
  }

  private static CollectionDAO.McpServiceDAO mockBatchMcpDao(Map<UUID, String> committedById) {
    CollectionDAO collection = mockCollectionDao();
    CollectionDAO.McpServiceDAO dao = mockMcpServiceDao(committedById);
    Entity.setCollectionDAO(collection);
    return dao;
  }

  private static CollectionDAO mockCollectionDao() {
    return mockCollectionDao(mockExtensionDao());
  }

  private static CollectionDAO mockCollectionDao(EntityExtensionDAO extensionDao) {
    CollectionDAO collection = mock(CollectionDAO.class);
    AtomicReference<Handle> activeHandle = new AtomicReference<>();
    when(collection.entityExtensionDAO()).thenReturn(extensionDao);
    doAnswer(
            invocation -> {
              Handle handle = activeHandle.get();
              if (handle != null) {
                invocation.<HandleConsumer<RuntimeException>>getArgument(0).useHandle(handle);
              }
              return null;
            })
        .when(collection)
        .useHandle(any());
    when(collection.withHandle(any()))
        .thenAnswer(
            invocation ->
                invocation
                    .<HandleCallback<Object, RuntimeException>>getArgument(0)
                    .withHandle(mock(Handle.class)));
    when(collection.inTransaction(
            ArgumentMatchers.<TransactionalCallback<Object, CollectionDAO, RuntimeException>>any()))
        .thenAnswer(
            invocation -> {
              Handle previous = activeHandle.get();
              Handle handle = mock(Handle.class);
              List<Runnable> afterCommit = new ArrayList<>();
              List<Runnable> afterRollback = new ArrayList<>();
              when(handle.afterCommit(any(Runnable.class)))
                  .thenAnswer(
                      hook -> {
                        afterCommit.add(hook.getArgument(0));
                        return handle;
                      });
              when(handle.afterRollback(any(Runnable.class)))
                  .thenAnswer(
                      hook -> {
                        afterRollback.add(hook.getArgument(0));
                        return handle;
                      });
              activeHandle.set(handle);
              try {
                Object result =
                    invocation
                        .<TransactionalCallback<Object, CollectionDAO, RuntimeException>>
                            getArgument(0)
                        .inTransaction(collection);
                afterCommit.forEach(Runnable::run);
                return result;
              } catch (RuntimeException e) {
                afterRollback.forEach(Runnable::run);
                throw e;
              } finally {
                activeHandle.set(previous);
              }
            });
    return collection;
  }

  private static class McpTestRepository
      extends ServiceEntityRepository<McpService, org.openmetadata.schema.type.McpConnection> {
    McpTestRepository(CollectionDAO.McpServiceDAO dao) {
      super(
          "/v1/services/mcpServices/",
          Entity.MCP_SERVICE,
          dao,
          org.openmetadata.schema.type.McpConnection.class,
          "",
          ServiceType.MCP);
    }

    void updateManyPublic(List<McpService> services) {
      updateMany(services);
    }
  }

  private static final class SoftDeletingAzureClient {
    private final Map<String, String> live = new HashMap<>();
    private final Map<String, String> deleted = new HashMap<>();
    private final SecretClient client = mock(SecretClient.class);

    @SuppressWarnings("unchecked")
    private SoftDeletingAzureClient() {
      when(client.setSecret(any(KeyVaultSecret.class)))
          .thenAnswer(call -> set(call.getArgument(0)));
      when(client.getSecret(anyString()))
          .thenAnswer(
              call -> {
                String name = ((String) call.getArgument(0)).toLowerCase(Locale.ROOT);
                String val = live.get(name);
                if (val == null) {
                  throw new IllegalStateException("missing " + name);
                }
                return new KeyVaultSecret(name, val);
              });
      when(client.beginDeleteSecret(anyString()))
          .thenAnswer(
              call -> {
                String name = ((String) call.getArgument(0)).toLowerCase(Locale.ROOT);
                if (live.containsKey(name)) {
                  deleted.put(name, live.remove(name));
                }
                return mock(SyncPoller.class);
              });
    }

    private KeyVaultSecret set(KeyVaultSecret secret) {
      String key = secret.getName().toLowerCase(Locale.ROOT);
      if (deleted.containsKey(key)) {
        HttpResponse response = mock(HttpResponse.class);
        when(response.getStatusCode()).thenReturn(409);
        throw new HttpResponseException("deleted but recoverable", response);
      }
      live.put(key, secret.getValue());
      return secret;
    }
  }
}
