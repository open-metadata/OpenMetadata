package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.util.List;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.lineage.AddLineage;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.ColumnLineage;
import org.openmetadata.schema.type.EntitiesEdge;
import org.openmetadata.schema.type.EntityLineage;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.LineageDetails;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.PreconditionFailedException;
import org.openmetadata.service.jdbi3.EntityRepository.ImportMutation;
import org.openmetadata.service.jdbi3.TableRepository;

@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
public class TableImportRollbackIT {
  @Test
  void laterRowFailurePreservesColumnLineageInSearch(TestNamespace namespace) throws Exception {
    final String schema = DatabaseSchemaTestFactory.createSimple(namespace).getFullyQualifiedName();
    final Table source = createTable(namespace, schema, "source");
    final Table later = createTable(namespace, schema, "later");
    final Table target = createTable(namespace, schema, "target");
    final String removedColumn = source.getColumns().getLast().getFullyQualifiedName();
    final String retainedColumn = source.getColumns().getFirst().getFullyQualifiedName();
    SdkClients.adminClient()
        .lineage()
        .addLineage(
            new AddLineage()
                .withEdge(
                    new EntitiesEdge()
                        .withFromEntity(source.getEntityReference())
                        .withToEntity(target.getEntityReference())
                        .withLineageDetails(
                            new LineageDetails()
                                .withColumnsLineage(
                                    List.of(
                                        new ColumnLineage()
                                            .withFromColumns(List.of(removedColumn))
                                            .withToColumn(
                                                target
                                                    .getColumns()
                                                    .getLast()
                                                    .getFullyQualifiedName()),
                                        new ColumnLineage()
                                            .withFromColumns(List.of(retainedColumn))
                                            .withToColumn(
                                                target
                                                    .getColumns()
                                                    .getFirst()
                                                    .getFullyQualifiedName()))))));
    Awaitility.await()
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(() -> assertTrue(indexedLineage(target).toString().contains(removedColumn)));
    final JsonNode indexedBefore = indexedLineage(target);
    final TableRepository repository = (TableRepository) Entity.getEntityRepository(Entity.TABLE);
    final ImportMutation<Table> first = removal(repository, source);
    final ImportMutation<Table> second = removal(repository, later);
    final Table concurrent =
        SdkClients.adminClient().tables().get(later.getId().toString(), "columns,tags");
    concurrent
        .getColumns()
        .getLast()
        .setTags(
            List.of(
                new TagLabel()
                    .withTagFQN("PII.Sensitive")
                    .withSource(TagLabel.TagSource.CLASSIFICATION)));
    SdkClients.adminClient().tables().update(concurrent.getId().toString(), concurrent);

    assertThrows(
        PreconditionFailedException.class,
        () ->
            repository.updateMutationsForImport(
                List.of(first, second), source.getUpdatedBy(), null));

    assertEquals(
        first.original().entity().getColumns(),
        SdkClients.adminClient()
            .tables()
            .get(source.getId().toString(), "columns,tags")
            .getColumns());
    assertEquals(indexedBefore, indexedLineage(target));
    assertTrue(
        JsonUtils.readValue(
                SdkClients.adminClient()
                    .lineage()
                    .getEntityLineage(Entity.TABLE, target.getId().toString(), "1", "0"),
                EntityLineage.class)
            .getUpstreamEdges()
            .stream()
            .flatMap(edge -> edge.getLineageDetails().getColumnsLineage().stream())
            .anyMatch(column -> column.getFromColumns().contains(removedColumn)));

    repository.updateMutationsForImport(List.of(first), source.getUpdatedBy(), null);

    Awaitility.await()
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(
            () -> {
              final String lineage = indexedLineage(target).toString();
              assertFalse(lineage.contains(removedColumn), lineage);
              assertTrue(lineage.contains(retainedColumn), lineage);
            });
    assertEquals(
        1,
        SdkClients.adminClient()
            .tables()
            .get(source.getId().toString(), "columns")
            .getColumns()
            .size());
  }

  @Test
  void laterRowFailureRollsBackTableRestore(TestNamespace namespace) {
    final String schema = DatabaseSchemaTestFactory.createSimple(namespace).getFullyQualifiedName();
    final Table deleted = createTable(namespace, schema, "deleted");
    final Table later = createTable(namespace, schema, "later");
    SdkClients.adminClient().tables().delete(deleted.getId().toString());
    final TableRepository repository = (TableRepository) Entity.getEntityRepository(Entity.TABLE);
    final ImportMutation<Table> first = removal(repository, deleted);
    final ImportMutation<Table> second = removal(repository, later);
    final Table concurrent =
        SdkClients.adminClient().tables().get(later.getId().toString(), "columns,tags");
    concurrent
        .getColumns()
        .getLast()
        .setTags(
            List.of(
                new TagLabel()
                    .withTagFQN("PII.Sensitive")
                    .withSource(TagLabel.TagSource.CLASSIFICATION)));
    SdkClients.adminClient().tables().update(concurrent.getId().toString(), concurrent);

    assertThrows(
        PreconditionFailedException.class,
        () ->
            repository.updateMutationsForImport(
                List.of(first, second), deleted.getUpdatedBy(), null));

    final Table persisted =
        repository
            .readForMutation(deleted.getId(), repository.getFields("*"), Include.ALL)
            .entity();
    assertTrue(persisted.getDeleted());
    assertEquals(first.original().entity().getVersion(), persisted.getVersion());
    assertEquals(
        List.of("id", "secret"), persisted.getColumns().stream().map(Column::getName).toList());
    assertTrue(first.original().entity().getDeleted());
    assertTrue(first.updated().getDeleted());
    assertNull(
        Entity.getCollectionDAO()
            .entityExtensionDAO()
            .getExtension(deleted.getId(), TableRepository.FAILED_ROWS_COLUMN_REMOVALS_EXTENSION));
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

  private static ImportMutation<Table> removal(TableRepository repository, Table table) {
    final var read =
        repository.readForMutation(table.getId(), repository.getFields("*"), Include.ALL);
    final Table updated = JsonUtils.deepCopy(read.entity(), Table.class);
    updated.setColumns(List.of(updated.getColumns().getFirst()));
    return new ImportMutation<>(read, updated);
  }

  private static JsonNode indexedLineage(Table table) throws Exception {
    final String query = "{\"query\":{\"term\":{\"id\":\"" + table.getId() + "\"}}}";
    final RequestOptions options =
        RequestOptions.builder()
            .queryParam("index", Entity.getSearchRepository().getIndexOrAliasName(Entity.TABLE))
            .build();
    final String result =
        SdkClients.adminClient()
            .getHttpClient()
            .executeForString(HttpMethod.POST, "/v1/test-support/search/search", query, options);
    final JsonNode hits = JsonUtils.readTree(result).path("hits").path("hits");
    assertEquals(1, hits.size(), result);
    return hits.get(0).path("_source").path("upstreamLineage");
  }
}
