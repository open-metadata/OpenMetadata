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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.api.services.CreateDatabaseService.DatabaseServiceType;
import org.openmetadata.schema.api.services.DatabaseConnection;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.services.ServiceType;
import org.openmetadata.schema.security.secrets.SecretsManagerProvider;
import org.openmetadata.schema.services.connections.database.SnowflakeConnection;
import org.openmetadata.schema.services.connections.metadata.OpenMetadataConnection;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.SecretsManagerException;
import org.openmetadata.service.fernet.Fernet;
import org.openmetadata.service.jdbi3.CoreRelationshipDAOs.EntityExtensionDAO;
import org.openmetadata.service.secrets.SecretHolder.StoredRow;
import org.openmetadata.service.secrets.SecretPathMigration.Deployment;
import org.openmetadata.service.secrets.SecretPathMigration.Mode;
import org.openmetadata.service.secrets.SecretPathMigration.Options;
import org.openmetadata.service.secrets.SecretPathMigration.Refused;
import org.openmetadata.service.secrets.SecretPathMigrationReport.Count;
import org.openmetadata.service.secrets.SecretPathMigrationReport.Deletion;
import org.openmetadata.service.secrets.SecretsManager.SecretInventory;
import org.openmetadata.service.secrets.SecretsManagerUpdateExtension.PathMigration;

/**
 * A deployment restored from one whose cluster name was {@code source}, now running as {@code
 * target}, both sharing one secrets manager.
 */
class SecretPathMigrationTest {
  private static final String FERNET_KEY = "-uvd2sz2yfe3XoJZnBk3Aw9o_CjL36hHv_yFJlZL3-g=";
  private static final SecretNamespace SOURCE = new SecretNamespace("om", "source");
  private static final String USER_PATH = "/team/vault/byo";
  private static final BooleanSupplier CONFIRMED = () -> true;
  private static final BooleanSupplier NEVER_ASKED =
      () -> {
        throw new AssertionError("asked to confirm a run that should have been refused");
      };

  private final Set<String> unreadable = new HashSet<>();
  private final Map<String, String> extensionRows = new HashMap<>();
  private final Map<String, String> vault = new HashMap<>();
  private InMemorySecretsManager source;
  private InMemorySecretsManager target;

  /** The manager of the deployment as it runs now; it reads and saves the rows. */
  private InMemorySecretsManager current;

  private ServiceRows services;
  private MovedSecrets moves;
  private List<SecretsManagerUpdateExtension> extensions;

  @BeforeEach
  void setUp() {
    Fernet.getInstance().setFernetKey(FERNET_KEY);
    source = sharedVaultManager(SOURCE);
    target = sharedVaultManager(new SecretNamespace("om", "target"));
    current = target;
    services = new ServiceRows();
    moves = new MovedSecrets(this::extensionDao, target);
    extensions = new ArrayList<>();
  }

  @Test
  void aReportCountsWhatWouldMoveAndChangesNothing() {
    UUID warehouse = services.add("warehouse", "warehouse-password");
    services.add("lake", SecretsManager.SECRET_FIELD_PREFIX + oldId("warehouse"));
    services.add("byo", SecretsManager.SECRET_FIELD_PREFIX + USER_PATH);
    String before = services.rows.get(warehouse);
    int vaultSize = vault().size();

    SecretPathMigrationReport report = run(Mode.REPORT, false);

    assertEquals(SecretPathMigrationReport.EXIT_PENDING, report.exitCode());
    assertEquals(1, report.total(Count.TO_MOVE));
    assertEquals(1, report.total(Count.REPOINTED));
    assertEquals(0, report.total(Count.SHARED_KEPT));
    assertEquals(before, services.rows.get(warehouse));
    assertEquals(vaultSize, vault().size());
    assertTrue(moves.all().isEmpty());
  }

  @Test
  void applyCopiesOwnSecretsToTheCurrentIdsAndRepointsSharedReferences() {
    UUID warehouse = services.add("warehouse", "warehouse-password");
    UUID lake = services.add("lake", SecretsManager.SECRET_FIELD_PREFIX + oldId("warehouse"));
    UUID byo = services.add("byo", SecretsManager.SECRET_FIELD_PREFIX + USER_PATH);

    SecretPathMigrationReport report = run(Mode.APPLY, false);

    assertEquals(SecretPathMigrationReport.EXIT_DONE, report.exitCode());
    assertEquals(1, report.total(Count.MOVED));
    assertEquals(1, report.total(Count.REPOINTED));
    assertEquals(newId("warehouse"), services.reference(warehouse));
    assertEquals(newId("warehouse"), services.reference(lake));
    assertEquals(USER_PATH, services.reference(byo));
    assertEquals("warehouse-password", vault().get(newId("warehouse")));
    assertEquals("warehouse-password", vault().get(oldId("warehouse")));
    assertEquals(Set.of(oldId("warehouse")), moves.all().keySet());
  }

  @Test
  void secretsThatCannotBeReadKeepTheirOldReferencesAndLeaveWork() {
    UUID gone = services.add("gone", "gone-password");
    UUID locked = services.add("locked", "locked-password");
    vault().remove(oldId("gone"));
    unreadable.add(oldId("locked"));

    SecretPathMigrationReport report = run(Mode.APPLY, false);

    assertEquals(SecretPathMigrationReport.EXIT_PENDING, report.exitCode());
    assertEquals(1, report.total(Count.MISSING));
    assertEquals(1, report.total(Count.UNREADABLE));
    assertEquals(2, report.total(Count.REMAINING));
    assertEquals(oldId("gone"), services.reference(gone));
    assertEquals(oldId("locked"), services.reference(locked));
  }

  @Test
  void aSecondRunFindsNothingLeft() {
    services.add("warehouse", "warehouse-password");
    run(Mode.APPLY, false);

    SecretPathMigrationReport second = run(Mode.APPLY, false);

    assertEquals(SecretPathMigrationReport.EXIT_DONE, second.exitCode());
    assertEquals(0, second.total(Count.MOVED));
  }

  @Test
  void aRowChangedDuringTheRunIsNotOverwritten() {
    UUID warehouse = services.add("warehouse", "warehouse-password");
    String concurrent = services.json(warehouse, "warehouse", "edited-meanwhile");
    services.beforeSave = () -> services.rows.put(warehouse, concurrent);

    SecretPathMigrationReport report = run(Mode.APPLY, false);

    assertEquals(1, report.total(Count.CHANGED));
    assertEquals(concurrent, services.rows.get(warehouse));
    assertTrue(moves.all().isEmpty());
  }

  @Test
  void aReferenceOutsideTheSchemaIsReportedRatherThanMissed() {
    UUID warehouse = services.add("warehouse", "warehouse-password");
    services.describeWithReference(warehouse, "/om/source/database/elsewhere/token");

    SecretPathMigrationReport report = run(Mode.APPLY, false);

    assertEquals(1, report.total(Count.UNTYPED));
    assertEquals(SecretPathMigrationReport.EXIT_PENDING, report.exitCode());
  }

  // Review of PR #40848: a name matching the owner's secret is still not a credential field.
  @Test
  void theSameReferenceOutsideACredentialFieldIsNeitherMovedNorRepointed() {
    UUID warehouse = services.add("warehouse", "warehouse-password");
    UUID lake = services.add("lake", SecretsManager.SECRET_FIELD_PREFIX + oldId("warehouse"));
    services.describeWithReference(warehouse, oldId("warehouse"));
    services.describeWithReference(lake, oldId("warehouse"));
    String warehouseDescription = services.description(warehouse);
    String lakeDescription = services.description(lake);

    SecretPathMigrationReport report = run(Mode.APPLY, false);

    assertEquals(newId("warehouse"), services.reference(warehouse));
    assertEquals(newId("warehouse"), services.reference(lake));
    assertEquals(warehouseDescription, services.description(warehouse));
    assertEquals(lakeDescription, services.description(lake));
    assertEquals(2, report.total(Count.UNTYPED));
  }

  // Review of PR #40848: moves recorded in the other direction must not steer a run back.
  @Test
  void aRunBackToTheFirstClusterIgnoresTheMovesTheFirstRunRecorded() {
    UUID warehouse = services.add("warehouse", "warehouse-password");
    UUID lake = services.add("lake", SecretsManager.SECRET_FIELD_PREFIX + oldId("warehouse"));
    run(Mode.APPLY, false);
    assertEquals(newId("warehouse"), services.reference(lake));

    current = source;
    SecretPathMigrationReport back = runFrom(target.namespace(), true);

    assertEquals(oldId("warehouse"), services.reference(warehouse));
    assertEquals(oldId("warehouse"), services.reference(lake));
    assertEquals(0, back.deletions(Deletion.DELETED));
    assertTrue(vault().containsKey(oldId("warehouse")));
    assertEquals(SecretPathMigrationReport.EXIT_DONE, back.exitCode());
  }

  // Review of PR #40848: the longer prefix decides when one namespace is nested in the other.
  @Test
  void anOldNamespaceInsideTheCurrentOneIsStillRecognisedAsOld() {
    source = sharedVaultManager(new SecretNamespace("om", "prod"));
    target = sharedVaultManager(new SecretNamespace("", "om"));
    current = target;
    UUID warehouse = services.add("warehouse", "warehouse-password");
    services.describeWithReference(warehouse, "/om/prod/database/elsewhere/token");

    SecretPathMigrationReport report = runFrom(source.namespace(), false);

    assertEquals(1, report.total(Count.MOVED));
    assertEquals(newId("warehouse"), services.reference(warehouse));
    assertEquals(1, report.total(Count.UNTYPED));
    assertEquals(SecretPathMigrationReport.EXIT_PENDING, report.exitCode());
  }

  // Review of PR #40848: a value no configured key opens may hide a reference to an old copy.
  @Test
  void deleteOldKeepsEveryOldCopyWhileAStoredValueCannotBeDecrypted() {
    UUID warehouse = services.add("warehouse", "warehouse-password");
    run(Mode.APPLY, false);
    Fernet.getInstance().setFernetKey("mFNuF9gyyS4zNItmwvFq8wAf9TUFnNwj6m6pW1P5RjE=");
    String foreignToken =
        Fernet.getInstance().encrypt(SecretsManager.SECRET_FIELD_PREFIX + oldId("warehouse"));
    Fernet.getInstance().setFernetKey(FERNET_KEY);
    services.describe(warehouse, foreignToken);

    SecretPathMigrationReport report = run(Mode.APPLY, true);

    assertEquals(0, report.deletions(Deletion.DELETED));
    assertEquals(1, report.deletions(Deletion.KEPT_SCAN_INCOMPLETE));
    assertTrue(vault().containsKey(oldId("warehouse")));
    assertEquals(SecretPathMigrationReport.EXIT_PENDING, report.exitCode());
  }

  // Review of PR #40848: a failed eviction leaves servers reading the old reference from Redis.
  @Test
  void aCacheEvictionThatFailsIsReportedAsWorkLeft() {
    services.add("warehouse", "warehouse-password");
    EntityCacheEviction failing =
        new EntityCacheEviction() {
          @Override
          public void evict(String entityType, UUID id, String fullyQualifiedName) {
            throw new IllegalStateException("Redis refused the delete");
          }

          @Override
          public void close() {
            // Nothing was opened.
          }
        };
    Deployment deployment =
        new Deployment(
            target, List.of(services), moves, () -> failing, List::of, OpenMetadataConnection::new);

    SecretPathMigrationReport report =
        new SecretPathMigration(deployment).run(new Options(SOURCE, Mode.APPLY, false, CONFIRMED));

    assertEquals(1, report.total(Count.MOVED));
    assertEquals(1, report.total(Count.CACHE_KEPT));
    assertEquals(SecretPathMigrationReport.EXIT_PENDING, report.exitCode());
  }

  @Test
  void deleteOldRemovesOnlyCopiesAnEarlierRunMovedAndNothingRefersTo() {
    services.add("warehouse", "warehouse-password");
    SecretPathMigrationReport first = run(Mode.APPLY, true);
    assertEquals(0, first.deletions(Deletion.DELETED));
    assertTrue(vault().containsKey(oldId("warehouse")));

    UUID pinned = services.add("pinned", "pinned-password");
    services.describeWithReference(pinned, oldId("warehouse"));
    SecretPathMigrationReport kept = run(Mode.APPLY, true);
    assertEquals(1, kept.deletions(Deletion.KEPT_REFERENCED));
    assertTrue(vault().containsKey(oldId("warehouse")));

    services.rows.remove(pinned);
    SecretPathMigrationReport deleted = run(Mode.APPLY, true);
    assertEquals(2, deleted.deletions(Deletion.DELETED));
    assertFalse(vault().containsKey(oldId("warehouse")));
    assertFalse(vault().containsKey(oldId("pinned")));
    assertEquals("warehouse-password", vault().get(newId("warehouse")));
    assertTrue(moves.all().isEmpty());
  }

  @Test
  void deleteOldKeepsEveryOldCopyWhenARowCouldNotBeRead() {
    services.add("warehouse", "warehouse-password");
    run(Mode.APPLY, false);
    UUID unreadable = UUID.randomUUID();
    services.rows.put(unreadable, "{not json");

    SecretPathMigrationReport report = run(Mode.APPLY, true);

    assertEquals(0, report.deletions(Deletion.DELETED));
    assertEquals(1, report.deletions(Deletion.KEPT_SCAN_INCOMPLETE));
    assertTrue(vault().containsKey(oldId("warehouse")));
    assertEquals(SecretPathMigrationReport.EXIT_PENDING, report.exitCode());

    services.rows.remove(unreadable);
    assertEquals(1, run(Mode.APPLY, true).deletions(Deletion.DELETED));
  }

  @Test
  void deleteOldKeepsTheOldCopyWhenTheMovedOneCannotBeRead() {
    services.add("warehouse", "warehouse-password");
    run(Mode.APPLY, false);
    vault().remove(newId("warehouse"));

    SecretPathMigrationReport report = run(Mode.APPLY, true);

    assertEquals(1, report.deletions(Deletion.KEPT_TARGET_UNREADABLE));
    assertTrue(vault().containsKey(oldId("warehouse")));
  }

  @Test
  void extensionsDecideWhetherWorkIsLeft() {
    extensions.add(extension("done", () -> PathMigration.DONE));
    assertEquals(SecretPathMigrationReport.EXIT_DONE, run(Mode.APPLY, false).exitCode());

    extensions.add(extension("legacy", () -> PathMigration.UNSUPPORTED));
    assertEquals(SecretPathMigrationReport.EXIT_PENDING, run(Mode.APPLY, false).exitCode());

    extensions.clear();
    extensions.add(
        extension(
            "broken",
            () -> {
              throw new IllegalStateException("provider down");
            }));
    assertEquals(SecretPathMigrationReport.EXIT_PENDING, run(Mode.APPLY, false).exitCode());
  }

  @Test
  void theReportNamesIdsButNeverValues() {
    services.add("warehouse", "warehouse-password");
    services.add("gone", "gone-password");
    vault().remove(oldId("gone"));
    List<List<String>> printedRows = new ArrayList<>();
    ByteArrayOutputStream out = new ByteArrayOutputStream();

    run(Mode.APPLY, false)
        .print(
            new PrintStream(out, true, StandardCharsets.UTF_8),
            (columns, rows, empty) -> printedRows.addAll(rows));

    String printed = out.toString(StandardCharsets.UTF_8) + printedRows;
    assertTrue(printed.contains(target.referencePrefix(SOURCE)));
    assertTrue(printed.contains(oldId("gone")));
    assertFalse(printed.contains("warehouse-password"));
  }

  @Test
  void aDatabaseBackedManagerIsRefusedBeforeAnythingIsRead() {
    SecretsManager database =
        DBSecretsManager.getInstance(SecretsManagerProvider.DB, config(SOURCE));
    SecretPathMigration migration = new SecretPathMigration(deployment(database, untouchable()));

    assertThrows(
        Refused.class, () -> migration.run(new Options(SOURCE, Mode.APPLY, false, NEVER_ASKED)));
  }

  @Test
  void optionsThatCannotMoveAnythingAreRefusedBeforeAnythingIsRead() {
    SecretPathMigration migration = new SecretPathMigration(deployment(target, untouchable()));

    for (Options refused :
        List.of(
            new Options(new SecretNamespace("om", " "), Mode.APPLY, false, NEVER_ASKED),
            new Options(new SecretNamespace("om", "target"), Mode.APPLY, false, NEVER_ASKED),
            new Options(new SecretNamespace("om", "TARGET"), Mode.APPLY, false, NEVER_ASKED),
            new Options(SOURCE, Mode.REPORT, true, NEVER_ASKED))) {
      assertThrows(Refused.class, () -> migration.run(refused), refused.toString());
    }
  }

  @Test
  void aClusterNameThatCleansToTheCurrentOneIsRefused() {
    InMemorySecretsManager cleaned =
        new InMemorySecretsManager(config(new SecretNamespace("om", "om_prod")));
    SecretPathMigration migration = new SecretPathMigration(deployment(cleaned, untouchable()));

    assertThrows(
        Refused.class,
        () ->
            migration.run(
                new Options(new SecretNamespace("om", "om.prod"), Mode.APPLY, false, NEVER_ASKED)));
  }

  @Test
  void anUnconfirmedMoveIsRefusedBeforeAnythingIsRead() {
    SecretPathMigration migration = new SecretPathMigration(deployment(target, untouchable()));

    assertThrows(
        Refused.class, () -> migration.run(new Options(SOURCE, Mode.APPLY, false, () -> false)));
  }

  private SecretPathMigrationReport run(Mode mode, boolean deleteOld) {
    return new SecretPathMigration(deployment(target, services))
        .run(new Options(SOURCE, mode, deleteOld, CONFIRMED));
  }

  /** An applied run of the current deployment, moving from {@code from}. */
  private SecretPathMigrationReport runFrom(SecretNamespace from, boolean deleteOld) {
    return new SecretPathMigration(deployment(current, services))
        .run(new Options(from, Mode.APPLY, deleteOld, CONFIRMED));
  }

  private Deployment deployment(SecretsManager manager, SecretHolder holder) {
    return new Deployment(
        manager,
        List.of(holder),
        moves,
        EntityCacheEviction::none,
        () -> List.copyOf(extensions),
        OpenMetadataConnection::new);
  }

  private SecretHolder untouchable() {
    return new ServiceRows() {
      @Override
      public void forEachRow(Consumer<StoredRow> visitor) {
        throw new AssertionError("read rows of a run that should have been refused");
      }
    };
  }

  private static SecretsManagerUpdateExtension extension(
      String name, Supplier<PathMigration> outcome) {
    return new SecretsManagerUpdateExtension() {
      @Override
      public String name() {
        return name;
      }

      @Override
      public void updateSecrets() {
        // Not part of this operation.
      }

      @Override
      public PathMigration migrateSecretPaths(SecretNamespace from, boolean apply) {
        return outcome.get();
      }
    };
  }

  private String oldId(String service) {
    return source.buildSecretId(
        false, source.serviceRoot(SOURCE, ServiceType.DATABASE, service), "password");
  }

  private String newId(String service) {
    return target.buildSecretId(
        false, target.serviceRoot(target.namespace(), ServiceType.DATABASE, service), "password");
  }

  private Map<String, String> vault() {
    return vault;
  }

  /** A manager for {@code namespace} over the one vault every deployment of a test shares. */
  private InMemorySecretsManager sharedVaultManager(SecretNamespace namespace) {
    return new InMemorySecretsManager(config(namespace)) {
      @Override
      void storeSecret(String secretName, String secretValue) {
        vault.put(secretName, secretValue);
      }

      @Override
      void updateSecret(String secretName, String secretValue) {
        vault.put(secretName, secretValue);
      }

      @Override
      protected void deleteSecretInternal(String secretName) {
        vault.remove(secretName);
      }

      @Override
      String getSecret(String secretName) {
        if (unreadable.contains(secretName)) {
          throw new SecretsManagerException("access denied");
        }
        if (!vault.containsKey(secretName)) {
          throw new NoSuchSecret(secretName);
        }
        return vault.get(secretName);
      }

      @Override
      protected boolean isNotFoundException(Exception exception) {
        return exception instanceof NoSuchSecret;
      }
    };
  }

  private static final class NoSuchSecret extends RuntimeException {
    private NoSuchSecret(String secretName) {
      super("No secret named " + secretName);
    }
  }

  private static SecretsManager.SecretsConfig config(SecretNamespace namespace) {
    return new SecretsManager.SecretsConfig(
        namespace.clusterName(), namespace.prefix(), List.of(), null);
  }

  private EntityExtensionDAO extensionDao() {
    EntityExtensionDAO dao = mock(EntityExtensionDAO.class);
    when(dao.getExtension(any(), anyString()))
        .thenAnswer(call -> extensionRows.get(call.getArgument(0) + "|" + call.getArgument(1)));
    when(dao.listExtensionIds(anyString(), anyString(), anyInt()))
        .thenAnswer(
            call ->
                extensionRows.keySet().stream()
                    .filter(key -> key.endsWith("|" + call.getArgument(0)))
                    .map(key -> key.substring(0, key.indexOf('|')))
                    .filter(id -> id.compareTo(call.getArgument(1)) > 0)
                    .sorted()
                    .limit(call.<Integer>getArgument(2))
                    .toList());
    doAnswer(
            call -> {
              extensionRows.put(
                  call.getArgument(0) + "|" + call.getArgument(1), call.getArgument(3));
              return null;
            })
        .when(dao)
        .insert(any(), anyString(), anyString(), anyString());
    doAnswer(
            call -> {
              extensionRows.remove(call.getArgument(0) + "|" + call.getArgument(1));
              return null;
            })
        .when(dao)
        .delete(any(), anyString());
    return dao;
  }

  /** Database services kept in memory, saved through the same encryption as the repository. */
  private class ServiceRows implements SecretHolder {
    private final Map<UUID, String> rows = new LinkedHashMap<>();
    private Runnable beforeSave = () -> {};

    /** A service whose password the source deployment stored. */
    UUID add(String name, String password) {
      UUID id = UUID.randomUUID();
      rows.put(id, json(id, name, password));
      return id;
    }

    /** Puts {@code reference} where the service's schema keeps no credential. */
    void describeWithReference(UUID id, String reference) {
      describe(id, Fernet.getInstance().encrypt(SecretsManager.SECRET_FIELD_PREFIX + reference));
    }

    void describe(UUID id, String description) {
      DatabaseService service = JsonUtils.readValue(rows.get(id), DatabaseService.class);
      service.setDescription(description);
      rows.put(id, JsonUtils.pojoToJson(service));
    }

    String description(UUID id) {
      return JsonUtils.readValue(rows.get(id), DatabaseService.class).getDescription();
    }

    String reference(UUID id) {
      DatabaseService service = JsonUtils.readValue(rows.get(id), DatabaseService.class);
      Object password =
          JsonUtils.convertValue(service.getConnection().getConfig(), Map.class).get("password");
      return Fernet.getInstance()
          .decrypt((String) password)
          .substring(SecretsManager.SECRET_FIELD_PREFIX.length());
    }

    String json(UUID id, String name, String password) {
      DatabaseService service = service(id, name, password);
      service
          .getConnection()
          .setConfig(
              source.encryptServiceConnectionConfig(
                  service.getConnection().getConfig(), "Snowflake", name, ServiceType.DATABASE));
      return JsonUtils.pojoToJson(service);
    }

    private DatabaseService service(UUID id, String name, String password) {
      return new DatabaseService()
          .withId(id)
          .withName(name)
          .withFullyQualifiedName(name)
          .withServiceType(DatabaseServiceType.Snowflake)
          .withConnection(
              new DatabaseConnection()
                  .withConfig(new SnowflakeConnection().withPassword(password)));
    }

    @Override
    public String entityType() {
      return Entity.DATABASE_SERVICE;
    }

    @Override
    public void forEachRow(Consumer<StoredRow> visitor) {
      List.copyOf(rows.entrySet())
          .forEach(row -> visitor.accept(new StoredRow(row.getKey(), row.getValue())));
    }

    @Override
    public Optional<SecretInventory> inventory(StoredRow row, SecretNamespace namespace) {
      DatabaseService service = JsonUtils.readValue(row.json(), DatabaseService.class);
      return Optional.of(current.secretInventory(service, ServiceType.DATABASE, namespace));
    }

    @Override
    public boolean saveIfUnchanged(StoredRow row, JsonNode updated, Consumer<JsonNode> afterStore) {
      beforeSave.run();
      boolean unchanged = row.json().equals(rows.get(row.id()));
      if (unchanged) {
        DatabaseService service = JsonUtils.treeToValue(updated, DatabaseService.class);
        service
            .getConnection()
            .setConfig(
                current.encryptServiceConnectionConfig(
                    service.getConnection().getConfig(),
                    "Snowflake",
                    service.getName(),
                    ServiceType.DATABASE));
        String stored = JsonUtils.pojoToJson(service);
        rows.put(row.id(), stored);
        afterStore.accept(JsonUtils.readTree(stored));
      }
      return unchanged;
    }
  }
}
