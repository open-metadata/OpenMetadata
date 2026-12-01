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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.automations.Workflow;
import org.openmetadata.schema.entity.services.ServiceType;
import org.openmetadata.schema.entity.services.ingestionPipelines.IngestionPipeline;
import org.openmetadata.schema.security.secrets.SecretsManagerProvider;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.exception.InvalidServiceConnectionException;
import org.openmetadata.service.fernet.Fernet;
import org.openmetadata.service.secrets.converter.UnmatchedOptions;

/**
 * {@code migrate} stores every connection again with {@link UnmatchedOptions#repairOrRefuse}. A
 * stored value that matches none of its options loses the keys no option declares when the rest
 * then matches exactly one option, and its secrets are encrypted like any other. Every other value
 * is refused, so its row stays as it is. Neither the repairs nor the refusals name a value.
 */
class UnmatchedOptionRepairTest {

  private static final String FERNET_KEY = "jJ/9sz0g0OHxsfxOoSfdFdmk3ysNmPRnH3TUAbz3IHA=";
  private static final String DATABRICKS = "DatabricksPipeline";
  private static final String BIG_QUERY = "BigQuery";
  private static final String POWER_BI = "PowerBI";
  private static final String TOKEN = "repair-option-token";
  private static final String EXTRA_VALUE = "repair-option-extra-value";
  private static final String CLIENT_SECRET = "repair-option-client-secret";
  private static final String PRIVATE_KEY = "repair-option-private-key";

  private static SecretsManager secretsManager;
  private final List<UnmatchedOptions.Repair> repairs = new ArrayList<>();

  @BeforeAll
  static void setUp() {
    Fernet.getInstance().setFernetKey(FERNET_KEY);
    secretsManager =
        DBSecretsManager.getInstance(
            SecretsManagerProvider.DB,
            new SecretsManager.SecretsConfig("openmetadata", "prefix", List.of(), null));
    secretsManager.setFernet(Fernet.getInstance());
  }

  @AfterAll
  static void tearDown() {
    Fernet.getInstance().setFernetKey((String) null);
  }

  @BeforeEach
  void clearRepairs() {
    repairs.clear();
  }

  @Test
  void dropsAKeyNoOptionDeclaresAndEncryptsTheSecret() {
    Map<String, Object> authType =
        authType(json(repairDatabricks(Map.of("token", TOKEN, "extraKey", EXTRA_VALUE))));

    assertEquals(List.of("token"), List.copyOf(authType.keySet()));
    String stored = (String) authType.get("token");
    assertTrue(Fernet.isTokenized(stored), stored);
    assertEquals(TOKEN, Fernet.getInstance().decrypt(stored));
    assertEquals(1, repairs.size(), repairs.toString());
    assertEquals("authType", repairs.getFirst().property());
    assertEquals(Set.of("extraKey"), repairs.getFirst().removedKeys());
    String line =
        SecretsManagerUpdateService.removalLine(
            "pipelineService", "legacy_dbx_extra", repairs.getFirst());
    assertEquals(
        "Upgrade removed keys [extraKey] that no option of [authType] declares from"
            + " pipelineService [legacy_dbx_extra]",
        line);
    assertNoValueIn(line);
  }

  @Test
  void removesEveryUndeclaredKeyAndNamesEachOne() {
    Map<String, Object> authType =
        authType(
            json(
                repairDatabricks(
                    Map.of("token", TOKEN, "extraKey", EXTRA_VALUE, "otherKey", EXTRA_VALUE))));

    assertEquals(List.of("token"), List.copyOf(authType.keySet()));
    assertEquals(Set.of("extraKey", "otherKey"), repairs.getFirst().removedKeys());
    assertNoValueIn(
        SecretsManagerUpdateService.removalLine(
            "pipelineService", "databricks", repairs.getFirst()));
  }

  @Test
  void neverRemovesAKeyThatAnotherOptionDeclares() {
    InvalidServiceConnectionException e =
        assertThrows(
            InvalidServiceConnectionException.class,
            () ->
                repairDatabricks(
                    Map.of("token", TOKEN, "clientId", "client", "extraKey", EXTRA_VALUE)));

    assertTrue(e.getMessage().contains("[authType]"), e.getMessage());
    assertNoValueIn(e.getMessage());
    assertTrue(repairs.isEmpty(), repairs.toString());
  }

  @Test
  void namesTheOptionsWhenThePropertyIsNotKnown() {
    UnmatchedOptions.Repair repair =
        new UnmatchedOptions.Repair(null, List.of("BasicAuth", "IamAuth"), Set.of("extraKey"));

    assertEquals(
        "Upgrade removed keys [extraKey] that no option of the value with options"
            + " [BasicAuth, IamAuth] declares from databaseService [mysql]",
        SecretsManagerUpdateService.removalLine("databaseService", "mysql", repair));
  }

  @Test
  void theUpdateEndsWithTheCountsOfRepairedRowsAndRowsLeftAsTheyWere() {
    assertEquals(
        "Secrets update finished: 2 repaired (each logged as \"Upgrade removed keys\"), 1 could"
            + " not be updated and keep their stored values (each logged as \"Failed to update\").",
        SecretsManagerUpdateService.summaryLine(2, 1));
  }

  @Test
  void refusesAListWhereAnOptionIsExpected() {
    InvalidServiceConnectionException e =
        assertThrows(
            InvalidServiceConnectionException.class,
            () -> repairDatabricks(List.of(Map.of("token", TOKEN))));

    assertTrue(e.getMessage().contains("[authType]"), e.getMessage());
    assertTrue(e.getMessage().contains("its type fits no option"), e.getMessage());
    assertNoValueIn(e.getMessage());
    assertTrue(repairs.isEmpty(), repairs.toString());
  }

  @Test
  void refusesAValueThatMixesTheKeysOfTwoOptions() {
    InvalidServiceConnectionException e =
        assertThrows(
            InvalidServiceConnectionException.class,
            () ->
                repairDatabricks(
                    Map.of("token", TOKEN, "clientId", "client", "clientSecret", CLIENT_SECRET)));

    assertTrue(e.getMessage().contains("[authType]"), e.getMessage());
    assertNoValueIn(e.getMessage());
    assertTrue(repairs.isEmpty(), repairs.toString());
  }

  @Test
  void refusesAValueWhoseEveryKeyIsUndeclared() {
    InvalidServiceConnectionException e =
        assertThrows(
            InvalidServiceConnectionException.class,
            () -> repairDatabricks(Map.of("extraKey", EXTRA_VALUE)));

    assertTrue(e.getMessage().contains("no option declares [extraKey]"), e.getMessage());
    assertNoValueIn(e.getMessage());
    assertTrue(repairs.isEmpty(), repairs.toString());
  }

  @Test
  void refusesAValueWhoseRestStillMatchesNoOption() {
    InvalidServiceConnectionException e =
        assertThrows(
            InvalidServiceConnectionException.class,
            () ->
                repairDatabricks(
                    Map.of(
                        "token", TOKEN, "clientSecret", CLIENT_SECRET, "extraKey", EXTRA_VALUE)));

    assertTrue(e.getMessage().contains("[authType]"), e.getMessage());
    assertNoValueIn(e.getMessage());
    assertTrue(repairs.isEmpty(), repairs.toString());
  }

  @Test
  void keepsAValueThatAlreadyMatchesAnOption() {
    Map<String, Object> authType = authType(json(repairDatabricks(Map.of("token", TOKEN))));

    assertEquals(TOKEN, Fernet.getInstance().decrypt((String) authType.get("token")));
    assertTrue(repairs.isEmpty(), repairs.toString());
  }

  @Test
  void dropsAKeyNoOptionDeclaresFromAGcpCredentialsPath() {
    Map<String, Object> path =
        Map.of("type", "gcp_credential_path", "path", "/keys/sa.json", "projectId", "analytics");
    Map<String, Object> legacy = new HashMap<>(path);
    legacy.put("extraKey", EXTRA_VALUE);

    Object repaired =
        secretsManager.encryptServiceConnectionConfig(
            Map.of("credentials", Map.of("gcpConfig", legacy)),
            BIG_QUERY,
            "big-query",
            ServiceType.DATABASE,
            UnmatchedOptions.repairOrRefuse(repairs::add));

    assertEquals(path, gcpConfig(json(repaired)));
    assertEquals("gcpConfig", repairs.getFirst().property());
    assertEquals(Set.of("extraKey"), repairs.getFirst().removedKeys());
  }

  @Test
  void dropsAKeyNoOptionDeclaresFromAPowerBiLocalConfig() {
    Map<String, Object> connection =
        Map.of(
            "type",
            POWER_BI,
            "clientId",
            "client",
            "clientSecret",
            CLIENT_SECRET,
            "tenantId",
            "tenant",
            "pbitFilesSource",
            Map.of("pbitFileConfigType", "local", "path", "/pbit", "extraKey", EXTRA_VALUE));

    Map<String, Object> repaired =
        json(
            secretsManager.encryptServiceConnectionConfig(
                connection,
                POWER_BI,
                "power-bi",
                ServiceType.DASHBOARD,
                UnmatchedOptions.repairOrRefuse(repairs::add)));

    @SuppressWarnings("unchecked")
    Map<String, Object> source = (Map<String, Object>) repaired.get("pbitFilesSource");
    assertFalse(source.containsKey("extraKey"), source.toString());
    assertEquals("/pbit", source.get("path"));
    assertTrue(Fernet.isTokenized((String) repaired.get("clientSecret")));
    assertEquals(1, repairs.size(), repairs.toString());
    assertEquals("pbitFilesSource", repairs.getFirst().property());
  }

  @Test
  void dropsAKeyNoOptionDeclaresFromATestConnectionWorkflow() {
    Workflow legacy =
        UnmatchedOptionWorkflowSecretsTest.testConnection(
            Map.of("token", TOKEN, "extraKey", EXTRA_VALUE));

    Workflow repaired =
        secretsManager.encryptWorkflow(legacy, UnmatchedOptions.repairOrRefuse(repairs::add));

    Map<String, Object> authType = UnmatchedOptionWorkflowSecretsTest.authType(repaired);
    assertEquals(List.of("token"), List.copyOf(authType.keySet()));
    assertEquals(TOKEN, Fernet.getInstance().decrypt((String) authType.get("token")));
    assertEquals("authType", repairs.getFirst().property());
  }

  @Test
  void refusesATestConnectionWorkflowWhoseValueCannotBeRepaired() {
    Workflow legacy =
        UnmatchedOptionWorkflowSecretsTest.testConnection(Map.of("token", List.of(TOKEN)));

    InvalidServiceConnectionException e =
        assertThrows(
            InvalidServiceConnectionException.class,
            () ->
                secretsManager.encryptWorkflow(
                    legacy, UnmatchedOptions.repairOrRefuse(repairs::add)));

    assertTrue(e.getMessage().contains("[authType]"), e.getMessage());
    assertNoValueIn(e.getMessage());
  }

  @Test
  void dropsAKeyNoOptionDeclaresFromAPipelineSource() {
    IngestionPipeline legacy =
        UnmatchedOptionPipelineSecretsTest.dbtGcs(
            Map.of(
                "type",
                "service_account",
                "projectId",
                "analytics",
                "privateKey",
                PRIVATE_KEY,
                "extraKey",
                EXTRA_VALUE));

    secretsManager.encryptIngestionPipeline(legacy, UnmatchedOptions.repairOrRefuse(repairs::add));

    Map<String, Object> gcpConfig = UnmatchedOptionPipelineSecretsTest.dbtGcpConfig(legacy);
    assertFalse(gcpConfig.containsKey("extraKey"), gcpConfig.toString());
    assertEquals(PRIVATE_KEY, Fernet.getInstance().decrypt((String) gcpConfig.get("privateKey")));
    assertEquals("gcpConfig", repairs.getFirst().property());
    assertEquals(Set.of("extraKey"), repairs.getFirst().removedKeys());
  }

  private Object repairDatabricks(Object authType) {
    return secretsManager.encryptServiceConnectionConfig(
        Map.of("type", DATABRICKS, "hostPort", "databricks.example:443", "authType", authType),
        DATABRICKS,
        "databricks",
        ServiceType.PIPELINE,
        UnmatchedOptions.repairOrRefuse(repairs::add));
  }

  private void assertNoValueIn(String message) {
    List.of(TOKEN, EXTRA_VALUE, CLIENT_SECRET, PRIVATE_KEY)
        .forEach(value -> assertFalse(message.contains(value), message));
    repairs.forEach(
        repair -> {
          String line = SecretsManagerUpdateService.removalLine("service", "name", repair);
          List.of(TOKEN, EXTRA_VALUE, CLIENT_SECRET, PRIVATE_KEY)
              .forEach(value -> assertFalse(line.contains(value), line));
        });
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> authType(Map<String, Object> connection) {
    return (Map<String, Object>) connection.get("authType");
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> gcpConfig(Map<String, Object> connection) {
    Map<String, Object> credentials = (Map<String, Object>) connection.get("credentials");
    return (Map<String, Object>) credentials.get("gcpConfig");
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> json(Object value) {
    return JsonUtils.readValue(JsonUtils.pojoToJson(value), Map.class);
  }
}
