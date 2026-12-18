package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.DriveServiceTestFactory;
import org.openmetadata.it.util.BulkApi;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateSpreadsheet;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.data.CreateWorksheet;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.data.Worksheet;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.services.DriveService;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.TableType;
import org.openmetadata.schema.type.api.BulkOperationResult;
import org.openmetadata.service.Entity;

/**
 * Integration tests for the sourceHash fast-path in the bulk create/update path ({@code PUT
 * /v1/tables/bulk}).
 *
 * <p>The connector stamps every entity with a {@code sourceHash}. When a bulk-update entity carries
 * a sourceHash equal to the stored one, the server must skip field hydration and diffing entirely
 * and report a no-change success - without a version bump. When the hash differs (or is absent),
 * the entity must go through the normal diff path.
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
public class BulkSourceHashFastPathIT {

  private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
  private static final HttpClient HTTP_CLIENT = HttpClient.newHttpClient();
  private static final String VIEW_DDL = "CREATE VIEW fp_view AS SELECT c1 FROM fp_source";

  @Test
  void test_identicalBatch_isAllSuccess_withNoVersionBump(TestNamespace ns) throws Exception {
    String schemaFqn = setupSchema(ns);
    List<CreateTable> batch = new ArrayList<>();
    for (int i = 0; i < 5; i++) {
      batch.add(table(ns, schemaFqn, "fp_same_" + i, "desc " + i, "hash-" + i));
    }

    BulkOperationResult created = BulkApi.upsert("tables", batch);
    assertEquals(5, created.getNumberOfRowsPassed().intValue(), "all 5 tables created");

    List<Double> versionsAfterCreate = new ArrayList<>();
    for (CreateTable ct : batch) {
      versionsAfterCreate.add(getTable(tableFqn(schemaFqn, ct.getName())).getVersion());
    }

    // Re-send the identical batch: every table has a matching sourceHash -> fast-path skip.
    BulkOperationResult resent = BulkApi.upsert("tables", batch);
    assertEquals(5, resent.getNumberOfRowsPassed().intValue(), "all 5 tables processed on re-send");
    assertEquals(0, resent.getNumberOfRowsFailed().intValue(), "no failures on re-send");

    for (int i = 0; i < batch.size(); i++) {
      Table t = getTable(tableFqn(schemaFqn, batch.get(i).getName()));
      assertEquals(
          versionsAfterCreate.get(i),
          t.getVersion(),
          "version must not change for a sourceHash-unchanged table");
      assertEquals("hash-" + i, t.getSourceHash(), "stored sourceHash preserved");
    }
  }

  @Test
  void test_matchingSourceHash_skipsFieldDiff(TestNamespace ns) throws Exception {
    String schemaFqn = setupSchema(ns);
    CreateTable original = table(ns, schemaFqn, "fp_skip", "original description", "stable-hash");
    BulkApi.upsert("tables", List.of(original));

    String fqn = tableFqn(schemaFqn, original.getName());
    Double versionAfterCreate = getTable(fqn).getVersion();

    // Same sourceHash but a changed description. The fast-path must skip the entity entirely,
    // so the description change is NOT applied even though the caller is an admin (non-bot).
    CreateTable changedDesc = table(ns, schemaFqn, "fp_skip", "changed description", "stable-hash");
    BulkApi.upsert("tables", List.of(changedDesc));

    Table after = getTable(fqn);
    assertEquals(
        "original description",
        after.getDescription(),
        "matching sourceHash must short-circuit before any field diff");
    assertEquals(versionAfterCreate, after.getVersion(), "no version bump on fast-path skip");
  }

  @Test
  void test_matchingSourceHash_storesSchemaDefinitionTheRowLacks(TestNamespace ns)
      throws Exception {
    String schemaFqn = setupSchema(ns);
    CreateTable withoutDefinition = view(ns, schemaFqn, "fp_lost_ddl", null);
    BulkApi.upsert("tables", List.of(withoutDefinition));

    // The stored row lacks a definition its sourceHash covers: the state a write that dropped
    // the definition leaves behind. Re-sending it under the same hash must still store it.
    BulkApi.upsert("tables", List.of(view(ns, schemaFqn, "fp_lost_ddl", VIEW_DDL)));

    Table after = getTable(tableFqn(schemaFqn, withoutDefinition.getName()), "schemaDefinition");
    assertEquals(VIEW_DDL, after.getSchemaDefinition());
  }

  @Test
  void test_changedSourceHash_appliesUpdate(TestNamespace ns) throws Exception {
    String schemaFqn = setupSchema(ns);
    CreateTable original = table(ns, schemaFqn, "fp_changed", "original description", "hash-v1");
    BulkApi.upsert("tables", List.of(original));

    String fqn = tableFqn(schemaFqn, original.getName());
    Double versionAfterCreate = getTable(fqn).getVersion();

    CreateTable updated = table(ns, schemaFqn, "fp_changed", "changed description", "hash-v2");
    BulkApi.upsert("tables", List.of(updated));

    Table after = getTable(fqn);
    assertEquals(
        "changed description",
        after.getDescription(),
        "a changed sourceHash must take the full diff path");
    assertTrue(
        after.getVersion() > versionAfterCreate, "version must bump when the entity changed");
    assertEquals("hash-v2", after.getSourceHash(), "new sourceHash stored");
  }

  @Test
  void test_nullSourceHash_fallsThroughToDiff(TestNamespace ns) throws Exception {
    String schemaFqn = setupSchema(ns);
    CreateTable original = table(ns, schemaFqn, "fp_null", "original description", "hash-v1");
    BulkApi.upsert("tables", List.of(original));

    String fqn = tableFqn(schemaFqn, original.getName());

    // No sourceHash on the incoming entity -> never eligible for the fast-path.
    CreateTable noHash = table(ns, schemaFqn, "fp_null", "changed description", null);
    BulkApi.upsert("tables", List.of(noHash));

    Table after = getTable(fqn);
    assertEquals(
        "changed description",
        after.getDescription(),
        "a null sourceHash must fall through to the normal diff path");
  }

  @Test
  void test_softDeletedTable_isRestored_evenWithMatchingHash(TestNamespace ns) throws Exception {
    String schemaFqn = setupSchema(ns);
    CreateTable original = table(ns, schemaFqn, "fp_restore", "desc", "restore-hash");
    BulkApi.upsert("tables", List.of(original));

    String fqn = tableFqn(schemaFqn, original.getName());
    Table createdTable = getTable(fqn);
    softDelete(createdTable.getId().toString());
    assertTrue(Boolean.TRUE.equals(getTable(fqn).getDeleted()), "table is soft-deleted");

    // Re-send with the SAME sourceHash. A deleted original must NOT be fast-path-skipped -
    // the bulk path has to restore it.
    BulkApi.upsert("tables", List.of(original));

    Table restored = getTable(fqn);
    assertFalse(
        Boolean.TRUE.equals(restored.getDeleted()),
        "soft-deleted table must be restored by the bulk path");
  }

  // ===================================================================
  // DRIVE (WORKSHEET) FAST-PATH
  // Drive mappers historically omitted sourceHash, leaving the bulk
  // fast-path unreachable for worksheets. These tests guard against that
  // regression by exercising the full PUT /v1/drives/worksheets/bulk path.
  // ===================================================================

  @Test
  void test_identicalWorksheetBatch_isAllSuccess_withNoVersionBump(TestNamespace ns)
      throws Exception {
    String spreadsheetFqn = setupSpreadsheet(ns);
    List<CreateWorksheet> batch = new ArrayList<>();
    for (int i = 0; i < 5; i++) {
      batch.add(worksheet(ns, spreadsheetFqn, "fp_ws_same_" + i, "desc " + i, "ws-hash-" + i));
    }

    BulkOperationResult created = BulkApi.upsert("drives/worksheets", batch);
    assertEquals(5, created.getNumberOfRowsPassed().intValue(), "all 5 worksheets created");

    List<Double> versionsAfterCreate = new ArrayList<>();
    for (CreateWorksheet cw : batch) {
      versionsAfterCreate.add(
          getWorksheet(worksheetFqn(spreadsheetFqn, cw.getName())).getVersion());
    }

    // Re-send the identical batch: every worksheet has a matching sourceHash -> fast-path skip.
    BulkOperationResult resent = BulkApi.upsert("drives/worksheets", batch);
    assertEquals(
        5, resent.getNumberOfRowsPassed().intValue(), "all 5 worksheets processed on resend");
    assertEquals(0, resent.getNumberOfRowsFailed().intValue(), "no failures on resend");

    for (int i = 0; i < batch.size(); i++) {
      Worksheet w = getWorksheet(worksheetFqn(spreadsheetFqn, batch.get(i).getName()));
      assertEquals(
          versionsAfterCreate.get(i),
          w.getVersion(),
          "version must not change for a sourceHash-unchanged worksheet");
      assertEquals("ws-hash-" + i, w.getSourceHash(), "stored sourceHash preserved");
    }
  }

  @Test
  void test_matchingSourceHash_skipsWorksheetFieldDiff(TestNamespace ns) throws Exception {
    String spreadsheetFqn = setupSpreadsheet(ns);
    CreateWorksheet original =
        worksheet(ns, spreadsheetFqn, "fp_ws_skip", "original description", "stable-ws-hash");
    BulkApi.upsert("drives/worksheets", List.of(original));

    String fqn = worksheetFqn(spreadsheetFqn, original.getName());
    Double versionAfterCreate = getWorksheet(fqn).getVersion();

    // Same sourceHash but a changed description. The fast-path must skip the entity entirely,
    // so the description change is NOT applied even though the caller is an admin (non-bot).
    CreateWorksheet changedDesc =
        worksheet(ns, spreadsheetFqn, "fp_ws_skip", "changed description", "stable-ws-hash");
    BulkApi.upsert("drives/worksheets", List.of(changedDesc));

    Worksheet after = getWorksheet(fqn);
    assertEquals(
        "original description",
        after.getDescription(),
        "matching sourceHash must short-circuit before any field diff");
    assertEquals(versionAfterCreate, after.getVersion(), "no version bump on fast-path skip");
  }

  @Test
  void test_changedSourceHash_appliesWorksheetUpdate(TestNamespace ns) throws Exception {
    String spreadsheetFqn = setupSpreadsheet(ns);
    CreateWorksheet original =
        worksheet(ns, spreadsheetFqn, "fp_ws_changed", "original description", "ws-hash-v1");
    BulkApi.upsert("drives/worksheets", List.of(original));

    String fqn = worksheetFqn(spreadsheetFqn, original.getName());
    Double versionAfterCreate = getWorksheet(fqn).getVersion();

    CreateWorksheet updated =
        worksheet(ns, spreadsheetFqn, "fp_ws_changed", "changed description", "ws-hash-v2");
    BulkApi.upsert("drives/worksheets", List.of(updated));

    Worksheet after = getWorksheet(fqn);
    assertEquals(
        "changed description",
        after.getDescription(),
        "a changed sourceHash must take the full diff path");
    assertTrue(
        after.getVersion() > versionAfterCreate, "version must bump when the entity changed");
    assertEquals("ws-hash-v2", after.getSourceHash(), "new sourceHash stored");
  }

  // ===================================================================
  // HELPERS
  // ===================================================================

  private String setupSchema(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);
    return schema.getFullyQualifiedName();
  }

  private CreateTable table(
      TestNamespace ns, String schemaFqn, String baseName, String description, String sourceHash) {
    CreateTable createTable =
        new CreateTable()
            .withName(ns.prefix(baseName))
            .withDatabaseSchema(schemaFqn)
            .withDescription(description)
            .withColumns(List.of(new Column().withName("c1").withDataType(ColumnDataType.STRING)));
    createTable.setSourceHash(sourceHash);
    return createTable;
  }

  private CreateTable view(
      TestNamespace ns, String schemaFqn, String baseName, String schemaDefinition) {
    return table(ns, schemaFqn, baseName, "view", "view-hash")
        .withTableType(TableType.View)
        .withSchemaDefinition(schemaDefinition);
  }

  private String tableFqn(String schemaFqn, String tableName) {
    return schemaFqn + "." + tableName;
  }

  private Table getTable(String fqn) throws Exception {
    return getTable(fqn, "sourceHash");
  }

  private Table getTable(String fqn, String fields) throws Exception {
    HttpRequest request =
        HttpRequest.newBuilder()
            .uri(
                URI.create(
                    SdkClients.getServerUrl()
                        + "/v1/tables/name/"
                        + fqn
                        + "?fields="
                        + fields
                        + "&include=all"))
            .header("Authorization", "Bearer " + SdkClients.getAdminToken())
            .GET()
            .build();
    HttpResponse<String> response = HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
    assertEquals(200, response.statusCode(), "get table " + fqn + ": " + response.body());
    Table table = OBJECT_MAPPER.readValue(response.body(), Table.class);
    assertNotNull(table.getId());
    return table;
  }

  private void softDelete(String tableId) throws Exception {
    HttpRequest request =
        HttpRequest.newBuilder()
            .uri(URI.create(SdkClients.getServerUrl() + "/v1/tables/" + tableId))
            .header("Authorization", "Bearer " + SdkClients.getAdminToken())
            .DELETE()
            .build();
    HttpResponse<String> response = HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
    assertTrue(
        response.statusCode() == 200 || response.statusCode() == 204,
        "soft delete failed: " + response.statusCode() + " " + response.body());
  }

  // --- Drive / worksheet helpers ---

  /** Creates a drive service and a parent spreadsheet, returning the spreadsheet FQN. */
  private String setupSpreadsheet(TestNamespace ns) throws Exception {
    DriveService service =
        ns.trackRoot(Entity.DRIVE_SERVICE, DriveServiceTestFactory.createGoogleDrive(ns));
    String spreadsheetName = ns.prefix("workbook");
    CreateSpreadsheet createSpreadsheet =
        new CreateSpreadsheet()
            .withName(spreadsheetName)
            .withService(service.getFullyQualifiedName());
    BulkApi.upsert("drives/spreadsheets", List.of(createSpreadsheet));
    return service.getFullyQualifiedName() + "." + spreadsheetName;
  }

  private CreateWorksheet worksheet(
      TestNamespace ns,
      String spreadsheetFqn,
      String baseName,
      String description,
      String sourceHash) {
    CreateWorksheet createWorksheet =
        new CreateWorksheet()
            .withName(ns.prefix(baseName))
            .withSpreadsheet(spreadsheetFqn)
            .withDescription(description);
    createWorksheet.setSourceHash(sourceHash);
    return createWorksheet;
  }

  private String worksheetFqn(String spreadsheetFqn, String worksheetName) {
    return spreadsheetFqn + "." + worksheetName;
  }

  private Worksheet getWorksheet(String fqn) throws Exception {
    HttpRequest request =
        HttpRequest.newBuilder()
            .uri(
                URI.create(
                    SdkClients.getServerUrl()
                        + "/v1/drives/worksheets/name/"
                        + fqn
                        + "?fields=sourceHash&include=all"))
            .header("Authorization", "Bearer " + SdkClients.getAdminToken())
            .GET()
            .build();
    HttpResponse<String> response = HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
    assertEquals(200, response.statusCode(), "get worksheet " + fqn + ": " + response.body());
    Worksheet worksheet = OBJECT_MAPPER.readValue(response.body(), Worksheet.class);
    assertNotNull(worksheet.getId());
    return worksheet;
  }
}
