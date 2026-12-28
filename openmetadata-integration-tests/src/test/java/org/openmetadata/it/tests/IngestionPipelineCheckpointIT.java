/*
 *  Copyright 2025 Collate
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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.TableTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.services.ingestionPipelines.CreateIngestionPipeline;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.services.ingestionPipelines.AirflowConfig;
import org.openmetadata.schema.entity.services.ingestionPipelines.IngestionPipeline;
import org.openmetadata.schema.entity.services.ingestionPipelines.IngestionPipelineCheckpoint;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineType;
import org.openmetadata.schema.metadataIngestion.DatabaseServiceAutoClassificationPipeline;
import org.openmetadata.schema.metadataIngestion.SourceConfig;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;

@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
public class IngestionPipelineCheckpointIT {
  @Test
  void repeatedCompletedMarkerPreservesOneTableAndWarnings(TestNamespace ns) {
    Fixture fixture = fixture(ns);
    assertTrue(lookup(SdkClients.adminClient(), fixture, fixture.table()).isEmpty());
    IngestionPipelineCheckpoint complete = checkpoint(fixture, 2);
    assertEquals(complete, put(SdkClients.adminClient(), fixture, complete));
    put(SdkClients.adminClient(), fixture, complete);
    assertEquals(complete, savedCheckpoint(fixture));
    Map<?, ?> expected = lookup(SdkClients.adminClient(), fixture, fixture.table());
    assertTrue(expected.containsKey(fixture.table().getId().toString()));
    assertEquals(
        400,
        assertThrows(
                OpenMetadataException.class,
                () ->
                    SdkClients.adminClient()
                        .getHttpClient()
                        .execute(
                            HttpMethod.POST,
                            fixture.path() + "/lookup",
                            Map.of(
                                "entityIds", List.of(fixture.table().getId()), "extra", "ignored"),
                            Map.class))
            .getStatusCode());
  }

  @Test
  void lookupReturnsCompletedTablesAndTheirWarnings(TestNamespace ns) {
    Fixture first = fixture(ns);
    Table secondTable =
        TableTestFactory.createWithName(
            ns, first.table().getDatabaseSchema().getFullyQualifiedName(), "second_table");
    Fixture second = new Fixture(first.service(), secondTable, first.pipeline(), first.runId());
    put(SdkClients.adminClient(), first, checkpoint(first, 2));
    put(SdkClients.adminClient(), second, checkpoint(second, 3));
    Map<?, ?> saved = lookup(SdkClients.adminClient(), first, first.table(), secondTable);
    assertEquals(2, saved.size());
    assertEquals(checkpoint(first, 2), savedCheckpoint(first));
    assertEquals(checkpoint(second, 3), savedCheckpoint(second));

    SdkClients.adminClient().tables().delete(secondTable.getId());
    String survivingTableId = first.table().getId().toString();
    assertEquals(
        Map.of(survivingTableId, saved.get(survivingTableId)),
        lookup(SdkClients.adminClient(), first, first.table(), secondTable));
    assertTrue(lookup(SdkClients.adminClient(), first, secondTable).isEmpty());
  }

  @Test
  void freshRunDoesNotRecoverEarlierRun(TestNamespace ns) {
    Fixture fixture = fixture(ns);
    put(SdkClients.adminClient(), fixture, checkpoint(fixture, 1));
    Fixture fresh =
        new Fixture(fixture.service(), fixture.table(), fixture.pipeline(), UUID.randomUUID());
    assertTrue(lookup(SdkClients.adminClient(), fresh, fresh.table()).isEmpty());
  }

  @Test
  void classifierWarningsSurviveDisablingClassification(TestNamespace ns) {
    Fixture fixture = fixture(ns);
    OpenMetadataClient admin = SdkClients.adminClient();
    IngestionPipelineCheckpoint before =
        checkpoint(fixture, 0).withWarnings(Map.of("classifier", 2L));
    put(admin, fixture, before);
    IngestionPipeline updated =
        admin
            .ingestionPipelines()
            .patch(
                fixture.pipeline().getId(),
                JsonUtils.readTree(
                    """
                    [{"op":"add","path":"/sourceConfig/config/enableAutoClassification","value":false}]
                    """));
    assertEquals(
        Boolean.FALSE,
        JsonUtils.convertValue(
                updated.getSourceConfig().getConfig(),
                DatabaseServiceAutoClassificationPipeline.class)
            .getEnableAutoClassification());
    assertEquals(before, savedCheckpoint(fixture));

    IngestionPipelineCheckpoint after =
        checkpoint(fixture, 0).withWarnings(Map.of("classifier", 3L));
    put(admin, fixture, after);
    assertEquals(after, savedCheckpoint(fixture));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("malformedWarnings")
  void rejectsMalformedWarningEntries(WarningCase warningCase, TestNamespace ns) {
    Fixture fixture = fixture(ns);
    assertEquals(
        400,
        assertThrows(
                OpenMetadataException.class,
                () ->
                    SdkClients.adminClient()
                        .getHttpClient()
                        .execute(
                            HttpMethod.PUT,
                            fixture.path() + "/" + fixture.table().getId(),
                            Map.of("runId", fixture.runId(), "warnings", warningCase.warnings()),
                            IngestionPipelineCheckpoint.class))
            .getStatusCode());
  }

  private static Stream<WarningCase> malformedWarnings() {
    return Stream.of(
        new WarningCase("string count", Map.of("sampler", "2")),
        new WarningCase("decimal count", Map.of("sampler", 2.0)),
        new WarningCase("unknown step", Map.of("other", 2)));
  }

  private record WarningCase(String name, Map<String, ?> warnings) {
    @Override
    public String toString() {
      return name;
    }
  }

  @Test
  void statusWritePermissionIsIndependentOfPipelineReadAndTablePermissions(TestNamespace ns) {
    Fixture fixture = fixture(ns);
    IngestionPipelineCheckpoint checkpoint = checkpoint(fixture, 0);
    assertEquals(
        403,
        assertThrows(
                OpenMetadataException.class,
                () -> put(SdkClients.testUserClient(), fixture, checkpoint))
            .getStatusCode());
    OpenMetadataClient restricted = statusOnlyClient(ns);
    assertEquals(
        403,
        assertThrows(
                OpenMetadataException.class, () -> lookup(restricted, fixture, fixture.table()))
            .getStatusCode());
    assertEquals(checkpoint, put(restricted, fixture, checkpoint));
    assertEquals(checkpoint, savedCheckpoint(fixture));
  }

  @Test
  void pipelineReadersCanRecoverOutcomesDespiteDeniedTablePermissions(TestNamespace ns) {
    Fixture fixture = fixture(ns);
    put(SdkClients.adminClient(), fixture, checkpoint(fixture, 2));
    IngestionPipelineCheckpoint saved = savedCheckpoint(fixture);
    assertEquals(checkpoint(fixture, 2), saved);
    OpenMetadataClient restricted =
        policyClient(
            ns,
            List.of(
                new Rule()
                    .withName("allowPipelineView")
                    .withResources(List.of(Entity.INGESTION_PIPELINE))
                    .withOperations(List.of(MetadataOperation.VIEW_ALL))
                    .withEffect(Rule.Effect.ALLOW),
                new Rule()
                    .withName("denyStatusWrite")
                    .withResources(List.of(Entity.INGESTION_PIPELINE))
                    .withOperations(List.of(MetadataOperation.EDIT_INGESTION_PIPELINE_STATUS))
                    .withEffect(Rule.Effect.DENY),
                new Rule()
                    .withName("denyTableView")
                    .withResources(List.of(Entity.TABLE))
                    .withOperations(List.of(MetadataOperation.VIEW_ALL))
                    .withEffect(Rule.Effect.DENY)));
    assertEquals(
        fixture.pipeline().getId(),
        restricted.ingestionPipelines().get(fixture.pipeline().getId().toString()).getId());
    assertEquals(
        403,
        assertThrows(
                OpenMetadataException.class,
                () -> restricted.tables().get(fixture.table().getId().toString()))
            .getStatusCode());
    assertEquals(
        lookup(SdkClients.adminClient(), fixture, fixture.table()),
        lookup(restricted, fixture, fixture.table()));
    assertEquals(
        403,
        assertThrows(
                OpenMetadataException.class, () -> put(restricted, fixture, checkpoint(fixture, 0)))
            .getStatusCode());
    assertEquals(saved, savedCheckpoint(fixture));
  }

  @Test
  void ingestionBotCanCheckpoint(TestNamespace ns) {
    Fixture fixture = fixture(ns);
    IngestionPipelineCheckpoint checkpoint = checkpoint(fixture, 0);
    assertEquals(checkpoint, put(SdkClients.ingestionBotClient(), fixture, checkpoint));
    assertEquals(checkpoint, savedCheckpoint(fixture));
  }

  @Test
  void agentsHaveIndependentCheckpointsForTheSameTable(TestNamespace ns) {
    Fixture first = fixture(ns);
    put(SdkClients.adminClient(), first, checkpoint(first, 1));
    Fixture second =
        new Fixture(
            first.service(),
            first.table(),
            createPipeline(ns, first.service(), "second"),
            first.runId());
    assertTrue(lookup(SdkClients.adminClient(), second, second.table()).isEmpty());
    put(SdkClients.adminClient(), second, checkpoint(second, 2));
    assertEquals(checkpoint(second, 2), savedCheckpoint(second));
    assertEquals(checkpoint(first, 1), savedCheckpoint(first));
  }

  @Test
  void rejectsTablesOutsideThePipelineService(TestNamespace ns) {
    Fixture fixture = fixture(ns);
    DatabaseSchema otherSchema = DatabaseSchemaTestFactory.createSimple(ns);
    Table otherTable = TableTestFactory.createSimple(ns, otherSchema.getFullyQualifiedName());
    IngestionPipelineCheckpoint checkpoint = checkpoint(fixture, 0);
    OpenMetadataClient writer = statusOnlyClient(ns);
    assertEquals(
        400,
        assertThrows(
                OpenMetadataException.class,
                () ->
                    writer
                        .getHttpClient()
                        .execute(
                            HttpMethod.PUT,
                            fixture.path() + "/" + otherTable.getId(),
                            checkpoint,
                            IngestionPipelineCheckpoint.class))
            .getStatusCode());
    assertEquals(
        400,
        assertThrows(
                OpenMetadataException.class,
                () -> lookup(SdkClients.adminClient(), fixture, otherTable))
            .getStatusCode());
    assertTrue(lookup(SdkClients.adminClient(), fixture, fixture.table()).isEmpty());
  }

  private Fixture fixture(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);
    Table table = TableTestFactory.createSimple(ns, schema.getFullyQualifiedName());
    return new Fixture(service, table, createPipeline(ns, service, "pipeline"), UUID.randomUUID());
  }

  private IngestionPipeline createPipeline(TestNamespace ns, DatabaseService service, String name) {
    return SdkClients.adminClient()
        .ingestionPipelines()
        .create(
            new CreateIngestionPipeline()
                .withName(ns.prefix(name))
                .withPipelineType(PipelineType.AUTO_CLASSIFICATION)
                .withService(service.getEntityReference())
                .withAirflowConfig(new AirflowConfig())
                .withSourceConfig(
                    new SourceConfig()
                        .withConfig(new DatabaseServiceAutoClassificationPipeline())));
  }

  private IngestionPipelineCheckpoint checkpoint(Fixture fixture, long warnings) {
    return new IngestionPipelineCheckpoint()
        .withRunId(fixture.runId())
        .withWarnings(warnings == 0 ? Map.of() : Map.of("sampler", warnings));
  }

  private IngestionPipelineCheckpoint put(
      OpenMetadataClient client, Fixture fixture, IngestionPipelineCheckpoint checkpoint) {
    return client
        .getHttpClient()
        .execute(
            HttpMethod.PUT,
            fixture.path() + "/" + fixture.table().getId(),
            checkpoint,
            IngestionPipelineCheckpoint.class);
  }

  private IngestionPipelineCheckpoint savedCheckpoint(Fixture fixture) {
    Object saved =
        lookup(SdkClients.adminClient(), fixture, fixture.table())
            .get(fixture.table().getId().toString());
    return JsonUtils.convertValue(saved, IngestionPipelineCheckpoint.class);
  }

  private Map<?, ?> lookup(OpenMetadataClient client, Fixture fixture, Table... tables) {
    return client
        .getHttpClient()
        .execute(
            HttpMethod.POST,
            fixture.path() + "/lookup",
            Map.of("entityIds", Arrays.stream(tables).map(Table::getId).toList()),
            Map.class);
  }

  private OpenMetadataClient statusOnlyClient(TestNamespace ns) {
    return policyClient(
        ns,
        List.of(
            new Rule()
                .withName("denyCheckpointReads")
                .withResources(List.of(Entity.INGESTION_PIPELINE))
                .withOperations(List.of(MetadataOperation.VIEW_ALL))
                .withEffect(Rule.Effect.DENY),
            new Rule()
                .withName("allowStatus")
                .withResources(List.of(Entity.INGESTION_PIPELINE))
                .withOperations(List.of(MetadataOperation.EDIT_INGESTION_PIPELINE_STATUS))
                .withEffect(Rule.Effect.ALLOW),
            new Rule()
                .withName("denyTablePermissions")
                .withResources(List.of(Entity.TABLE))
                .withOperations(
                    List.of(
                        MetadataOperation.VIEW_ALL,
                        MetadataOperation.EDIT_TAGS,
                        MetadataOperation.EDIT_SAMPLE_DATA))
                .withEffect(Rule.Effect.DENY)));
  }

  private OpenMetadataClient policyClient(TestNamespace ns, List<Rule> rules) {
    var admin = SdkClients.adminClient();
    var policy =
        ns.trackRoot(
            Entity.POLICY,
            admin
                .policies()
                .create(
                    new CreatePolicy().withName(ns.prefix("checkpoint_policy")).withRules(rules)));
    var role =
        ns.trackRoot(
            Entity.ROLE,
            admin
                .roles()
                .create(
                    new CreateRole()
                        .withName(ns.prefix("checkpoint_role"))
                        .withPolicies(List.of(policy.getFullyQualifiedName()))));
    String name = ns.shortPrefix("checkpointviewer");
    var user =
        ns.trackRoot(
            Entity.USER,
            admin
                .users()
                .create(
                    new CreateUser()
                        .withName(name)
                        .withEmail(name + "@test.com")
                        .withRoles(List.of(role.getId()))));
    return SdkClients.createClient(user.getName(), user.getEmail(), new String[] {});
  }

  private record Fixture(
      DatabaseService service, Table table, IngestionPipeline pipeline, UUID runId) {
    String path() {
      return "/v1/services/ingestionPipelines/"
          + pipeline.getFullyQualifiedName()
          + "/checkpoints/"
          + runId;
    }
  }
}
