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

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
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
import org.openmetadata.schema.entity.services.ingestionPipelines.CheckpointStepCounts;
import org.openmetadata.schema.entity.services.ingestionPipelines.IngestionPipeline;
import org.openmetadata.schema.entity.services.ingestionPipelines.IngestionPipelineCheckpoint;
import org.openmetadata.schema.entity.services.ingestionPipelines.IngestionPipelineCheckpointSummary;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineType;
import org.openmetadata.schema.metadataIngestion.DatabaseServiceAutoClassificationPipeline;
import org.openmetadata.schema.metadataIngestion.SourceConfig;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;

@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
public class IngestionPipelineCheckpointIT {
  @Test
  void replacesSnapshotsAndPreservesHistoricalErrors(TestNamespace ns) {
    Fixture fixture = fixture(ns);
    assertEquals(0L, summary(fixture).getCompletedCount());
    IngestionPipelineCheckpoint incomplete = checkpoint(fixture, false, 0, 1);
    assertEquals(incomplete, put(SdkClients.adminClient(), fixture, incomplete));
    assertEquals(0L, summary(fixture).getCompletedCount());
    assertEquals(1L, summary(fixture).getSteps().get("sampler").getErrors());

    IngestionPipelineCheckpoint complete = checkpoint(fixture, true, 1, 1);
    put(SdkClients.adminClient(), fixture, complete);
    put(SdkClients.adminClient(), fixture, complete);
    IngestionPipelineCheckpointSummary summary = summary(fixture);
    assertEquals(1L, summary.getCompletedCount());
    assertEquals(1L, summary.getSteps().get("sampler").getErrors());
    assertEquals(1L, summary.getSteps().get("sampler").getRecords());
    Map<?, ?> expected = lookup(SdkClients.adminClient(), fixture, fixture.table());
    assertTrue(expected.containsKey(fixture.table().getId().toString()));
    Map<?, ?> outcomes =
        SdkClients.adminClient()
            .getHttpClient()
            .execute(
                HttpMethod.POST,
                fixture.path() + "/lookup",
                Map.of(
                    "entityType", "table",
                    "entityIds", List.of(fixture.table().getId()),
                    "extra", "ignored"),
                Map.class);
    assertEquals(expected, outcomes);
  }

  @Test
  void freshRunDoesNotRecoverEarlierRun(TestNamespace ns) {
    Fixture fixture = fixture(ns);
    put(SdkClients.adminClient(), fixture, checkpoint(fixture, true, 1, 1));
    Fixture fresh =
        new Fixture(fixture.service(), fixture.table(), fixture.pipeline(), UUID.randomUUID());
    assertEquals(0L, summary(fresh).getCompletedCount());
    assertTrue(summary(fresh).getSteps().isEmpty());
    assertTrue(lookup(SdkClients.adminClient(), fresh, fresh.table()).isEmpty());
  }

  @Test
  void statusWritePermissionIsIndependentOfPipelineReadAndTablePermissions(TestNamespace ns) {
    Fixture fixture = fixture(ns);
    IngestionPipelineCheckpoint checkpoint = checkpoint(fixture, true, 1, 0);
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
                OpenMetadataException.class,
                () ->
                    restricted
                        .getHttpClient()
                        .execute(
                            HttpMethod.GET,
                            fixture.path() + "/summary",
                            null,
                            IngestionPipelineCheckpointSummary.class))
            .getStatusCode());
    assertEquals(
        403,
        assertThrows(
                OpenMetadataException.class, () -> lookup(restricted, fixture, fixture.table()))
            .getStatusCode());
    assertEquals(checkpoint, put(restricted, fixture, checkpoint));
    assertEquals(1L, summary(fixture).getCompletedCount());
  }

  @Test
  void pipelineReadersCanRecoverOutcomesDespiteDeniedTablePermissions(TestNamespace ns) {
    Fixture fixture = fixture(ns);
    put(SdkClients.adminClient(), fixture, checkpoint(fixture, true, 3, 2));
    IngestionPipelineCheckpointSummary saved = summary(fixture);
    assertEquals(1L, saved.getCompletedCount());
    assertEquals(3L, saved.getSteps().get("sampler").getRecords());
    assertEquals(2L, saved.getSteps().get("sampler").getErrors());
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
    IngestionPipelineCheckpointSummary recovered =
        restricted
            .getHttpClient()
            .execute(
                HttpMethod.GET,
                fixture.path() + "/summary",
                null,
                IngestionPipelineCheckpointSummary.class);
    assertEquals(saved, recovered);
    assertEquals(
        403,
        assertThrows(
                OpenMetadataException.class,
                () -> put(restricted, fixture, checkpoint(fixture, true, 1, 0)))
            .getStatusCode());
    assertEquals(saved, summary(fixture));
  }

  @Test
  void ingestionBotCanCheckpoint(TestNamespace ns) {
    Fixture fixture = fixture(ns);
    IngestionPipelineCheckpoint checkpoint = checkpoint(fixture, true, 1, 0);
    assertEquals(checkpoint, put(SdkClients.ingestionBotClient(), fixture, checkpoint));
    assertEquals(1L, summary(fixture).getCompletedCount());
  }

  @Test
  void agentsHaveIndependentCheckpointsForTheSameTable(TestNamespace ns) {
    Fixture first = fixture(ns);
    put(SdkClients.adminClient(), first, checkpoint(first, true, 1, 1));
    Fixture second =
        new Fixture(
            first.service(),
            first.table(),
            createPipeline(ns, first.service(), "second"),
            first.runId());
    assertEquals(0L, summary(second).getCompletedCount());
    put(SdkClients.adminClient(), second, checkpoint(second, false, 0, 2));
    assertEquals(0L, summary(second).getCompletedCount());
    assertEquals(2L, summary(second).getSteps().get("sampler").getErrors());
    assertEquals(1L, summary(first).getCompletedCount());
    assertEquals(1L, summary(first).getSteps().get("sampler").getErrors());
  }

  @Test
  void rejectsTablesOutsideThePipelineService(TestNamespace ns) {
    Fixture fixture = fixture(ns);
    DatabaseSchema otherSchema = DatabaseSchemaTestFactory.createSimple(ns);
    Table otherTable = TableTestFactory.createSimple(ns, otherSchema.getFullyQualifiedName());
    IngestionPipelineCheckpoint checkpoint = checkpoint(fixture, true, 1, 0);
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
                            fixture.path() + "/table/" + otherTable.getId(),
                            checkpoint,
                            IngestionPipelineCheckpoint.class))
            .getStatusCode());
    assertEquals(
        400,
        assertThrows(
                OpenMetadataException.class,
                () -> lookup(SdkClients.adminClient(), fixture, otherTable))
            .getStatusCode());
    assertEquals(0L, summary(fixture).getCompletedCount());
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

  private IngestionPipelineCheckpoint checkpoint(
      Fixture fixture, boolean completed, long records, long errors) {
    return new IngestionPipelineCheckpoint()
        .withRunId(fixture.runId())
        .withCompleted(completed)
        .withSteps(
            Map.of("sampler", new CheckpointStepCounts().withRecords(records).withErrors(errors)));
  }

  private IngestionPipelineCheckpoint put(
      OpenMetadataClient client, Fixture fixture, IngestionPipelineCheckpoint checkpoint) {
    return client
        .getHttpClient()
        .execute(
            HttpMethod.PUT,
            fixture.path() + "/table/" + fixture.table().getId(),
            checkpoint,
            IngestionPipelineCheckpoint.class);
  }

  private IngestionPipelineCheckpointSummary summary(Fixture fixture) {
    return SdkClients.adminClient()
        .getHttpClient()
        .execute(
            HttpMethod.GET,
            fixture.path() + "/summary",
            null,
            IngestionPipelineCheckpointSummary.class);
  }

  private Map<?, ?> lookup(OpenMetadataClient client, Fixture fixture, Table table) {
    return client
        .getHttpClient()
        .execute(
            HttpMethod.POST,
            fixture.path() + "/lookup",
            Map.of("entityType", "table", "entityIds", List.of(table.getId())),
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
