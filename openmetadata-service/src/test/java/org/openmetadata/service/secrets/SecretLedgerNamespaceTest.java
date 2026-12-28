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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.schema.entity.services.ServiceType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.jdbi3.CoreRelationshipDAOs.EntityExtensionDAO;

/**
 * A database restored from another deployment carries that deployment's ownership ledger rows,
 * keyed by roots under its own prefix and cluster name. Cleanup can only tell which secrets are
 * still in use from the rows of this database, so it must never act on those roots: the source
 * deployment may still be reading the secrets they own.
 */
class SecretLedgerNamespaceTest {
  private static final String LEDGER = "secrets.mapOwnership";
  private static final String SERVICE = "restored_kafka";

  private final Map<String, String> rows = new HashMap<>();
  private EntityExtensionDAO dao;

  @BeforeEach
  void setUp() {
    dao = mock(EntityExtensionDAO.class);
    when(dao.getExtension(any(), anyString()))
        .thenAnswer(call -> rows.get(rowKey(call.getArgument(0), call.getArgument(1))));
    when(dao.getExtensionForUpdate(any(), anyString()))
        .thenAnswer(call -> rows.get(rowKey(call.getArgument(0), call.getArgument(1))));
    doAnswer(
            call -> {
              rows.put(rowKey(call.getArgument(0), call.getArgument(1)), call.getArgument(3));
              return null;
            })
        .when(dao)
        .insert(any(), anyString(), anyString(), anyString());
    doAnswer(
            call -> {
              rows.remove(rowKey(call.getArgument(0), call.getArgument(1)));
              return null;
            })
        .when(dao)
        .delete(any(), anyString());
  }

  static Stream<Arguments> namespaces() {
    return Stream.of(IdStyle.values())
        .flatMap(
            style ->
                Stream.of(
                    Arguments.of(style, "prefix", "target", "prefix", "source"),
                    Arguments.of(style, "prefix", "target", "other", "target"),
                    Arguments.of(style, "", "om", "om", "prod"),
                    Arguments.of(style, "om", "prod", "", "om")));
  }

  @ParameterizedTest(name = "{0}: {1}/{2} leaves {3}/{4} alone")
  @MethodSource("namespaces")
  void cleanupDeletesOnlyWithinItsOwnNamespace(
      IdStyle style, String prefix, String cluster, String foreignPrefix, String foreignCluster) {
    InMemorySecretsManager target = style.manager(prefix, cluster);
    String ownRoot = target.buildSecretId(true, ServiceType.MESSAGING.value(), SERVICE);
    String foreignRoot =
        style
            .manager(foreignPrefix, foreignCluster)
            .buildSecretId(true, ServiceType.MESSAGING.value(), SERVICE);
    String ownSecret = target.buildSecretId(false, ownRoot, "password");
    String foreignSecret = target.buildSecretId(false, foreignRoot, "password");
    target.upsertSecret(ownSecret, "unused here");
    target.upsertSecret(foreignSecret, "read by the source deployment");
    writeLedger(ownRoot, Set.of(ownSecret), Set.of());
    writeLedger(foreignRoot, Set.of(foreignSecret), Set.of());
    SecretMapOwnership ownership = new SecretMapOwnership(dao, target);

    ownership.clean(foreignRoot);
    ownership.clean(ownRoot);

    assertFalse(target.getSecretsMap().containsKey(ownSecret));
    assertEquals("read by the source deployment", target.getSecretsMap().get(foreignSecret));
  }

  @Test
  void aCleanupRootRecordedBeforeTheGuardIsSkipped() {
    InMemorySecretsManager target = IdStyle.SLASH.manager("prefix", "target");
    String ownRoot = target.buildSecretId(true, ServiceType.MESSAGING.value(), SERVICE);
    String foreignRoot =
        IdStyle.SLASH
            .manager("prefix", "source")
            .buildSecretId(true, ServiceType.MESSAGING.value(), SERVICE);
    String foreignSecret = target.buildSecretId(false, foreignRoot, "password");
    target.upsertSecret(foreignSecret, "read by the source deployment");
    writeLedger(foreignRoot, Set.of(foreignSecret), Set.of());
    writeLedger(ownRoot, Set.of(), Set.of(foreignRoot));

    new SecretMapOwnership(dao, target).clean(ownRoot);

    assertEquals("read by the source deployment", target.getSecretsMap().get(foreignSecret));
  }

  @Test
  void aSharedKeyHeldForAnotherDeploymentsRootIsNotReleasedToCleanup() {
    InMemorySecretsManager target = IdStyle.SLASH.manager("prefix", "target");
    String root = target.buildSecretId(true, ServiceType.MESSAGING.value(), SERVICE);
    String siblingRoot = target.buildSecretId(true, ServiceType.DATABASE.value(), "sibling");
    String foreignRoot =
        IdStyle.SLASH
            .manager("prefix", "source")
            .buildSecretId(true, ServiceType.MESSAGING.value(), SERVICE);
    String siblingSecret = target.buildSecretId(false, siblingRoot, "password");
    String foreignSecret = target.buildSecretId(false, foreignRoot, "password");
    SharedSecretReferences references = new SharedSecretReferences(dao, target);
    references.defer(siblingSecret, siblingRoot);
    references.defer(foreignSecret, foreignRoot);

    Set<String> released =
        references.rootsReleasedBy(root, Set.of(siblingSecret, foreignSecret), Set.of());

    assertEquals(Set.of(siblingRoot), released);
  }

  @Test
  void pipelineAndWorkflowRootsStayInsideTheNamespace() {
    InMemorySecretsManager target = IdStyle.SLASH.manager("prefix", "target");
    String pipelineRoot = target.buildSecretId(true, "pipeline", UUID.randomUUID().toString());
    String workflowRoot = target.buildSecretId(true, "workflow", "test-connection");
    String pipelineSecret = target.buildSecretId(false, pipelineRoot, "password");
    String workflowSecret = target.buildSecretId(false, workflowRoot, "password");
    target.upsertSecret(pipelineSecret, "pipeline");
    target.upsertSecret(workflowSecret, "workflow");
    writeLedger(pipelineRoot, Set.of(pipelineSecret), Set.of());
    writeLedger(workflowRoot, Set.of(workflowSecret), Set.of());
    SecretMapOwnership ownership = new SecretMapOwnership(dao, target);

    ownership.clean(pipelineRoot);
    ownership.clean(workflowRoot);

    assertTrue(target.getSecretsMap().isEmpty());
  }

  @ParameterizedTest
  @MethodSource("idStyles")
  void aFreshListKeyIsRecognisedWhenTheClusterNameHoldsCharactersTheProviderReplaces(
      IdStyle style) {
    InMemorySecretsManager manager = style.manager("prefix", "om.prod-eu_1");
    String root = manager.buildSecretId(true, ServiceType.MCP.value(), SERVICE);
    String slot = manager.buildSecretId(false, root, "servers", "alpha", "apikey");
    String fresh = manager.buildSecretId(false, slot, SecretKeyEncoding.freshSuffix());

    assertTrue(manager.isGeneratedListReference(root, slot, fresh));
  }

  static Stream<IdStyle> idStyles() {
    return Stream.of(IdStyle.values());
  }

  private void writeLedger(String root, Set<String> owned, Set<String> cleanupRoots) {
    rows.put(
        rowKey(
            UUID.nameUUIDFromBytes((LEDGER + ":" + root).getBytes(StandardCharsets.UTF_8)), LEDGER),
        JsonUtils.pojoToJson(
            Map.of("owned", owned, "owners", Map.of(), "cleanupRoots", cleanupRoots)));
  }

  private static String rowKey(UUID id, String extension) {
    return id + "|" + extension;
  }

  /** Separators and character rules of the supported providers. */
  enum IdStyle {
    SLASH(null),
    DASH(new SecretsManager.SecretsIdConfig("-", false, "-", Pattern.compile("[^A-Za-z0-9\\-]"))),
    UNDERSCORE(
        new SecretsManager.SecretsIdConfig("_", false, "", Pattern.compile("[^A-Za-z0-9_]")));

    private final SecretsManager.SecretsIdConfig idConfig;

    IdStyle(SecretsManager.SecretsIdConfig idConfig) {
      this.idConfig = idConfig;
    }

    InMemorySecretsManager manager(String prefix, String cluster) {
      SecretsManager.SecretsConfig config =
          new SecretsManager.SecretsConfig(cluster, prefix, List.of(), null);
      return idConfig == null
          ? new InMemorySecretsManager(config)
          : new InMemorySecretsManager(config) {
            @Override
            protected SecretsIdConfig builSecretsIdConfig() {
              return idConfig;
            }
          };
    }
  }
}
