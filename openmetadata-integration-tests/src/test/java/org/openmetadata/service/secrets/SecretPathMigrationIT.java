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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestLane;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.services.CreateDatabaseService;
import org.openmetadata.schema.api.services.CreateDatabaseService.DatabaseServiceType;
import org.openmetadata.schema.api.services.DatabaseConnection;
import org.openmetadata.schema.api.services.ingestionPipelines.CreateIngestionPipeline;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.services.ServiceType;
import org.openmetadata.schema.entity.services.ingestionPipelines.AirflowConfig;
import org.openmetadata.schema.entity.services.ingestionPipelines.IngestionPipeline;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineType;
import org.openmetadata.schema.metadataIngestion.DbtPipeline;
import org.openmetadata.schema.metadataIngestion.SourceConfig;
import org.openmetadata.schema.metadataIngestion.dbtconfig.DbtHttpConfig;
import org.openmetadata.schema.metadataIngestion.dbtconfig.DbtHttpHeaders;
import org.openmetadata.schema.services.connections.database.SnowflakeConnection;
import org.openmetadata.schema.services.connections.metadata.OpenMetadataConnection;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.fernet.Fernet;
import org.openmetadata.service.secrets.SecretHolder.StoredRow;
import org.openmetadata.service.secrets.SecretPathMigration.Deployment;
import org.openmetadata.service.secrets.SecretPathMigration.Mode;
import org.openmetadata.service.secrets.SecretPathMigration.Options;
import org.openmetadata.service.secrets.SecretPathMigrationReport.Count;
import org.openmetadata.service.secrets.SecretPathMigrationReport.Deletion;
import org.openmetadata.service.secrets.SecretsManager.SecretInventory;

/**
 * A deployment that wrote its secrets as cluster {@code path-old}, now running as {@code path-new}
 * against the same secrets manager. Services and a pipeline are created through the API, then
 * moved through the repositories' own storage paths.
 *
 * <p>The suite's server runs the {@code db} secrets manager, so the class swaps in two in-memory
 * external managers and restores the original afterwards. The move only reads this class's rows.
 *
 * <p>Serial: it swaps the process-wide secrets manager, which every other class's requests use
 * while it is swapped.
 */
@Tag(TestLane.SERIAL)
@ExtendWith(TestNamespaceExtension.class)
class SecretPathMigrationIT {
  private static final SecretNamespace OLD = new SecretNamespace("it", "path-old");
  private static final SecretNamespace NEW = new SecretNamespace("it", "path-new");
  private static final String PASSWORD_POINTER = "/connection/config/password";
  private static final String HEADER_POINTER =
      "/sourceConfig/config/dbtConfigSource/dbtHttpHeaders/Authorization";
  private static final Date START_DATE = Date.from(Instant.parse("2022-06-10T15:06:47Z"));

  private static SecretsManager original;
  private static InMemorySecretsManager oldVault;
  private static InMemorySecretsManager newVault;

  private final Set<UUID> rows = new HashSet<>();

  @BeforeAll
  static void installVaults() {
    original = SecretsManagerFactory.getSecretsManager();
    oldVault = new InMemorySecretsManager(config(OLD));
    newVault = new InMemorySecretsManager(config(NEW));
  }

  @AfterAll
  static void restoreSecretsManager() {
    SecretsManagerFactory.setSecretsManager(original);
  }

  @BeforeEach
  void writeAsTheOldDeployment() {
    SecretsManagerFactory.setSecretsManager(oldVault);
  }

  @Test
  void ownSecretsMoveSharedReferencesFollowAndOldCopiesGoOnlyWhenAsked(TestNamespace ns) {
    DatabaseService warehouse = service(ns, "warehouse", "warehouse-password");
    DatabaseService lake = service(ns, "lake", reference(oldId(warehouse)));
    DatabaseService byo = service(ns, "byo", reference("/it/user/byo"));
    IngestionPipeline dbt = dbtPipeline(ns, warehouse, "Bearer dbt-token");
    String oldHeader = storedReference(Entity.INGESTION_PIPELINE, dbt.getId(), HEADER_POINTER);
    switchToTheNewDeployment();

    String before = stored(Entity.DATABASE_SERVICE, warehouse.getId());
    SecretPathMigrationReport report = migration(row -> {}).run(options(Mode.REPORT, false));
    assertEquals(SecretPathMigrationReport.EXIT_PENDING, report.exitCode());
    assertEquals(2, report.total(Count.TO_MOVE));
    assertEquals(1, report.total(Count.REPOINTED));
    assertEquals(before, stored(Entity.DATABASE_SERVICE, warehouse.getId()));

    SecretPathMigrationReport applied = migration(row -> {}).run(options(Mode.APPLY, false));
    assertEquals(SecretPathMigrationReport.EXIT_DONE, applied.exitCode());
    assertEquals(newId(warehouse), storedReference(Entity.DATABASE_SERVICE, warehouse.getId()));
    assertEquals(newId(warehouse), storedReference(Entity.DATABASE_SERVICE, lake.getId()));
    assertEquals("/it/user/byo", storedReference(Entity.DATABASE_SERVICE, byo.getId()));
    String newHeader = storedReference(Entity.INGESTION_PIPELINE, dbt.getId(), HEADER_POINTER);
    assertTrue(newHeader.startsWith(newVault.referencePrefix(NEW)), newHeader);
    assertEquals("warehouse-password", newVault.getSecretsMap().get(newId(warehouse)));
    assertEquals("Bearer dbt-token", newVault.getSecretsMap().get(newHeader));
    assertNotNull(ledgerOf(newVault.serviceRoot(NEW, ServiceType.DATABASE, warehouse.getName())));

    describe(warehouse, "edited after the move");
    assertTrue(
        newVault.getSecretsMap().containsKey(oldId(warehouse)), "an edit keeps the old copy");
    SecretPathMigrationReport second = migration(row -> {}).run(options(Mode.APPLY, false));
    assertEquals(0, second.total(Count.MOVED));
    assertEquals(SecretPathMigrationReport.EXIT_DONE, second.exitCode());

    SecretPathMigrationReport deleted = migration(row -> {}).run(options(Mode.APPLY, true));
    assertEquals(2, deleted.deletions(Deletion.DELETED));
    assertFalse(newVault.getSecretsMap().containsKey(oldId(warehouse)));
    assertFalse(newVault.getSecretsMap().containsKey(oldHeader));
    assertEquals("warehouse-password", newVault.getSecretsMap().get(newId(warehouse)));
  }

  @Test
  void aServiceEditedWhileTheMoveRunsKeepsTheEdit(TestNamespace ns) {
    DatabaseService warehouse = service(ns, "edited", "edited-password");
    switchToTheNewDeployment();

    SecretPathMigrationReport report =
        migration(row -> describe(warehouse, "edited during the move"))
            .run(options(Mode.APPLY, false));

    assertEquals(1, report.total(Count.CHANGED));
    assertEquals(oldId(warehouse), storedReference(Entity.DATABASE_SERVICE, warehouse.getId()));
    assertEquals(
        "edited during the move",
        JsonUtils.readTree(stored(Entity.DATABASE_SERVICE, warehouse.getId()))
            .path("description")
            .asText());
    assertEquals(
        SecretPathMigrationReport.EXIT_DONE,
        migration(row -> {}).run(options(Mode.APPLY, false)).exitCode());
  }

  private void switchToTheNewDeployment() {
    newVault.getSecretsMap().putAll(oldVault.getSecretsMap());
    SecretsManagerFactory.setSecretsManager(newVault);
  }

  private SecretPathMigration migration(Consumer<StoredRow> beforeSave) {
    List<SecretHolder> holders =
        SecretHolders.forDeployment(newVault, Entity.getJdbi()).stream()
            .map(holder -> (SecretHolder) new OnlyTheseRows(holder, rows, beforeSave))
            .toList();
    return new SecretPathMigration(
        new Deployment(
            newVault,
            holders,
            new MovedSecrets(() -> Entity.getCollectionDAO().entityExtensionDAO(), newVault),
            EntityCacheEviction::none,
            List::of,
            OpenMetadataConnection::new));
  }

  private static Options options(Mode mode, boolean deleteOld) {
    return new Options(OLD, mode, deleteOld, () -> true);
  }

  private DatabaseService service(TestNamespace ns, String name, String password) {
    CreateDatabaseService request =
        new CreateDatabaseService()
            .withName(ns.prefix(name + "_" + UUID.randomUUID().toString().substring(0, 8)))
            .withServiceType(DatabaseServiceType.Snowflake)
            .withConnection(
                new DatabaseConnection()
                    .withConfig(
                        new SnowflakeConnection()
                            .withAccount("account")
                            .withUsername("user")
                            .withWarehouse("warehouse")
                            .withPassword(password)));
    DatabaseService service = SdkClients.adminClient().databaseServices().create(request);
    rows.add(service.getId());
    return ns.trackRoot(Entity.DATABASE_SERVICE, service);
  }

  private IngestionPipeline dbtPipeline(TestNamespace ns, DatabaseService service, String header) {
    DbtHttpHeaders headers = new DbtHttpHeaders();
    headers.setAdditionalProperty("Authorization", header);
    IngestionPipeline pipeline =
        SdkClients.adminClient()
            .ingestionPipelines()
            .create(
                new CreateIngestionPipeline()
                    .withName(ns.prefix("dbt_" + UUID.randomUUID().toString().substring(0, 8)))
                    .withPipelineType(PipelineType.DBT)
                    .withService(service.getEntityReference())
                    .withSourceConfig(
                        new SourceConfig()
                            .withConfig(
                                new DbtPipeline()
                                    .withDbtConfigSource(
                                        new DbtHttpConfig()
                                            .withDbtManifestHttpPath("https://dbt.example/manifest")
                                            .withDbtHttpHeaders(headers))))
                    .withAirflowConfig(new AirflowConfig().withStartDate(START_DATE)));
    rows.add(pipeline.getId());
    return pipeline;
  }

  private static void describe(DatabaseService service, String description) {
    SdkClients.adminClient()
        .databaseServices()
        .patch(
            service.getId().toString(),
            JsonUtils.readTree(
                "[{\"op\":\"add\",\"path\":\"/description\",\"value\":\"" + description + "\"}]"));
  }

  private String oldId(DatabaseService service) {
    return oldVault.buildSecretId(
        false, oldVault.serviceRoot(OLD, ServiceType.DATABASE, service.getName()), "password");
  }

  private String newId(DatabaseService service) {
    return newVault.buildSecretId(
        false, newVault.serviceRoot(NEW, ServiceType.DATABASE, service.getName()), "password");
  }

  private static String reference(String name) {
    return SecretsManager.SECRET_FIELD_PREFIX + name;
  }

  private static String storedReference(String entityType, UUID id) {
    return storedReference(entityType, id, PASSWORD_POINTER);
  }

  private static String storedReference(String entityType, UUID id, String pointer) {
    return StoredReferences.at(
            JsonUtils.readTree(stored(entityType, id)), pointer, Fernet.getInstance())
        .orElseThrow(() -> new AssertionError("no reference at " + pointer));
  }

  private static String stored(String entityType, UUID id) {
    return Entity.getEntityRepository(entityType).getDao().findJsonByIdForUpdate(id, Include.ALL);
  }

  private static String ledgerOf(String root) {
    UUID id =
        UUID.nameUUIDFromBytes(("secrets.mapOwnership:" + root).getBytes(StandardCharsets.UTF_8));
    return Entity.getCollectionDAO().entityExtensionDAO().getExtension(id, "secrets.mapOwnership");
  }

  private static SecretsManager.SecretsConfig config(SecretNamespace namespace) {
    return new SecretsManager.SecretsConfig(
        namespace.clusterName(), namespace.prefix(), List.of(), null);
  }

  /** The real holders, restricted to this class's rows, so the suite's other data cannot interfere. */
  private record OnlyTheseRows(SecretHolder delegate, Set<UUID> ids, Consumer<StoredRow> beforeSave)
      implements SecretHolder {
    @Override
    public String entityType() {
      return delegate.entityType();
    }

    @Override
    public void forEachRow(Consumer<StoredRow> visitor) {
      delegate.forEachRow(
          row -> {
            if (ids.contains(row.id())) {
              visitor.accept(row);
            }
          });
    }

    @Override
    public Optional<SecretInventory> inventory(StoredRow row, SecretNamespace namespace) {
      return delegate.inventory(row, namespace);
    }

    @Override
    public boolean saveIfUnchanged(StoredRow row, JsonNode updated, Consumer<JsonNode> afterStore) {
      beforeSave.accept(row);
      return delegate.saveIfUnchanged(row, updated, afterStore);
    }
  }
}
