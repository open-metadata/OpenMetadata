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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import jakarta.json.Json;
import jakarta.json.JsonPatch;
import jakarta.json.JsonPatchBuilder;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.core.SecurityContext;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;
import org.openmetadata.schema.entity.services.ingestionPipelines.IngestionPipeline;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineType;
import org.openmetadata.schema.metadataIngestion.ApplicationPipeline;
import org.openmetadata.schema.metadataIngestion.DbtPipeline;
import org.openmetadata.schema.metadataIngestion.SourceConfig;
import org.openmetadata.schema.metadataIngestion.dbtconfig.DbtS3Config;
import org.openmetadata.schema.security.credentials.AWSCredentials;
import org.openmetadata.schema.services.connections.metadata.OpenMetadataConnection;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.OpenMetadataApplicationConfig;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.IngestionPipelineRepository;
import org.openmetadata.service.secrets.masker.EntityMaskerFactory;
import org.openmetadata.service.secrets.masker.PasswordEntityMasker;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.util.OpenMetadataConnectionBuilder;

class IngestionPipelineSecretsTest {

  private final OpenMetadataApplicationConfig config = mock(OpenMetadataApplicationConfig.class);
  private final SecretsManager secretsManager = mock(SecretsManager.class);
  private final OpenMetadataConnection builtConnection = new OpenMetadataConnection();
  private final OpenMetadataConnection encryptedConnection = new OpenMetadataConnection();
  private final List<List<?>> builderArguments = new ArrayList<>();

  private MockedStatic<Entity> entity;
  private MockedStatic<SecretsManagerFactory> secretsManagerFactory;
  private MockedConstruction<OpenMetadataConnectionBuilder> connectionBuilders;

  @BeforeEach
  void setUp() {
    entity = mockStatic(Entity.class);
    entity
        .when(() -> Entity.getEntityRepository(Entity.INGESTION_PIPELINE))
        .thenReturn(mock(IngestionPipelineRepository.class));
    secretsManagerFactory = mockStatic(SecretsManagerFactory.class);
    secretsManagerFactory.when(SecretsManagerFactory::getSecretsManager).thenReturn(secretsManager);
    when(secretsManager.encryptOpenMetadataConnection(builtConnection, false))
        .thenReturn(encryptedConnection);
    connectionBuilders =
        mockConstruction(
            OpenMetadataConnectionBuilder.class,
            (builder, context) -> {
              builderArguments.add(context.arguments());
              when(builder.build()).thenReturn(builtConnection);
            });
  }

  @AfterEach
  void tearDown() {
    connectionBuilders.close();
    secretsManagerFactory.close();
    entity.close();
  }

  private static IngestionPipeline storedPipeline() {
    return new IngestionPipeline()
        .withId(UUID.randomUUID())
        .withName("lineage")
        .withPipelineType(PipelineType.LINEAGE)
        .withSourceConfig(new SourceConfig());
  }

  @Test
  void prepareForPipelineServiceAttachesTheConnectionOfThePipelinesBot() {
    IngestionPipeline pipeline = storedPipeline();

    IngestionPipelineSecrets.prepareForPipelineService(config, pipeline);

    assertSame(encryptedConnection, pipeline.getOpenMetadataServerConnection());
    assertEquals(List.of(List.of(config, pipeline)), builderArguments);
    verify(secretsManager).decryptIngestionPipeline(pipeline);
  }

  @Test
  void deployPreparationMatchesPrepareForPipelineService() {
    IngestionPipeline pipeline = storedPipeline();

    IngestionPipelineSecrets.decryptOrNullify(
        mock(Authorizer.class), mock(SecurityContext.class), config, pipeline);

    assertSame(encryptedConnection, pipeline.getOpenMetadataServerConnection());
    assertEquals(List.of(List.of(config, pipeline)), builderArguments);
    verify(secretsManager).decryptIngestionPipeline(pipeline);
  }

  @Test
  void aViewNeverCarriesTheConnection() {
    IngestionPipeline pipeline =
        storedPipeline().withOpenMetadataServerConnection(new OpenMetadataConnection());

    IngestionPipelineSecrets.view(mock(Authorizer.class), mock(SecurityContext.class), pipeline);

    assertNull(pipeline.getOpenMetadataServerConnection());
    assertTrue(builderArguments.isEmpty());
  }

  @Test
  void aViewOfAPipelineThatIsNoLongerStoredLeavesOutItsSourceConfig() {
    Authorizer authorizer = mock(Authorizer.class);
    SecurityContext caller = mock(SecurityContext.class);
    doThrow(EntityNotFoundException.byMessage("hard deleted"))
        .when(authorizer)
        .authorize(eq(caller), any(), any());
    IngestionPipeline pipeline = applicationPipeline(Map.of("a", "b"), Map.of("c", "d"));

    IngestionPipelineSecrets.view(authorizer, caller, pipeline);

    assertNull(pipeline.getSourceConfig().getConfig());
  }

  private static IngestionPipeline applicationPipeline(Object appConfig, Object privateConfig) {
    return storedPipeline()
        .withPipelineType(PipelineType.APPLICATION)
        .withSourceConfig(
            new SourceConfig()
                .withConfig(
                    new ApplicationPipeline()
                        .withSourcePythonClass("exporter.App")
                        .withAppConfig(appConfig)
                        .withAppPrivateConfig(privateConfig)));
  }

  private static ApplicationPipeline config(IngestionPipeline pipeline) {
    return JsonUtils.convertValue(
        pipeline.getSourceConfig().getConfig(), ApplicationPipeline.class);
  }

  @Test
  void aResponseToAPersonLeavesOutTheApplicationConfig() {
    Authorizer authorizer = mock(Authorizer.class);
    SecurityContext person = mock(SecurityContext.class);
    when(authorizer.shouldMaskPasswords(person)).thenReturn(true);
    IngestionPipeline pipeline =
        applicationPipeline(Map.of("type", "MetadataExporter"), Map.of("token", "t"));
    EntityMaskerFactory.createEntityMasker();

    IngestionPipelineSecrets.view(authorizer, person, pipeline);

    assertNull(config(pipeline).getAppConfig());
    assertNull(config(pipeline).getAppPrivateConfig());
    assertEquals("exporter.App", config(pipeline).getSourcePythonClass());
  }

  @Test
  void aBotAndADeployKeepTheApplicationConfig() {
    Authorizer authorizer = mock(Authorizer.class);
    SecurityContext bot = mock(SecurityContext.class);
    SecurityContext person = mock(SecurityContext.class);
    when(authorizer.shouldMaskPasswords(person)).thenReturn(true);
    IngestionPipeline forBot = applicationPipeline(Map.of("type", "Exporter"), Map.of("k", "v"));
    IngestionPipeline forDeploy = applicationPipeline(Map.of("type", "Exporter"), Map.of("k", "v"));

    IngestionPipelineSecrets.view(authorizer, bot, forBot);
    IngestionPipelineSecrets.decryptOrNullify(authorizer, person, config, forDeploy);

    for (IngestionPipeline pipeline : List.of(forBot, forDeploy)) {
      assertEquals(Map.of("type", "Exporter"), config(pipeline).getAppConfig());
      assertEquals(Map.of("k", "v"), config(pipeline).getAppPrivateConfig());
    }
  }

  @Test
  void aViewLeavesOutTheApplicationConfigForAPersonOnly() {
    Authorizer authorizer = mock(Authorizer.class);
    SecurityContext person = mock(SecurityContext.class);
    when(authorizer.shouldMaskPasswords(person)).thenReturn(true);
    EntityMaskerFactory.createEntityMasker();

    IngestionPipeline toPerson =
        IngestionPipelineSecrets.view(
            authorizer, person, applicationPipeline(Map.of("a", "b"), Map.of("c", "d")));
    IngestionPipeline toBot =
        IngestionPipelineSecrets.view(
            authorizer,
            mock(SecurityContext.class),
            applicationPipeline(Map.of("a", "b"), Map.of("c", "d")));

    assertNull(config(toPerson).getAppConfig());
    assertNull(config(toPerson).getAppPrivateConfig());
    assertEquals(Map.of("a", "b"), config(toBot).getAppConfig());
  }

  @Test
  void otherPipelinesAreLeftAsTheyAre() {
    IngestionPipeline lineage = storedPipeline();
    SourceConfig sourceConfig = lineage.getSourceConfig();

    IngestionPipelineSecrets.removeApplicationConfig(lineage);
    IngestionPipelineSecrets.removeApplicationConfig(
        storedPipeline().withPipelineType(PipelineType.APPLICATION));

    assertSame(sourceConfig, lineage.getSourceConfig());
    assertNull(sourceConfig.getConfig());
  }

  @Test
  void aStoredConfigWithKeysOutsideTheSchemaIsReadToo() {
    IngestionPipeline pipeline =
        storedPipeline()
            .withPipelineType(PipelineType.APPLICATION)
            .withSourceConfig(
                new SourceConfig()
                    .withConfig(
                        Map.of(
                            "type", "Application",
                            "appConfig", Map.of("a", "b"),
                            "legacyField", "kept")));

    IngestionPipelineSecrets.removeApplicationConfig(pipeline);

    assertEquals(
        Map.of("type", "Application", "legacyField", "kept"),
        pipeline.getSourceConfig().getConfig());
  }

  @Test
  void aChangeEventRecordsACopyWithoutTheApplicationConfig() {
    IngestionPipeline pipeline = applicationPipeline(Map.of("a", "b"), Map.of("c", "d"));
    IngestionPipeline lineage = storedPipeline();

    IngestionPipeline recorded = IngestionPipelineSecrets.asPerson(pipeline);

    assertNull(config(recorded).getAppConfig());
    assertNull(config(recorded).getAppPrivateConfig());
    assertEquals(Map.of("a", "b"), config(pipeline).getAppConfig());
    assertSame(lineage, IngestionPipelineSecrets.asPerson(lineage));
  }

  @Test
  void aWriteWithoutTheApplicationConfigKeepsTheStoredOne() {
    IngestionPipeline stored = applicationPipeline(Map.of("a", "stored"), Map.of("p", "stored"));
    IngestionPipeline omitted = applicationPipeline(null, null);
    IngestionPipeline replaced = applicationPipeline(Map.of("a", "new"), null);

    IngestionPipelineSecrets.keepStoredApplicationConfig(omitted, stored);
    IngestionPipelineSecrets.keepStoredApplicationConfig(replaced, stored);
    IngestionPipelineSecrets.keepStoredApplicationConfig(replaced, null);

    assertEquals(Map.of("a", "stored"), config(omitted).getAppConfig());
    assertEquals(Map.of("p", "stored"), config(omitted).getAppPrivateConfig());
    assertEquals(Map.of("a", "new"), config(replaced).getAppConfig());
    assertEquals(Map.of("p", "stored"), config(replaced).getAppPrivateConfig());
  }

  @Test
  void aPersonCannotAddChangeOrRemoveTheApplicationConfig() {
    Authorizer authorizer = mock(Authorizer.class);
    SecurityContext person = mock(SecurityContext.class);
    when(authorizer.shouldMaskPasswords(person)).thenReturn(true);
    IngestionPipeline stored =
        applicationPipeline(Map.of("host", "a", "key", "k"), Map.of("p", "stored"));
    List<IngestionPipeline> refusedUpdates =
        List.of(
            applicationPipeline(Map.of("host", "b", "key", "k"), Map.of("p", "stored")),
            applicationPipeline(Map.of("host", "a", "key", "k"), null),
            applicationPipeline(Map.of("host", "a", "key", "k"), Map.of()),
            storedPipeline()
                .withSourceConfig(
                    new SourceConfig()
                        .withConfig(
                            Map.of(
                                "appConfig", Map.of("host", "a", "key", "k"),
                                "appPrivateConfig", Map.of("p", "stored")))));

    for (IngestionPipeline update : refusedUpdates) {
      assertRefused(authorizer, person, update, stored);
    }
    assertRefused(authorizer, person, applicationPipeline(Map.of("type", "Exporter"), null), null);
  }

  @Test
  void aPersonCanWriteAnApplicationPipelineThatKeepsItsConfig() {
    Authorizer authorizer = mock(Authorizer.class);
    SecurityContext person = mock(SecurityContext.class);
    when(authorizer.shouldMaskPasswords(person)).thenReturn(true);
    IngestionPipeline stored =
        applicationPipeline(Map.of("host", "a", "key", "k"), Map.of("p", "stored"));
    IngestionPipeline reordered =
        applicationPipeline(Map.of("key", "k", "host", "a"), Map.of("p", "stored"));
    IngestionPipeline omitted = applicationPipeline(null, null);
    IngestionPipelineSecrets.keepStoredApplicationConfig(omitted, stored);

    for (IngestionPipeline update : List.of(reordered, omitted)) {
      IngestionPipelineSecrets.acceptApplicationConfigOnlyFromBots(
          authorizer, person, update, stored);
    }
    IngestionPipelineSecrets.acceptApplicationConfigOnlyFromBots(
        authorizer, person, applicationPipeline(Map.of(), null), null);
    IngestionPipelineSecrets.acceptApplicationConfigOnlyFromBots(
        authorizer, person, storedPipeline(), storedPipeline());
  }

  @Test
  void aBotCanSetTheApplicationConfig() {
    Authorizer authorizer = mock(Authorizer.class);
    SecurityContext bot = mock(SecurityContext.class);
    IngestionPipeline stored = applicationPipeline(Map.of("host", "a"), Map.of("p", "stored"));

    IngestionPipelineSecrets.acceptApplicationConfigOnlyFromBots(
        authorizer, bot, applicationPipeline(Map.of("host", "b"), null), stored);
    IngestionPipelineSecrets.acceptApplicationConfigOnlyFromBots(
        authorizer, bot, applicationPipeline(Map.of("host", "b"), Map.of("p", "new")), null);
  }

  private static final String DBT_SECRET =
      "/sourceConfig/config/dbtConfigSource/dbtSecurityConfig/awsSecretAccessKey";
  private static final String DBT_REGION =
      "/sourceConfig/config/dbtConfigSource/dbtSecurityConfig/awsRegion";

  @Test
  void aPatchThatCopiesOrMovesASecretReadsIt() {
    EntityMaskerFactory.createEntityMasker();
    IngestionPipeline stored = dbtPipeline("stored-secret");

    assertTrue(readsSecret(stored, Json.createPatchBuilder().copy("/description", DBT_SECRET)));
    assertTrue(readsSecret(stored, Json.createPatchBuilder().copy("/displayName", DBT_SECRET)));
    assertTrue(readsSecret(stored, Json.createPatchBuilder().move("/description", DBT_SECRET)));
  }

  @Test
  void aPatchThatTestsASecretReadsIt() {
    EntityMaskerFactory.createEntityMasker();
    IngestionPipeline stored = dbtPipeline("stored-secret");

    assertTrue(readsSecret(stored, Json.createPatchBuilder().test(DBT_SECRET, "stored-secret")));
    assertTrue(
        readsSecret(
            stored,
            Json.createPatchBuilder().test(DBT_SECRET, PasswordEntityMasker.PASSWORD_MASK)));
  }

  @Test
  void aPatchOfOtherValuesOrOfASecretsOwnPathReadsNoSecret() {
    EntityMaskerFactory.createEntityMasker();
    IngestionPipeline stored = dbtPipeline("stored-secret");

    assertFalse(readsSecret(stored, Json.createPatchBuilder().replace("/description", "new")));
    assertFalse(readsSecret(stored, Json.createPatchBuilder().copy("/description", DBT_REGION)));
    assertFalse(readsSecret(stored, Json.createPatchBuilder().replace(DBT_SECRET, "new-secret")));
    assertFalse(readsSecret(stored, Json.createPatchBuilder().remove("/missing")));
  }

  @Test
  void aPatchThatCopiesTheApplicationConfigReadsIt() {
    EntityMaskerFactory.createEntityMasker();
    IngestionPipeline stored = applicationPipeline(Map.of("host", "a"), Map.of("p", "stored"));

    assertTrue(
        readsSecret(
            stored,
            Json.createPatchBuilder().copy("/description", "/sourceConfig/config/appConfig/host")));
    assertTrue(
        readsSecret(
            stored,
            Json.createPatchBuilder().test("/sourceConfig/config/appPrivateConfig/p", "stored")));
    assertFalse(readsSecret(stored, Json.createPatchBuilder().replace("/description", "new")));
  }

  @Test
  void aPatchOfTheApplicationConfigAtItsOwnPathsReadsNoSecret() {
    EntityMaskerFactory.createEntityMasker();
    IngestionPipeline stored = applicationPipeline(Map.of("host", "a"), Map.of("p", "stored"));

    assertFalse(
        readsSecret(
            stored,
            Json.createPatchBuilder().replace("/sourceConfig/config/appPrivateConfig/p", "new")));
    assertFalse(
        readsSecret(
            stored, Json.createPatchBuilder().add("/sourceConfig/config/appConfig/port", "1")));
    assertFalse(
        readsSecret(
            stored, Json.createPatchBuilder().remove("/sourceConfig/config/appPrivateConfig")));
  }

  private static boolean readsSecret(IngestionPipeline stored, JsonPatchBuilder patch) {
    JsonPatch built = patch.build();
    return IngestionPipelineSecrets.readsSecret(stored, built);
  }

  private static IngestionPipeline dbtPipeline(String secret) {
    AWSCredentials credentials =
        new AWSCredentials()
            .withAwsAccessKeyId("access-key")
            .withAwsSecretAccessKey(secret)
            .withAwsRegion("us-east-1");
    DbtPipeline dbt =
        new DbtPipeline().withDbtConfigSource(new DbtS3Config().withDbtSecurityConfig(credentials));
    return storedPipeline()
        .withPipelineType(PipelineType.DBT)
        .withDescription("stored description")
        .withSourceConfig(new SourceConfig().withConfig(dbt));
  }

  private static void assertRefused(
      Authorizer authorizer,
      SecurityContext securityContext,
      IngestionPipeline update,
      IngestionPipeline stored) {
    BadRequestException refused =
        assertThrows(
            BadRequestException.class,
            () ->
                IngestionPipelineSecrets.acceptApplicationConfigOnlyFromBots(
                    authorizer, securityContext, update, stored));
    assertEquals(IngestionPipelineSecrets.APPLICATION_CONFIG_WRITE_REFUSED, refused.getMessage());
  }
}
