package org.openmetadata.csv;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.csv.CsvUtil.LINE_SEPARATOR;
import static org.openmetadata.csv.CsvUtil.recordToString;
import static org.openmetadata.csv.EntityCsv.ENTITY_CREATED;
import static org.openmetadata.csv.EntityCsv.ENTITY_UPDATED;

import com.networknt.schema.Schema;
import jakarta.ws.rs.core.Response;
import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVPrinter;
import org.apache.commons.csv.CSVRecord;
import org.apache.commons.lang3.StringEscapeUtils;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.openmetadata.common.utils.CommonUtil;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.configuration.EntityRulesSettings;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.data.StoredProcedure;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.domains.DataProduct;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.teams.AuthenticationMechanism;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.exception.JsonParsingException;
import org.openmetadata.schema.settings.SettingsType;
import org.openmetadata.schema.type.ApiStatus;
import org.openmetadata.schema.type.AssetCertification;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.SemanticsRule;
import org.openmetadata.schema.type.StoredProcedureLanguage;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.csv.CsvDocumentation;
import org.openmetadata.schema.type.csv.CsvErrorType;
import org.openmetadata.schema.type.csv.CsvFile;
import org.openmetadata.schema.type.csv.CsvHeader;
import org.openmetadata.schema.type.csv.CsvImportResult;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.TypeRegistry;
import org.openmetadata.service.events.ChangeEvents;
import org.openmetadata.service.governance.approval.GovernanceApprovalRegistry;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.DatabaseSchemaRepository;
import org.openmetadata.service.jdbi3.EntityRelationshipRepository;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.StoredProcedureRepository;
import org.openmetadata.service.jdbi3.SystemRepository;
import org.openmetadata.service.jdbi3.TableRepository;
import org.openmetadata.service.jdbi3.UserRepository;
import org.openmetadata.service.resources.settings.SettingsCache;
import org.openmetadata.service.rules.RuleEngine;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.security.AuthorizationException;
import org.openmetadata.service.security.ImpersonationContext;
import org.openmetadata.service.util.AsyncService;
import org.openmetadata.service.util.AsyncService.DatabaseOperation;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.RestUtil;
import org.openmetadata.service.util.RestUtil.PutResponse;
import org.openmetadata.service.util.ValidatorUtil;

public class EntityCsvTest {
  private static final String IMPORTING_BOT = "caip-bot";
  private static final List<CsvHeader> CSV_HEADERS;
  private static final String HEADER_STRING = "h1*,h2,h3" + LINE_SEPARATOR;
  private static final String ORDERS_FQN = "service.db.schema.orders";
  // The stray character after the closing quote makes Commons CSV fail while iterating records.
  private static final String MALFORMED_QUOTED_CSV =
      HEADER_STRING + "\"value1\"x,value2,value3" + LINE_SEPARATOR;

  static {
    Object[][] headers = {
      {"h1", Boolean.TRUE},
      {"h2", Boolean.FALSE},
      {"h3", Boolean.FALSE}
    };
    CSV_HEADERS = getHeaders(headers);
  }

  @BeforeAll
  public static void setup() {
    TableRepository tableRepository = Mockito.mock(TableRepository.class);
    // This registration is global and never torn down, so the stand-in must answer the indexing
    // policy hooks the way the real repository does. A bare mock answers false, which would make
    // Entity.isSearchIndexable report every table as non-indexable for the rest of the JVM.
    Mockito.doReturn(true).when(tableRepository).isSearchIndexable(ArgumentMatchers.any());
    Mockito.doReturn(true).when(tableRepository).isVectorEmbeddable(ArgumentMatchers.any());
    Entity.registerEntity(Table.class, Entity.TABLE, tableRepository);
  }

  @Test
  void test_formatHeader() throws IOException {
    CsvFile csvFile = new CsvFile();
    csvFile.withHeaders(CSV_HEADERS);
    String file = CsvUtil.formatCsv(csvFile);
    assertEquals(HEADER_STRING, file);
  }

  @Test
  void test_exportNeutralizesFormulaCellsAndImportRestoresThem() throws IOException {
    Map<String, String> exportedByValue = new LinkedHashMap<>();
    exportedByValue.put("=HYPERLINK(\"http://x\",\"y\")", "'=HYPERLINK(\"http://x\",\"y\")");
    exportedByValue.put("+1", "'+1");
    exportedByValue.put("-staging.db", "'-staging.db");
    exportedByValue.put("@SUM(A1)", "'@SUM(A1)");
    exportedByValue.put("\tx", "'\tx");
    exportedByValue.put("\rx", "'\rx");
    exportedByValue.put("'=already quoted", "''=already quoted");
    exportedByValue.put("\"local.mysql\".default", "\"local.mysql\".default");
    exportedByValue.put(
        "service.db.\"schema.with.dots\".table", "service.db.\"schema.with.dots\".table");
    exportedByValue.put("'plain quote", "'plain quote");
    exportedByValue.put("user:admin;team:data", "user:admin;team:data");
    List<String> values = new ArrayList<>(exportedByValue.keySet());
    List<List<String>> records = new ArrayList<>();
    for (String value : values) {
      records.add(List.of(value, "", ""));
    }
    String exported =
        CsvUtil.formatCsv(new CsvFile().withHeaders(CSV_HEADERS).withRecords(records));

    List<CSVRecord> exportedRows = CSVFormat.DEFAULT.parse(new StringReader(exported)).getRecords();
    List<CSVRecord> imported = new TestCsv().parse(exported);
    List<CSVRecord> importedRecursive = new TestCsv().parse(exported, true);
    for (int i = 0; i < values.size(); i++) {
      String value = values.get(i);
      assertEquals(exportedByValue.get(value), exportedRows.get(i + 1).get(0));
      assertEquals(value, imported.get(i + 1).get(0));
      assertEquals(value, importedRecursive.get(i + 1).get(0));
    }
  }

  @Test
  void test_validateCsvInvalidHeader() throws IOException {
    String csv = ",h2,h3" + LINE_SEPARATOR; // Header h1 is missing in the CSV file
    TestCsv testCsv = new TestCsv();
    CsvImportResult importResult = testCsv.importCsv(csv, true);
    assertSummary(importResult, ApiStatus.ABORTED, 1, 0, 1);
    assertNull(importResult.getImportResultsCsv());
    assertEquals(TestCsv.invalidHeader("h1*,h2,h3", ",h2,h3"), importResult.getAbortReason());
  }

  public static void assertSummary(
      CsvImportResult importResult,
      ApiStatus expectedStatus,
      int expectedRowsProcessed,
      int expectedRowsPassed,
      int expectedRowsFailed) {
    assertEquals(expectedStatus, importResult.getStatus(), importResult.toString());
    assertEquals(
        expectedRowsProcessed,
        importResult.getNumberOfRowsProcessed(),
        importResult.getImportResultsCsv());
    assertEquals(
        expectedRowsPassed,
        importResult.getNumberOfRowsPassed(),
        importResult.getImportResultsCsv());
    assertEquals(
        expectedRowsFailed,
        importResult.getNumberOfRowsFailed(),
        importResult.getImportResultsCsv());
  }

  public static void assertRows(CsvImportResult importResult, String... expectedRows) {
    String[] resultRecords = importResult.getImportResultsCsv().split(LINE_SEPARATOR);
    assertEquals(expectedRows.length, resultRecords.length);
    for (int i = 0; i < resultRecords.length; i++) {
      assertEquals(expectedRows[i], resultRecords[i], "Row number is " + i);
    }
  }

  public static String getSuccessRecord(String record, String successDetails) {
    return String.format("%s,%s,%s", EntityCsv.IMPORT_SUCCESS, successDetails, record);
  }

  public static String getFailedRecord(String record, String errorDetails) {
    errorDetails = StringEscapeUtils.escapeCsv(errorDetails);
    String format = errorDetails.startsWith("\"") ? "%s,%s,%s" : "%s,\"%s\",%s";
    return String.format(format, EntityCsv.IMPORT_FAILED, errorDetails, record);
  }

  private static List<CsvHeader> getHeaders(Object[][] headers) {
    List<CsvHeader> csvHeaders = new ArrayList<>();
    for (Object[] header : headers) {
      csvHeaders.add(
          new CsvHeader().withName((String) header[0]).withRequired((Boolean) header[1]));
    }
    return csvHeaders;
  }

  public static String createCsv(List<CsvHeader> csvHeaders, List<String> records) {
    records.add(0, recordToString(CsvUtil.getHeaders(csvHeaders)));
    return String.join(LINE_SEPARATOR, records) + LINE_SEPARATOR;
  }

  public static String createCsv(
      List<CsvHeader> csvHeaders, List<String> createRecords, List<String> updateRecords) {
    // Create CSV
    List<String> csvRecords = new ArrayList<>();
    if (!nullOrEmpty(createRecords)) {
      csvRecords.addAll(createRecords);
    }
    if (!nullOrEmpty(updateRecords)) {
      csvRecords.addAll(updateRecords);
    }
    return createCsv(csvHeaders, csvRecords);
  }

  public static String createCsvResult(
      List<CsvHeader> csvHeaders, List<String> createRecords, List<String> updateRecords) {
    // Create CSV
    List<String> csvRecords = new ArrayList<>();
    csvRecords.add(recordToString(EntityCsv.getResultHeaders(csvHeaders)));
    if (!nullOrEmpty(createRecords)) {
      for (String record : createRecords) {
        csvRecords.add(getSuccessRecord(record, ENTITY_CREATED));
      }
    }
    if (!nullOrEmpty(updateRecords)) {
      for (String record : updateRecords) {
        csvRecords.add(getSuccessRecord(record, ENTITY_UPDATED));
      }
    }
    return String.join(LINE_SEPARATOR, csvRecords) + LINE_SEPARATOR;
  }

  @Test
  void test_importCsvWithProgressCallback() throws IOException {
    List<String> records = new ArrayList<>();
    records.add("value1,value2,value3");
    records.add("value4,value5,value6");
    records.add("value7,value8,value9");
    String csv = createCsv(CSV_HEADERS, records);

    TestCsv testCsv = new TestCsv();
    AtomicInteger callbackCount = new AtomicInteger(0);
    List<Integer> progressValues = new ArrayList<>();
    List<Integer> totalValues = new ArrayList<>();
    List<Integer> batchNumbers = new ArrayList<>();

    CsvImportProgressCallback callback =
        (rowsProcessed, totalRows, batchNumber, message) -> {
          callbackCount.incrementAndGet();
          progressValues.add(rowsProcessed);
          totalValues.add(totalRows);
          batchNumbers.add(batchNumber);
        };

    CsvImportResult importResult = testCsv.importCsv(csv, true, callback);

    // 3 data rows (header excluded from counts)
    assertSummary(importResult, ApiStatus.SUCCESS, 3, 3, 0);
    assertTrue(callbackCount.get() >= 1, "Callback should be called at least once");
    assertFalse(progressValues.isEmpty(), "Progress values should be recorded");
    assertEquals(3, totalValues.get(0), "Total rows should be 3 (excluding header)");
  }

  @Test
  void test_importCsvWithProgressCallback_multipleBatches() throws IOException {
    List<String> records = new ArrayList<>();
    int totalRecords = EntityCsv.DEFAULT_BATCH_SIZE + 50;
    for (int i = 0; i < totalRecords; i++) {
      records.add("value" + i + ",data" + i + ",info" + i);
    }
    String csv = createCsv(CSV_HEADERS, records);

    TestCsv testCsv = new TestCsv();
    AtomicInteger callbackCount = new AtomicInteger(0);
    List<Integer> batchNumbers = new ArrayList<>();

    CsvImportProgressCallback callback =
        (rowsProcessed, totalRows, batchNumber, message) -> {
          callbackCount.incrementAndGet();
          batchNumbers.add(batchNumber);
          assertEquals(totalRecords, totalRows, "Total rows should match");
        };

    CsvImportResult importResult = testCsv.importCsv(csv, true, callback);

    // numberOfRowsProcessed = data rows only (header excluded)
    int expectedRowsProcessed = totalRecords;
    assertSummary(importResult, ApiStatus.SUCCESS, expectedRowsProcessed, expectedRowsProcessed, 0);
    assertEquals(2, callbackCount.get(), "Callback should be called twice for 2 batches");
    assertEquals(1, batchNumbers.get(0), "First batch number should be 1");
    assertEquals(2, batchNumbers.get(1), "Second batch number should be 2");
  }

  @Test
  void test_importCsvProgressMessageFormat() throws IOException {
    List<String> records = new ArrayList<>();
    records.add("value1,value2,value3");
    records.add("value4,value5,value6");
    String csv = createCsv(CSV_HEADERS, records);

    TestCsv testCsv = new TestCsv();
    List<String> messages = new ArrayList<>();

    CsvImportProgressCallback callback =
        (rowsProcessed, totalRows, batchNumber, message) -> messages.add(message);

    testCsv.importCsv(csv, true, callback);

    assertFalse(messages.isEmpty(), "Should have at least one message");
    String finalMessage = messages.get(messages.size() - 1);
    assertTrue(
        finalMessage.contains("Processed"), "Message should contain 'Processed': " + finalMessage);
    assertTrue(finalMessage.contains("of"), "Message should contain 'of': " + finalMessage);
    assertTrue(finalMessage.contains("batch"), "Message should contain 'batch': " + finalMessage);
  }

  @Test
  void test_importCsvWithNullCallback() throws IOException {
    List<String> records = new ArrayList<>();
    records.add("value1,value2,value3");
    String csv = createCsv(CSV_HEADERS, records);

    TestCsv testCsv = new TestCsv();
    CsvImportResult importResult = testCsv.importCsv(csv, true, null);

    // 1 data row (header excluded from counts)
    assertSummary(importResult, ApiStatus.SUCCESS, 1, 1, 0);
  }

  @Test
  void test_referenceParsingResolvesOwnersDomainsAndUsers() {
    TestCsv testCsv = new TestCsv();
    testCsv.enableProcessing();
    testCsv.addEntity(Entity.USER, "alice", user("alice"));
    testCsv.addEntity(Entity.USER, "bob", user("bob"));
    testCsv.addEntity(Entity.TEAM, "engineering", team("engineering"));
    testCsv.addEntity(Entity.DOMAIN, "finance", domain("finance"));
    testCsv.addEntity(Entity.DOMAIN, "marketing", domain("marketing"));

    CSVRecord csvRecord =
        singleRecord(testCsv, "user:alice;team:engineering", "finance;marketing", "bob");

    List<EntityReference> owners = testCsv.parseOwners(csvRecord, 0);
    List<EntityReference> domains = testCsv.parseDomains(csvRecord, 1);
    EntityReference owner = testCsv.parseOwnerAsUser(csvRecord, 2);

    assertEquals(
        List.of("alice", "engineering"), owners.stream().map(EntityReference::getName).toList());
    assertEquals(
        List.of("finance", "marketing"), domains.stream().map(EntityReference::getName).toList());
    assertEquals("bob", owner.getName());
    assertTrue(testCsv.isProcessRecord());
  }

  @Test
  void test_invalidOwnersAndBooleansStopProcessing() {
    TestCsv ownerCsv = new TestCsv();
    ownerCsv.enableProcessing();
    CSVRecord invalidOwnerRecord = singleRecord(ownerCsv, "alice", "", "");

    List<EntityReference> owners = ownerCsv.parseOwners(invalidOwnerRecord, 0);

    assertTrue(owners.isEmpty());
    assertFalse(ownerCsv.isProcessRecord());
    assertEquals(ApiStatus.FAILURE, ownerCsv.status());

    TestCsv booleanCsv = new TestCsv();
    booleanCsv.enableProcessing();
    CSVRecord invalidBooleanRecord = singleRecord(booleanCsv, "", "not-a-boolean", "");

    Boolean value = booleanCsv.parseBoolean(invalidBooleanRecord, 1);

    assertFalse(value);
    assertFalse(booleanCsv.isProcessRecord());
    assertEquals(ApiStatus.FAILURE, booleanCsv.status());
  }

  @Test
  void test_entityReferencesAreSortedAndGlossaryTermsMustBeApproved() {
    TestCsv referenceCsv = new TestCsv();
    referenceCsv.enableProcessing();
    referenceCsv.addEntity(Entity.DOMAIN, "zeta", domain("zeta"));
    referenceCsv.addEntity(Entity.DOMAIN, "alpha", domain("alpha"));

    List<EntityReference> refs =
        referenceCsv.parseEntityReferences(
            singleRecord(referenceCsv, "zeta;alpha", "", ""), 0, Entity.DOMAIN);

    assertEquals(List.of("alpha", "zeta"), refs.stream().map(EntityReference::getName).toList());

    TestCsv glossaryCsv = new TestCsv();
    glossaryCsv.enableProcessing();
    glossaryCsv.addEntity(
        Entity.GLOSSARY_TERM,
        "Glossary.Approved",
        glossaryTerm("Glossary.Approved", EntityStatus.APPROVED));
    glossaryCsv.addEntity(
        Entity.GLOSSARY_TERM, "Glossary.Draft", glossaryTerm("Glossary.Draft", EntityStatus.DRAFT));

    List<EntityReference> glossaryRefs =
        glossaryCsv.parseGlossaryTerms(
            singleRecord(glossaryCsv, "Glossary.Approved;Glossary.Draft", "", ""), 0);

    assertNull(glossaryRefs);
    assertFalse(glossaryCsv.isProcessRecord());
    assertEquals(ApiStatus.FAILURE, glossaryCsv.status());
  }

  @Test
  void test_extensionValidationRejectsMalformedFields() throws IOException {
    TestCsv missingSeparatorCsv = new TestCsv();
    missingSeparatorCsv.enableProcessing();

    Map<String, Object> extension =
        missingSeparatorCsv.parseExtension(singleRecord(missingSeparatorCsv, "", "broken", ""), 1);

    assertNull(extension);
    assertFalse(missingSeparatorCsv.isProcessRecord());
  }

  @Test
  void test_extensionValidationSkipsEmptyValues() throws IOException {
    TestCsv allEmptyCsv = new TestCsv();
    allEmptyCsv.enableProcessing();

    Map<String, Object> allEmptyExtension =
        allEmptyCsv.parseExtension(singleRecord(allEmptyCsv, "", "key:", ""), 1);

    assertNotNull(allEmptyExtension);
    assertTrue(allEmptyExtension.isEmpty());
    assertTrue(allEmptyCsv.isProcessRecord());
  }

  @Test
  void test_extensionValidationSkipsEmptyValuesInMixedInput() throws IOException {
    Schema schema = mock(Schema.class);
    Mockito.when(schema.validate(Mockito.any())).thenReturn(List.of());

    TypeRegistry registry = mock(TypeRegistry.class);
    Mockito.when(registry.getSchema(Entity.TABLE, "region")).thenReturn(schema);

    try (MockedStatic<TypeRegistry> typeRegistry = Mockito.mockStatic(TypeRegistry.class)) {
      typeRegistry.when(TypeRegistry::instance).thenReturn(registry);
      typeRegistry
          .when(() -> TypeRegistry.getCustomPropertyType(Entity.TABLE, "region"))
          .thenReturn("string");
      typeRegistry
          .when(() -> TypeRegistry.getCustomPropertyConfig(Entity.TABLE, "region"))
          .thenReturn(null);

      TestCsv testCsv = new TestCsv();
      testCsv.enableProcessing();

      Map<String, Object> extension =
          testCsv.parseExtension(
              singleRecord(testCsv, "", "inputformat:;outputformat:;region:eu-west-1", ""), 1);

      assertNotNull(extension);
      assertFalse(extension.containsKey("inputformat"));
      assertFalse(extension.containsKey("outputformat"));
      assertEquals("eu-west-1", extension.get("region"));
      assertTrue(testCsv.isProcessRecord());
    }
  }

  // The hyperlink-cp definition from customProperties/complexTypes.json.
  private static final String HYPERLINK_SCHEMA =
      "{\"type\":\"object\",\"properties\":{\"url\":{\"type\":\"string\",\"format\":\"uri\"},"
          + "\"displayText\":{\"type\":\"string\"}},\"required\":[\"url\"],"
          + "\"additionalProperties\":false}";

  private static MockedStatic<TypeRegistry> mockDocsHyperlinkAndRegionString() {
    TypeRegistry registry = mock(TypeRegistry.class);
    Mockito.when(registry.getSchema(Entity.TABLE, "docs"))
        .thenReturn(JsonUtils.getJsonSchema(HYPERLINK_SCHEMA));
    Mockito.when(registry.getSchema(Entity.TABLE, "region"))
        .thenReturn(JsonUtils.getJsonSchema("{\"type\":\"string\"}"));
    MockedStatic<TypeRegistry> typeRegistry = Mockito.mockStatic(TypeRegistry.class);
    typeRegistry.when(TypeRegistry::instance).thenReturn(registry);
    typeRegistry
        .when(() -> TypeRegistry.getCustomPropertyType(Entity.TABLE, "docs"))
        .thenReturn("hyperlink-cp");
    typeRegistry
        .when(() -> TypeRegistry.getCustomPropertyType(Entity.TABLE, "region"))
        .thenReturn("string");
    return typeRegistry;
  }

  private static TestCsv processingCsv() {
    TestCsv testCsv = new TestCsv();
    testCsv.enableProcessing();
    return testCsv;
  }

  @Test
  void test_hyperlinkCustomPropertyIsItsUrlThenOptionallyItsDisplayText() throws IOException {
    Map<String, Map<String, String>> expectedByCell = new LinkedHashMap<>();
    expectedByCell.put("docs:https://example.com/docs", Map.of("url", "https://example.com/docs"));
    expectedByCell.put(
        "docs:https://example.com/docs|Payments documentation",
        Map.of("url", "https://example.com/docs", "displayText", "Payments documentation"));
    expectedByCell.put(
        "docs:https://example.com/a?b=1|Runbook | on-call",
        Map.of("url", "https://example.com/a?b=1", "displayText", "Runbook | on-call"));
    expectedByCell.put("docs: https://example.com/x |", Map.of("url", "https://example.com/x"));

    try (MockedStatic<TypeRegistry> ignored = mockDocsHyperlinkAndRegionString()) {
      for (Map.Entry<String, Map<String, String>> entry : expectedByCell.entrySet()) {
        TestCsv testCsv = processingCsv();
        Map<String, Object> extension =
            testCsv.parseExtension(singleRecord(testCsv, "", entry.getKey(), ""), 1);
        assertTrue(testCsv.isProcessRecord(), "Should accept " + entry.getKey());
        assertEquals(entry.getValue(), extension.get("docs"), entry.getKey());
      }
    }
  }

  @Test
  void test_hyperlinkCustomPropertyParsesAlongsideOtherProperties() throws IOException {
    try (MockedStatic<TypeRegistry> ignored = mockDocsHyperlinkAndRegionString()) {
      TestCsv testCsv = processingCsv();
      Map<String, Object> extension =
          testCsv.parseExtension(
              singleRecord(testCsv, "", "region:eu-west-1;docs:https://example.com/docs|Docs", ""),
              1);

      assertTrue(testCsv.isProcessRecord());
      assertEquals("eu-west-1", extension.get("region"));
      assertEquals(
          Map.of("url", "https://example.com/docs", "displayText", "Docs"), extension.get("docs"));
    }
  }

  @Test
  void test_hyperlinkCustomPropertyRejectsANonHttpOrMissingUrl() throws IOException {
    try (MockedStatic<TypeRegistry> ignored = mockDocsHyperlinkAndRegionString()) {
      for (String invalid :
          List.of("docs:javascript:alert(1)", "docs:ftp://example.com/f", "docs:|Docs")) {
        TestCsv testCsv = processingCsv();
        testCsv.parseExtension(singleRecord(testCsv, "", invalid, ""), 1);
        assertFalse(testCsv.isProcessRecord(), "Should reject " + invalid);
      }
    }
  }

  @Test
  void test_hyperlinkCustomPropertyExportImportsBackUnchanged() throws IOException {
    try (MockedStatic<TypeRegistry> ignored = mockDocsHyperlinkAndRegionString()) {
      for (Map<String, String> original :
          List.of(
              Map.of("url", "https://example.com/docs"),
              Map.of("url", "https://example.com/docs", "displayText", "Payments, EU; v2"))) {
        List<String> exported = new ArrayList<>();
        CsvUtil.addExtension(exported, Map.of("docs", original, "region", "eu-west-1"));
        TestCsv testCsv = processingCsv();
        // Written as the export writes it, so the cell's own quotes are escaped.
        String line = CSVFormat.DEFAULT.format("", exported.getFirst(), "");
        CSVRecord exportedRecord =
            testCsv.parse(createCsv(CSV_HEADERS, new ArrayList<>(List.of(line))), true).get(1);
        Map<String, Object> imported = testCsv.parseExtension(exportedRecord, 1);

        assertTrue(testCsv.isProcessRecord(), exported.getFirst());
        assertEquals(original, imported.get("docs"));
        assertEquals("eu-west-1", imported.get("region"));
      }
    }
  }

  @Test
  void test_parseRecursivePadsAndTrimsRows() {
    TestCsv testCsv = new TestCsv();
    String csv =
        HEADER_STRING
            + "value1,value2"
            + LINE_SEPARATOR
            + "value3,value4,value5,value6"
            + LINE_SEPARATOR;

    List<CSVRecord> records = testCsv.parse(csv, true);

    assertEquals(3, records.size());
    assertEquals(List.of("h1*", "h2", "h3"), records.get(0).toList());
    assertEquals(List.of("value1", "value2", ""), records.get(1).toList());
    assertEquals(List.of("value3", "value4", "value5"), records.get(2).toList());
  }

  @Test
  void test_importMalformedCsvAbortsWithParserFailure() throws IOException {
    TestCsv testCsv = new TestCsv();

    assertParserFailureAbort(testCsv.importCsv(MALFORMED_QUOTED_CSV, true));
  }

  @Test
  void test_recursiveImportOfMalformedCsvAbortsWithParserFailure() throws IOException {
    // Mirrors the recursive import path of DatabaseRepository and DatabaseSchemaRepository.
    TestCsv testCsv = new TestCsv();
    List<CSVRecord> records = testCsv.parse(MALFORMED_QUOTED_CSV, true);

    assertNull(records);
    assertParserFailureAbort(testCsv.importCsv(records, true));
  }

  private static void assertParserFailureAbort(CsvImportResult importResult) {
    assertEquals(ApiStatus.ABORTED, importResult.getStatus(), importResult.toString());
    assertTrue(
        importResult
            .getAbortReason()
            .startsWith(
                "#PARSER_FAILURE: Failed to parse the CSV file: line 2 has characters after the"
                    + " closing quote of a quoted value."),
        importResult.getAbortReason());
  }

  @Test
  void test_getNextRecordRejectsInvalidFieldCountsAndMissingRequiredFields() throws IOException {
    TestCsv wrongFieldCountCsv = new TestCsv();
    wrongFieldCountCsv.enableProcessing();

    CSVRecord wrongFieldCountRecord = wrongFieldCountCsv.parse("value1,value2").get(0);
    CSVRecord result =
        wrongFieldCountCsv.nextRecord(mock(CSVPrinter.class), List.of(wrongFieldCountRecord));

    assertNull(result);
    assertFalse(wrongFieldCountCsv.isProcessRecord());
    assertEquals(ApiStatus.FAILURE, wrongFieldCountCsv.status());

    TestCsv missingRequiredCsv = new TestCsv();
    missingRequiredCsv.enableProcessing();
    CSVRecord missingRequiredRecord = singleRecord(missingRequiredCsv, "", "value2", "value3");
    CSVRecord nextRecord =
        missingRequiredCsv.nextRecord(mock(CSVPrinter.class), List.of(missingRequiredRecord));

    assertNull(nextRecord);
    assertFalse(missingRequiredCsv.isProcessRecord());
    assertEquals(1, missingRequiredCsv.rowsFailed());
  }

  @Test
  void test_formattedDateTimeParsingSupportsExpectedFormats() {
    TestCsv testCsv = new TestCsv();
    testCsv.enableProcessing();
    CSVRecord csvRecord = singleRecord(testCsv, "", "", "");

    assertEquals(
        "2026-03-09",
        testCsv.parseFormattedDateTime(
            csvRecord, 0, "startDate", "2026-03-09", "date-cp", "yyyy-MM-dd"));
    assertEquals(
        "2026-03-09 10:15",
        testCsv.parseFormattedDateTime(
            csvRecord, 0, "startDateTime", "2026-03-09 10:15", "dateTime-cp", "yyyy-MM-dd HH:mm"));
    assertEquals(
        "10:15",
        testCsv.parseFormattedDateTime(csvRecord, 0, "startTime", "10:15", "time-cp", "HH:mm"));

    TestCsv invalidCsv = new TestCsv();
    invalidCsv.enableProcessing();
    String invalid =
        invalidCsv.parseFormattedDateTime(
            singleRecord(invalidCsv, "", "", ""),
            0,
            "startDate",
            "03/09/2026",
            "date-cp",
            "yyyy-MM-dd");

    assertNull(invalid);
    assertFalse(invalidCsv.isProcessRecord());
  }

  @Test
  void test_privateNumericAndIntervalParsersHandleValidAndInvalidValues() throws Exception {
    TestCsv validCsv = new TestCsv();
    validCsv.enableProcessing();
    CSVRecord csvRecord = singleRecord(validCsv, "", "", "");

    assertEquals(
        Long.valueOf(42),
        invokePrivate(validCsv, "parseLongField", csvRecord, 0, "count", "number", "42"));
    assertEquals(
        Map.of("start", 100L, "end", 200L),
        invokePrivate(validCsv, "parseTimeInterval", csvRecord, 0, "window", "100:200"));

    TestCsv invalidLongCsv = new TestCsv();
    invalidLongCsv.enableProcessing();
    Object invalidLong =
        invokePrivate(
            invalidLongCsv,
            "parseLongField",
            singleRecord(invalidLongCsv, "", "", ""),
            0,
            "count",
            "integer",
            "forty-two");
    assertNull(invalidLong);
    assertFalse(invalidLongCsv.isProcessRecord());

    TestCsv invalidIntervalCsv = new TestCsv();
    invalidIntervalCsv.enableProcessing();
    Object invalidInterval =
        invokePrivate(
            invalidIntervalCsv,
            "parseTimeInterval",
            singleRecord(invalidIntervalCsv, "", "", ""),
            0,
            "window",
            "100:bad");
    assertNull(invalidInterval);
    assertFalse(invalidIntervalCsv.isProcessRecord());
  }

  @Test
  void test_numberCustomPropertyAcceptsDecimalsAndIntegersThroughJsonSchema() throws IOException {
    Schema numberSchema = JsonUtils.getJsonSchema("{\"type\":\"number\"}");
    Schema integerSchema = JsonUtils.getJsonSchema("{\"type\":\"integer\"}");
    TypeRegistry registry = mock(TypeRegistry.class);
    Mockito.when(registry.getSchema(Entity.TABLE, "score")).thenReturn(numberSchema);
    Mockito.when(registry.getSchema(Entity.TABLE, "count")).thenReturn(integerSchema);

    try (MockedStatic<TypeRegistry> typeRegistry = Mockito.mockStatic(TypeRegistry.class)) {
      typeRegistry.when(TypeRegistry::instance).thenReturn(registry);
      typeRegistry
          .when(() -> TypeRegistry.getCustomPropertyType(Entity.TABLE, "score"))
          .thenReturn("number");
      typeRegistry
          .when(() -> TypeRegistry.getCustomPropertyConfig(Entity.TABLE, "score"))
          .thenReturn(null);
      typeRegistry
          .when(() -> TypeRegistry.getCustomPropertyType(Entity.TABLE, "count"))
          .thenReturn("integer");
      typeRegistry
          .when(() -> TypeRegistry.getCustomPropertyConfig(Entity.TABLE, "count"))
          .thenReturn(null);

      Map<String, Number> expectedByInput = new LinkedHashMap<>();
      expectedByInput.put("4.5", 4.5);
      expectedByInput.put("0.1", 0.1);
      expectedByInput.put("-3.14", -3.14);
      expectedByInput.put("1.5e2", 150.0);
      expectedByInput.put("42", 42);
      expectedByInput.put("0", 0);
      expectedByInput.put("3000000000", 3000000000L);
      expectedByInput.put("99999999999999999999", 1.0e20);

      for (Map.Entry<String, Number> entry : expectedByInput.entrySet()) {
        TestCsv testCsv = new TestCsv();
        testCsv.enableProcessing();
        Map<String, Object> extension =
            testCsv.parseExtension(singleRecord(testCsv, "", "score:" + entry.getKey(), ""), 1);
        assertTrue(testCsv.isProcessRecord(), "Should accept number value: " + entry.getKey());
        assertEquals(entry.getValue(), extension.get("score"));
      }

      // Exported decimal and integral number extensions round-trip back through CSV parsing.
      for (Number original : List.<Number>of(4.5, 42)) {
        List<String> exportedRecord = new ArrayList<>();
        CsvUtil.addExtension(exportedRecord, Map.of("score", original));
        TestCsv roundTripCsv = new TestCsv();
        roundTripCsv.enableProcessing();
        Map<String, Object> roundTripped =
            roundTripCsv.parseExtension(
                singleRecord(roundTripCsv, "", exportedRecord.getFirst(), ""), 1);
        assertTrue(roundTripCsv.isProcessRecord());
        assertEquals(original, roundTripped.get("score"));
      }

      // Reject non-JSON numeric strings (NaN, Infinity, Java suffixes, overflow, whitespace).
      for (String invalidValue :
          List.of(
              "abc", "NaN", "Infinity", "-Infinity", "1.5d", "1.5f", "0x1.0p0", "1e400", " 4.5 ")) {
        TestCsv invalidCsv = new TestCsv();
        invalidCsv.enableProcessing();
        invalidCsv.parseExtension(singleRecord(invalidCsv, "", "score:" + invalidValue, ""), 1);
        assertFalse(invalidCsv.isProcessRecord(), "Should reject invalid number: " + invalidValue);
      }

      // Integer custom properties still reject decimals while accepting whole numbers.
      TestCsv decimalForIntegerCsv = new TestCsv();
      decimalForIntegerCsv.enableProcessing();
      decimalForIntegerCsv.parseExtension(
          singleRecord(decimalForIntegerCsv, "", "count:4.5", ""), 1);
      assertFalse(decimalForIntegerCsv.isProcessRecord());

      TestCsv validIntegerCsv = new TestCsv();
      validIntegerCsv.enableProcessing();
      Map<String, Object> intExtension =
          validIntegerCsv.parseExtension(singleRecord(validIntegerCsv, "", "count:42", ""), 1);
      assertTrue(validIntegerCsv.isProcessRecord());
      assertEquals(42L, intExtension.get("count"));
    }
  }

  @Test
  void test_privateEnumAndTableParsersValidateConfigs() throws Exception {
    TestCsv enumCsv = new TestCsv();
    enumCsv.enableProcessing();
    CSVRecord csvRecord = singleRecord(enumCsv, "", "", "");
    String enumConfig = "{\"multiSelect\":true,\"values\":[\"A\",\"B\",\"C\"]}";

    assertEquals(
        List.of("A", "B"),
        invokePrivate(
            enumCsv, "parseEnumType", csvRecord, 0, "priority", "enum", "A|B", enumConfig));

    TestCsv invalidEnumCsv = new TestCsv();
    invalidEnumCsv.enableProcessing();
    Object invalidEnum =
        invokePrivate(
            invalidEnumCsv,
            "parseEnumType",
            singleRecord(invalidEnumCsv, "", "", ""),
            0,
            "priority",
            "enum",
            "Z",
            enumConfig);
    assertEquals(List.of("Z"), invalidEnum);
    assertFalse(invalidEnumCsv.isProcessRecord());

    TestCsv tableCsv = new TestCsv();
    tableCsv.enableProcessing();
    String tableConfig = "{\"columns\":[\"name\",\"value\"]}";
    @SuppressWarnings("unchecked")
    Map<String, Object> tableValue =
        invokePrivate(
            tableCsv,
            "parseTableType",
            csvRecord,
            0,
            "matrix",
            "alpha,beta|gamma,delta",
            tableConfig);
    assertEquals(Set.of("name", "value"), tableValue.get("columns"));
    @SuppressWarnings("unchecked")
    List<Map<String, String>> rows = (List<Map<String, String>>) tableValue.get("rows");
    assertEquals(Map.of("name", "alpha", "value", "beta"), rows.get(0));
    assertEquals(Map.of("name", "gamma", "value", "delta"), rows.get(1));

    TestCsv invalidTableCsv = new TestCsv();
    invalidTableCsv.enableProcessing();
    Object invalidTable =
        invokePrivate(
            invalidTableCsv,
            "parseTableType",
            singleRecord(invalidTableCsv, "", "", ""),
            0,
            "matrix",
            "alpha,beta,gamma",
            tableConfig);
    assertNull(invalidTable);
    assertFalse(invalidTableCsv.isProcessRecord());
  }

  @Test
  void test_miscImportHelpersReturnStableContractValues() {
    AssetCertification certification = new TestCsv().getCertificationLabels("Tier.Tier1");
    assertNotNull(certification);
    assertEquals("Tier.Tier1", certification.getTagLabel().getTagFQN());
    assertEquals(TagLabel.TagSource.CLASSIFICATION, certification.getTagLabel().getSource());
    assertNull(new TestCsv().getCertificationLabels(null));

    List<CsvHeader> headers =
        new ArrayList<>(
            List.of(
                new CsvHeader().withName("required").withRequired(true),
                new CsvHeader().withName("optional").withRequired(false)));
    EntityCsv.resetRequiredColumns(headers, List.of("required"));
    assertNotEquals(Boolean.TRUE, headers.get(0).getRequired());

    assertTrue(EntityCsv.invalidBoolean(1, "maybe").contains("maybe"));
    assertTrue(new TestCsv().failed("boom", CsvErrorType.PARSER_FAILURE).contains("boom"));
  }

  @Test
  void test_exportCsvWritesRecordsAndReportsBatchProgress() throws IOException {
    TestCsv testCsv = new TestCsv();
    Table singleEntity = tableEntity("orders", "service.db.schema.orders", "Orders table");

    assertEquals(
        HEADER_STRING + "orders,service.db.schema.orders,Orders table" + LINE_SEPARATOR,
        testCsv.exportCsv(singleEntity));

    List<EntityInterface<?>> entities = new ArrayList<>();
    for (int i = 0; i < EntityCsv.DEFAULT_BATCH_SIZE + 1; i++) {
      entities.add(tableEntity("table" + i, "service.db.schema.table" + i, "description-" + i));
    }

    List<Integer> exportedCounts = new ArrayList<>();
    List<Integer> totalCounts = new ArrayList<>();
    List<String> messages = new ArrayList<>();

    String csv =
        testCsv.exportCsv(
            entities,
            (exported, total, message) -> {
              exportedCounts.add(exported);
              totalCounts.add(total);
              messages.add(message);
            });

    assertEquals(
        List.of(EntityCsv.DEFAULT_BATCH_SIZE, EntityCsv.DEFAULT_BATCH_SIZE + 1), exportedCounts);
    assertEquals(
        List.of(EntityCsv.DEFAULT_BATCH_SIZE + 1, EntityCsv.DEFAULT_BATCH_SIZE + 1), totalCounts);
    assertTrue(messages.get(0).contains("batch 1"));
    assertTrue(messages.get(1).contains("batch 2"));
    assertTrue(csv.contains("table0,service.db.schema.table0,description-0"));
    assertTrue(csv.contains("table100,service.db.schema.table100,description-100"));

    String csvWithoutCallback = testCsv.exportCsv(entities.subList(0, 1));
    assertEquals(
        HEADER_STRING + "table0,service.db.schema.table0,description-0" + LINE_SEPARATOR,
        csvWithoutCallback);
  }

  @Test
  void test_getCsvDocumentationLoadsKnownResourcesAndHandlesMissingEntityType() {
    CsvDocumentation tableDocumentation = EntityCsv.getCsvDocumentation(Entity.TABLE, false);
    assertNotNull(tableDocumentation);
    assertTrue(tableDocumentation.getSummary().contains("Table CSV file"));
    assertEquals("column.name", tableDocumentation.getHeaders().get(0).getName());

    CsvDocumentation recursiveDocumentation = EntityCsv.getCsvDocumentation(Entity.TABLE, true);
    assertNotNull(recursiveDocumentation);
    assertTrue(recursiveDocumentation.getSummary().contains("Entity CSV file"));

    org.openmetadata.service.exception.EntityNotFoundException exception =
        assertThrows(
            org.openmetadata.service.exception.EntityNotFoundException.class,
            () -> EntityCsv.getCsvDocumentation("missing-entity-type", false));
    assertEquals(Response.Status.NOT_FOUND.getStatusCode(), exception.getResponse().getStatus());
    assertTrue(exception.getMessage().contains("missing-entity-type"));
  }

  @Test
  void test_getCsvDocumentationServesGlossaryDocumentationForGlossaryTerms() {
    CsvDocumentation glossaryDocumentation = EntityCsv.getCsvDocumentation(Entity.GLOSSARY, false);
    CsvDocumentation termDocumentation = EntityCsv.getCsvDocumentation(Entity.GLOSSARY_TERM, false);

    assertFalse(termDocumentation.getHeaders().isEmpty());
    assertEquals(glossaryDocumentation, termDocumentation);
  }

  @Test
  void test_getCsvDocumentationWrapsIoFailures() throws IOException {
    String path = ".*json/data/table/tableCsvDocumentation.json$";
    String resource = EntityUtil.getJsonDataResources(path).getFirst();
    try (MockedStatic<CommonUtil> commonUtil =
        Mockito.mockStatic(CommonUtil.class, Mockito.CALLS_REAL_METHODS)) {
      commonUtil
          .when(
              () ->
                  CommonUtil.getResourceAsStream(EntityRepository.class.getClassLoader(), resource))
          .thenThrow(new IOException("broken docs"));

      IllegalStateException exception =
          assertThrows(
              IllegalStateException.class,
              () -> EntityCsv.getCsvDocumentation(Entity.TABLE, false));

      assertTrue(exception.getMessage().contains("table"));
    }
  }

  @Test
  void test_getCsvDocumentationWrapsMalformedJsonDocumentation() throws IOException {
    String path = ".*json/data/table/tableCsvDocumentation.json$";
    String resource = EntityUtil.getJsonDataResources(path).getFirst();
    try (MockedStatic<CommonUtil> commonUtil =
        Mockito.mockStatic(CommonUtil.class, Mockito.CALLS_REAL_METHODS)) {
      commonUtil
          .when(
              () ->
                  CommonUtil.getResourceAsStream(EntityRepository.class.getClassLoader(), resource))
          .thenReturn("{not-json");

      IllegalStateException exception =
          assertThrows(
              IllegalStateException.class,
              () -> EntityCsv.getCsvDocumentation(Entity.TABLE, false));

      assertTrue(exception.getMessage().contains("table"));
      assertInstanceOf(JsonParsingException.class, exception.getCause());
    }
  }

  @Test
  void test_extensionValidationParsesEntityReferenceCustomProperties() throws IOException {
    TestCsv testCsv = new TestCsv();
    testCsv.enableProcessing();
    testCsv.addEntity(Entity.USER, "alice", user("alice"));
    testCsv.addEntity(Entity.USER, "bob", user("bob"));
    testCsv.addEntity(Entity.TEAM, "engineering", team("engineering"));

    Schema schema = mock(Schema.class);
    Mockito.when(schema.validate(Mockito.any())).thenReturn(List.of());

    TypeRegistry registry = mock(TypeRegistry.class);
    Mockito.when(registry.getSchema(Entity.TABLE, "owner")).thenReturn(schema);
    Mockito.when(registry.getSchema(Entity.TABLE, "reviewers")).thenReturn(schema);

    try (MockedStatic<TypeRegistry> typeRegistry = Mockito.mockStatic(TypeRegistry.class)) {
      typeRegistry.when(TypeRegistry::instance).thenReturn(registry);
      typeRegistry
          .when(() -> TypeRegistry.getCustomPropertyType(Entity.TABLE, "owner"))
          .thenReturn("entityReference");
      typeRegistry
          .when(() -> TypeRegistry.getCustomPropertyType(Entity.TABLE, "reviewers"))
          .thenReturn("entityReferenceList");

      Map<String, Object> extension =
          testCsv.parseExtension(
              singleRecord(testCsv, "", "owner:user:alice;reviewers:user:bob|team:engineering", ""),
              1);

      EntityReference owner = assertInstanceOf(EntityReference.class, extension.get("owner"));
      assertEquals("alice", owner.getName());
      @SuppressWarnings("unchecked")
      List<EntityReference> reviewers = (List<EntityReference>) extension.get("reviewers");
      assertEquals(
          List.of("bob", "engineering"), reviewers.stream().map(EntityReference::getName).toList());
      assertTrue(testCsv.isProcessRecord());
    }
  }

  @Test
  void test_extensionEntityReferenceStoresOnlyTheTargetIdentity() throws IOException {
    TestCsv testCsv = new TestCsv();
    testCsv.enableProcessing();
    User target = user("alice").withDisplayName("Alice Smith").withDescription("Payroll owner");
    testCsv.addEntity(Entity.USER, "alice", target);

    Schema schema = mock(Schema.class);
    Mockito.when(schema.validate(Mockito.any())).thenReturn(List.of());
    TypeRegistry registry = mock(TypeRegistry.class);
    Mockito.when(registry.getSchema(Entity.TABLE, "steward")).thenReturn(schema);

    try (MockedStatic<TypeRegistry> typeRegistry = Mockito.mockStatic(TypeRegistry.class)) {
      typeRegistry.when(TypeRegistry::instance).thenReturn(registry);
      typeRegistry
          .when(() -> TypeRegistry.getCustomPropertyType(Entity.TABLE, "steward"))
          .thenReturn("entityReference");

      Map<String, Object> extension =
          testCsv.parseExtension(singleRecord(testCsv, "", "steward:user:alice", ""), 1);

      EntityReference stored = assertInstanceOf(EntityReference.class, extension.get("steward"));
      assertEquals(target.getId(), stored.getId());
      assertEquals("alice", stored.getFullyQualifiedName());
      assertNull(stored.getDescription());
      assertNull(stored.getDisplayName());
    }
  }

  @Test
  void test_updateColumnsFromCsvRecursiveCreatesMissingParentHierarchyInDryRun() throws Exception {
    TestCsv testCsv = new TestCsv();
    testCsv.enableProcessing();
    testCsv.setDryRun(true);
    Table table =
        new Table()
            .withFullyQualifiedName("service.db.schema.orders")
            .withColumns(new ArrayList<>());

    testCsv.updateColumns(
        table,
        columnRecord(
            testCsv,
            "address.location.street",
            "Street",
            "Street column",
            "service.db.schema.orders.address.location.street",
            "VARCHAR(64)",
            "VARCHAR",
            "",
            "64"));

    assertEquals(1, table.getColumns().size());
    Column address = table.getColumns().get(0);
    assertEquals("address", address.getName());
    assertNotNull(address.getChildren());
    assertEquals(1, address.getChildren().size());
    Column location = address.getChildren().get(0);
    assertEquals("location", location.getName());
    assertNotNull(location.getChildren());
    assertEquals(1, location.getChildren().size());
    Column street = location.getChildren().get(0);
    assertEquals("street", street.getName());
    assertEquals("Street", street.getDisplayName());
    assertEquals("Street column", street.getDescription());
    assertEquals("VARCHAR(64)", street.getDataTypeDisplay());
    assertEquals(
        "service.db.schema.orders.address.location.street", street.getFullyQualifiedName());
    assertEquals(64, street.getDataLength());
    assertEquals(1, street.getOrdinalPosition());
  }

  @Test
  void test_updateColumnsFromCsvRecursiveKeepsStoredPositionOfEditedColumn() throws Exception {
    TestCsv testCsv = new TestCsv();
    testCsv.enableProcessing();
    Table table =
        new Table()
            .withFullyQualifiedName(ORDERS_FQN)
            .withColumns(
                new ArrayList<>(
                    List.of(
                        storedColumn("id", 1),
                        storedColumn("status", 2),
                        storedColumn("total", 3))));

    // The planner passes on only edited rows, so the edited column is the file's first row
    testCsv.updateColumns(
        table,
        columnRecord(
            testCsv, "total", "Total", "Order total", ORDERS_FQN + ".total", "int", "INT", "", ""));

    Column total = table.getColumns().get(2);
    assertEquals("Order total", total.getDescription());
    assertEquals(3, total.getOrdinalPosition());
    assertEquals(
        List.of(1, 2, 3), table.getColumns().stream().map(Column::getOrdinalPosition).toList());
  }

  @Test
  void test_updateColumnsFromCsvRecursivePutsNewColumnAfterTableColumns() throws Exception {
    TestCsv testCsv = new TestCsv();
    testCsv.enableProcessing();
    Table table =
        new Table()
            .withFullyQualifiedName(ORDERS_FQN)
            .withColumns(new ArrayList<>(List.of(storedColumn("id", 1), storedColumn("total", 5))));

    testCsv.updateColumns(
        table,
        columnRecord(
            testCsv, "email", "", "", ORDERS_FQN + ".email", "varchar", "VARCHAR", "", "64"));

    Column email = table.getColumns().get(2);
    assertEquals("email", email.getName());
    assertEquals(6, email.getOrdinalPosition());
  }

  @Test
  void test_updateColumnsFromCsvRecursivePutsNewNestedColumnAfterParentChildren() throws Exception {
    TestCsv testCsv = new TestCsv();
    testCsv.enableProcessing();
    Column address =
        storedColumn("address", 2)
            .withDataType(ColumnDataType.STRUCT)
            .withChildren(
                new ArrayList<>(
                    List.of(
                        storedColumn("address.street", 1).withName("street"),
                        storedColumn("address.city", 2).withName("city"))));
    Table table =
        new Table()
            .withFullyQualifiedName(ORDERS_FQN)
            .withColumns(new ArrayList<>(List.of(storedColumn("id", 1), address)));

    testCsv.updateColumns(
        table,
        columnRecord(
            testCsv, "address.zip", "", "", ORDERS_FQN + ".address.zip", "int", "INT", "", ""));

    Column zip = address.getChildren().get(2);
    assertEquals("zip", zip.getName());
    assertEquals(3, zip.getOrdinalPosition());
    assertEquals(2, address.getOrdinalPosition());
  }

  @Test
  void test_createMissingParentHierarchyForDryRunInitializesTopLevelColumnList() throws Exception {
    TestCsv testCsv = new TestCsv();
    Table table = new Table().withFullyQualifiedName("service.db.schema.orders").withColumns(null);
    Method method =
        EntityCsv.class.getDeclaredMethod(
            "createMissingParentHierarchyForDryRun", Table.class, String.class);
    method.setAccessible(true);

    Column created = (Column) method.invoke(testCsv, table, "address");

    assertNotNull(table.getColumns());
    assertEquals(1, table.getColumns().size());
    assertSame(created, table.getColumns().get(0));
    assertEquals("address", created.getName());
  }

  @Test
  void test_createMissingParentHierarchyForDryRunReusesExistingParentsAndInitializesChildLists()
      throws Exception {
    TestCsv testCsv = new TestCsv();
    Column address =
        new Column()
            .withName("address")
            .withFullyQualifiedName("service.db.schema.orders.address")
            .withChildren(null);
    Table table =
        new Table()
            .withFullyQualifiedName("service.db.schema.orders")
            .withColumns(new ArrayList<>(List.of(address)));
    Method method =
        EntityCsv.class.getDeclaredMethod(
            "createMissingParentHierarchyForDryRun", Table.class, String.class);
    method.setAccessible(true);

    Column created = (Column) method.invoke(testCsv, table, "address.location");
    Column reused = (Column) method.invoke(testCsv, table, "address.location");

    assertEquals("address", address.getName());
    assertNotNull(address.getChildren());
    assertSame(created, reused);
    assertSame(created, address.getChildren().get(0));
  }

  @Test
  void test_updateColumnsFromCsvRecursiveRejectsMissingParentOutsideDryRun() throws Exception {
    TestCsv testCsv = new TestCsv();
    testCsv.enableProcessing();
    testCsv.setDryRun(false);
    Table table =
        new Table()
            .withFullyQualifiedName("service.db.schema.orders")
            .withColumns(new ArrayList<>());

    testCsv.updateColumns(
        table,
        columnRecord(
            testCsv,
            "address.street",
            "Street",
            "",
            "service.db.schema.orders.address.street",
            "VARCHAR(32)",
            "VARCHAR",
            "",
            "32"));

    assertTrue(table.getColumns().isEmpty());
    assertFalse(testCsv.isProcessRecord());
    assertEquals(ApiStatus.FAILURE, testCsv.status());
    assertEquals(1, testCsv.rowsFailed());
  }

  @Test
  void test_updateColumnsFromCsvRecursiveValidatesDataTypeRequirements() throws Exception {
    Table invalidTypeTable =
        new Table()
            .withFullyQualifiedName("service.db.schema.orders")
            .withColumns(new ArrayList<>());
    TestCsv missingTypeCsv = new TestCsv();
    missingTypeCsv.enableProcessing();
    missingTypeCsv.setDryRun(true);
    IllegalArgumentException missingType =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                missingTypeCsv.updateColumns(
                    invalidTypeTable,
                    columnRecord(
                        missingTypeCsv,
                        "customer_id",
                        "",
                        "",
                        "service.db.schema.orders.customer_id",
                        "",
                        "",
                        "",
                        "")));
    assertTrue(missingType.getMessage().contains("Column dataType is mandatory"));

    TestCsv invalidDataTypeCsv = new TestCsv();
    invalidDataTypeCsv.enableProcessing();
    invalidDataTypeCsv.setDryRun(true);
    IllegalArgumentException invalidDataType =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                invalidDataTypeCsv.updateColumns(
                    new Table()
                        .withFullyQualifiedName("service.db.schema.orders")
                        .withColumns(new ArrayList<>()),
                    columnRecord(
                        invalidDataTypeCsv,
                        "customer_id",
                        "",
                        "",
                        "service.db.schema.orders.customer_id",
                        "",
                        "NOT_A_TYPE",
                        "",
                        "")));
    assertTrue(invalidDataType.getMessage().contains("Invalid dataType"));

    TestCsv missingArrayTypeCsv = new TestCsv();
    missingArrayTypeCsv.enableProcessing();
    missingArrayTypeCsv.setDryRun(true);
    IllegalArgumentException missingArrayType =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                missingArrayTypeCsv.updateColumns(
                    new Table()
                        .withFullyQualifiedName("service.db.schema.orders")
                        .withColumns(new ArrayList<>()),
                    columnRecord(
                        missingArrayTypeCsv,
                        "customer_ids",
                        "",
                        "",
                        "service.db.schema.orders.customer_ids",
                        "",
                        "ARRAY",
                        "",
                        "")));
    assertTrue(missingArrayType.getMessage().contains("Array data type is mandatory"));

    TestCsv invalidLengthCsv = new TestCsv();
    invalidLengthCsv.enableProcessing();
    invalidLengthCsv.setDryRun(true);
    IllegalArgumentException invalidLength =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                invalidLengthCsv.updateColumns(
                    new Table()
                        .withFullyQualifiedName("service.db.schema.orders")
                        .withColumns(new ArrayList<>()),
                    columnRecord(
                        invalidLengthCsv,
                        "customer_name",
                        "",
                        "",
                        "service.db.schema.orders.customer_name",
                        "",
                        "VARCHAR",
                        "",
                        "bad")));
    assertTrue(invalidLength.getMessage().contains("Invalid data length"));

    TestCsv tolerantLengthCsv = new TestCsv();
    tolerantLengthCsv.enableProcessing();
    tolerantLengthCsv.setDryRun(true);
    Table table =
        new Table()
            .withFullyQualifiedName("service.db.schema.orders")
            .withColumns(new ArrayList<>());

    tolerantLengthCsv.updateColumns(
        table,
        columnRecord(
            tolerantLengthCsv,
            "total",
            "",
            "",
            "service.db.schema.orders.total",
            "",
            "INT",
            "",
            "not-a-number"));

    assertEquals(1, table.getColumns().size());
    assertNull(table.getColumns().get(0).getDataLength());
  }

  @Test
  void test_createEntityAndFlushPendingEntityOperationsBatchesCreatesAndUpdates() throws Exception {
    TestCsv testCsv = new TestCsv();
    testCsv.enableProcessing();
    testCsv.setDryRun(false);

    CSVRecord createRecord = singleRecord(testCsv, "service.db.schema.created_table", "", "");
    CSVRecord updateRecord = singleRecord(testCsv, "service.db.schema.updated_table", "", "");

    Table createdEntity =
        new Table()
            .withName("created_table")
            .withFullyQualifiedName("service.db.schema.created_table");
    Table originalEntity =
        new Table()
            .withId(UUID.randomUUID())
            .withName("updated_table")
            .withFullyQualifiedName("service.db.schema.updated_table");
    Table updatedEntity =
        new Table()
            .withName("updated_table")
            .withFullyQualifiedName("service.db.schema.updated_table");

    @SuppressWarnings("unchecked")
    EntityRepository<EntityInterface<?>> repository = mock(EntityRepository.class);
    RuleEngine ruleEngine = mock(RuleEngine.class);

    ChangeEvent createdChangeEvent =
        new ChangeEvent()
            .withEntityType(Entity.TABLE)
            .withEntity(createdEntity)
            .withEventType(EventType.ENTITY_CREATED);
    ChangeEvent updatedChangeEvent =
        new ChangeEvent()
            .withEntityType(Entity.TABLE)
            .withEntity(updatedEntity)
            .withEventType(EventType.ENTITY_UPDATED);

    try (MockedStatic<Entity> entity = Mockito.mockStatic(Entity.class);
        MockedStatic<RuleEngine> ruleEngineStatic = Mockito.mockStatic(RuleEngine.class);
        MockedStatic<ValidatorUtil> validatorUtil = Mockito.mockStatic(ValidatorUtil.class);
        MockedStatic<ChangeEvents> formatterUtil = Mockito.mockStatic(ChangeEvents.class)) {
      entity.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(repository);
      ruleEngineStatic.when(RuleEngine::getInstance).thenReturn(ruleEngine);
      validatorUtil.when(() -> ValidatorUtil.validate(createdEntity)).thenReturn(null);
      validatorUtil.when(() -> ValidatorUtil.validate(updatedEntity)).thenReturn(null);
      formatterUtil
          .when(
              () ->
                  ChangeEvents.createChangeEventForEntity(
                      "admin", EventType.ENTITY_CREATED, createdEntity))
          .thenReturn(createdChangeEvent);
      formatterUtil
          .when(
              () ->
                  ChangeEvents.createChangeEventForEntity(
                      "admin", EventType.ENTITY_UPDATED, updatedEntity))
          .thenReturn(updatedChangeEvent);

      Mockito.when(repository.findMatchForImport(createdEntity)).thenReturn(null);
      Mockito.<EntityInterface<?>>when(repository.findMatchForImport(updatedEntity))
          .thenReturn(originalEntity);
      // The batch writes name the bot importing for the user, never the importer itself.
      ImpersonationContext.setImpersonatedBy(IMPORTING_BOT);
      Mockito.when(repository.createManyEntitiesForImport(List.of(createdEntity), IMPORTING_BOT))
          .thenReturn(List.of(createdEntity));
      Mockito.when(
              repository.updateManyEntitiesForImport(
                  List.of(originalEntity), List.of(updatedEntity), "admin", IMPORTING_BOT))
          .thenReturn(List.of(updatedEntity));

      testCsv.queueEntity(createRecord, createdEntity);
      testCsv.queueEntity(updateRecord, updatedEntity);
      testCsv.flushPendingEntityOperations();

      assertEquals(2, testCsv.importResult.getNumberOfRowsPassed());
      assertEquals(List.of(createdEntity, updatedEntity), testCsv.pendingSearchIndexUpdates);
      assertEquals(2, testCsv.pendingChangeEvents.size());
      assertTrue(testCsv.pendingEntityOperations.isEmpty());
      assertTrue(testCsv.pendingEntityFQNs.isEmpty());
    } finally {
      ImpersonationContext.clear();
    }
  }

  @Test
  void test_flushPendingEntityOperationsFallsBackToIndividualWritesOnBatchFailure()
      throws Exception {
    TestCsv testCsv = new TestCsv();
    testCsv.enableProcessing();
    testCsv.setDryRun(false);

    CSVRecord successRecord = singleRecord(testCsv, "service.db.schema.success_table", "", "");
    CSVRecord failedRecord = singleRecord(testCsv, "service.db.schema.failed_table", "", "");

    Table successfulEntity =
        new Table()
            .withName("success_table")
            .withFullyQualifiedName("service.db.schema.success_table");
    Table failingEntity =
        new Table()
            .withName("failed_table")
            .withFullyQualifiedName("service.db.schema.failed_table");

    @SuppressWarnings("unchecked")
    EntityRepository<EntityInterface<?>> repository = mock(EntityRepository.class);
    RuleEngine ruleEngine = mock(RuleEngine.class);

    try (MockedStatic<Entity> entity = Mockito.mockStatic(Entity.class);
        MockedStatic<RuleEngine> ruleEngineStatic = Mockito.mockStatic(RuleEngine.class);
        MockedStatic<ValidatorUtil> validatorUtil = Mockito.mockStatic(ValidatorUtil.class)) {
      entity.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(repository);
      ruleEngineStatic.when(RuleEngine::getInstance).thenReturn(ruleEngine);
      validatorUtil.when(() -> ValidatorUtil.validate(successfulEntity)).thenReturn(null);
      validatorUtil.when(() -> ValidatorUtil.validate(failingEntity)).thenReturn(null);

      Mockito.when(repository.findMatchForImport(successfulEntity)).thenReturn(null);
      Mockito.when(repository.findMatchForImport(failingEntity)).thenReturn(null);
      Mockito.when(
              repository.createManyEntitiesForImport(
                  List.of(successfulEntity, failingEntity), null))
          .thenThrow(new IllegalStateException("batch insert failed"));
      Mockito.when(repository.createOrUpdate(null, successfulEntity, "admin"))
          .thenReturn(
              new PutResponse<>(
                  Response.Status.CREATED, successfulEntity, EventType.ENTITY_CREATED));
      Mockito.when(repository.createOrUpdate(null, failingEntity, "admin"))
          .thenThrow(new IllegalStateException("individual insert failed"));

      testCsv.queueEntity(successRecord, successfulEntity);
      testCsv.queueEntity(failedRecord, failingEntity);
      testCsv.flushPendingEntityOperations();

      assertEquals(1, testCsv.importResult.getNumberOfRowsPassed());
      assertEquals(1, testCsv.importResult.getNumberOfRowsFailed());
      assertEquals("individual insert failed", testCsv.pendingCsvResults.get(failedRecord));
      assertEquals(List.of(successfulEntity), testCsv.pendingSearchIndexUpdates);
      assertTrue(testCsv.pendingEntityOperations.isEmpty());
    }
  }

  @Test
  void test_createEntityDryRunTracksCreateAndUpdateStatuses() throws Exception {
    TestCsv testCsv = new TestCsv();
    testCsv.enableProcessing();
    testCsv.setDryRun(true);

    Table createdEntity =
        tableEntity("created_table", "service.db.schema.created_table", "Created");
    Table originalEntity =
        tableEntity("updated_table", "service.db.schema.updated_table", "Original");
    originalEntity.setId(UUID.randomUUID());
    Table updatedEntity =
        tableEntity("updated_table", "service.db.schema.updated_table", "Updated");
    CSVRecord createRecord = singleRecord(testCsv, createdEntity.getFullyQualifiedName(), "", "");
    CSVRecord updateRecord = singleRecord(testCsv, updatedEntity.getFullyQualifiedName(), "", "");

    @SuppressWarnings("unchecked")
    EntityRepository<EntityInterface<?>> repository = mock(EntityRepository.class);
    RuleEngine ruleEngine = mock(RuleEngine.class);

    try (MockedStatic<Entity> entity = Mockito.mockStatic(Entity.class);
        MockedStatic<RuleEngine> ruleEngineStatic = Mockito.mockStatic(RuleEngine.class);
        MockedStatic<ValidatorUtil> validatorUtil = Mockito.mockStatic(ValidatorUtil.class)) {
      entity.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(repository);
      ruleEngineStatic.when(RuleEngine::getInstance).thenReturn(ruleEngine);
      validatorUtil.when(() -> ValidatorUtil.validate(createdEntity)).thenReturn(null);
      validatorUtil.when(() -> ValidatorUtil.validate(updatedEntity)).thenReturn(null);
      Mockito.when(repository.findMatchForImport(createdEntity)).thenReturn(null);
      Mockito.<EntityInterface<?>>when(repository.findMatchForImport(updatedEntity))
          .thenReturn(originalEntity);

      testCsv.queueEntity(createRecord, createdEntity);
      testCsv.queueEntity(updateRecord, updatedEntity);

      assertEquals(2, testCsv.importResult.getNumberOfRowsPassed());
      assertTrue(testCsv.pendingEntityOperations.isEmpty());
      assertEquals(ENTITY_CREATED, testCsv.pendingCsvResults.get(createRecord));
      assertEquals(ENTITY_UPDATED, testCsv.pendingCsvResults.get(updateRecord));
      assertEquals(
          createdEntity, testCsv.dryRunCreatedEntities.get(createdEntity.getFullyQualifiedName()));
      assertEquals(
          updatedEntity, testCsv.dryRunCreatedEntities.get(updatedEntity.getFullyQualifiedName()));
      Mockito.verify(ruleEngine).evaluate(createdEntity);
      Mockito.verify(ruleEngine).evaluateUpdate(originalEntity, updatedEntity);
    }
  }

  @Test
  void test_createEntityFlushesPendingOperationsWhenPrepareInternalNeedsDependencies()
      throws Exception {
    TestCsv testCsv = new TestCsv();
    testCsv.enableProcessing();
    testCsv.setDryRun(false);

    Table firstEntity = tableEntity("first_table", "service.db.schema.first_table", "First");
    Table dependentEntity =
        tableEntity("dependent_table", "service.db.schema.dependent_table", "Dependent");
    CSVRecord firstRecord = singleRecord(testCsv, firstEntity.getFullyQualifiedName(), "", "");
    CSVRecord dependentRecord =
        singleRecord(testCsv, dependentEntity.getFullyQualifiedName(), "", "");

    @SuppressWarnings("unchecked")
    EntityRepository<EntityInterface<?>> repository = mock(EntityRepository.class);
    RuleEngine ruleEngine = mock(RuleEngine.class);
    ChangeEvent createdChangeEvent =
        new ChangeEvent()
            .withEntityType(Entity.TABLE)
            .withEntity(firstEntity)
            .withEventType(EventType.ENTITY_CREATED);

    try (MockedStatic<Entity> entity = Mockito.mockStatic(Entity.class);
        MockedStatic<RuleEngine> ruleEngineStatic = Mockito.mockStatic(RuleEngine.class);
        MockedStatic<ValidatorUtil> validatorUtil = Mockito.mockStatic(ValidatorUtil.class);
        MockedStatic<ChangeEvents> formatterUtil = Mockito.mockStatic(ChangeEvents.class)) {
      entity.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(repository);
      ruleEngineStatic.when(RuleEngine::getInstance).thenReturn(ruleEngine);
      validatorUtil.when(() -> ValidatorUtil.validate(firstEntity)).thenReturn(null);
      validatorUtil.when(() -> ValidatorUtil.validate(dependentEntity)).thenReturn(null);
      formatterUtil
          .when(
              () ->
                  ChangeEvents.createChangeEventForEntity(
                      "admin", EventType.ENTITY_CREATED, firstEntity))
          .thenReturn(createdChangeEvent);
      Mockito.when(repository.findMatchForImport(firstEntity)).thenReturn(null);
      Mockito.when(repository.findMatchForImport(dependentEntity)).thenReturn(null);
      Mockito.when(repository.createManyEntitiesForImport(Mockito.anyList(), Mockito.isNull()))
          .thenReturn(List.of(firstEntity));
      Mockito.doNothing().when(repository).prepareInternal(firstEntity, false);
      Mockito.doThrow(
              org.openmetadata.service.exception.EntityNotFoundException.byName(
                  dependentEntity.getFullyQualifiedName()))
          .doNothing()
          .when(repository)
          .prepareInternal(dependentEntity, false);

      testCsv.queueEntity(firstRecord, firstEntity);
      testCsv.queueEntity(dependentRecord, dependentEntity);

      Mockito.verify(repository, Mockito.times(2)).prepareInternal(dependentEntity, false);
      assertEquals(1, testCsv.importResult.getNumberOfRowsPassed());
      assertEquals(1, testCsv.pendingEntityOperations.size());
      assertEquals(dependentEntity, testCsv.pendingEntityOperations.get(0).entity);
      assertEquals(List.of(firstEntity), testCsv.pendingSearchIndexUpdates);
      assertEquals(1, testCsv.pendingChangeEvents.size());
      assertFalse(testCsv.pendingEntityFQNs.contains(firstEntity.getFullyQualifiedName()));
      assertTrue(testCsv.pendingEntityFQNs.contains(dependentEntity.getFullyQualifiedName()));
    }
  }

  @Test
  void test_createEntityValidationAndUnexpectedFailuresRecordImportErrors() throws Exception {
    TestCsv validationCsv = new TestCsv();
    validationCsv.enableProcessing();
    validationCsv.setDryRun(true);
    Table invalidEntity =
        tableEntity("invalid_table", "service.db.schema.invalid_table", "Invalid");
    CSVRecord validationRecord =
        singleRecord(validationCsv, invalidEntity.getFullyQualifiedName(), "", "");

    @SuppressWarnings("unchecked")
    EntityRepository<EntityInterface<?>> validationRepository = mock(EntityRepository.class);

    try (MockedStatic<Entity> entity = Mockito.mockStatic(Entity.class);
        MockedStatic<ValidatorUtil> validatorUtil = Mockito.mockStatic(ValidatorUtil.class)) {
      entity.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(validationRepository);
      validatorUtil.when(() -> ValidatorUtil.validate(invalidEntity)).thenReturn("[name missing]");

      validationCsv.queueEntity(validationRecord, invalidEntity);

      assertEquals(1, validationCsv.importResult.getNumberOfRowsFailed());
      assertFalse(validationCsv.isProcessRecord());
      assertTrue(validationCsv.pendingEntityOperations.isEmpty());
      Mockito.verify(validationRepository, Mockito.never()).findMatchForImport(invalidEntity);
    }

    TestCsv failingCsv = new TestCsv();
    failingCsv.enableProcessing();
    failingCsv.setDryRun(false);
    Table failingEntity =
        tableEntity("failing_table", "service.db.schema.failing_table", "Failing");
    CSVRecord failingRecord =
        singleRecord(failingCsv, failingEntity.getFullyQualifiedName(), "", "");

    @SuppressWarnings("unchecked")
    EntityRepository<EntityInterface<?>> failingRepository = mock(EntityRepository.class);

    try (MockedStatic<Entity> entity = Mockito.mockStatic(Entity.class);
        MockedStatic<ValidatorUtil> validatorUtil = Mockito.mockStatic(ValidatorUtil.class)) {
      entity.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(failingRepository);
      validatorUtil.when(() -> ValidatorUtil.validate(failingEntity)).thenReturn(null);
      Mockito.doThrow(new IllegalStateException("prepare failure"))
          .when(failingRepository)
          .setFullyQualifiedName(failingEntity);

      failingCsv.queueEntity(failingRecord, failingEntity);

      assertEquals(1, failingCsv.importResult.getNumberOfRowsFailed());
      assertEquals(ApiStatus.FAILURE, failingCsv.importResult.getStatus());
      assertEquals("prepare failure", failingCsv.pendingCsvResults.get(failingRecord));
      assertTrue(failingCsv.pendingEntityOperations.isEmpty());
    }
  }

  @Test
  void test_createEntityWithTypeDryRunTracksCreateAndUpdateStatuses() throws Exception {
    TestCsv testCsv = new TestCsv();
    testCsv.enableProcessing();
    testCsv.setDryRun(true);

    Table createdEntity =
        tableEntity("typed_created", "service.db.schema.typed_created", "Created");
    Table originalEntity =
        tableEntity("typed_updated", "service.db.schema.typed_updated", "Original");
    originalEntity.setId(UUID.randomUUID());
    Table updatedEntity =
        tableEntity("typed_updated", "service.db.schema.typed_updated", "Updated");
    CSVRecord createRecord = singleRecord(testCsv, createdEntity.getFullyQualifiedName(), "", "");
    CSVRecord updateRecord = singleRecord(testCsv, updatedEntity.getFullyQualifiedName(), "", "");

    @SuppressWarnings("unchecked")
    EntityRepository<EntityInterface<?>> repository = mock(EntityRepository.class);
    RuleEngine ruleEngine = mock(RuleEngine.class);

    try (MockedStatic<Entity> entity = Mockito.mockStatic(Entity.class);
        MockedStatic<RuleEngine> ruleEngineStatic = Mockito.mockStatic(RuleEngine.class);
        MockedStatic<ValidatorUtil> validatorUtil = Mockito.mockStatic(ValidatorUtil.class)) {
      entity.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(repository);
      ruleEngineStatic.when(RuleEngine::getInstance).thenReturn(ruleEngine);
      validatorUtil.when(() -> ValidatorUtil.validate(createdEntity)).thenReturn(null);
      validatorUtil.when(() -> ValidatorUtil.validate(updatedEntity)).thenReturn(null);
      Mockito.when(repository.findMatchForImport(createdEntity)).thenReturn(null);
      Mockito.<EntityInterface<?>>when(repository.findMatchForImport(updatedEntity))
          .thenReturn(originalEntity);

      testCsv.queueEntityWithType(createRecord, createdEntity, Entity.TABLE);
      testCsv.queueEntityWithType(updateRecord, updatedEntity, Entity.TABLE);

      assertEquals(2, testCsv.importResult.getNumberOfRowsPassed());
      assertTrue(testCsv.pendingEntityOperations.isEmpty());
      assertEquals(ENTITY_CREATED, testCsv.pendingCsvResults.get(createRecord));
      assertEquals(ENTITY_UPDATED, testCsv.pendingCsvResults.get(updateRecord));
      assertEquals(
          createdEntity, testCsv.dryRunCreatedEntities.get(createdEntity.getFullyQualifiedName()));
      assertEquals(
          updatedEntity, testCsv.dryRunCreatedEntities.get(updatedEntity.getFullyQualifiedName()));
      Mockito.verify(ruleEngine).evaluate(createdEntity);
      Mockito.verify(ruleEngine).evaluateUpdate(originalEntity, updatedEntity);
    }
  }

  @Test
  void test_createEntityWithTypeFlushesPendingOperationsWhenPrepareInternalNeedsDependencies()
      throws Exception {
    TestCsv testCsv = new TestCsv();
    testCsv.enableProcessing();
    testCsv.setDryRun(false);

    Table firstEntity = tableEntity("typed_first", "service.db.schema.typed_first", "First");
    Table dependentEntity =
        tableEntity("typed_dependent", "service.db.schema.typed_dependent", "Dependent");
    CSVRecord firstRecord = singleRecord(testCsv, firstEntity.getFullyQualifiedName(), "", "");
    CSVRecord dependentRecord =
        singleRecord(testCsv, dependentEntity.getFullyQualifiedName(), "", "");

    @SuppressWarnings("unchecked")
    EntityRepository<EntityInterface<?>> repository = mock(EntityRepository.class);
    RuleEngine ruleEngine = mock(RuleEngine.class);
    ChangeEvent createdChangeEvent =
        new ChangeEvent()
            .withEntityType(Entity.TABLE)
            .withEntity(firstEntity)
            .withEventType(EventType.ENTITY_CREATED);

    try (MockedStatic<Entity> entity = Mockito.mockStatic(Entity.class);
        MockedStatic<RuleEngine> ruleEngineStatic = Mockito.mockStatic(RuleEngine.class);
        MockedStatic<ValidatorUtil> validatorUtil = Mockito.mockStatic(ValidatorUtil.class);
        MockedStatic<ChangeEvents> formatterUtil = Mockito.mockStatic(ChangeEvents.class)) {
      entity.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(repository);
      ruleEngineStatic.when(RuleEngine::getInstance).thenReturn(ruleEngine);
      validatorUtil.when(() -> ValidatorUtil.validate(firstEntity)).thenReturn(null);
      validatorUtil.when(() -> ValidatorUtil.validate(dependentEntity)).thenReturn(null);
      formatterUtil
          .when(
              () ->
                  ChangeEvents.createChangeEventForEntity(
                      "admin", EventType.ENTITY_CREATED, firstEntity))
          .thenReturn(createdChangeEvent);
      Mockito.when(repository.findMatchForImport(firstEntity)).thenReturn(null);
      Mockito.when(repository.findMatchForImport(dependentEntity)).thenReturn(null);
      Mockito.when(repository.createManyEntitiesForImport(Mockito.anyList(), Mockito.isNull()))
          .thenReturn(List.of(firstEntity));
      Mockito.doNothing().when(repository).prepareInternal(firstEntity, false);
      Mockito.doThrow(
              org.openmetadata.service.exception.EntityNotFoundException.byName(
                  dependentEntity.getFullyQualifiedName()))
          .doNothing()
          .when(repository)
          .prepareInternal(dependentEntity, false);

      testCsv.queueEntityWithType(firstRecord, firstEntity, Entity.TABLE);
      testCsv.queueEntityWithType(dependentRecord, dependentEntity, Entity.TABLE);

      Mockito.verify(repository, Mockito.times(2)).prepareInternal(dependentEntity, false);
      assertEquals(1, testCsv.importResult.getNumberOfRowsPassed());
      assertEquals(1, testCsv.pendingEntityOperations.size());
      assertEquals(dependentEntity, testCsv.pendingEntityOperations.get(0).entity);
      assertEquals(List.of(firstEntity), testCsv.pendingSearchIndexUpdates);
      assertEquals(1, testCsv.pendingChangeEvents.size());
      assertFalse(testCsv.pendingEntityFQNs.contains(firstEntity.getFullyQualifiedName()));
      assertTrue(testCsv.pendingEntityFQNs.contains(dependentEntity.getFullyQualifiedName()));
    }
  }

  @Test
  void test_authorizeRowRefusalFailsRowsWithoutReachingRulesOrPreparation() throws Exception {
    TestCsv testCsv = new TestCsv();
    testCsv.enableProcessing();
    testCsv.setDryRun(true);
    testCsv.refuseRows();

    Table originalEntity =
        tableEntity("updated_table", "service.db.schema.updated_table", "Original");
    originalEntity.setId(UUID.randomUUID());
    Table updatedEntity =
        tableEntity("updated_table", "service.db.schema.updated_table", "Updated");
    Table createdEntity =
        tableEntity("created_table", "service.db.schema.created_table", "Created");
    CSVRecord updateRecord = singleRecord(testCsv, updatedEntity.getFullyQualifiedName(), "", "");
    CSVRecord createRecord = singleRecord(testCsv, createdEntity.getFullyQualifiedName(), "", "");

    @SuppressWarnings("unchecked")
    EntityRepository<EntityInterface<?>> repository = mock(EntityRepository.class);
    RuleEngine ruleEngine = mock(RuleEngine.class);

    try (MockedStatic<Entity> entity = Mockito.mockStatic(Entity.class);
        MockedStatic<RuleEngine> ruleEngineStatic = Mockito.mockStatic(RuleEngine.class);
        MockedStatic<ValidatorUtil> validatorUtil = Mockito.mockStatic(ValidatorUtil.class)) {
      entity.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(repository);
      ruleEngineStatic.when(RuleEngine::getInstance).thenReturn(ruleEngine);
      validatorUtil.when(() -> ValidatorUtil.validate(updatedEntity)).thenReturn(null);
      validatorUtil.when(() -> ValidatorUtil.validate(createdEntity)).thenReturn(null);
      Mockito.<EntityInterface<?>>when(repository.findMatchForImport(updatedEntity))
          .thenReturn(originalEntity);
      Mockito.when(repository.findMatchForImport(createdEntity)).thenReturn(null);

      testCsv.queueEntity(updateRecord, updatedEntity);
      testCsv.queueEntity(createRecord, createdEntity);

      assertEquals(2, testCsv.importResult.getNumberOfRowsFailed());
      assertEquals(0, testCsv.importResult.getNumberOfRowsPassed());
      assertEquals(ApiStatus.FAILURE, testCsv.importResult.getStatus());
      assertEquals("row denied by test policy", testCsv.pendingCsvResults.get(updateRecord));
      assertEquals("row denied by test policy", testCsv.pendingCsvResults.get(createRecord));
      assertTrue(testCsv.pendingEntityOperations.isEmpty());
      Mockito.verify(ruleEngine, Mockito.never()).evaluateUpdate(Mockito.any(), Mockito.any());
      Mockito.verify(ruleEngine, Mockito.never()).evaluate(Mockito.any());
      Mockito.verify(repository, Mockito.never())
          .prepareInternal(Mockito.any(), Mockito.anyBoolean());
    }
  }

  @Test
  void test_createEntityWithTypeValidationAndUnexpectedFailuresRecordImportErrors()
      throws Exception {
    TestCsv validationCsv = new TestCsv();
    validationCsv.enableProcessing();
    validationCsv.setDryRun(true);
    Table invalidEntity =
        tableEntity("typed_invalid", "service.db.schema.typed_invalid", "Invalid");
    CSVRecord validationRecord =
        singleRecord(validationCsv, invalidEntity.getFullyQualifiedName(), "", "");

    @SuppressWarnings("unchecked")
    EntityRepository<EntityInterface<?>> validationRepository = mock(EntityRepository.class);

    try (MockedStatic<Entity> entity = Mockito.mockStatic(Entity.class);
        MockedStatic<ValidatorUtil> validatorUtil = Mockito.mockStatic(ValidatorUtil.class)) {
      entity.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(validationRepository);
      validatorUtil.when(() -> ValidatorUtil.validate(invalidEntity)).thenReturn("[typed missing]");

      validationCsv.queueEntityWithType(validationRecord, invalidEntity, Entity.TABLE);

      assertEquals(1, validationCsv.importResult.getNumberOfRowsFailed());
      assertFalse(validationCsv.isProcessRecord());
      assertTrue(validationCsv.pendingEntityOperations.isEmpty());
      Mockito.verify(validationRepository, Mockito.never()).findMatchForImport(invalidEntity);
    }

    TestCsv failingCsv = new TestCsv();
    failingCsv.enableProcessing();
    failingCsv.setDryRun(false);
    Table failingEntity =
        tableEntity("typed_failing", "service.db.schema.typed_failing", "Failing");
    CSVRecord failingRecord =
        singleRecord(failingCsv, failingEntity.getFullyQualifiedName(), "", "");

    @SuppressWarnings("unchecked")
    EntityRepository<EntityInterface<?>> failingRepository = mock(EntityRepository.class);

    try (MockedStatic<Entity> entity = Mockito.mockStatic(Entity.class);
        MockedStatic<ValidatorUtil> validatorUtil = Mockito.mockStatic(ValidatorUtil.class)) {
      entity.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(failingRepository);
      validatorUtil.when(() -> ValidatorUtil.validate(failingEntity)).thenReturn(null);
      Mockito.doThrow(new IllegalStateException("typed prepare failure"))
          .when(failingRepository)
          .setFullyQualifiedName(failingEntity);

      failingCsv.queueEntityWithType(failingRecord, failingEntity, Entity.TABLE);

      assertEquals(1, failingCsv.importResult.getNumberOfRowsFailed());
      assertEquals(ApiStatus.FAILURE, failingCsv.importResult.getStatus());
      assertEquals("typed prepare failure", failingCsv.pendingCsvResults.get(failingRecord));
      assertTrue(failingCsv.pendingEntityOperations.isEmpty());
    }
  }

  @Test
  void test_changeEventHelpersHandleNoChangeAndQueueEvents() throws Exception {
    TestCsv testCsv = new TestCsv();
    Table entity = tableEntity("orders", "service.db.schema.orders", "Orders");
    PutResponse<EntityInterface<?>> updatedResponse =
        new PutResponse<>(Response.Status.OK, entity, EventType.ENTITY_UPDATED);
    PutResponse<EntityInterface<?>> noChangeResponse =
        new PutResponse<>(Response.Status.OK, entity, EventType.ENTITY_NO_CHANGE);
    ChangeEvent changeEvent =
        new ChangeEvent()
            .withEntityType(Entity.TABLE)
            .withEntity(entity)
            .withEventType(EventType.ENTITY_UPDATED);
    try (MockedStatic<ChangeEvents> formatterUtil = Mockito.mockStatic(ChangeEvents.class)) {
      formatterUtil
          .when(
              () ->
                  ChangeEvents.createChangeEventForEntity(
                      "admin", EventType.ENTITY_UPDATED, entity))
          .thenReturn(changeEvent);
      formatterUtil
          .when(
              () ->
                  ChangeEvents.createChangeEventForEntity(
                      "admin", EventType.ENTITY_CREATED, entity))
          .thenReturn(
              new ChangeEvent()
                  .withEntityType(Entity.TABLE)
                  .withEntity(entity)
                  .withEventType(EventType.ENTITY_CREATED));

      testCsv.invokeCreateChangeEventAndUpdateInES(updatedResponse, "admin");
      testCsv.invokeCreateChangeEventAndUpdateInES(noChangeResponse, "admin");
      testCsv.invokeCreateChangeEventForBatchedEntity(entity, EventType.ENTITY_CREATED);

      assertEquals(List.of(entity), testCsv.pendingSearchIndexUpdates);
      assertEquals(2, testCsv.pendingChangeEvents.size());
      assertTrue(testCsv.pendingChangeEvents.get(0).contains(entity.getFullyQualifiedName()));
      assertTrue(testCsv.pendingChangeEvents.get(1).contains(entity.getFullyQualifiedName()));
    }
  }

  @Test
  void test_flushPendingTableUpdatesPatchesTablesAndTracksDryRunEntities() {
    TestCsv testCsv = new TestCsv();
    testCsv.setDryRun(false);

    Table original =
        new Table().withId(UUID.randomUUID()).withFullyQualifiedName("service.db.schema.orders");
    // The row adds a column: a PATCH that changes nothing is not sent.
    Table updated =
        new Table()
            .withId(original.getId())
            .withFullyQualifiedName("service.db.schema.orders")
            .withColumns(
                List.of(new Column().withName("customer_id").withDataType(ColumnDataType.INT)));
    CSVRecord record =
        columnRecord(
            testCsv,
            "customer_id",
            "",
            "",
            "service.db.schema.orders.customer_id",
            "",
            "INT",
            "",
            "");

    TableRepository repository = mock(TableRepository.class);
    Mockito.when(
            repository.patch(
                Mockito.isNull(), Mockito.eq(original.getId()), Mockito.eq("admin"), Mockito.any()))
        .thenReturn(
            new RestUtil.PatchResponse<>(
                jakarta.ws.rs.core.Response.Status.OK,
                updated,
                org.openmetadata.schema.type.EventType.ENTITY_UPDATED));

    try (MockedStatic<Entity> entity = Mockito.mockStatic(Entity.class)) {
      entity.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(repository);
      testCsv.queuePendingTableUpdate("service.db.schema.orders", original, updated, record);

      testCsv.flushPendingTableUpdates(mock(CSVPrinter.class));

      Mockito.verify(repository)
          .patch(
              Mockito.isNull(), Mockito.eq(original.getId()), Mockito.eq("admin"), Mockito.any());
      assertTrue(testCsv.pendingTableUpdates.isEmpty());
      assertEquals(1, testCsv.importResult.getNumberOfRowsPassed());
      assertEquals(0, testCsv.importResult.getNumberOfRowsFailed());
    }
  }

  @Test
  void test_flushPendingTableUpdatesReportsHeldColumnRowsAsPendingApproval() {
    TestCsv testCsv = new TestCsv();
    testCsv.setDryRun(false);

    Table original =
        new Table().withId(UUID.randomUUID()).withFullyQualifiedName("service.db.schema.orders");
    // The row adds a column: a PATCH that changes nothing is not sent.
    Table updated =
        new Table()
            .withId(original.getId())
            .withFullyQualifiedName("service.db.schema.orders")
            .withColumns(
                List.of(new Column().withName("customer_id").withDataType(ColumnDataType.INT)));
    CSVRecord record =
        columnRecord(
            testCsv,
            "customer_id",
            "",
            "held description",
            "service.db.schema.orders.customer_id",
            "",
            "INT",
            "",
            "");
    UUID changeRequestId = UUID.randomUUID();
    TableRepository repository = mock(TableRepository.class);
    Mockito.when(
            repository.patch(
                Mockito.isNull(), Mockito.eq(original.getId()), Mockito.eq("admin"), Mockito.any()))
        .thenReturn(
            new RestUtil.PatchResponse<>(
                jakarta.ws.rs.core.Response.Status.OK,
                original,
                org.openmetadata.schema.type.EventType.ENTITY_NO_CHANGE,
                changeRequestId));

    try (MockedStatic<Entity> entity = Mockito.mockStatic(Entity.class)) {
      entity.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(repository);
      testCsv.queuePendingTableUpdate("service.db.schema.orders", original, updated, record);

      testCsv.flushPendingTableUpdates(mock(CSVPrinter.class));

      assertEquals(1, testCsv.importResult.getNumberOfRowsPendingApproval());
      assertEquals(1, testCsv.importResult.getNumberOfRowsPassed());
      assertEquals(0, testCsv.importResult.getNumberOfRowsFailed());
      assertEquals(
          "Pending approval: change request " + changeRequestId,
          testCsv.pendingCsvResults.get(record));
    }
  }

  @Test
  void test_flushPendingTableUpdatesMarksCsvRowsFailedWhenPatchFails() {
    TestCsv testCsv = new TestCsv();
    testCsv.setDryRun(false);

    Table original =
        new Table().withId(UUID.randomUUID()).withFullyQualifiedName("service.db.schema.orders");
    // The row adds a column: a PATCH that changes nothing is not sent.
    Table updated =
        new Table()
            .withId(original.getId())
            .withFullyQualifiedName("service.db.schema.orders")
            .withColumns(
                List.of(new Column().withName("customer_id").withDataType(ColumnDataType.INT)));
    CSVRecord record =
        columnRecord(
            testCsv,
            "customer_id",
            "",
            "",
            "service.db.schema.orders.customer_id",
            "",
            "INT",
            "",
            "");

    TableRepository repository = mock(TableRepository.class);

    try (MockedStatic<Entity> entity = Mockito.mockStatic(Entity.class)) {
      entity.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(repository);
      Mockito.doThrow(new IllegalStateException("patch failed"))
          .when(repository)
          .patch(
              Mockito.isNull(), Mockito.eq(original.getId()), Mockito.eq("admin"), Mockito.any());
      testCsv.queuePendingTableUpdate("service.db.schema.orders", original, updated, record);

      testCsv.flushPendingTableUpdates(mock(CSVPrinter.class));

      assertEquals(ApiStatus.PARTIAL_SUCCESS, testCsv.importResult.getStatus());
      assertEquals(0, testCsv.importResult.getNumberOfRowsPassed());
      assertEquals(1, testCsv.importResult.getNumberOfRowsFailed());
      assertEquals("patch failed", testCsv.pendingCsvResults.get(record));
      assertTrue(testCsv.pendingTableUpdates.isEmpty());
    }
  }

  @Test
  void test_flushPendingTableUpdatesNamesAPatchFailureWithoutAMessage() {
    TestCsv testCsv = new TestCsv();
    testCsv.setDryRun(false);

    Table original =
        new Table().withId(UUID.randomUUID()).withFullyQualifiedName("service.db.schema.orders");
    // The row adds a column: a PATCH that changes nothing is not sent.
    Table updated =
        new Table()
            .withId(original.getId())
            .withFullyQualifiedName("service.db.schema.orders")
            .withColumns(
                List.of(new Column().withName("customer_id").withDataType(ColumnDataType.INT)));
    CSVRecord record =
        columnRecord(
            testCsv,
            "customer_id",
            "",
            "",
            "service.db.schema.orders.customer_id",
            "",
            "INT",
            "",
            "");

    TableRepository repository = mock(TableRepository.class);

    try (MockedStatic<Entity> entity = Mockito.mockStatic(Entity.class)) {
      entity.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(repository);
      Mockito.doThrow(new IllegalStateException())
          .when(repository)
          .patch(
              Mockito.isNull(), Mockito.eq(original.getId()), Mockito.eq("admin"), Mockito.any());
      testCsv.queuePendingTableUpdate("service.db.schema.orders", original, updated, record);

      testCsv.flushPendingTableUpdates(mock(CSVPrinter.class));

      assertEquals(ApiStatus.PARTIAL_SUCCESS, testCsv.importResult.getStatus());
      assertEquals(0, testCsv.importResult.getNumberOfRowsPassed());
      assertEquals(1, testCsv.importResult.getNumberOfRowsFailed());
      assertEquals("java.lang.IllegalStateException", testCsv.pendingCsvResults.get(record));
      assertTrue(testCsv.pendingTableUpdates.isEmpty());
    }
  }

  @Test
  void test_createColumnEntityUsesPendingTableFromCurrentBatch() {
    TestCsv testCsv = new TestCsv();
    testCsv.enableProcessing();
    testCsv.setDryRun(false);

    Table pendingTable =
        new Table()
            .withFullyQualifiedName("service.db.schema.orders")
            .withColumns(new ArrayList<>());
    testCsv.dryRunCreatedEntities.put(pendingTable.getFullyQualifiedName(), pendingTable);
    testCsv.pendingEntityFQNs.add(pendingTable.getFullyQualifiedName());
    testCsv.pendingEntityOperations.add(
        new EntityCsv.PendingEntityOperation(pendingTable, null, null, Entity.TABLE, true));

    CSVRecord record =
        columnRecord(
            testCsv,
            "customer_id",
            "Customer Id",
            "Customer identifier",
            "service.db.schema.orders.customer_id",
            "",
            "INT",
            "",
            "");

    testCsv.createColumnEntity(
        mock(CSVPrinter.class), record, "service.db.schema.orders.customer_id");

    assertEquals(1, pendingTable.getColumns().size());
    Column column = pendingTable.getColumns().get(0);
    assertEquals("customer_id", column.getName());
    assertEquals(ENTITY_UPDATED, testCsv.pendingCsvResults.get(record));
    assertEquals(1, testCsv.importResult.getNumberOfRowsPassed());
  }

  @Test
  void test_createColumnEntityDoesNotFoldIntoAQueuedTableUpdate() {
    // A table the batch only updates is written without the columns' change events, so its column
    // rows are a PATCH of their own instead.
    TestCsv testCsv = new TestCsv();
    testCsv.enableProcessing();
    testCsv.setDryRun(false);
    Table queuedTable =
        new Table()
            .withFullyQualifiedName("service.db.schema.orders")
            .withColumns(new ArrayList<>());
    testCsv.dryRunCreatedEntities.put(queuedTable.getFullyQualifiedName(), queuedTable);
    testCsv.pendingEntityFQNs.add(queuedTable.getFullyQualifiedName());
    testCsv.pendingEntityOperations.add(
        new EntityCsv.PendingEntityOperation(queuedTable, queuedTable, null, Entity.TABLE, false));
    DatabaseSchema schema =
        new DatabaseSchema()
            .withId(UUID.randomUUID())
            .withName("schema")
            .withFullyQualifiedName("service.db.schema");
    Table stored =
        new Table()
            .withId(UUID.randomUUID())
            .withName("orders")
            .withFullyQualifiedName("service.db.schema.orders")
            .withColumns(new ArrayList<>());
    CSVRecord record =
        columnRecord(
            testCsv,
            "customer_id",
            "Customer Id",
            "Customer identifier",
            "service.db.schema.orders.customer_id",
            "",
            "INT",
            "",
            "");

    try (MockedStatic<Entity> entity = Mockito.mockStatic(Entity.class)) {
      entity
          .when(
              () ->
                  Entity.getEntityByName(
                      Entity.DATABASE_SCHEMA,
                      "service.db.schema",
                      "name,displayName,service,database",
                      org.openmetadata.schema.type.Include.NON_DELETED))
          .thenReturn(schema);
      entity
          .when(
              () ->
                  Entity.getEntityByName(
                      Entity.TABLE,
                      "service.db.schema.orders",
                      "name,displayName,fullyQualifiedName,columns,tags",
                      org.openmetadata.schema.type.Include.NON_DELETED))
          .thenReturn(stored);

      testCsv.createColumnEntity(
          mock(CSVPrinter.class), record, "service.db.schema.orders.customer_id");
    }

    assertTrue(queuedTable.getColumns().isEmpty(), "nothing was folded into the queued update");
    Table patched = testCsv.pendingTableUpdates.get("service.db.schema.orders").updatedTable;
    assertEquals(
        "Customer identifier",
        patched.getColumns().stream()
            .filter(column -> "customer_id".equals(column.getName()))
            .findFirst()
            .orElseThrow()
            .getDescription());
  }

  @Test
  void test_aRowNamingAColumnsStoredTagsKeepsTheirLabels() {
    TagLabel storedEmail =
        new TagLabel()
            .withTagFQN("Glossary.Email")
            .withSource(TagLabel.TagSource.GLOSSARY)
            .withLabelType(TagLabel.LabelType.MANUAL)
            .withName("Email")
            .withStyle(new org.openmetadata.schema.entity.type.Style().withColor("#fff"));
    TagLabel derivedPii =
        new TagLabel()
            .withTagFQN("PII.Sensitive")
            .withSource(TagLabel.TagSource.CLASSIFICATION)
            .withLabelType(TagLabel.LabelType.DERIVED);
    TagLabel parsedEmail =
        new TagLabel().withTagFQN("Glossary.Email").withSource(TagLabel.TagSource.GLOSSARY);
    TagLabel parsedPii =
        new TagLabel().withTagFQN("PII.Sensitive").withSource(TagLabel.TagSource.CLASSIFICATION);
    TagLabel parsedEmailAsClassification =
        new TagLabel().withTagFQN("Glossary.Email").withSource(TagLabel.TagSource.CLASSIFICATION);
    List<TagLabel> stored = List.of(storedEmail, derivedPii);

    // The column's own tags, as the export writes them: the stored labels stay whole.
    assertEquals(stored, EntityCsv.sameTagsKept(stored, List.of(parsedEmail)));
    // Naming a derived tag makes it the column's own.
    assertEquals(
        List.of(parsedEmail, parsedPii),
        EntityCsv.sameTagsKept(stored, List.of(parsedEmail, parsedPii)));
    // A tag of the same name from the other source is another tag.
    assertEquals(
        List.of(parsedEmailAsClassification),
        EntityCsv.sameTagsKept(stored, List.of(parsedEmailAsClassification)));
    assertNull(EntityCsv.sameTagsKept(stored, List.of()), "a blank cell clears them");
    assertEquals(List.of(), EntityCsv.sameTagsKept(List.of(), List.of()), "none stays none");
  }

  @Test
  void test_aBlankCellLeavesAnAbsentFieldAbsentAndClearsAStoredOne() {
    assertNull(EntityCsv.blankStaysAbsent(null, ""));
    assertEquals("", EntityCsv.blankStaysAbsent("stored", ""));
    assertEquals("new", EntityCsv.blankStaysAbsent(null, "new"));
  }

  @Test
  void test_getEntityWithDependencyResolutionFlushesPendingEntitiesAndRetriesLookup()
      throws Exception {
    TestCsv testCsv = new TestCsv();
    testCsv.enableProcessing();
    testCsv.setDryRun(false);

    CSVRecord record = singleRecord(testCsv, "service.db.schema.pending_table", "", "");
    Table pendingEntity =
        new Table()
            .withName("pending_table")
            .withFullyQualifiedName("service.db.schema.pending_table");

    @SuppressWarnings("unchecked")
    EntityRepository<EntityInterface<?>> repository = mock(EntityRepository.class);
    RuleEngine ruleEngine = mock(RuleEngine.class);
    ChangeEvent createdChangeEvent =
        new ChangeEvent()
            .withEntityType(Entity.TABLE)
            .withEntity(pendingEntity)
            .withEventType(EventType.ENTITY_CREATED);

    try (MockedStatic<Entity> entity = Mockito.mockStatic(Entity.class);
        MockedStatic<RuleEngine> ruleEngineStatic = Mockito.mockStatic(RuleEngine.class);
        MockedStatic<ValidatorUtil> validatorUtil = Mockito.mockStatic(ValidatorUtil.class);
        MockedStatic<ChangeEvents> formatterUtil = Mockito.mockStatic(ChangeEvents.class)) {
      entity.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(repository);
      entity
          .when(
              () ->
                  Entity.getEntityByName(
                      Entity.TABLE,
                      "service.db.schema.pending_table",
                      "owners",
                      org.openmetadata.schema.type.Include.NON_DELETED))
          .thenThrow(
              org.openmetadata.service.exception.EntityNotFoundException.byName("pending_table"))
          .thenReturn(pendingEntity);
      ruleEngineStatic.when(RuleEngine::getInstance).thenReturn(ruleEngine);
      validatorUtil.when(() -> ValidatorUtil.validate(pendingEntity)).thenReturn(null);
      formatterUtil
          .when(
              () ->
                  ChangeEvents.createChangeEventForEntity(
                      "admin", EventType.ENTITY_CREATED, pendingEntity))
          .thenReturn(createdChangeEvent);

      Mockito.when(repository.findMatchForImport(pendingEntity)).thenReturn(null);
      Mockito.when(repository.createManyEntitiesForImport(List.of(pendingEntity), null))
          .thenReturn(List.of(pendingEntity));

      testCsv.queueEntity(record, pendingEntity);

      EntityInterface<?> resolved =
          testCsv.getEntityWithDependencyResolution(
              Entity.TABLE,
              "service.db.schema.pending_table",
              "owners",
              org.openmetadata.schema.type.Include.NON_DELETED);

      assertEquals(pendingEntity, resolved);
      assertTrue(testCsv.pendingEntityOperations.isEmpty());
      assertTrue(testCsv.pendingEntityFQNs.isEmpty());
    }
  }

  @Test
  void test_createSchemaEntityDryRunBuildsSchemaFromMissingDatabase() throws Exception {
    TestCsv testCsv = new TestCsv();
    testCsv.enableProcessing();
    testCsv.setDryRun(true);

    CSVRecord record = entityRecord(testCsv, "sales", "Sales", "Sales schema");
    DatabaseSchemaRepository repository = mock(DatabaseSchemaRepository.class);
    RuleEngine ruleEngine = mock(RuleEngine.class);

    try (MockedStatic<Entity> entity = Mockito.mockStatic(Entity.class);
        MockedStatic<RuleEngine> ruleEngineStatic = Mockito.mockStatic(RuleEngine.class);
        MockedStatic<ValidatorUtil> validatorUtil = Mockito.mockStatic(ValidatorUtil.class)) {
      entity
          .when(
              () ->
                  Entity.getEntityByNameWithExcludedFields(
                      Entity.DATABASE,
                      "service.db",
                      "owners,tags,domains,extension",
                      org.openmetadata.schema.type.Include.NON_DELETED))
          .thenThrow(
              org.openmetadata.service.exception.EntityNotFoundException.byName("service.db"));
      entity
          .when(
              () ->
                  Entity.getEntityByNameWithExcludedFields(
                      Entity.DATABASE_SCHEMA,
                      "service.db.sales",
                      "owners,tags,extension",
                      org.openmetadata.schema.type.Include.NON_DELETED))
          .thenThrow(
              org.openmetadata.service.exception.EntityNotFoundException.byName(
                  "service.db.sales"));
      entity.when(() -> Entity.getEntityRepository(Entity.DATABASE_SCHEMA)).thenReturn(repository);
      ruleEngineStatic.when(RuleEngine::getInstance).thenReturn(ruleEngine);
      validatorUtil
          .when(() -> ValidatorUtil.validate(Mockito.any(DatabaseSchema.class)))
          .thenReturn(null);

      DatabaseSchema[] captured = new DatabaseSchema[1];
      Mockito.doAnswer(
              invocation -> {
                captured[0] = invocation.getArgument(0);
                return null;
              })
          .when(repository)
          .findMatchForImport(Mockito.any(DatabaseSchema.class));

      testCsv.createSchemaEntity(mock(CSVPrinter.class), record, "service.db.sales");

      assertNotNull(captured[0]);
      assertEquals("sales", captured[0].getName());
      assertEquals("Sales", captured[0].getDisplayName());
      assertEquals("Sales schema", captured[0].getDescription());
      assertEquals("service.db.sales", captured[0].getFullyQualifiedName());
      assertEquals("service.db", captured[0].getDatabase().getName());
      assertEquals(ENTITY_CREATED, testCsv.pendingCsvResults.get(record));
      assertEquals(1, testCsv.importResult.getNumberOfRowsPassed());
      assertEquals(captured[0], testCsv.dryRunCreatedEntities.get("service.db.sales"));
    }
  }

  @Test
  void test_createSchemaEntityRequiresFqnAndExistingDatabaseOutsideDryRun() {
    TestCsv nullFqnCsv = new TestCsv();
    nullFqnCsv.enableProcessing();

    IllegalArgumentException missingFqn =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                nullFqnCsv.createSchemaEntity(
                    mock(CSVPrinter.class), entityRecord(nullFqnCsv, "sales", "", ""), null));
    assertEquals(
        "Schema import requires fullyQualifiedName to determine the schema it belongs to",
        missingFqn.getMessage());

    TestCsv missingDatabaseCsv = new TestCsv();
    missingDatabaseCsv.enableProcessing();
    missingDatabaseCsv.setDryRun(false);
    CSVRecord record = entityRecord(missingDatabaseCsv, "sales", "Sales", "Sales schema");

    try (MockedStatic<Entity> entity = Mockito.mockStatic(Entity.class)) {
      entity
          .when(
              () ->
                  Entity.getEntityByNameWithExcludedFields(
                      Entity.DATABASE,
                      "service.db",
                      "owners,tags,domains,extension",
                      org.openmetadata.schema.type.Include.NON_DELETED))
          .thenThrow(
              org.openmetadata.service.exception.EntityNotFoundException.byName("service.db"));

      IllegalArgumentException missingDatabase =
          assertThrows(
              IllegalArgumentException.class,
              () ->
                  missingDatabaseCsv.createSchemaEntity(
                      mock(CSVPrinter.class), record, "service.db.sales"));
      assertEquals("Database not found: service.db", missingDatabase.getMessage());
    }
  }

  @Test
  void test_createTableEntityDryRunSimulatesMissingSchemaAndTable() throws Exception {
    TestCsv testCsv = new TestCsv();
    testCsv.enableProcessing();
    testCsv.setDryRun(true);

    String tableFqn = "service.db.schema.orders";
    CSVRecord record = entityRecord(testCsv, "orders", "Orders", "Orders table");
    TableRepository repository = mock(TableRepository.class);
    RuleEngine ruleEngine = mock(RuleEngine.class);

    try (MockedStatic<Entity> entity = Mockito.mockStatic(Entity.class);
        MockedStatic<RuleEngine> ruleEngineStatic = Mockito.mockStatic(RuleEngine.class);
        MockedStatic<ValidatorUtil> validatorUtil = Mockito.mockStatic(ValidatorUtil.class)) {
      entity
          .when(
              () ->
                  Entity.getEntityByName(
                      Entity.DATABASE_SCHEMA,
                      "service.db.schema",
                      "name,displayName,service,database",
                      org.openmetadata.schema.type.Include.NON_DELETED))
          .thenThrow(
              org.openmetadata.service.exception.EntityNotFoundException.byName(
                  "service.db.schema"));
      entity
          .when(
              () ->
                  Entity.getEntityByNameWithExcludedFields(
                      Entity.TABLE,
                      tableFqn,
                      "owners,tags,extension",
                      org.openmetadata.schema.type.Include.NON_DELETED))
          .thenThrow(org.openmetadata.service.exception.EntityNotFoundException.byName(tableFqn));
      entity.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(repository);
      ruleEngineStatic.when(RuleEngine::getInstance).thenReturn(ruleEngine);
      validatorUtil.when(() -> ValidatorUtil.validate(Mockito.any(Table.class))).thenReturn(null);

      Table[] captured = new Table[1];
      Mockito.doAnswer(
              invocation -> {
                captured[0] = invocation.getArgument(0);
                return null;
              })
          .when(repository)
          .findMatchForImport(Mockito.any(Table.class));

      testCsv.createTableEntity(mock(CSVPrinter.class), record, tableFqn);

      assertNotNull(captured[0]);
      assertEquals("orders", captured[0].getName());
      assertEquals(tableFqn, captured[0].getFullyQualifiedName());
      assertNull(captured[0].getDatabase());
      assertNull(captured[0].getService());
      assertEquals(0, captured[0].getColumns().size());
      assertEquals(ENTITY_CREATED, testCsv.pendingCsvResults.get(record));
      assertEquals(1, testCsv.importResult.getNumberOfRowsPassed());
      assertEquals(captured[0], testCsv.dryRunCreatedEntities.get(tableFqn));
    }
  }

  @Test
  void test_createTableEntityRejectsMissingFqnAndSchemaOutsideDryRun() {
    TestCsv nullFqnCsv = new TestCsv();
    nullFqnCsv.enableProcessing();

    IllegalArgumentException missingFqn =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                nullFqnCsv.createTableEntity(
                    mock(CSVPrinter.class), entityRecord(nullFqnCsv, "orders", "", ""), null));
    assertEquals(
        "Table import requires fullyQualifiedName to determine the schema it belongs to",
        missingFqn.getMessage());

    TestCsv missingSchemaCsv = Mockito.spy(new TestCsv());
    missingSchemaCsv.enableProcessing();
    missingSchemaCsv.setDryRun(false);
    CSVRecord record = entityRecord(missingSchemaCsv, "orders", "Orders", "Orders table");

    Mockito.doThrow(
            org.openmetadata.service.exception.EntityNotFoundException.byName("service.db.schema"))
        .when(missingSchemaCsv)
        .getEntityWithDependencyResolution(
            Entity.DATABASE_SCHEMA,
            "service.db.schema",
            "name,displayName,service,database",
            org.openmetadata.schema.type.Include.NON_DELETED);

    IllegalArgumentException missingSchema =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                missingSchemaCsv.createTableEntity(
                    mock(CSVPrinter.class), record, "service.db.schema.orders"));
    assertEquals("Schema not found: service.db.schema", missingSchema.getMessage());
  }

  @Test
  void test_createTableEntityQueuesNewTableUsingResolvedSchema() throws Exception {
    TestCsv testCsv = Mockito.spy(new TestCsv());
    testCsv.enableProcessing();
    testCsv.setDryRun(false);

    DatabaseSchema schema =
        new DatabaseSchema()
            .withId(UUID.randomUUID())
            .withName("schema")
            .withFullyQualifiedName("service.db.schema")
            .withDatabase(new EntityReference().withId(UUID.randomUUID()).withName("service.db"))
            .withService(new EntityReference().withId(UUID.randomUUID()).withName("service"));
    String tableFqn = "service.db.schema.orders";
    CSVRecord record = entityRecord(testCsv, "orders", "Orders", "Orders table");
    TableRepository repository = mock(TableRepository.class);
    RuleEngine ruleEngine = mock(RuleEngine.class);

    Mockito.doReturn(schema)
        .when(testCsv)
        .getEntityWithDependencyResolution(
            Entity.DATABASE_SCHEMA,
            "service.db.schema",
            "name,displayName,service,database",
            org.openmetadata.schema.type.Include.NON_DELETED);
    Mockito.doThrow(org.openmetadata.service.exception.EntityNotFoundException.byName(tableFqn))
        .when(testCsv)
        .getEntityWithDependencyResolution(
            Entity.TABLE,
            tableFqn,
            "owners,tags,domains,extension,tableConstraints,tablePartition,columns",
            org.openmetadata.schema.type.Include.NON_DELETED);

    try (MockedStatic<Entity> entity = Mockito.mockStatic(Entity.class);
        MockedStatic<RuleEngine> ruleEngineStatic = Mockito.mockStatic(RuleEngine.class);
        MockedStatic<ValidatorUtil> validatorUtil = Mockito.mockStatic(ValidatorUtil.class)) {
      entity.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(repository);
      ruleEngineStatic.when(RuleEngine::getInstance).thenReturn(ruleEngine);
      validatorUtil.when(() -> ValidatorUtil.validate(Mockito.any(Table.class))).thenReturn(null);

      Table[] captured = new Table[1];
      Mockito.doAnswer(
              invocation -> {
                captured[0] = invocation.getArgument(0);
                return null;
              })
          .when(repository)
          .findMatchForImport(Mockito.any(Table.class));

      testCsv.createTableEntity(mock(CSVPrinter.class), record, tableFqn);

      assertNotNull(captured[0]);
      assertEquals("orders", captured[0].getName());
      assertEquals(tableFqn, captured[0].getFullyQualifiedName());
      assertEquals("service.db", captured[0].getDatabase().getName());
      assertEquals("schema", captured[0].getDatabaseSchema().getName());
      assertEquals("Orders", captured[0].getDisplayName());
      assertEquals("Orders table", captured[0].getDescription());
      assertEquals(1, testCsv.pendingEntityOperations.size());
      assertTrue(testCsv.pendingEntityFQNs.contains(tableFqn));
      assertEquals(ENTITY_CREATED, testCsv.pendingCsvResults.get(record));
    }
  }

  @Test
  void test_createStoredProcedureEntityRejectsMissingFqnAndSchemaOutsideDryRun() {
    TestCsv nullFqnCsv = new TestCsv();
    nullFqnCsv.enableProcessing();
    CSVRecord nullFqnRecord =
        storedProcedureRecord(
            nullFqnCsv, "daily_sales", "Daily Sales", "Daily sales procedure", "select 1", "SQL");

    IllegalArgumentException missingFqn =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                nullFqnCsv.createStoredProcedureEntity(
                    mock(CSVPrinter.class), nullFqnRecord, null));
    assertEquals(
        "Stored procedure import requires fullyQualifiedName to determine the schema it belongs to",
        missingFqn.getMessage());

    TestCsv missingSchemaCsv = Mockito.spy(new TestCsv());
    missingSchemaCsv.enableProcessing();
    missingSchemaCsv.setDryRun(false);
    CSVRecord record =
        storedProcedureRecord(
            missingSchemaCsv,
            "daily_sales",
            "Daily Sales",
            "Daily sales procedure",
            "select 1",
            "SQL");

    Mockito.doThrow(
            org.openmetadata.service.exception.EntityNotFoundException.byName("service.db.schema"))
        .when(missingSchemaCsv)
        .getEntityWithDependencyResolution(
            Entity.DATABASE_SCHEMA,
            "service.db.schema",
            "name,displayName,service,database",
            org.openmetadata.schema.type.Include.NON_DELETED);

    IllegalArgumentException missingSchema =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                missingSchemaCsv.createStoredProcedureEntity(
                    mock(CSVPrinter.class), record, "service.db.schema.daily_sales"));
    assertEquals("Schema not found: service.db.schema", missingSchema.getMessage());
  }

  @Test
  void test_createStoredProcedureEntityDryRunBuildsStoredProcedureCode() throws Exception {
    TestCsv testCsv = new TestCsv();
    testCsv.enableProcessing();
    testCsv.setDryRun(true);

    String storedProcedureFqn = "service.db.schema.daily_sales";
    CSVRecord record =
        storedProcedureRecord(
            testCsv, "daily_sales", "Daily Sales", "Daily sales procedure", "select 1", "SQL");
    StoredProcedureRepository repository = mock(StoredProcedureRepository.class);
    RuleEngine ruleEngine = mock(RuleEngine.class);

    try (MockedStatic<Entity> entity = Mockito.mockStatic(Entity.class);
        MockedStatic<RuleEngine> ruleEngineStatic = Mockito.mockStatic(RuleEngine.class);
        MockedStatic<ValidatorUtil> validatorUtil = Mockito.mockStatic(ValidatorUtil.class)) {
      entity
          .when(
              () ->
                  Entity.getEntityByName(
                      Entity.DATABASE_SCHEMA,
                      "service.db.schema",
                      "name,displayName,service,database",
                      org.openmetadata.schema.type.Include.NON_DELETED))
          .thenThrow(
              org.openmetadata.service.exception.EntityNotFoundException.byName(
                  "service.db.schema"));
      entity
          .when(
              () ->
                  Entity.getEntityByName(
                      Entity.STORED_PROCEDURE,
                      storedProcedureFqn,
                      "name,displayName,fullyQualifiedName,domains",
                      org.openmetadata.schema.type.Include.NON_DELETED))
          .thenThrow(
              org.openmetadata.service.exception.EntityNotFoundException.byName(
                  storedProcedureFqn));
      entity.when(() -> Entity.getEntityRepository(Entity.STORED_PROCEDURE)).thenReturn(repository);
      ruleEngineStatic.when(RuleEngine::getInstance).thenReturn(ruleEngine);
      validatorUtil
          .when(() -> ValidatorUtil.validate(Mockito.any(StoredProcedure.class)))
          .thenReturn(null);

      Mockito.doAnswer(
              invocation -> {
                StoredProcedure storedProcedure = invocation.getArgument(0);
                storedProcedure.setFullyQualifiedName(storedProcedureFqn);
                return null;
              })
          .when(repository)
          .setFullyQualifiedName(Mockito.any(StoredProcedure.class));

      StoredProcedure[] captured = new StoredProcedure[1];
      Mockito.doAnswer(
              invocation -> {
                captured[0] = invocation.getArgument(0);
                return null;
              })
          .when(repository)
          .findMatchForImport(Mockito.any(StoredProcedure.class));

      testCsv.createStoredProcedureEntity(mock(CSVPrinter.class), record, storedProcedureFqn);

      assertNotNull(captured[0]);
      assertEquals("daily_sales", captured[0].getName());
      assertEquals("select 1", captured[0].getStoredProcedureCode().getCode());
      assertEquals(StoredProcedureLanguage.SQL, captured[0].getStoredProcedureCode().getLanguage());
      assertEquals(ENTITY_CREATED, testCsv.pendingCsvResults.get(record));
      assertEquals(1, testCsv.importResult.getNumberOfRowsPassed());
      assertEquals(captured[0], testCsv.dryRunCreatedEntities.get(storedProcedureFqn));
    }
  }

  @Test
  void test_createStoredProcedureEntityQueuesMissingProcedureWhenSchemaExists() throws Exception {
    TestCsv testCsv = Mockito.spy(new TestCsv());
    testCsv.enableProcessing();
    testCsv.setDryRun(false);

    String storedProcedureFqn = "service.db.schema.daily_sales";
    CSVRecord record =
        storedProcedureRecord(
            testCsv, "daily_sales", "Daily Sales", "Daily sales procedure", "select 1", "SQL");
    DatabaseSchema schema =
        new DatabaseSchema()
            .withId(UUID.randomUUID())
            .withName("schema")
            .withFullyQualifiedName("service.db.schema")
            .withDatabase(new EntityReference().withId(UUID.randomUUID()).withName("service.db"))
            .withService(new EntityReference().withId(UUID.randomUUID()).withName("service"));
    StoredProcedureRepository repository = mock(StoredProcedureRepository.class);
    RuleEngine ruleEngine = mock(RuleEngine.class);

    Mockito.doReturn(schema)
        .when(testCsv)
        .getEntityWithDependencyResolution(
            Entity.DATABASE_SCHEMA,
            "service.db.schema",
            "name,displayName,service,database",
            org.openmetadata.schema.type.Include.NON_DELETED);
    Mockito.doThrow(
            org.openmetadata.service.exception.EntityNotFoundException.byName(storedProcedureFqn))
        .when(testCsv)
        .getEntityWithDependencyResolution(
            Entity.STORED_PROCEDURE,
            storedProcedureFqn,
            "name,displayName,fullyQualifiedName,domains",
            org.openmetadata.schema.type.Include.NON_DELETED);

    try (MockedStatic<Entity> entity = Mockito.mockStatic(Entity.class);
        MockedStatic<RuleEngine> ruleEngineStatic = Mockito.mockStatic(RuleEngine.class);
        MockedStatic<ValidatorUtil> validatorUtil = Mockito.mockStatic(ValidatorUtil.class)) {
      entity.when(() -> Entity.getEntityRepository(Entity.STORED_PROCEDURE)).thenReturn(repository);
      ruleEngineStatic.when(RuleEngine::getInstance).thenReturn(ruleEngine);
      validatorUtil
          .when(() -> ValidatorUtil.validate(Mockito.any(StoredProcedure.class)))
          .thenReturn(null);

      Mockito.doAnswer(
              invocation -> {
                StoredProcedure storedProcedure = invocation.getArgument(0);
                storedProcedure.setFullyQualifiedName(storedProcedureFqn);
                return null;
              })
          .when(repository)
          .setFullyQualifiedName(Mockito.any(StoredProcedure.class));

      StoredProcedure[] captured = new StoredProcedure[1];
      Mockito.doAnswer(
              invocation -> {
                captured[0] = invocation.getArgument(0);
                return null;
              })
          .when(repository)
          .findMatchForImport(Mockito.any(StoredProcedure.class));
      Mockito.doNothing()
          .when(repository)
          .prepareInternal(Mockito.any(StoredProcedure.class), Mockito.eq(false));

      testCsv.createStoredProcedureEntity(mock(CSVPrinter.class), record, storedProcedureFqn);

      assertNotNull(captured[0]);
      assertEquals("daily_sales", captured[0].getName());
      assertEquals(storedProcedureFqn, captured[0].getFullyQualifiedName());
      assertEquals("service", captured[0].getService().getName());
      assertEquals("service.db", captured[0].getDatabase().getName());
      assertEquals("select 1", captured[0].getStoredProcedureCode().getCode());
      assertEquals(StoredProcedureLanguage.SQL, captured[0].getStoredProcedureCode().getLanguage());
      assertEquals(1, testCsv.pendingEntityOperations.size());
      assertTrue(testCsv.pendingEntityFQNs.contains(storedProcedureFqn));
      assertEquals(ENTITY_CREATED, testCsv.pendingCsvResults.get(record));
    }
  }

  @Test
  void test_createStoredProcedureEntityRejectsInvalidLanguage() {
    TestCsv testCsv = new TestCsv();
    testCsv.enableProcessing();
    testCsv.setDryRun(true);

    String storedProcedureFqn = "service.db.schema.bad_language";
    CSVRecord record =
        storedProcedureRecord(
            testCsv, "bad_language", "Bad Language", "Invalid language", "select 1", "Ruby");

    try (MockedStatic<Entity> entity = Mockito.mockStatic(Entity.class)) {
      entity
          .when(
              () ->
                  Entity.getEntityByName(
                      Entity.DATABASE_SCHEMA,
                      "service.db.schema",
                      "name,displayName,service,database",
                      org.openmetadata.schema.type.Include.NON_DELETED))
          .thenThrow(
              org.openmetadata.service.exception.EntityNotFoundException.byName(
                  "service.db.schema"));
      entity
          .when(
              () ->
                  Entity.getEntityByName(
                      Entity.STORED_PROCEDURE,
                      storedProcedureFqn,
                      "name,displayName,fullyQualifiedName,domains",
                      org.openmetadata.schema.type.Include.NON_DELETED))
          .thenThrow(
              org.openmetadata.service.exception.EntityNotFoundException.byName(
                  storedProcedureFqn));

      IllegalArgumentException exception =
          assertThrows(
              IllegalArgumentException.class,
              () ->
                  testCsv.createStoredProcedureEntity(
                      mock(CSVPrinter.class), record, storedProcedureFqn));

      assertEquals("Invalid storedProcedure.language: Ruby", exception.getMessage());
    }
  }

  @Test
  void test_createColumnEntityDryRunCreatesPendingTableAndFlushesToCache() {
    TestCsv testCsv = new TestCsv();
    testCsv.enableProcessing();
    testCsv.setDryRun(true);

    CSVRecord record =
        columnRecord(
            testCsv,
            "customer_id",
            "Customer Id",
            "Customer identifier",
            "service.db.schema.orders.customer_id",
            "",
            "INT",
            "",
            "");
    TableRepository repository = mock(TableRepository.class);

    try (MockedStatic<Entity> entity = Mockito.mockStatic(Entity.class)) {
      entity
          .when(
              () ->
                  Entity.getEntityByName(
                      Entity.DATABASE_SCHEMA,
                      "service.db.schema",
                      "name,displayName,service,database",
                      org.openmetadata.schema.type.Include.NON_DELETED))
          .thenThrow(
              org.openmetadata.service.exception.EntityNotFoundException.byName(
                  "service.db.schema"));
      entity
          .when(
              () ->
                  Entity.getEntityByName(
                      Entity.TABLE,
                      "service.db.schema.orders",
                      "name,displayName,fullyQualifiedName,columns,tags",
                      org.openmetadata.schema.type.Include.NON_DELETED))
          .thenThrow(
              org.openmetadata.service.exception.EntityNotFoundException.byName(
                  "service.db.schema.orders"));
      entity.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(repository);

      testCsv.createColumnEntity(
          mock(CSVPrinter.class), record, "service.db.schema.orders.customer_id");

      assertEquals(1, testCsv.pendingTableUpdates.size());
      assertEquals(ENTITY_UPDATED, testCsv.pendingCsvResults.get(record));
      assertEquals(1, testCsv.importResult.getNumberOfRowsPassed());

      testCsv.flushPendingTableUpdates(mock(CSVPrinter.class));

      Table cachedTable = (Table) testCsv.dryRunCreatedEntities.get("service.db.schema.orders");
      assertNotNull(cachedTable);
      assertEquals(1, cachedTable.getColumns().size());
      assertEquals("customer_id", cachedTable.getColumns().get(0).getName());
      Mockito.verify(repository).setFullyQualifiedName(cachedTable);
      assertTrue(testCsv.pendingTableUpdates.isEmpty());
    }
  }

  @Test
  void test_flushPendingSearchIndexUpdatesClearsQueueOnSuccessAndFailure() {
    SearchRepository searchRepository = mock(SearchRepository.class);
    Table successEntity = tableEntity("orders", "service.db.schema.orders", "Orders");
    Table failedEntity = tableEntity("payments", "service.db.schema.payments", "Payments");
    List<List<EntityInterface<?>>> capturedBatches = new ArrayList<>();

    TestCsv successfulCsv = new TestCsv();
    successfulCsv.pendingSearchIndexUpdates.add(successEntity);

    try (MockedStatic<Entity> entity = Mockito.mockStatic(Entity.class)) {
      entity.when(Entity::getSearchRepository).thenReturn(searchRepository);
      Mockito.doAnswer(
              invocation -> {
                capturedBatches.add(new ArrayList<>(invocation.getArgument(0)));
                return null;
              })
          .when(searchRepository)
          .updateEntitiesBulk(Mockito.anyList());
      successfulCsv.flushPendingSearchIndexUpdates();
      assertEquals(List.of(successEntity), capturedBatches.get(0));
      assertTrue(successfulCsv.pendingSearchIndexUpdates.isEmpty());
    }

    TestCsv failingCsv = new TestCsv();
    failingCsv.pendingSearchIndexUpdates.add(failedEntity);
    SearchRepository failingRepository = mock(SearchRepository.class);

    try (MockedStatic<Entity> entity = Mockito.mockStatic(Entity.class)) {
      entity.when(Entity::getSearchRepository).thenReturn(failingRepository);
      Mockito.doThrow(new IllegalStateException("search bulk failed"))
          .when(failingRepository)
          .updateEntitiesBulk(List.of(failedEntity));

      failingCsv.flushPendingSearchIndexUpdates();

      assertTrue(failingCsv.pendingSearchIndexUpdates.isEmpty());
    }
  }

  @Test
  void test_flushPendingChangeEventsSubmitsBatchInsertAndClearsQueue() {
    TestCsv testCsv = new TestCsv();
    testCsv.pendingChangeEvents.add("event-1");
    testCsv.pendingChangeEvents.add("event-2");

    AsyncService asyncService = mock(AsyncService.class);
    CollectionDAO collectionDAO = mock(CollectionDAO.class);
    CollectionDAO.ChangeEventDAO changeEventDAO = mock(CollectionDAO.ChangeEventDAO.class);

    Mockito.when(collectionDAO.changeEventDAO()).thenReturn(changeEventDAO);
    Mockito.doAnswer(
            invocation -> {
              ((Runnable) invocation.getArgument(2)).run();
              return null;
            })
        .when(asyncService)
        .executeDatabaseTask(
            Mockito.eq(DatabaseOperation.CSV_CHANGE_EVENT),
            Mockito.eq("table:2"),
            Mockito.any(Runnable.class));

    try (MockedStatic<AsyncService> asyncServiceStatic = Mockito.mockStatic(AsyncService.class);
        MockedStatic<Entity> entity = Mockito.mockStatic(Entity.class)) {
      asyncServiceStatic.when(AsyncService::getInstance).thenReturn(asyncService);
      entity.when(Entity::getCollectionDAO).thenReturn(collectionDAO);

      testCsv.flushPendingChangeEvents();

      Mockito.verify(changeEventDAO).insertBatch(List.of("event-1", "event-2"));
      assertTrue(testCsv.pendingChangeEvents.isEmpty());
    }
  }

  @Test
  void test_aFailureWithoutAMessageFailsItsRowAndNotTheImport() throws Exception {
    assertEquals(
        "java.lang.NullPointerException", EntityCsv.failureMessage(new NullPointerException()));
    assertEquals("refused", EntityCsv.failureMessage(new IllegalStateException("refused")));

    TestCsv testCsv = new TestCsv();
    CSVRecord passed = singleRecord(testCsv, "passed", "value", "details");
    CSVRecord failed = singleRecord(testCsv, "failed", "value", "details");
    testCsv.pendingCsvResults.put(passed, ENTITY_UPDATED);
    testCsv.pendingCsvResults.put(failed, null);

    StringWriter writer = new StringWriter();
    try (CSVPrinter printer = new CSVPrinter(writer, CSVFormat.DEFAULT)) {
      testCsv.flushPendingCsvResults(printer);
    }

    String output = writer.toString();
    assertTrue(output.contains(EntityCsv.IMPORT_SUCCESS), output);
    assertTrue(output.contains(EntityCsv.IMPORT_FAILED), output);
    assertTrue(output.contains("Failed without a message"), output);
  }

  @Test
  void test_flushPendingCsvResultsWritesSuccessAndFailureRows() throws Exception {
    TestCsv testCsv = new TestCsv();
    CSVRecord successRecord = singleRecord(testCsv, "success", "value", "details");
    CSVRecord failedRecord = singleRecord(testCsv, "failure", "value", "details");
    testCsv.pendingCsvResults.put(successRecord, ENTITY_CREATED);
    testCsv.pendingCsvResults.put(failedRecord, "boom");

    StringWriter writer = new StringWriter();
    try (CSVPrinter printer = new CSVPrinter(writer, CSVFormat.DEFAULT)) {
      testCsv.flushPendingCsvResults(printer);
    }

    String output = writer.toString();
    assertTrue(output.contains(EntityCsv.IMPORT_SUCCESS));
    assertTrue(output.contains(ENTITY_CREATED));
    assertTrue(output.contains(EntityCsv.IMPORT_FAILED));
    assertTrue(output.contains("boom"));
    assertTrue(testCsv.pendingCsvResults.isEmpty());
  }

  @Test
  void test_createUserEntityDryRunValidatesAndTracksCreateVsUpdate() throws Exception {
    UserCsv userCsv = new UserCsv();
    userCsv.enableProcessing();
    userCsv.setDryRun(true);

    UserRepository repository = mock(UserRepository.class);
    User createdUser = user("alice");
    User updatedUser = user("bob");
    CSVRecord createdRecord = userRecord(userCsv, "alice", "", "", "alice@example.com");
    CSVRecord updatedRecord = userRecord(userCsv, "bob", "", "", "bob@example.com");
    CSVPrinter printer = mock(CSVPrinter.class);

    try (MockedStatic<Entity> entity = Mockito.mockStatic(Entity.class);
        MockedStatic<ValidatorUtil> validatorUtil = Mockito.mockStatic(ValidatorUtil.class)) {
      entity.when(() -> Entity.getEntityRepository(Entity.USER)).thenReturn(repository);
      validatorUtil.when(() -> ValidatorUtil.validate(createdUser)).thenReturn(null);
      validatorUtil.when(() -> ValidatorUtil.validate(updatedUser)).thenReturn(null);
      validatorUtil
          .when(() -> ValidatorUtil.validateUserNameWithEmailPrefix(createdRecord))
          .thenReturn("");
      validatorUtil
          .when(() -> ValidatorUtil.validateUserNameWithEmailPrefix(updatedRecord))
          .thenReturn("");
      Mockito.when(repository.isUpdateForImport(createdUser)).thenReturn(false);
      Mockito.when(repository.isUpdateForImport(updatedUser)).thenReturn(true);

      userCsv.createUserEntity(printer, createdRecord, createdUser);
      userCsv.createUserEntity(printer, updatedRecord, updatedUser);

      assertEquals(2, userCsv.importResult.getNumberOfRowsPassed());
      assertEquals(createdUser, userCsv.dryRunCreatedEntities.get("alice"));
      assertEquals(updatedUser, userCsv.dryRunCreatedEntities.get("bob"));
    }
  }

  @Test
  void test_createUserEntityNonDryRunQueuesChangeEventWithoutAuthMechanism() throws Exception {
    UserCsv userCsv = new UserCsv();
    userCsv.enableProcessing();
    userCsv.setDryRun(false);

    User user =
        user("charlie")
            .withAuthenticationMechanism(new AuthenticationMechanism())
            .withDisplayName("Charlie");
    CSVRecord record = userRecord(userCsv, "charlie", "Charlie", "", "charlie@example.com");
    UserRepository repository = mock(UserRepository.class);
    ChangeEvent changeEvent =
        new ChangeEvent().withEntityType(Entity.USER).withEventType(EventType.ENTITY_CREATED);
    EntityInterface<?>[] eventEntity = new EntityInterface<?>[1];

    try (MockedStatic<Entity> entity = Mockito.mockStatic(Entity.class);
        MockedStatic<ValidatorUtil> validatorUtil = Mockito.mockStatic(ValidatorUtil.class);
        MockedStatic<ChangeEvents> formatterUtil = Mockito.mockStatic(ChangeEvents.class)) {
      entity.when(() -> Entity.getEntityRepository(Entity.USER)).thenReturn(repository);
      validatorUtil.when(() -> ValidatorUtil.validate(user)).thenReturn(null);
      validatorUtil
          .when(() -> ValidatorUtil.validateUserNameWithEmailPrefix(record))
          .thenReturn("");
      formatterUtil
          .when(
              () ->
                  ChangeEvents.createChangeEventForEntity(
                      Mockito.eq("admin"),
                      Mockito.eq(EventType.ENTITY_CREATED),
                      Mockito.any(EntityInterface.class)))
          .thenAnswer(
              invocation -> {
                eventEntity[0] = invocation.getArgument(2);
                changeEvent.setEntity(eventEntity[0]);
                return changeEvent;
              });
      Mockito.when(repository.isUpdateForImport(user)).thenReturn(false);
      Mockito.when(repository.createOrUpdate(null, user, "admin"))
          .thenReturn(new PutResponse<>(Response.Status.CREATED, user, EventType.ENTITY_CREATED));

      userCsv.createUserEntity(mock(CSVPrinter.class), record, user);

      User redactedUser = assertInstanceOf(User.class, eventEntity[0]);
      assertNull(redactedUser.getAuthenticationMechanism());
      assertEquals(List.of(user), userCsv.pendingSearchIndexUpdates);
      assertEquals(1, userCsv.pendingChangeEvents.size());
      assertTrue(userCsv.pendingChangeEvents.getFirst().contains("charlie"));
      assertEquals(1, userCsv.importResult.getNumberOfRowsPassed());
    }
  }

  @Test
  void test_createUserEntityValidationFailureRecordsImportError() throws Exception {
    UserCsv userCsv = new UserCsv();
    userCsv.enableProcessing();
    userCsv.setDryRun(true);

    User invalidUser = user("dave");
    CSVRecord record = userRecord(userCsv, "dave", "", "", "wrong@example.com");
    UserRepository repository = mock(UserRepository.class);

    try (MockedStatic<Entity> entity = Mockito.mockStatic(Entity.class);
        MockedStatic<ValidatorUtil> validatorUtil = Mockito.mockStatic(ValidatorUtil.class)) {
      entity.when(() -> Entity.getEntityRepository(Entity.USER)).thenReturn(repository);
      validatorUtil
          .when(() -> ValidatorUtil.validate(invalidUser))
          .thenReturn("[displayName must not be null]");
      validatorUtil
          .when(() -> ValidatorUtil.validateUserNameWithEmailPrefix(record))
          .thenReturn(ValidatorUtil.NAME_EMAIL_VOILATION);

      userCsv.createUserEntity(mock(CSVPrinter.class), record, invalidUser);

      assertEquals(1, userCsv.importResult.getNumberOfRowsFailed());
      assertEquals(0, userCsv.importResult.getNumberOfRowsPassed());
    }
  }

  @Test
  void test_createUserEntitySkipsEmailPrefixValidationWhenNamePatternFails() throws Exception {
    UserCsv userCsv = new UserCsv();
    userCsv.enableProcessing();
    userCsv.setDryRun(true);

    User invalidUser = user("invalid<name");
    CSVRecord record = userRecord(userCsv, "invalid<name", "", "", "invalid@example.com");
    UserRepository repository = mock(UserRepository.class);

    try (MockedStatic<Entity> entity = Mockito.mockStatic(Entity.class);
        MockedStatic<ValidatorUtil> validatorUtil = Mockito.mockStatic(ValidatorUtil.class)) {
      entity.when(() -> Entity.getEntityRepository(Entity.USER)).thenReturn(repository);
      validatorUtil
          .when(() -> ValidatorUtil.validate(invalidUser))
          .thenReturn("[name must match \"future-regex\"]");

      userCsv.createUserEntity(mock(CSVPrinter.class), record, invalidUser);

      validatorUtil.verify(
          () -> ValidatorUtil.validateUserNameWithEmailPrefix(record), Mockito.never());
      assertEquals(1, userCsv.importResult.getNumberOfRowsFailed());
      assertEquals(0, userCsv.importResult.getNumberOfRowsPassed());
    }
  }

  @Test
  void test_createUserEntitySkipsEmailPrefixValidationWhenEmailFormatFails() throws Exception {
    UserCsv userCsv = new UserCsv();
    userCsv.enableProcessing();
    userCsv.setDryRun(true);

    User invalidUser = user("dave");
    CSVRecord record = userRecord(userCsv, "dave", "", "", "wrong-email");
    UserRepository repository = mock(UserRepository.class);

    try (MockedStatic<Entity> entity = Mockito.mockStatic(Entity.class);
        MockedStatic<ValidatorUtil> validatorUtil = Mockito.mockStatic(ValidatorUtil.class)) {
      entity.when(() -> Entity.getEntityRepository(Entity.USER)).thenReturn(repository);
      validatorUtil
          .when(() -> ValidatorUtil.validate(invalidUser))
          .thenReturn("[email must be a well-formed email address]");

      userCsv.createUserEntity(mock(CSVPrinter.class), record, invalidUser);

      validatorUtil.verify(
          () -> ValidatorUtil.validateUserNameWithEmailPrefix(record), Mockito.never());
      assertEquals(1, userCsv.importResult.getNumberOfRowsFailed());
      assertEquals(0, userCsv.importResult.getNumberOfRowsPassed());
    }
  }

  @Test
  void test_headerNotCountedInRowCounts() throws IOException {
    List<String> records = new ArrayList<>();
    records.add("value1,value2,value3");
    records.add("value4,value5,value6");
    String csv = createCsv(CSV_HEADERS, records);

    TestCsv testCsv = new TestCsv();
    CsvImportResult importResult = testCsv.importCsv(csv, true);

    assertSummary(importResult, ApiStatus.SUCCESS, 2, 2, 0);
  }

  @Test
  void test_multipleFieldFailuresOnSameRowCountedOnce() throws Exception {
    TestCsv testCsv = new TestCsv();
    CSVRecord record = testCsv.parse("value1,value2,value3").get(0);

    Method deferredFailureMethod =
        EntityCsv.class.getDeclaredMethod("deferredFailure", CSVRecord.class, String.class);
    deferredFailureMethod.setAccessible(true);
    deferredFailureMethod.invoke(testCsv, record, "first field error");
    deferredFailureMethod.invoke(testCsv, record, "second field error");

    assertEquals(1, testCsv.importResult.getNumberOfRowsFailed());
  }

  @Test
  void test_rowEntityTypeOverridesEntityTypeInExtensionValidation() throws IOException {
    TestCsv testCsv = new TestCsv();
    testCsv.enableProcessing();
    testCsv.rowEntityType = Entity.DATABASE;

    Schema schemaForDatabase = mock(Schema.class);
    Mockito.when(schemaForDatabase.validate(Mockito.any())).thenReturn(List.of());

    TypeRegistry registry = mock(TypeRegistry.class);
    Mockito.when(registry.getSchema(Entity.TABLE, "potato")).thenReturn(null);
    Mockito.when(registry.getSchema(Entity.DATABASE, "potato")).thenReturn(schemaForDatabase);

    try (MockedStatic<TypeRegistry> typeRegistry = Mockito.mockStatic(TypeRegistry.class)) {
      typeRegistry.when(TypeRegistry::instance).thenReturn(registry);
      typeRegistry
          .when(() -> TypeRegistry.getCustomPropertyType(Entity.DATABASE, "potato"))
          .thenReturn("string");
      typeRegistry
          .when(() -> TypeRegistry.getCustomPropertyConfig(Entity.DATABASE, "potato"))
          .thenReturn(null);

      Map<String, Object> extension =
          testCsv.parseExtension(singleRecord(testCsv, "", "potato:s3://bucket/file.csv", ""), 1);

      assertNotNull(extension);
      assertTrue(testCsv.isProcessRecord());
    }
  }

  @Test
  void test_aRowThatThrowsFailsAloneAndTheImportContinues() throws IOException {
    String csv =
        createCsv(
            CSV_HEADERS,
            new ArrayList<>(
                List.of("value1,value2,value3", "boom,value5,value6", "value7,value8,value9")));
    TestCsv testCsv =
        new TestCsv() {
          @Override
          protected void createEntity(CSVPrinter resultsPrinter, List<CSVRecord> records)
              throws IOException {
            if ("boom".equals(records.get(recordIndex).get(0))) {
              recordIndex++;
              throw new IllegalArgumentException("Unparseable value in row boom");
            }
            super.createEntity(resultsPrinter, records);
          }
        };

    CsvImportResult importResult = testCsv.importCsv(csv, true);

    assertSummary(importResult, ApiStatus.PARTIAL_SUCCESS, 3, 2, 1);
    assertTrue(
        importResult.getImportResultsCsv().contains("Unparseable value in row boom"),
        importResult.getImportResultsCsv());
  }

  @Test
  void test_existingColumnWithEmptyDataTypeKeepsItsStoredType() throws Exception {
    Column stored =
        new Column()
            .withName("customer_id")
            .withFullyQualifiedName("service.db.schema.orders.customer_id")
            .withDataType(ColumnDataType.INT);
    Table table =
        new Table()
            .withFullyQualifiedName("service.db.schema.orders")
            .withColumns(new ArrayList<>(List.of(stored)));
    TestCsv testCsv = new TestCsv();
    testCsv.enableProcessing();
    testCsv.setDryRun(true);

    testCsv.updateColumns(
        table,
        columnRecord(
            testCsv,
            "customer_id",
            "Kunden-ID",
            "Kundennummer",
            "service.db.schema.orders.customer_id",
            "",
            "",
            "",
            ""));

    assertTrue(testCsv.isProcessRecord());
    assertEquals(ColumnDataType.INT, table.getColumns().getFirst().getDataType());
    assertEquals("Kundennummer", table.getColumns().getFirst().getDescription());
  }

  private static class TestCsv extends EntityCsv<EntityInterface<?>> {
    private final Map<String, EntityInterface<?>> entitiesByTypeAndName = new HashMap<>();
    private boolean refuseRows;

    protected TestCsv() {
      super(Entity.TABLE, CSV_HEADERS, "admin");
    }

    protected TestCsv(String entityType) {
      super(entityType, CSV_HEADERS, "admin");
    }

    // These tests exercise parsing and batching; row authorization is covered by the import ITs.
    @Override
    protected boolean checksRowWrites() {
      return false;
    }

    @Override
    protected void authorizeRow(EntityInterface<?> original, EntityInterface<?> entity) {
      if (refuseRows) {
        throw new AuthorizationException("row denied by test policy");
      }
    }

    private void refuseRows() {
      this.refuseRows = true;
    }

    private void addEntity(String entityType, String fqn, EntityInterface<?> entity) {
      entitiesByTypeAndName.put(entityType + ":" + fqn, entity);
    }

    private void enableProcessing() {
      this.processRecord = true;
      this.recordIndex = 0;
    }

    private boolean isProcessRecord() {
      return processRecord;
    }

    private ApiStatus status() {
      return importResult.getStatus();
    }

    private Integer rowsFailed() {
      return importResult.getNumberOfRowsFailed();
    }

    private void setDryRun(boolean dryRun) {
      importResult.withDryRun(dryRun);
    }

    private void queueEntity(CSVRecord csvRecord, EntityInterface<?> entity) throws IOException {
      createEntity(mock(CSVPrinter.class), csvRecord, entity);
    }

    private void queueEntityWithType(CSVRecord csvRecord, EntityInterface<?> entity, String type)
        throws IOException {
      createEntity(mock(CSVPrinter.class), csvRecord, entity, type);
    }

    private void queuePendingTableUpdate(
        String tableFqn, Table original, Table updated, CSVRecord record) {
      TableUpdateContext context = new TableUpdateContext(original, updated);
      context.csvRecords.add(record);
      pendingTableUpdates.put(tableFqn, context);
      pendingCsvResults.put(record, ENTITY_UPDATED);
      importResult.withNumberOfRowsProcessed((int) record.getRecordNumber() - 1);
      importResult.withNumberOfRowsPassed(importResult.getNumberOfRowsPassed() + 1);
    }

    private Boolean parseBoolean(CSVRecord csvRecord, int fieldNumber) {
      return getBoolean(mock(CSVPrinter.class), csvRecord, fieldNumber);
    }

    private List<EntityReference> parseOwners(CSVRecord csvRecord, int fieldNumber) {
      return getOwners(mock(CSVPrinter.class), csvRecord, fieldNumber);
    }

    private List<EntityReference> parseDomains(CSVRecord csvRecord, int fieldNumber) {
      return getDomains(mock(CSVPrinter.class), csvRecord, fieldNumber);
    }

    private EntityReference parseOwnerAsUser(CSVRecord csvRecord, int fieldNumber) {
      return getOwnerAsUser(mock(CSVPrinter.class), csvRecord, fieldNumber);
    }

    private List<EntityReference> parseEntityReferences(
        CSVRecord csvRecord, int fieldNumber, String entityType) {
      return getEntityReferences(mock(CSVPrinter.class), csvRecord, fieldNumber, entityType);
    }

    private List<EntityReference> parseGlossaryTerms(CSVRecord csvRecord, int fieldNumber) {
      return getEntityReferencesForGlossaryTerms(mock(CSVPrinter.class), csvRecord, fieldNumber);
    }

    private Map<String, Object> parseExtension(CSVRecord csvRecord, int fieldNumber)
        throws IOException {
      return getExtension(mock(CSVPrinter.class), csvRecord, fieldNumber);
    }

    private CSVRecord nextRecord(CSVPrinter resultsPrinter, List<CSVRecord> csvRecords)
        throws IOException {
      return getNextRecord(resultsPrinter, csvRecords);
    }

    private String parseFormattedDateTime(
        CSVRecord csvRecord,
        int fieldNumber,
        String fieldName,
        String fieldValue,
        String fieldType,
        String propertyConfig) {
      return parseFormattedDateTimeField(
          mock(CSVPrinter.class),
          csvRecord,
          fieldNumber,
          fieldName,
          fieldValue,
          fieldType,
          propertyConfig);
    }

    @Override
    protected EntityInterface<?> getEntityByName(String entityType, String fqn) {
      EntityInterface<?> entity = entitiesByTypeAndName.get(entityType + ":" + fqn);
      return entity != null ? entity : super.getEntityByName(entityType, fqn);
    }

    @Override
    protected EntityReference getEntityReferenceByName(String entityType, String fqn) {
      EntityInterface<?> entity = entitiesByTypeAndName.get(entityType + ":" + fqn);
      return entity != null
          ? entity.getEntityReference()
          : super.getEntityReferenceByName(entityType, fqn);
    }

    @Override
    protected void createEntity(CSVPrinter resultsPrinter, List<CSVRecord> records)
        throws IOException {
      CSVRecord csvRecord = getNextRecord(resultsPrinter, records);
      Table entity = new Table();
      entity.setName(csvRecord.get(0));
      entity.setFullyQualifiedName(csvRecord.get(0));
      createEntity(resultsPrinter, csvRecord, entity);
    }

    @Override
    protected void addRecord(CsvFile csvFile, EntityInterface<?> entity) {
      addRecord(
          csvFile,
          List.of(
              entity.getName(),
              entity.getFullyQualifiedName(),
              nullOrEmpty(entity.getDescription()) ? "" : entity.getDescription()));
    }

    private void updateColumns(Table table, CSVRecord csvRecord) throws Exception {
      Method method =
          EntityCsv.class.getDeclaredMethod(
              "updateColumnsFromCsvRecursive", Table.class, CSVRecord.class, CSVPrinter.class);
      method.setAccessible(true);
      try {
        method.invoke(this, table, csvRecord, mock(CSVPrinter.class));
      } catch (InvocationTargetException e) {
        if (e.getCause() instanceof Exception exception) {
          throw exception;
        }
        throw new RuntimeException(e.getCause());
      }
    }

    private void invokeCreateChangeEventAndUpdateInES(
        PutResponse<EntityInterface<?>> response, String importedBy) throws Exception {
      Method method =
          EntityCsv.class.getDeclaredMethod(
              "createChangeEventAndUpdateInES", PutResponse.class, String.class);
      method.setAccessible(true);
      try {
        method.invoke(this, response, importedBy);
      } catch (InvocationTargetException e) {
        if (e.getCause() instanceof Exception exception) {
          throw exception;
        }
        throw new RuntimeException(e.getCause());
      }
    }

    private void invokeCreateChangeEventForBatchedEntity(
        EntityInterface<?> entity, EventType eventType) throws Exception {
      Method method =
          EntityCsv.class.getDeclaredMethod(
              "createChangeEventForBatchedEntity", EntityInterface.class, EventType.class);
      method.setAccessible(true);
      try {
        method.invoke(this, entity, eventType);
      } catch (InvocationTargetException e) {
        if (e.getCause() instanceof Exception exception) {
          throw exception;
        }
        throw new RuntimeException(e.getCause());
      }
    }
  }

  private static class UserCsv extends EntityCsv<User> {
    protected UserCsv() {
      super(Entity.USER, List.of(new CsvHeader().withName("name").withRequired(true)), "admin");
    }

    private void enableProcessing() {
      this.processRecord = true;
      this.recordIndex = 0;
    }

    private void setDryRun(boolean dryRun) {
      importResult.withDryRun(dryRun);
    }

    @Override
    protected void createEntity(CSVPrinter resultsPrinter, List<CSVRecord> records) {
      throw new UnsupportedOperationException("Not used in UserCsv tests");
    }

    @Override
    protected void addRecord(CsvFile csvFile, User entity) {
      addRecord(csvFile, List.of(entity.getName(), entity.getEmail()));
    }
  }

  private static CSVRecord singleRecord(
      TestCsv testCsv, String first, String second, String third) {
    List<String> records = new ArrayList<>();
    records.add(recordToString(List.of(first, second, third)));
    return testCsv.parse(createCsv(CSV_HEADERS, records), true).get(1);
  }

  private static CSVRecord entityRecord(
      TestCsv testCsv, String name, String displayName, String description) {
    List<String> fields = new ArrayList<>();
    for (int i = 0; i < 12; i++) {
      fields.add("");
    }
    fields.set(0, name);
    fields.set(1, displayName);
    fields.set(2, description);
    return testCsv.parse(recordToString(fields)).get(0);
  }

  private static CSVRecord columnRecord(
      TestCsv testCsv,
      String columnFqn,
      String displayName,
      String description,
      String columnFullyQualifiedName,
      String dataTypeDisplay,
      String dataType,
      String arrayDataType,
      String dataLength) {
    List<String> fields = new ArrayList<>();
    for (int i = 0; i < 18; i++) {
      fields.add("");
    }
    fields.set(0, columnFqn);
    fields.set(1, displayName);
    fields.set(2, description);
    fields.set(13, columnFullyQualifiedName);
    fields.set(14, dataTypeDisplay);
    fields.set(15, dataType);
    fields.set(16, arrayDataType);
    fields.set(17, dataLength);
    return testCsv.parse(recordToString(fields)).get(0);
  }

  private static Column storedColumn(String columnFqn, int ordinalPosition) {
    return new Column()
        .withName(columnFqn)
        .withFullyQualifiedName(ORDERS_FQN + "." + columnFqn)
        .withDataType(ColumnDataType.INT)
        .withOrdinalPosition(ordinalPosition);
  }

  private static CSVRecord storedProcedureRecord(
      TestCsv testCsv,
      String name,
      String displayName,
      String description,
      String code,
      String language) {
    List<String> fields = new ArrayList<>();
    for (int i = 0; i < 20; i++) {
      fields.add("");
    }
    fields.set(0, name);
    fields.set(1, displayName);
    fields.set(2, description);
    fields.set(18, code);
    fields.set(19, language);
    return testCsv.parse(recordToString(fields)).get(0);
  }

  private static CSVRecord userRecord(
      UserCsv userCsv, String name, String displayName, String description, String email) {
    List<String> fields = new ArrayList<>();
    for (int i = 0; i < 6; i++) {
      fields.add("");
    }
    fields.set(0, name);
    fields.set(1, displayName);
    fields.set(2, description);
    fields.set(3, email);
    return userCsv.parse(recordToString(fields)).get(0);
  }

  private static User user(String name) {
    User user = new User();
    user.setId(UUID.randomUUID());
    user.setName(name);
    user.setFullyQualifiedName(name);
    user.setEmail(name + "@example.com");
    return user;
  }

  private static Team team(String name) {
    Team team = new Team();
    team.setId(UUID.randomUUID());
    team.setName(name);
    team.setFullyQualifiedName(name);
    return team;
  }

  private static Domain domain(String name) {
    Domain domain = new Domain();
    domain.setId(UUID.randomUUID());
    domain.setName(name);
    domain.setFullyQualifiedName(name);
    return domain;
  }

  private static GlossaryTerm glossaryTerm(String fullyQualifiedName, EntityStatus status) {
    GlossaryTerm glossaryTerm = new GlossaryTerm();
    glossaryTerm.setId(UUID.randomUUID());
    glossaryTerm.setName(fullyQualifiedName);
    glossaryTerm.setFullyQualifiedName(fullyQualifiedName);
    glossaryTerm.setEntityStatus(status);
    return glossaryTerm;
  }

  private static Table tableEntity(String name, String fullyQualifiedName, String description) {
    Table table = new Table();
    table.setName(name);
    table.setFullyQualifiedName(fullyQualifiedName);
    table.setDescription(description);
    return table;
  }

  @SuppressWarnings("unchecked")
  private static <T> T invokePrivate(
      TestCsv testCsv, String methodName, CSVRecord csvRecord, int fieldNumber, Object... extraArgs)
      throws Exception {
    Class<?>[] parameterTypes =
        switch (methodName) {
          case "parseLongField" -> new Class<?>[] {
            CSVPrinter.class, CSVRecord.class, int.class, String.class, String.class, Object.class
          };
          case "parseTimeInterval" -> new Class<?>[] {
            CSVPrinter.class, CSVRecord.class, int.class, String.class, Object.class
          };
          case "parseEnumType" -> new Class<?>[] {
            CSVPrinter.class,
            CSVRecord.class,
            int.class,
            String.class,
            String.class,
            Object.class,
            String.class
          };
          case "parseTableType" -> new Class<?>[] {
            CSVPrinter.class, CSVRecord.class, int.class, String.class, Object.class, String.class
          };
          default -> throw new IllegalArgumentException("Unsupported method " + methodName);
        };

    Method method = EntityCsv.class.getDeclaredMethod(methodName, parameterTypes);
    method.setAccessible(true);
    Object[] args = new Object[extraArgs.length + 3];
    args[0] = mock(CSVPrinter.class);
    args[1] = csvRecord;
    args[2] = fieldNumber;
    System.arraycopy(extraArgs, 0, args, 3, extraArgs.length);
    try {
      return (T) method.invoke(testCsv, args);
    } catch (InvocationTargetException e) {
      if (e.getCause() instanceof Exception exception) {
        throw exception;
      }
      throw new RuntimeException(e.getCause());
    }
  }

  @Test
  void test_getDomainsEmptyColumnKeepsOnlyInheritedDomains() {
    TestCsv testCsv = new TestCsv();
    testCsv.enableProcessing();
    testCsv.addEntity(Entity.DOMAIN, "finance", domain("finance"));
    EntityReference inheritedDomain = ref(Entity.DOMAIN, "inheritedDomain").withInherited(true);
    EntityReference directDomain = ref(Entity.DOMAIN, "directDomain");
    List<EntityReference> existingDomains = List.of(inheritedDomain, directDomain);

    List<EntityReference> keptWhenEmpty =
        testCsv.getDomains(
            mock(CSVPrinter.class), singleRecord(testCsv, "", "", ""), 0, existingDomains);
    assertEquals(
        List.of(inheritedDomain),
        keptWhenEmpty,
        "Empty domain column must keep only inherited domains and clear direct ones");

    List<EntityReference> clearedWhenNoInherited =
        testCsv.getDomains(
            mock(CSVPrinter.class), singleRecord(testCsv, "", "", ""), 0, List.of(directDomain));
    assertNull(
        clearedWhenNoInherited,
        "Empty domain column with only direct domains must clear them (pre-existing behavior)");

    List<EntityReference> parsedWhenPresent =
        testCsv.getDomains(
            mock(CSVPrinter.class), singleRecord(testCsv, "finance", "", ""), 0, existingDomains);
    assertEquals(
        List.of("finance"),
        parsedWhenPresent.stream().map(EntityReference::getName).toList(),
        "A provided domain column must override the existing domains");

    TestCsv deadRowCsv = new TestCsv();
    assertNull(
        deadRowCsv.getDomains(
            mock(CSVPrinter.class), singleRecord(testCsv, "", "", ""), 0, existingDomains),
        "A failed row (processRecord=false) must not carry over any domains");
  }

  @Test
  void test_bulkEditInheritedDomainWithMatchingDataProductPassesRule() throws IOException {
    EntityReference inheritedDomain = ref(Entity.DOMAIN, "finance");
    DataProductImportScenario scenario =
        importTableUpdateWithInheritedDomain(inheritedDomain, inheritedDomain);

    assertEquals(0, scenario.testCsv().importResult.getNumberOfRowsFailed());
    assertEquals(1, scenario.testCsv().importResult.getNumberOfRowsPassed());
    assertEquals(ENTITY_UPDATED, scenario.testCsv().pendingCsvResults.get(scenario.csvRecord()));
    assertTrue(
        scenario.updatedEntity().getDomains() == null
            || scenario.updatedEntity().getDomains().isEmpty(),
        "Inherited domain must be dropped before persistence, not materialized as a direct domain");
  }

  @Test
  void test_bulkEditInheritedDomainWithMismatchedDataProductFailsRule() throws IOException {
    EntityReference inheritedDomain = ref(Entity.DOMAIN, "finance");
    EntityReference unrelatedDomain = ref(Entity.DOMAIN, "marketing");
    DataProductImportScenario scenario =
        importTableUpdateWithInheritedDomain(inheritedDomain, unrelatedDomain);

    assertSummary(scenario.testCsv().importResult, ApiStatus.FAILURE, 1, 0, 1);
    String failureMessage = scenario.testCsv().pendingCsvResults.get(scenario.csvRecord());
    assertNotNull(failureMessage);
    assertTrue(
        failureMessage.contains("Data Product Domain Validation"),
        "Genuine Data Product / domain mismatch must still fail: " + failureMessage);
  }

  private record DataProductImportScenario(
      TestCsv testCsv,
      CSVRecord csvRecord,
      EntityRepository<EntityInterface<?>> repository,
      Table updatedEntity) {}

  /**
   * Simulates the importer state after the fix: the entity reaching rule evaluation carries the
   * inherited domain the importer already loaded (an empty CSV domain column no longer discards it).
   * Validates that the platform rule then passes when the data product matches that domain.
   */
  @SuppressWarnings("unchecked")
  private DataProductImportScenario importTableUpdateWithInheritedDomain(
      EntityReference inheritedDomain, EntityReference dataProductDomain) throws IOException {
    EntityReference dataProductRef = ref(Entity.DATA_PRODUCT, "salesDataProduct");
    DataProduct dataProduct =
        new DataProduct()
            .withId(dataProductRef.getId())
            .withName("salesDataProduct")
            .withFullyQualifiedName("salesDataProduct")
            .withDomains(List.of(dataProductDomain));
    EntityReference resolvedInheritedDomain =
        new EntityReference()
            .withId(inheritedDomain.getId())
            .withType(Entity.DOMAIN)
            .withName(inheritedDomain.getName())
            .withFullyQualifiedName(inheritedDomain.getName())
            .withInherited(true);

    Table originalEntity =
        new Table().withId(UUID.randomUUID()).withFullyQualifiedName("service.db.schema.orders");
    Table updatedEntity =
        new Table()
            .withId(UUID.randomUUID())
            .withName("orders")
            .withFullyQualifiedName("service.db.schema.orders")
            .withDataProducts(new ArrayList<>(List.of(dataProductRef)))
            .withDomains(new ArrayList<>(List.of(resolvedInheritedDomain)));

    TestCsv testCsv = new TestCsv();
    testCsv.enableProcessing();
    testCsv.setDryRun(true);
    CSVRecord csvRecord = singleRecord(testCsv, updatedEntity.getFullyQualifiedName(), "", "");

    EntityRepository<EntityInterface<?>> repository = mock(EntityRepository.class);
    EntityRulesSettings rulesSettings =
        new EntityRulesSettings().withEntitySemantics(List.of(dataProductDomainValidationRule()));

    try (MockedStatic<Entity> entityStatic = Mockito.mockStatic(Entity.class);
        MockedStatic<SettingsCache> settingsCache = Mockito.mockStatic(SettingsCache.class);
        MockedStatic<ValidatorUtil> validatorUtil = Mockito.mockStatic(ValidatorUtil.class);
        MockedStatic<GovernanceApprovalRegistry> approvalRegistry =
            Mockito.mockStatic(GovernanceApprovalRegistry.class)) {
      // No approval workflow gates the table in this scenario.
      approvalRegistry
          .when(() -> GovernanceApprovalRegistry.gatingRules(Entity.TABLE))
          .thenReturn(List.of());
      entityStatic.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(repository);
      for (String ignoredType : List.of(Entity.USER, Entity.TEAM, Entity.PERSONA, Entity.BOT)) {
        EntityRepository<EntityInterface<?>> ignoredRepo = mock(EntityRepository.class);
        Mockito.doReturn(User.class).when(ignoredRepo).getEntityClass();
        entityStatic.when(() -> Entity.getEntityRepository(ignoredType)).thenReturn(ignoredRepo);
      }
      entityStatic.when(Entity::getSystemRepository).thenReturn(mock(SystemRepository.class));
      CollectionDAO collectionDAO = mock(CollectionDAO.class);
      CollectionDAO.EntityRelationshipDAO relationshipDAO =
          mock(CollectionDAO.EntityRelationshipDAO.class);
      EntityRelationshipRepository relationshipRepository =
          mock(EntityRelationshipRepository.class);
      entityStatic.when(Entity::getCollectionDAO).thenReturn(collectionDAO);
      entityStatic.when(Entity::getEntityRelationshipRepository).thenReturn(relationshipRepository);
      Mockito.when(collectionDAO.relationshipDAO()).thenReturn(relationshipDAO);
      Mockito.when(
              relationshipRepository.getEntityReferences(
                  Mockito.anyList(), Mockito.eq(Include.NON_DELETED)))
          .thenReturn(dataProduct.getDomains());
      settingsCache
          .when(
              () ->
                  SettingsCache.getSetting(
                      SettingsType.ENTITY_RULES_SETTINGS, EntityRulesSettings.class))
          .thenReturn(rulesSettings);
      validatorUtil.when(() -> ValidatorUtil.validate(Mockito.any())).thenReturn(null);

      Mockito.<EntityInterface<?>>when(repository.findMatchForImport(Mockito.any()))
          .thenReturn(originalEntity);

      testCsv.queueEntity(csvRecord, updatedEntity);
    }
    return new DataProductImportScenario(testCsv, csvRecord, repository, updatedEntity);
  }

  private static SemanticsRule dataProductDomainValidationRule() {
    return new SemanticsRule()
        .withName("Data Product Domain Validation")
        .withDescription("Validates that Data Products assigned to an entity match the domains.")
        .withRule(
            "{\"validateDataProductDomainMatch\":[{\"var\":\"dataProducts\"},{\"var\":\"domains\"}]}")
        .withEnabled(true)
        .withIgnoredEntities(List.of(Entity.USER, Entity.TEAM, Entity.PERSONA, Entity.BOT));
  }

  private static EntityReference ref(String type, String name) {
    return new EntityReference()
        .withId(UUID.randomUUID())
        .withType(type)
        .withName(name)
        .withFullyQualifiedName(name);
  }
}
