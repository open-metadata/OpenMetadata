package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.TableRepository;

@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
public class TableImportRollbackIT {
  @Test
  void outerFailureRollsBackTableRestore(TestNamespace namespace) {
    final String schema = DatabaseSchemaTestFactory.createSimple(namespace).getFullyQualifiedName();
    final Table deleted = createTable(namespace, schema, "deleted");
    SdkClients.adminClient().tables().delete(deleted.getId().toString());
    final TableRepository repository = (TableRepository) Entity.getEntityRepository(Entity.TABLE);
    final Table original =
        repository.get(null, deleted.getId(), repository.getFields("*"), Include.ALL, false);
    final Double originalVersion = original.getVersion();
    final Table updated = removal(repository, deleted);
    assertThrows(
        IllegalStateException.class,
        () ->
            repository.executeInTransaction(
                () -> {
                  repository.updateForImport(null, original, updated, deleted.getUpdatedBy());
                  throw new IllegalStateException("Synthetic outer import failure");
                }));
    final Table persisted =
        repository.get(null, deleted.getId(), repository.getFields("*"), Include.ALL, false);
    assertTrue(persisted.getDeleted());
    assertEquals(originalVersion, persisted.getVersion());
    assertEquals(
        List.of("id", "secret"), persisted.getColumns().stream().map(Column::getName).toList());
  }

  private static Table createTable(TestNamespace namespace, String schema, String name) {
    return SdkClients.adminClient()
        .tables()
        .create(
            new CreateTable()
                .withName(namespace.prefix(name))
                .withDatabaseSchema(schema)
                .withColumns(
                    List.of(
                        new Column().withName("id").withDataType(ColumnDataType.BIGINT),
                        new Column().withName("secret").withDataType(ColumnDataType.BIGINT))));
  }

  private static Table removal(TableRepository repository, Table table) {
    final Table original =
        repository.get(null, table.getId(), repository.getFields("*"), Include.ALL, false);
    final Table updated = JsonUtils.deepCopy(original, Table.class);
    updated.setColumns(List.of(updated.getColumns().getFirst()));
    return updated;
  }
}
