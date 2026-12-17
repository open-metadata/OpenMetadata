/*
 *  Copyright 2026 Collate.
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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.csv.EntityCsv.ENTITY_CREATED;
import static org.openmetadata.csv.EntityCsv.ENTITY_UPDATED;
import static org.openmetadata.it.util.SearchDocs.awaitDoc;
import static org.openmetadata.it.util.SearchDocs.awaitDocAsserted;
import static org.openmetadata.it.util.SearchDocs.tagFqns;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVPrinter;
import org.apache.commons.csv.CSVRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.it.bootstrap.SharedEntities;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.util.CustomPropertyTestSupport;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.data.CreateDatabase;
import org.openmetadata.schema.api.data.CreateDatabaseSchema;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.domains.CreateDataProduct;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.domains.CreateDomain.DomainType;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.domains.DataProduct;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.type.ApiStatus;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.DailyCount;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityUsage;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.type.TableType;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.csv.CsvImportResult;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.services.EntityServiceBase;

/**
 * The server half of the bulk import journeys (Playwright {@code BulkImport.spec.ts}; the page
 * half is in {@code src/test/browser/bulk-import}): a recursive CSV import into a database
 * service, database or schema, and a column import into a table, sent in the cell formats the
 * import grid writes. A dry run reports each row and writes nothing; the import writes every field;
 * re-importing a row with its fields blank clears them.
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
public class DatabaseHierarchyCsvImportIT {

  private static final List<String> RECURSIVE_HEADER =
      List.of(
          "name*",
          "displayName",
          "description",
          "owner",
          "tags",
          "glossaryTerms",
          "tiers",
          "certification",
          "retentionPeriod",
          "sourceUrl",
          "domains",
          "extension",
          "entityType*",
          "fullyQualifiedName",
          "column.dataTypeDisplay",
          "column.dataType",
          "column.arrayDataType",
          "column.dataLength",
          "storedProcedure.code",
          "storedProcedure.language");
  private static final String NAME = "name*";
  private static final String ENTITY_TYPE = "entityType*";
  private static final String FQN = "fullyQualifiedName";
  private static final String DESCRIPTION = "<p>Playwright description, in brief.</p>";
  private static final String TIER = "Tier.Tier1";
  private static final String CERTIFICATION = "Certification.Gold";
  private static final String RETENTION_PERIOD = "1 year";
  private static final String SOURCE_URL = "www.xy,z.com";
  private static final String STRUCT_DISPLAY = "struct<a:int,b:string>";
  private static final String PROCEDURE_CODE = "select * from orders";
  private static final String FIELDS = "owners,tags,domains,certification,extension";
  private static final Set<String> METADATA_FIELDS =
      Set.of(
          "displayName",
          "description",
          "owner",
          "tags",
          "glossaryTerms",
          "tiers",
          "certification",
          "retentionPeriod",
          "sourceUrl",
          "domains");
  private static final int NOT_FOUND = 404;
  private static final int DAILY_USAGE = 7;
  private static final String TABLE_INDEX = "table_search_index";
  private static final String ORDERS = "orders";
  private static final String DESCRIPTION_COLUMN = "description";

  @Test
  void test_serviceImportCreatesHierarchyWithEveryField(final TestNamespace ns) throws IOException {
    final OpenMetadataClient client = SdkClients.adminClient();
    final List<String> properties = registerDatabaseProperties(client, ns);
    try {
      final DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
      final Hierarchy hierarchy = new Hierarchy(service.getFullyQualifiedName(), ns);
      final String csv = csvOf(RECURSIVE_HEADER, serviceRows(hierarchy, properties));
      final List<String> details =
          List.of(
              ENTITY_CREATED,
              ENTITY_CREATED,
              ENTITY_CREATED,
              ENTITY_UPDATED,
              ENTITY_CREATED,
              ENTITY_CREATED);

      assertImported(importInto(client.databaseServices(), hierarchy.parent, csv, true), details);
      assertNotFound(() -> client.databases().getByName(hierarchy.database()));

      assertImported(importInto(client.databaseServices(), hierarchy.parent, csv, false), details);
      assertServiceHierarchy(client, hierarchy, properties);
    } finally {
      properties.forEach(
          name -> CustomPropertyTestSupport.removeProperty(client, "database", name));
    }
  }

  @Test
  void test_reimportSavesEveryEditToATableCustomProperty(final TestNamespace ns)
      throws IOException {
    final OpenMetadataClient client = SdkClients.adminClient();
    final String id = ns.uniqueShortId();
    final String keyed = "keyedTable" + id;
    final String tagged = "taggedTable" + id;
    try {
      CustomPropertyTestSupport.registerProperty(
          client, "database", keyed, "table-cp", Map.of("columns", List.of("id", "type", "value")));
      CustomPropertyTestSupport.registerProperty(
          client, "database", tagged, "table-cp", Map.of("columns", List.of("tagFQN", "value")));
      final DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
      final String name = ns.prefix("custom_property_db");
      final String fqn = service.getFullyQualifiedName() + "." + name;
      final String extension = "\"" + keyed + ":1,x,%1$s\";\"" + tagged + ":a.b,%1$s\"";

      for (final String value : List.of("old", "new")) {
        final Map<String, String> cells =
            Map.of(
                NAME,
                name,
                ENTITY_TYPE,
                "database",
                FQN,
                fqn,
                "extension",
                extension.formatted(value));
        final String csv = csvOf(RECURSIVE_HEADER, List.of(rowOf(RECURSIVE_HEADER, cells)));
        final CsvImportResult result =
            importInto(client.databaseServices(), service.getFullyQualifiedName(), csv, false);

        assertEquals(ApiStatus.SUCCESS, result.getStatus(), result.getImportResultsCsv());
        final Object stored = client.databases().getByName(fqn, "extension").getExtension();
        assertEquals(
            Map.of(
                "columns",
                List.of("id", "type", "value"),
                "rows",
                List.of(Map.of("id", "1", "type", "x", "value", value))),
            CustomPropertyTestSupport.extensionValue(stored, keyed));
        assertEquals(
            Map.of(
                "columns",
                List.of("tagFQN", "value"),
                "rows",
                List.of(Map.of("tagFQN", "a.b", "value", value))),
            CustomPropertyTestSupport.extensionValue(stored, tagged));
      }
    } finally {
      CustomPropertyTestSupport.removeProperty(client, "database", keyed);
      CustomPropertyTestSupport.removeProperty(client, "database", tagged);
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void test_importKeepsADomainSetToTheInheritedOne(final boolean recursive, final TestNamespace ns)
      throws IOException {
    final OpenMetadataClient client = SdkClients.adminClient();
    final Domain domain = createDomain(client, ns);
    final DatabaseSchema schema = createSchema(client, createDatabase(client, ns), ns);
    schema.setDomains(List.of(domain.getEntityReference()));
    client.databaseSchemas().update(schema.getId(), schema);
    final Table table = createTable(client, schema.getFullyQualifiedName(), ORDERS);

    importEdited(
        client.databaseSchemas(),
        schema.getFullyQualifiedName(),
        recursive,
        ORDERS,
        Map.of("domains", List.of(domain.getFullyQualifiedName())));

    final List<EntityReference> stored =
        client.tables().getByName(table.getFullyQualifiedName(), "domains").getDomains();
    assertEquals(List.of(domain.getId()), stored.stream().map(EntityReference::getId).toList());
    assertFalse(Boolean.TRUE.equals(stored.getFirst().getInherited()));
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void test_lastRowOfARepeatedTableWins(final boolean recursive, final TestNamespace ns)
      throws IOException {
    final OpenMetadataClient client = SdkClients.adminClient();
    final DatabaseSchema schema = createSchema(client, createDatabase(client, ns), ns);
    final String fqn = schema.getFullyQualifiedName();
    final Table table = createTable(client, fqn, ORDERS);

    for (final List<String> rows : List.of(List.of("first"), List.of("second", "first"))) {
      importEdited(
          client.databaseSchemas(), fqn, recursive, ORDERS, Map.of(DESCRIPTION_COLUMN, rows));
    }

    final Table stored = client.tables().getByName(table.getFullyQualifiedName());
    assertEquals("first", stored.getDescription());
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void test_importKeepsUsageInSearch(final boolean recursive, final TestNamespace ns)
      throws IOException {
    final OpenMetadataClient client = SdkClients.adminClient();
    final Database database = createDatabase(client, ns);
    final DatabaseSchema schema = createSchema(client, database, ns);
    final Table table = createTable(client, schema.getFullyQualifiedName(), ORDERS);
    final Map<String, List<String>> edit = Map.of(DESCRIPTION_COLUMN, List.of("edited"));

    awaitDoc(TABLE_INDEX, table.getId(), doc -> true);
    reportUsage(client, table.getEntityReference());
    awaitUsage(TABLE_INDEX, table.getId(), "");
    importEdited(client.databaseSchemas(), schema.getFullyQualifiedName(), recursive, ORDERS, edit);
    awaitUsage(TABLE_INDEX, table.getId(), "edited");

    importEdited(
        client.databases(), database.getFullyQualifiedName(), recursive, schema.getName(), edit);
    awaitUsage("database_schema_search_index", schema.getId(), "edited");
  }

  /** A schema's import names what it changed, so the tables below it follow in search. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void test_importedSchemaTagsReachItsTablesInSearch(
      final boolean recursive, final TestNamespace ns) throws IOException {
    final OpenMetadataClient client = SdkClients.adminClient();
    final String tag = SharedEntities.get().PERSONAL_DATA_TAG_LABEL.getTagFQN();
    final Database database = createDatabase(client, ns);
    final DatabaseSchema schema = createSchema(client, database, ns);
    final Table table = createTable(client, schema.getFullyQualifiedName(), ORDERS);
    awaitDoc(TABLE_INDEX, table.getId(), doc -> !tagFqns(doc).contains(tag));

    for (final String cell : List.of(tag, "")) {
      importEdited(
          client.databases(),
          database.getFullyQualifiedName(),
          recursive,
          schema.getName(),
          Map.of("tags", List.of(cell)));

      awaitDoc(TABLE_INDEX, table.getId(), doc -> tagFqns(doc).contains(tag) != cell.isEmpty());
      final ChangeDescription change =
          client.databaseSchemas().get(schema.getId().toString()).getChangeDescription();
      final List<FieldChange> recorded =
          cell.isEmpty() ? change.getFieldsDeleted() : change.getFieldsAdded();
      assertEquals(List.of("tags"), recorded.stream().map(FieldChange::getName).toList());
    }
  }

  /** A repeated row writes the earlier row first, search included, so the tables still follow. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void test_repeatedSchemaRowTagsReachItsTablesInSearch(
      final boolean recursive, final TestNamespace ns) throws IOException {
    final OpenMetadataClient client = SdkClients.adminClient();
    final String tag = SharedEntities.get().PERSONAL_DATA_TAG_LABEL.getTagFQN();
    final Database database = createDatabase(client, ns);
    final DatabaseSchema schema = createSchema(client, database, ns);
    final Table table = createTable(client, schema.getFullyQualifiedName(), ORDERS);
    awaitDoc(TABLE_INDEX, table.getId(), doc -> !tagFqns(doc).contains(tag));

    final String parent = database.getFullyQualifiedName();
    final String exported = client.databases().exportCsv(parent, recursive);
    final List<String> header = headerOf(exported);
    final List<String> tagged =
        new ArrayList<>(
            recordsOf(exported).stream()
                .filter(cells -> schema.getName().equals(cells.getFirst()))
                .findFirst()
                .orElseThrow());
    tagged.set(header.indexOf("tags"), tag);
    final List<String> described = new ArrayList<>(tagged);
    described.set(header.indexOf(DESCRIPTION_COLUMN), "edited");
    final CsvImportResult result =
        JsonUtils.readValue(
            client
                .databases()
                .importCsv(parent, csvOf(header, List.of(tagged, described)), false, recursive),
            CsvImportResult.class);
    assertEquals(ApiStatus.SUCCESS, result.getStatus(), result.getImportResultsCsv());

    awaitDoc(TABLE_INDEX, table.getId(), doc -> tagFqns(doc).contains(tag));
  }

  private static void reportUsage(final OpenMetadataClient client, final EntityReference entity) {
    client
        .getHttpClient()
        .execute(
            HttpMethod.POST,
            "/v1/usage/" + entity.getType() + "/" + entity.getId(),
            new DailyCount().withDate(LocalDate.now().toString()).withCount(DAILY_USAGE),
            EntityUsage.class);
  }

  private static void awaitUsage(
      final String index, final UUID entityId, final String description) {
    awaitDocAsserted(
        index,
        entityId,
        doc -> {
          assertEquals(description, doc.path(DESCRIPTION_COLUMN).asText(""));
          assertEquals(
              DAILY_USAGE, doc.path("usageSummary").path("dailyStats").path("count").asInt());
        });
  }

  /** Imports only the exported row called {@code name}, once per value of each edited column. */
  private static void importEdited(
      final EntityServiceBase<?> api,
      final String parent,
      final boolean recursive,
      final String name,
      final Map<String, List<String>> edits)
      throws IOException {
    final String exported = api.exportCsv(parent, recursive);
    final List<String> header = headerOf(exported);
    final List<String> row =
        recordsOf(exported).stream()
            .filter(cells -> name.equals(cells.getFirst()))
            .findFirst()
            .orElseThrow();
    final List<List<String>> rows = new ArrayList<>();
    edits.forEach(
        (column, values) ->
            values.forEach(
                value -> {
                  final List<String> edited = new ArrayList<>(row);
                  edited.set(header.indexOf(column), value);
                  rows.add(edited);
                }));
    final CsvImportResult result =
        JsonUtils.readValue(
            api.importCsv(parent, csvOf(header, rows), false, recursive), CsvImportResult.class);
    assertEquals(ApiStatus.SUCCESS, result.getStatus(), result.getImportResultsCsv());
  }

  private static Domain createDomain(final OpenMetadataClient client, final TestNamespace ns) {
    return client
        .domains()
        .create(
            new CreateDomain()
                .withName(ns.shortPrefix("csv_dom"))
                .withDomainType(DomainType.AGGREGATE)
                .withDescription("CSV import keeps data products"));
  }

  @Test
  void test_databaseImportAddsSchemasTableAndColumnToItsExport(final TestNamespace ns)
      throws IOException {
    final OpenMetadataClient client = SdkClients.adminClient();
    final Database database = createDatabaseWithTable(client, ns);
    final String exported = client.databases().exportCsv(database.getFullyQualifiedName(), true);
    final Hierarchy hierarchy = new Hierarchy(database.getFullyQualifiedName(), ns);
    final List<List<String>> rows = recordsOf(exported);
    rows.addAll(databaseRows(hierarchy));
    final List<String> details =
        new ArrayList<>(Collections.nCopies(rows.size() - 4, ENTITY_UPDATED));
    details.addAll(List.of(ENTITY_CREATED, ENTITY_CREATED, ENTITY_UPDATED, ENTITY_CREATED));
    final String csv = csvOf(RECURSIVE_HEADER, rows);

    assertImported(importInto(client.databases(), hierarchy.parent, csv, true), details);
    assertNotFound(() -> client.databaseSchemas().getByName(hierarchy.schema()));

    assertImported(importInto(client.databases(), hierarchy.parent, csv, false), details);
    assertEveryField(
        client.databaseSchemas().getByName(hierarchy.schema(), FIELDS), "databaseSchema");
    assertTableWithColumn(client, hierarchy.table(), hierarchy.column);
    assertEveryField(
        client.databaseSchemas().getByName(hierarchy.secondSchema(), FIELDS), "databaseSchema");
  }

  @Test
  void test_schemaImportAddsTablesWithAColumnEach(final TestNamespace ns) throws IOException {
    final OpenMetadataClient client = SdkClients.adminClient();
    final DatabaseSchema schema = createSchema(client, createDatabase(client, ns), ns);
    final String parent = schema.getFullyQualifiedName();
    final Hierarchy first = new Hierarchy(parent, ns);
    final Hierarchy second = new Hierarchy(parent, ns);
    final String csv = csvOf(RECURSIVE_HEADER, schemaRows(first, second));
    final List<String> details =
        List.of(ENTITY_CREATED, ENTITY_UPDATED, ENTITY_CREATED, ENTITY_UPDATED);

    assertImported(importInto(client.databaseSchemas(), parent, csv, true), details);
    assertNotFound(() -> client.tables().getByName(first.tableIn(parent)));

    assertImported(importInto(client.databaseSchemas(), parent, csv, false), details);
    assertEveryField(client.tables().getByName(first.tableIn(parent), FIELDS), "table");
    assertTableWithColumn(client, first.tableIn(parent), first.column);
    assertTableWithColumn(client, second.tableIn(parent), second.column);
  }

  @Test
  void test_tableImportReportsEveryColumnRowUpdated(final TestNamespace ns) throws IOException {
    final OpenMetadataClient client = SdkClients.adminClient();
    final DatabaseSchema schema = createSchema(client, createDatabase(client, ns), ns);
    final Table table = createTable(client, schema.getFullyQualifiedName(), ns.shortPrefix("t"));
    final String exported = client.tables().exportCsv(table.getFullyQualifiedName());
    final List<String> header = headerOf(exported);
    final List<List<String>> rows = recordsOf(exported);
    rows.add(rowOf(header, tableColumnCells(ns.shortPrefix("c,1"))));
    rows.add(rowOf(header, tableColumnCells(ns.shortPrefix("c,2"))));
    final List<String> details = Collections.nCopies(rows.size(), ENTITY_UPDATED);
    final String csv = csvOf(header, rows);

    assertImported(importInto(client.tables(), table.getFullyQualifiedName(), csv, true), details);
    assertImported(importInto(client.tables(), table.getFullyQualifiedName(), csv, false), details);
    assertTableWithColumn(client, table.getFullyQualifiedName(), ns.shortPrefix("c,1"));
    assertTableWithColumn(client, table.getFullyQualifiedName(), ns.shortPrefix("c,2"));
  }

  @Test
  void test_reimportWithBlankFieldsClearsThem(final TestNamespace ns) throws IOException {
    final OpenMetadataClient client = SdkClients.adminClient();
    final Database database = createDatabase(client, ns);
    final Hierarchy hierarchy = new Hierarchy(database.getFullyQualifiedName(), ns);
    final String fqn = hierarchy.schema();
    final String filled =
        csvOf(RECURSIVE_HEADER, List.of(entityRow(hierarchy.schemaName, "databaseSchema", fqn)));
    assertImported(
        importInto(client.databases(), hierarchy.parent, filled, false), List.of(ENTITY_CREATED));
    assertEveryField(client.databaseSchemas().getByName(fqn, FIELDS), "databaseSchema");

    final String exported = client.databases().exportCsv(hierarchy.parent, true);
    final String cleared = csvOf(RECURSIVE_HEADER, blankedRows(exported, fqn));

    assertImported(
        importInto(client.databases(), hierarchy.parent, cleared, false), List.of(ENTITY_UPDATED));
    assertCleared(client.databaseSchemas().getByName(fqn, FIELDS));
  }

  @Test
  void test_reorderedColumnsPreserveOrdinalsAndUnchangedReimportSkipsVersionBump(
      final TestNamespace ns) throws IOException {
    final OpenMetadataClient client = SdkClients.adminClient();
    final Database database = createDatabase(client, ns);
    final DatabaseSchema schema = createSchema(client, database, ns);
    final Table alpha = createTable(client, schema.getFullyQualifiedName(), "alpha");
    final Table beta = createTable(client, schema.getFullyQualifiedName(), "beta");

    // 1. Unchanged recursive round-trip must not bump versions or disturb stored ordinals.
    final String exported = client.databases().exportCsv(database.getFullyQualifiedName(), true);
    final List<List<String>> exportedRows = recordsOf(exported);
    assertImported(
        importInto(client.databases(), database.getFullyQualifiedName(), exported, false),
        Collections.nCopies(exportedRows.size(), ENTITY_UPDATED));

    assertEquals(
        alpha.getVersion(),
        client.tables().getByName(alpha.getFullyQualifiedName()).getVersion(),
        0.001,
        "Unchanged re-import must not bump table version");
    assertEquals(
        beta.getVersion(),
        client.tables().getByName(beta.getFullyQualifiedName()).getVersion(),
        0.001,
        "Unchanged re-import must not bump table version");

    // 2. Sort rows alphabetically by name* (placing columns before their table rows and
    // interleaving tables, as spreadsheet sorts do), edit one column description, and add a new
    // column. Results must come back in input order, existing ordinals stay 1..3, new column is 4.
    final int descIndex = RECURSIVE_HEADER.indexOf("description");
    final int fqnIndex = RECURSIVE_HEADER.indexOf(FQN);
    final List<List<String>> editedRows = new ArrayList<>();
    for (List<String> row : exportedRows) {
      final List<String> copy = new ArrayList<>(row);
      if ((alpha.getFullyQualifiedName() + ".status").equals(copy.get(fqnIndex))) {
        copy.set(descIndex, "Updated status description");
      }
      editedRows.add(copy);
    }
    editedRows.add(
        rowOf(RECURSIVE_HEADER, columnCells("zeta", beta.getFullyQualifiedName() + ".zeta")));
    editedRows.sort(Comparator.comparing(row -> row.getFirst()));

    final String sortedCsv = csvOf(RECURSIVE_HEADER, editedRows);
    final CsvImportResult result =
        importInto(client.databases(), database.getFullyQualifiedName(), sortedCsv, false);
    assertImported(result, Collections.nCopies(editedRows.size(), ENTITY_UPDATED));

    final List<List<String>> resultRows = recordsOf(result.getImportResultsCsv());
    final List<String> expectedInputNames = editedRows.stream().map(List::getFirst).toList();
    final List<String> actualResultNames = resultRows.stream().map(row -> row.get(2)).toList();
    assertEquals(
        expectedInputNames,
        actualResultNames,
        "importResultsCsv must preserve the original spreadsheet row order");

    final Table updatedAlpha = client.tables().getByName(alpha.getFullyQualifiedName(), "columns");
    assertEquals(List.of(1, 2, 3), ordinalPositionsOf(updatedAlpha));
    assertEquals(
        "Updated status description",
        updatedAlpha.getColumns().stream()
            .filter(col -> "status".equals(col.getName()))
            .findFirst()
            .orElseThrow()
            .getDescription());

    final Table updatedBeta = client.tables().getByName(beta.getFullyQualifiedName(), "columns");
    assertEquals(List.of(1, 2, 3, 4), ordinalPositionsOf(updatedBeta));
    assertEquals("zeta", updatedBeta.getColumns().get(3).getName());
  }

  private static List<Integer> ordinalPositionsOf(final Table table) {
    return table.getColumns().stream().map(Column::getOrdinalPosition).toList();
  }

  /** Names of one test's hierarchy under {@code parent}; commas exercise CSV quoting. */
  private static final class Hierarchy {
    private final String parent;
    private final String databaseName;
    private final String schemaName;
    private final String secondSchemaName;
    private final String tableName;
    private final String column;
    private final String procedureName;
    private final String secondDatabaseName;

    private Hierarchy(final String parent, final TestNamespace ns) {
      this.parent = parent;
      final String id = ns.uniqueShortId();
      this.databaseName = "db," + id;
      this.schemaName = "schema," + id;
      this.secondSchemaName = "schema2," + id;
      this.tableName = "table," + id;
      this.column = "column," + id;
      this.procedureName = "procedure," + id;
      this.secondDatabaseName = "db2," + id;
    }

    private String database() {
      return parent + "." + databaseName;
    }

    private String schema() {
      return parent + "." + schemaName;
    }

    private String schemaInDatabase() {
      return database() + "." + schemaName;
    }

    private String secondSchema() {
      return parent + "." + secondSchemaName;
    }

    private String table() {
      return schema() + "." + tableName;
    }

    private String tableIn(final String schemaFqn) {
      return schemaFqn + "." + tableName;
    }
  }

  private static List<List<String>> serviceRows(
      final Hierarchy hierarchy, final List<String> properties) {
    final String schema = hierarchy.schemaInDatabase();
    final String table = schema + "." + hierarchy.tableName;
    final Map<String, String> database =
        entityCells(hierarchy.databaseName, "database", hierarchy.database());
    database.put("extension", extensionOf(properties));
    final Map<String, String> procedure =
        entityCells(
            hierarchy.procedureName, "storedProcedure", schema + "." + hierarchy.procedureName);
    procedure.put("storedProcedure.code", PROCEDURE_CODE);
    return List.of(
        rowOf(RECURSIVE_HEADER, database),
        entityRow(hierarchy.schemaName, "databaseSchema", schema),
        entityRow(hierarchy.tableName, "table", table),
        rowOf(RECURSIVE_HEADER, columnCells(hierarchy.column, table + "." + hierarchy.column)),
        rowOf(RECURSIVE_HEADER, procedure),
        entityRow(
            hierarchy.secondDatabaseName,
            "database",
            hierarchy.parent + "." + hierarchy.secondDatabaseName));
  }

  private static List<List<String>> databaseRows(final Hierarchy hierarchy) {
    final String table = hierarchy.table();
    return List.of(
        entityRow(hierarchy.schemaName, "databaseSchema", hierarchy.schema()),
        entityRow(hierarchy.tableName, "table", table),
        rowOf(RECURSIVE_HEADER, columnCells(hierarchy.column, table + "." + hierarchy.column)),
        entityRow(hierarchy.secondSchemaName, "databaseSchema", hierarchy.secondSchema()));
  }

  private static List<List<String>> schemaRows(final Hierarchy first, final Hierarchy second) {
    final List<List<String>> rows = new ArrayList<>();
    for (final Hierarchy table : List.of(first, second)) {
      final String fqn = table.tableIn(table.parent);
      rows.add(entityRow(table.tableName, "table", fqn));
      rows.add(rowOf(RECURSIVE_HEADER, columnCells(table.column, fqn + "." + table.column)));
    }
    return rows;
  }

  private static List<String> entityRow(
      final String name, final String entityType, final String fqn) {
    return rowOf(RECURSIVE_HEADER, entityCells(name, entityType, fqn));
  }

  /** Every field the import grid fills for an entity row, as the grid writes it. */
  private static Map<String, String> entityCells(
      final String name, final String entityType, final String fqn) {
    final SharedEntities shared = SharedEntities.get();
    final Map<String, String> cells = new HashMap<>();
    cells.put(NAME, name);
    cells.put("displayName", "Playwright," + entityType);
    cells.put("description", DESCRIPTION);
    cells.put("owner", "user:" + shared.USER1.getName() + ";user:" + shared.USER2.getName());
    cells.put("tags", shared.PERSONAL_DATA_TAG_LABEL.getTagFQN());
    cells.put("glossaryTerms", shared.GLOSSARY1_TERM1_LABEL.getTagFQN());
    cells.put("tiers", TIER);
    cells.put("certification", CERTIFICATION);
    cells.put("retentionPeriod", RETENTION_PERIOD);
    cells.put("sourceUrl", SOURCE_URL);
    cells.put("domains", "\"" + shared.DOMAIN.getFullyQualifiedName() + "\"");
    cells.put(ENTITY_TYPE, entityType);
    cells.put(FQN, fqn);
    return cells;
  }

  /** The fields the import grid fills for a column row of a recursive import. */
  private static Map<String, String> columnCells(final String name, final String fqn) {
    final SharedEntities shared = SharedEntities.get();
    final Map<String, String> cells = new HashMap<>();
    cells.put(NAME, name);
    cells.put("displayName", "Playwright,Table column");
    cells.put("description", DESCRIPTION);
    cells.put("tags", shared.PERSONAL_DATA_TAG_LABEL.getTagFQN());
    cells.put("glossaryTerms", shared.GLOSSARY1_TERM1_LABEL.getTagFQN());
    cells.put(ENTITY_TYPE, "column");
    cells.put(FQN, fqn);
    cells.put("column.dataTypeDisplay", STRUCT_DISPLAY);
    cells.put("column.dataType", ColumnDataType.STRUCT.value());
    cells.put("column.arrayDataType", ColumnDataType.INT.value());
    cells.put("column.dataLength", "10");
    return cells;
  }

  /** The fields the import grid fills for a new row of a table's column import. */
  private static Map<String, String> tableColumnCells(final String name) {
    final Map<String, String> recursive = columnCells(name, "");
    final Map<String, String> cells = new HashMap<>();
    cells.put("column.name*", name);
    cells.put("column.dataType*", recursive.get("column.dataType"));
    for (final String field : List.of("displayName", "description", "tags", "glossaryTerms")) {
      cells.put("column." + field, recursive.get(field));
    }
    for (final String field : List.of("dataTypeDisplay", "arrayDataType", "dataLength")) {
      cells.put("column." + field, recursive.get("column." + field));
    }
    return cells;
  }

  private static List<String> rowOf(final List<String> header, final Map<String, String> cells) {
    return header.stream().map(column -> cells.getOrDefault(column, "")).toList();
  }

  /**
   * The custom properties the spec adds, one per editor kind, registered on {@code database} under
   * names this test owns: string, markdown, SQL query and table.
   */
  private static List<String> registerDatabaseProperties(
      final OpenMetadataClient client, final TestNamespace ns) throws JsonProcessingException {
    final String id = ns.uniqueShortId();
    final List<String> names =
        List.of("pwString" + id, "pwMarkdown" + id, "pwSql" + id, "pwTable" + id);
    CustomPropertyTestSupport.registerProperty(client, "database", names.get(0), "string");
    CustomPropertyTestSupport.registerProperty(client, "database", names.get(1), "markdown");
    CustomPropertyTestSupport.registerProperty(client, "database", names.get(2), "sqlQuery");
    CustomPropertyTestSupport.registerProperty(
        client, "database", names.get(3), "table-cp", Map.of("columns", List.of("c1", "c2")));
    return names;
  }

  /** The extension cell as the grid's custom property editor writes it. */
  private static String extensionOf(final List<String> properties) {
    return properties.get(0)
        + ":string value;"
        + properties.get(1)
        + ":<p>Bold statement</p>;"
        + properties.get(2)
        + ":Select * from table;\""
        + properties.get(3)
        + ":column1,column2\"";
  }

  private static String csvOf(final List<String> header, final List<List<String>> rows)
      throws IOException {
    final StringWriter out = new StringWriter();
    try (CSVPrinter printer =
        new CSVPrinter(out, CSVFormat.DEFAULT.builder().setRecordSeparator('\n').get())) {
      printer.printRecord(header);
      printer.printRecords(rows);
    }
    return out.toString();
  }

  private static List<CSVRecord> parse(final String csv) throws IOException {
    try (CSVParser parser =
        CSVFormat.DEFAULT
            .builder()
            .setHeader()
            .setSkipHeaderRecord(true)
            .get()
            .parse(new StringReader(csv))) {
      return parser.getRecords();
    }
  }

  private static List<String> headerOf(final String csv) throws IOException {
    try (CSVParser parser =
        CSVFormat.DEFAULT.builder().setHeader().get().parse(new StringReader(csv))) {
      return parser.getHeaderNames();
    }
  }

  private static List<List<String>> recordsOf(final String csv) throws IOException {
    return parse(csv).stream()
        .map(record -> new ArrayList<>(record.toList()))
        .collect(Collectors.toCollection(ArrayList::new));
  }

  /**
   * The export with every display name blank, as selecting the Display Name column and pressing
   * Delete leaves it, and every metadata field of the {@code fqn} row blank.
   */
  private static List<List<String>> blankedRows(final String exported, final String fqn)
      throws IOException {
    final List<List<String>> rows = new ArrayList<>();
    for (final CSVRecord record : parse(exported)) {
      final Map<String, String> cells = new HashMap<>(record.toMap());
      cells.put("displayName", "");
      final boolean isClearedRow = fqn.equals(cells.get(FQN));
      cells.replaceAll(
          (column, value) -> isClearedRow && METADATA_FIELDS.contains(column) ? "" : value);
      rows.add(rowOf(RECURSIVE_HEADER, cells));
    }
    return rows;
  }

  private static CsvImportResult importInto(
      final EntityServiceBase<?> api, final String fqn, final String csv, final boolean dryRun) {
    return JsonUtils.readValue(api.importCsv(fqn, csv, dryRun, true), CsvImportResult.class);
  }

  private static void assertImported(final CsvImportResult result, final List<String> details)
      throws IOException {
    final String rows = String.valueOf(details.size());
    assertEquals(ApiStatus.SUCCESS, result.getStatus(), result.getImportResultsCsv());
    assertEquals(rows, String.valueOf(result.getNumberOfRowsProcessed()));
    assertEquals(rows, String.valueOf(result.getNumberOfRowsPassed()));
    assertEquals(0, result.getNumberOfRowsFailed());
    assertEquals(
        details, parse(result.getImportResultsCsv()).stream().map(r -> r.get("details")).toList());
  }

  private static void assertNotFound(final Supplier<?> read) {
    final OpenMetadataException missing = assertThrows(OpenMetadataException.class, read::get);
    assertEquals(NOT_FOUND, missing.getStatusCode());
  }

  private static void assertServiceHierarchy(
      final OpenMetadataClient client, final Hierarchy hierarchy, final List<String> properties) {
    final Database database = client.databases().getByName(hierarchy.database(), FIELDS);
    assertEveryField(database, "database");
    assertExtension(database, properties);
    final String schema = hierarchy.schemaInDatabase();
    assertEveryField(client.databaseSchemas().getByName(schema, FIELDS), "databaseSchema");
    assertTableWithColumn(client, schema + "." + hierarchy.tableName, hierarchy.column);
    final String procedure = schema + "." + hierarchy.procedureName;
    assertEquals(
        PROCEDURE_CODE,
        client.storedProcedures().getByName(procedure).getStoredProcedureCode().getCode());
    final String secondDatabase = hierarchy.parent + "." + hierarchy.secondDatabaseName;
    assertEveryField(client.databases().getByName(secondDatabase, FIELDS), "database");
  }

  private static void assertExtension(final Database database, final List<String> properties) {
    final Object extension = database.getExtension();
    assertEquals(
        "string value", CustomPropertyTestSupport.extensionValue(extension, properties.get(0)));
    assertEquals(
        "<p>Bold statement</p>",
        CustomPropertyTestSupport.extensionValue(extension, properties.get(1)));
    assertEquals(
        "Select * from table",
        CustomPropertyTestSupport.extensionValue(extension, properties.get(2)));
    assertEquals(
        Map.of(
            "columns",
            List.of("c1", "c2"),
            "rows",
            List.of(Map.of("c1", "column1", "c2", "column2"))),
        CustomPropertyTestSupport.extensionValue(extension, properties.get(3)));
  }

  /** Every field the grid filled, as the server holds it; {@code label} ends the display name. */
  private static void assertEveryField(final EntityInterface<?> entity, final String label) {
    final SharedEntities shared = SharedEntities.get();
    assertTrue(entity.getDisplayName().startsWith("Playwright,"), entity.getDisplayName());
    assertTrue(entity.getDisplayName().endsWith(label), entity.getDisplayName());
    assertEquals(DESCRIPTION, entity.getDescription());
    assertEquals(
        Set.of(shared.USER1.getName(), shared.USER2.getName()), namesOf(entity.getOwners()));
    assertEquals(
        Set.of(
            shared.PERSONAL_DATA_TAG_LABEL.getTagFQN(),
            shared.GLOSSARY1_TERM1_LABEL.getTagFQN(),
            TIER),
        tagsOf(entity));
    assertEquals(CERTIFICATION, entity.getCertification().getTagLabel().getTagFQN());
    // Not on EntityInterface; every row the grid fills sets both.
    final JsonNode json = JsonUtils.valueToTree(entity);
    assertEquals(RETENTION_PERIOD, json.path("retentionPeriod").asText(), "retention period");
    assertEquals(SOURCE_URL, json.path("sourceUrl").asText(), "source URL");
    assertEquals(
        List.of(shared.DOMAIN.getFullyQualifiedName()),
        orEmpty(entity.getDomains()).stream().map(EntityReference::getFullyQualifiedName).toList());
  }

  private static void assertCleared(final DatabaseSchema schema) {
    assertTrue(isBlank(schema.getDisplayName()), "display name");
    assertTrue(isBlank(schema.getDescription()), "description");
    assertTrue(orEmpty(schema.getOwners()).isEmpty(), "owners");
    assertTrue(orEmpty(schema.getTags()).isEmpty(), "tags, glossary terms and tier");
    assertNull(schema.getCertification(), "certification");
    assertTrue(isBlank(schema.getRetentionPeriod()), "retention period");
    assertTrue(isBlank(schema.getSourceUrl()), "source URL");
    assertTrue(orEmpty(schema.getDomains()).isEmpty(), "domains");
  }

  private static void assertTableWithColumn(
      final OpenMetadataClient client, final String tableFqn, final String columnName) {
    final Column column =
        client.tables().getByName(tableFqn, "columns").getColumns().stream()
            .filter(candidate -> columnName.equals(candidate.getName()))
            .findFirst()
            .orElseThrow(() -> new AssertionError(columnName + " missing from " + tableFqn));
    assertEquals(ColumnDataType.STRUCT, column.getDataType());
    assertEquals(STRUCT_DISPLAY, column.getDataTypeDisplay());
    assertEquals(DESCRIPTION, column.getDescription());
  }

  private static Set<String> namesOf(final List<EntityReference> references) {
    return orEmpty(references).stream().map(EntityReference::getName).collect(Collectors.toSet());
  }

  private static Set<String> tagsOf(final EntityInterface<?> entity) {
    return orEmpty(entity.getTags()).stream().map(TagLabel::getTagFQN).collect(Collectors.toSet());
  }

  @Test
  void test_schemaImportsKeepDataProductsAndViewDefinition(final TestNamespace ns)
      throws IOException {
    final OpenMetadataClient client = SdkClients.adminClient();
    final DatabaseSchema schema = createSchema(client, createDatabase(client, ns), ns);
    final Domain domain = createDomain(client, ns);
    final DataProduct product =
        client
            .dataProducts()
            .create(
                new CreateDataProduct()
                    .withName(ns.shortPrefix("csv_dp"))
                    .withDomains(List.of(domain.getFullyQualifiedName()))
                    .withDescription("CSV import keeps data products"));
    final String viewSql = "SELECT id FROM orders";
    final Table view =
        client
            .tables()
            .create(
                new CreateTable()
                    .withName("orders_view")
                    .withDatabaseSchema(schema.getFullyQualifiedName())
                    .withTableType(TableType.View)
                    .withSchemaDefinition(viewSql)
                    .withDomains(List.of(domain.getFullyQualifiedName()))
                    .withDataProducts(List.of(product.getFullyQualifiedName()))
                    .withColumns(
                        List.of(new Column().withName("id").withDataType(ColumnDataType.INT))));

    final String unchanged =
        client.databaseSchemas().exportCsv(schema.getFullyQualifiedName(), true);
    importInto(client.databaseSchemas(), schema.getFullyQualifiedName(), unchanged, false);
    assertKeepsDataProductAndDefinition(client, view, product, viewSql);

    final String edited =
        withTableDescription(
            client.databaseSchemas().exportCsv(schema.getFullyQualifiedName()),
            view.getName(),
            "Edited by CSV");
    final CsvImportResult result =
        JsonUtils.readValue(
            client
                .databaseSchemas()
                .importCsv(schema.getFullyQualifiedName(), edited, false, false),
            CsvImportResult.class);
    assertEquals(ApiStatus.SUCCESS, result.getStatus(), result.getImportResultsCsv());
    assertEquals(
        "Edited by CSV",
        assertKeepsDataProductAndDefinition(client, view, product, viewSql).getDescription());
  }

  private static Table assertKeepsDataProductAndDefinition(
      final OpenMetadataClient client,
      final Table view,
      final DataProduct product,
      final String viewSql) {
    final Table stored =
        client.tables().getByName(view.getFullyQualifiedName(), "dataProducts,schemaDefinition");
    assertEquals(
        List.of(product.getId()),
        orEmpty(stored.getDataProducts()).stream().map(EntityReference::getId).toList());
    assertEquals(viewSql, stored.getSchemaDefinition());
    return stored;
  }

  private static String withTableDescription(
      final String csv, final String tableName, final String description) throws IOException {
    final StringWriter out = new StringWriter();
    try (CSVParser parser =
            CSVFormat.DEFAULT
                .builder()
                .setHeader()
                .setSkipHeaderRecord(true)
                .get()
                .parse(new StringReader(csv));
        CSVPrinter printer =
            new CSVPrinter(out, CSVFormat.DEFAULT.builder().setRecordSeparator('\n').get())) {
      final List<String> header = parser.getHeaderNames();
      final int descriptionIndex = header.indexOf("description");
      printer.printRecord(header);
      for (CSVRecord record : parser) {
        final List<String> cells = new ArrayList<>(record.toList());
        if (tableName.equals(cells.getFirst())) {
          cells.set(descriptionIndex, description);
        }
        printer.printRecord(cells);
      }
    }
    return out.toString();
  }

  private static Database createDatabase(final OpenMetadataClient client, final TestNamespace ns) {
    final DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    return client
        .databases()
        .create(
            new CreateDatabase()
                .withName(ns.shortPrefix("db"))
                .withService(service.getFullyQualifiedName()));
  }

  private static DatabaseSchema createSchema(
      final OpenMetadataClient client, final Database database, final TestNamespace ns) {
    return client
        .databaseSchemas()
        .create(
            new CreateDatabaseSchema()
                .withName(ns.shortPrefix("schema"))
                .withDatabase(database.getFullyQualifiedName()));
  }

  private static Table createTable(
      final OpenMetadataClient client, final String schemaFqn, final String name) {
    final List<Column> columns =
        List.of(
            new Column().withName("id").withDataType(ColumnDataType.INT).withOrdinalPosition(1),
            new Column()
                .withName("status")
                .withDataType(ColumnDataType.VARCHAR)
                .withDataLength(20)
                .withOrdinalPosition(2),
            new Column()
                .withName("total")
                .withDataType(ColumnDataType.DECIMAL)
                .withOrdinalPosition(3));
    return client
        .tables()
        .create(
            new CreateTable().withName(name).withDatabaseSchema(schemaFqn).withColumns(columns));
  }

  /** A database with one schema and one three-column table, as the spec's DatabaseClass. */
  private static Database createDatabaseWithTable(
      final OpenMetadataClient client, final TestNamespace ns) {
    final Database database = createDatabase(client, ns);
    createTable(client, createSchema(client, database, ns).getFullyQualifiedName(), "orders");
    return database;
  }

  private static <T> List<T> orEmpty(final List<T> list) {
    return list == null ? List.of() : list;
  }

  private static boolean isBlank(final String value) {
    return value == null || value.isBlank();
  }
}
