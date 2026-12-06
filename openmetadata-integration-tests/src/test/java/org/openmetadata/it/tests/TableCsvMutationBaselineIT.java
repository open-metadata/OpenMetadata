package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.apache.commons.csv.CSVPrinter;
import org.apache.commons.csv.CSVRecord;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.openmetadata.csv.EntityCsv;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.ApiStatus;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.csv.CsvFile;
import org.openmetadata.schema.type.csv.CsvHeader;
import org.openmetadata.schema.type.csv.CsvImportResult;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.initialization.LockManagerInitializer;
import org.openmetadata.service.jdbi3.DeletionLock;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.TableRepository;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.lock.HierarchicalLockManager;
import org.openmetadata.service.security.mask.FailedRowsSamplePolicy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Isolated
@Execution(ExecutionMode.SAME_THREAD)
@ExtendWith(TestNamespaceExtension.class)
public class TableCsvMutationBaselineIT {
  private static final Logger LOG = LoggerFactory.getLogger(TableCsvMutationBaselineIT.class);
  private static final String SENSITIVE_TAG = "PII.Sensitive";
  private static final String STALE_POLICY_MESSAGE =
      "The table source columns or classification changed. Please refresh and retry.";

  @ParameterizedTest
  @EnumSource(QueuedMutation.class)
  void queuedStructuralImportRetainsOriginalPolicyThroughBatchFailure(
      QueuedMutation mutation, TestNamespace namespace) throws IOException {
    final Table table = createTable(namespace);
    final QueuedStructuralImport csv = new QueuedStructuralImport(mutation);
    try {
      assertQueuedImport(table, csv);
    } finally {
      csv.releaseParentLock();
    }
  }

  private static void assertQueuedImport(Table table, QueuedStructuralImport csv)
      throws IOException {
    final QueuedMutation mutation = csv.mutation;
    final CsvImportResult result =
        csv.importCsv("fullyQualifiedName*\n" + table.getFullyQualifiedName() + "\n", false);
    assertNotNull(csv.loadedOriginal, result.toString());
    assertEquals(1, csv.queuedFlushes);
    assertEquals(1, result.getNumberOfRowsProcessed());
    if (mutation != QueuedMutation.ADD_SENSITIVE_COLUMN) {
      assertEquals(table.getVersion(), csv.beforeFlush.getVersion());
    }
    final Table persisted = refresh(table);
    if (mutation != QueuedMutation.UNCHANGED_POLICY) {
      assertRejectedImport(csv, result, persisted);
    } else {
      assertSuccessfulImport(result, persisted);
    }
  }

  private static void assertRejectedImport(
      QueuedStructuralImport csv, CsvImportResult result, Table persisted) {
    assertEquals(ApiStatus.FAILURE, result.getStatus());
    assertEquals(0, result.getNumberOfRowsPassed());
    assertEquals(1, result.getNumberOfRowsFailed());
    assertTrue(
        result
            .getImportResultsCsv()
            .contains(
                csv.mutation == QueuedMutation.PARENT_DELETION_LOCK
                    ? "is being deleted"
                    : STALE_POLICY_MESSAGE));
    assertEquals(csv.beforeFlush.getColumns(), persisted.getColumns());
    assertEquals(csv.beforeFlush.getVersion(), persisted.getVersion());
    assertEquals(csv.evidenceBeforeFlush, removalEvidence(persisted));
  }

  private static void assertSuccessfulImport(CsvImportResult result, Table persisted) {
    assertEquals(ApiStatus.SUCCESS, result.getStatus());
    assertEquals(1, result.getNumberOfRowsPassed());
    assertEquals(0, result.getNumberOfRowsFailed());
    assertEquals(List.of("id"), persisted.getColumns().stream().map(Column::getName).toList());
    final FailedRowsSamplePolicy.RemovalRecord record =
        FailedRowsSamplePolicy.decodeRemovalRecord(removalEvidence(persisted));
    assertEquals(1L, record.sequence());
    assertEquals(
        List.of(new FailedRowsSamplePolicy.RemovalFact(List.of("secret"), true)),
        record.batches().getFirst().facts());
  }

  private static Table createTable(TestNamespace namespace) {
    final var service = DatabaseServiceTestFactory.createPostgres(namespace);
    final var schema = DatabaseSchemaTestFactory.createSimple(namespace, service);
    final TagLabel sensitive =
        new TagLabel().withTagFQN(SENSITIVE_TAG).withSource(TagLabel.TagSource.CLASSIFICATION);
    final Table table =
        SdkClients.adminClient()
            .tables()
            .create(
                new CreateTable()
                    .withName(namespace.prefix("csv_policy"))
                    .withDatabaseSchema(schema.getFullyQualifiedName())
                    .withColumns(
                        List.of(
                            new Column().withName("id").withDataType(ColumnDataType.BIGINT),
                            new Column()
                                .withName("secret")
                                .withDataType(ColumnDataType.BIGINT)
                                .withTags(List.of(sensitive)))));
    assertNull(removalEvidence(table));
    return refresh(table);
  }

  private static Table refresh(Table table) {
    EntityRepository.invalidateCacheForEntity(
        Entity.TABLE, table.getId(), table.getFullyQualifiedName());
    return SdkClients.adminClient().tables().get(table.getId().toString(), "columns,tags");
  }

  private static String removalEvidence(Table table) {
    return Entity.getCollectionDAO()
        .entityExtensionDAO()
        .getExtension(table.getId(), TableRepository.FAILED_ROWS_COLUMN_REMOVALS_EXTENSION);
  }

  private enum QueuedMutation {
    UNCHANGED_POLICY,
    CHANGE_POLICY,
    ADD_SENSITIVE_COLUMN,
    PARENT_DELETION_LOCK
  }

  private static final class QueuedStructuralImport extends EntityCsv<Table> {
    private final QueuedMutation mutation;
    private Table loadedOriginal;
    private Table beforeFlush;
    private String evidenceBeforeFlush;
    private int queuedFlushes;
    private HierarchicalLockManager parentLockManager;
    private EntityReference lockedParent;

    private QueuedStructuralImport(QueuedMutation mutation) {
      super(
          Entity.TABLE,
          List.of(new CsvHeader().withName("fullyQualifiedName").withRequired(true)),
          "admin");
      this.mutation = mutation;
    }

    @Override
    protected void createEntity(CSVPrinter printer, List<CSVRecord> records) throws IOException {
      final CSVRecord record = getNextRecord(printer, records);
      assertNotNull(record);
      final Table updated =
          SdkClients.adminClient().tables().getByName(record.get(0), "columns,tags");
      if (mutation != QueuedMutation.ADD_SENSITIVE_COLUMN) {
        updated.setColumns(List.of(updated.getColumns().getFirst()));
      }
      createEntity(printer, record, updated);
    }

    @Override
    protected void authorizeRow(Table original, Table updated) {
      assertNotNull(original);
      assertTrue(
          original.getColumns().get(1).getTags().stream()
              .anyMatch(tag -> SENSITIVE_TAG.equals(tag.getTagFQN())));
      loadedOriginal = JsonUtils.deepCopy(original, Table.class);
    }

    @Override
    protected void flushPendingEntityOperations() {
      if (!pendingEntityOperations.isEmpty()) {
        assertEquals(1, pendingEntityOperations.size());
        assertNotNull(loadedOriginal, "The mutation original must be loaded before policy changes");
        queuedFlushes++;
        if (mutation == QueuedMutation.CHANGE_POLICY) {
          Entity.getCollectionDAO()
              .tagUsageDAO()
              .deleteTagsByTarget(loadedOriginal.getColumns().get(1).getFullyQualifiedName());
        }
        if (mutation == QueuedMutation.ADD_SENSITIVE_COLUMN) {
          addSensitiveColumn();
        }
        observeCommittedPolicy();
        if (mutation == QueuedMutation.PARENT_DELETION_LOCK) {
          acquireParentLock();
        }
      }
      // A changed policy makes the real batch fail; its per-row fallback must reject the same read.
      super.flushPendingEntityOperations();
    }

    private void acquireParentLock() {
      // The production prefix-cache loader is a stub; enforce this admission boundary using its
      // existing DAO-backed FQN check while retaining a real persisted parent deletion lock.
      parentLockManager =
          new HierarchicalLockManager(Entity.getCollectionDAO().deletionLockDAO()) {
            @Override
            public void checkModificationsAllowed(List<? extends EntityInterface<?>> entities) {
              entities.forEach(
                  entity -> checkModificationAllowedByFqn(entity.getFullyQualifiedName()));
            }
          };
      lockedParent = loadedOriginal.getDatabaseSchema();
      var parent = SdkClients.adminClient().databaseSchemas().get(lockedParent.getId());
      recordSqlMode();
      final DeletionLock lock = parentLockManager.acquireDeletionLock(parent, "admin", true);
      assertParentLockLookups(lock);
      EntityRepository.setLockManager(parentLockManager);
    }

    private void recordSqlMode() {
      Entity.getJdbi()
          .useHandle(
              handle -> {
                final String database =
                    assertDoesNotThrow(
                        () -> handle.getConnection().getMetaData().getDatabaseProductName());
                if (ConnectionType.MYSQL.name().equalsIgnoreCase(database)) {
                  LOG.info(
                      "Deletion lock session sql_mode={}",
                      handle.createQuery("SELECT @@SESSION.sql_mode").mapTo(String.class).one());
                }
              });
    }

    private void assertParentLockLookups(DeletionLock lock) {
      final var dao = Entity.getCollectionDAO().deletionLockDAO();
      final DeletionLock persisted = dao.findByEntity(lockedParent.getId(), Entity.DATABASE_SCHEMA);
      assertNotNull(persisted);
      assertEquals(lock.getId(), persisted.getId());
      assertEquals(lockedParent.getId(), persisted.getEntityId());
      assertEquals(List.of(lock.getId()), lockIds(dao.findParentLocks(lock.getEntityFqn())));
      assertEquals(
          List.of(lock.getId()),
          lockIds(dao.findParentLocks(loadedOriginal.getFullyQualifiedName())));
      assertTrue(dao.findParentLocks(lock.getEntityFqn() + "_unrelated").isEmpty());
      assertEquals(List.of(lock.getId()), lockIds(dao.findByFqnPrefix(lock.getEntityFqn())));
      assertTrue(dao.findByFqnPrefix(loadedOriginal.getFullyQualifiedName()).isEmpty());
      dao.deleteByEntity(lockedParent.getId(), Entity.DATABASE_SCHEMA);
      assertNull(dao.findByEntity(lockedParent.getId(), Entity.DATABASE_SCHEMA));
      dao.insert(lock);
      assertEquals(
          lock.getId(), dao.findByEntity(lockedParent.getId(), Entity.DATABASE_SCHEMA).getId());
    }

    private List<UUID> lockIds(List<DeletionLock> locks) {
      return locks.stream().map(DeletionLock::getId).toList();
    }

    private void releaseParentLock() {
      if (parentLockManager != null) {
        try {
          parentLockManager.releaseDeletionLock(lockedParent.getId(), Entity.DATABASE_SCHEMA);
          final var dao = Entity.getCollectionDAO().deletionLockDAO();
          assertNull(dao.findByEntity(lockedParent.getId(), Entity.DATABASE_SCHEMA));
          assertTrue(dao.findParentLocks(loadedOriginal.getFullyQualifiedName()).isEmpty());
          assertTrue(dao.findByFqnPrefix(lockedParent.getFullyQualifiedName()).isEmpty());
        } finally {
          LockManagerInitializer.forceReinitialize();
        }
      }
    }

    private void addSensitiveColumn() {
      final Table concurrent = refresh(loadedOriginal);
      final List<Column> columns = new ArrayList<>(concurrent.getColumns());
      columns.add(
          new Column()
              .withName("concurrent_secret")
              .withDataType(ColumnDataType.BIGINT)
              .withTags(
                  List.of(
                      new TagLabel()
                          .withTagFQN(SENSITIVE_TAG)
                          .withSource(TagLabel.TagSource.CLASSIFICATION))));
      concurrent.setColumns(columns);
      SdkClients.adminClient().tables().update(concurrent.getId().toString(), concurrent);
    }

    private void observeCommittedPolicy() {
      beforeFlush = refresh(loadedOriginal);
      evidenceBeforeFlush = removalEvidence(beforeFlush);
      if (mutation == QueuedMutation.ADD_SENSITIVE_COLUMN) {
        assertEquals(2, loadedOriginal.getColumns().size());
        assertEquals(3, beforeFlush.getColumns().size());
        assertTrue(
            beforeFlush.getColumns().getLast().getTags().stream()
                .anyMatch(tag -> SENSITIVE_TAG.equals(tag.getTagFQN())));
        assertTrue(beforeFlush.getVersion() > loadedOriginal.getVersion());
      } else {
        assertEquals(loadedOriginal.getVersion(), beforeFlush.getVersion());
      }
      assertEquals(
          mutation != QueuedMutation.CHANGE_POLICY,
          Entity.getCollectionDAO()
              .tagUsageDAO()
              .getTags(loadedOriginal.getColumns().get(1).getFullyQualifiedName())
              .stream()
              .anyMatch(tag -> SENSITIVE_TAG.equals(tag.getTagFQN())));
    }

    @Override
    protected void addRecord(CsvFile file, Table table) {
      addRecord(file, List.of(table.getFullyQualifiedName()));
    }
  }
}
