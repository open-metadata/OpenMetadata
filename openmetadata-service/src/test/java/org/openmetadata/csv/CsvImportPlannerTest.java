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

package org.openmetadata.csv;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVPrinter;
import org.apache.commons.csv.CSVRecord;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.type.ApiStatus;
import org.openmetadata.schema.type.csv.CsvImportResult;

/** Runs the planner on real CSV text. */
class CsvImportPlannerTest {
  private static final List<String> HEADERS =
      List.of(
          "name*",
          "displayName",
          "description",
          "owner",
          "entityType*",
          "fullyQualifiedName",
          "column.dataType");

  private static final CsvImportPlanner.Importer HIERARCHY =
      new CsvImportPlanner.Importer(List.of("entityType", "fullyQualifiedName"));

  private static final List<String> DATABASE_SERVICE_HEADERS =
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

  private static final String CURRENT_EXPORT =
      String.join(
          "\r\n",
          String.join(",", HEADERS),
          "t,,,,table,svc.db.sch.t,",
          "A_BEZ,,,,column,svc.db.sch.t.A_BEZ,VARCHAR",
          "B,,\"multi\nline \"\"quoted\"\"\",user:alice,column,svc.db.sch.t.B,INT",
          "C,'=SUM(A1),,,column,svc.db.sch.t.C,INT",
          "");

  // Saved by a German Excel: semicolons, a generated header row, renamed headers, and no
  // owner or column.dataType columns.
  private static final String SPREADSHEET_UPLOAD =
      String.join(
          "\n",
          "﻿Column1;Column2;Column3;Column4;Column5",
          "Entity Type;FQN;Name;Display Name;Description",
          "column;svc.db.sch.t.A_BEZ;A_BEZ;Bezugsquelle;",
          "column;svc.db.sch.t.B;B;;\"multi\nline \"\"quoted\"\"\"",
          "column;svc.db.sch.t.C;C;'=SUM(A1);",
          "column;svc.db.sch.t.NEW;NEW;Neu;",
          ";;;;",
          "");

  @Test
  void spreadsheetUploadIsCanonicalizedAndOnlyChangedRowsAreImported() throws Exception {
    {
      CsvImportPlan plan = plan(SPREADSHEET_UPLOAD, () -> CURRENT_EXPORT, true);

      List<CSVRecord> imported = parse(plan.csvToImport());

      assertEquals(HEADERS, imported.getFirst().toList());
      assertEquals(3, imported.size(), "header + A_BEZ + NEW; B and C are unchanged");
      assertEquals(
          List.of("A_BEZ", "Bezugsquelle", "", "", "column", "svc.db.sch.t.A_BEZ", "VARCHAR"),
          imported.get(1).toList(),
          "absent owner and column.dataType keep the stored values");
      assertEquals(
          List.of("NEW", "Neu", "", "", "column", "svc.db.sch.t.NEW", ""),
          imported.get(2).toList());
      assertEquals(2, plan.unchangedRows());
      assertEquals(4, plan.totalRows(), "the blank ';;;;' row is dropped");
    }
  }

  @Test
  void mergedResultsKeepFileOrderAndCountUnchangedRowsAsPassed() throws Exception {
    {
      CsvImportPlan plan = plan(SPREADSHEET_UPLOAD, () -> CURRENT_EXPORT, true);
      List<CSVRecord> imported = parse(plan.csvToImport());
      String pipelineCsv =
          String.join(
              "\r\n",
              "status,details," + String.join(",", HEADERS),
              "failure,Column dataType is mandatory," + String.join(",", imported.get(2).toList()),
              "success,Entity updated," + String.join(",", imported.get(1).toList()),
              "");
      CsvImportResult pipeline =
          new CsvImportResult()
              .withStatus(ApiStatus.PARTIAL_SUCCESS)
              .withNumberOfRowsProcessed(2)
              .withNumberOfRowsPassed(1)
              .withNumberOfRowsFailed(1)
              .withImportResultsCsv(pipelineCsv);

      CsvImportResult merged = plan.mergeResults(pipeline);
      List<CSVRecord> rows = parse(merged.getImportResultsCsv());

      assertEquals(
          List.of("status", "details", "svc.db.sch.t.A_BEZ", "svc.db.sch.t.B", "svc.db.sch.t.C"),
          List.of(
              rows.get(0).get(0),
              rows.get(0).get(1),
              rows.get(1).get(7),
              rows.get(2).get(7),
              rows.get(3).get(7)));
      assertEquals(List.of("success", "Entity updated"), rows.get(1).toList().subList(0, 2));
      assertEquals(List.of("success", "Entity unchanged"), rows.get(2).toList().subList(0, 2));
      assertEquals("multi\nline \"quoted\"", rows.get(2).get(4));
      assertEquals("=SUM(A1)", rows.get(3).get(3), "unchanged rows echo restored values");
      assertEquals("failure", rows.get(4).get(0));
      assertEquals(4, merged.getNumberOfRowsProcessed());
      assertEquals(3, merged.getNumberOfRowsPassed());
      assertEquals(1, merged.getNumberOfRowsFailed());
      assertEquals(ApiStatus.PARTIAL_SUCCESS, merged.getStatus());
    }
  }

  @Test
  void withoutCurrentStateEveryRowIsImportedWithItsOwnColumnsOnly() throws Exception {
    {
      CsvImportPlan plan = plan(SPREADSHEET_UPLOAD, null, true);

      List<CSVRecord> imported = parse(plan.csvToImport());

      assertEquals(
          List.of("name*", "displayName", "description", "entityType*", "fullyQualifiedName"),
          imported.getFirst().toList(),
          "absent columns stay absent, so the header check reports them");
      assertEquals(5, imported.size());
      assertEquals(0, plan.unchangedRows());
      assertFalse(plan.hasCurrentState());
    }
  }

  @Test
  void anExportWithADifferentLayoutIsNotUsedForDiffing() throws Exception {
    {
      CsvImportPlan plan = plan(CURRENT_EXPORT, () -> "name*,description\r\nx,y\r\n", true);

      assertFalse(plan.hasCurrentState());
      assertEquals(5, parse(plan.csvToImport()).size());
    }
  }

  @Test
  void reimportingTheExportUnchangedImportsNothing() throws Exception {
    {
      CsvImportPlan plan = plan(CURRENT_EXPORT, () -> CURRENT_EXPORT, true);

      assertEquals(
          List.of(HEADERS), parse(plan.csvToImport()).stream().map(r -> r.toList()).toList());
      assertEquals(4, plan.unchangedRows());
    }
  }

  @Test
  void skipUnchangedOffStillFillsAbsentColumnsButImportsEveryRow() throws Exception {
    {
      CsvImportPlan plan = plan(SPREADSHEET_UPLOAD, () -> CURRENT_EXPORT, false);

      List<CSVRecord> imported = parse(plan.csvToImport());

      assertEquals(5, imported.size());
      assertEquals("INT", imported.get(2).get(6));
      assertEquals(0, plan.unchangedRows());
      assertTrue(plan.hasCurrentState());
    }
  }

  @Test
  void anUnrecognisedHeaderPassesThroughAsCommaSeparatedRows() throws Exception {
    {
      CsvImportPlan plan = plan("Spalte A;Spalte B\nx;y\n", () -> CURRENT_EXPORT, true);

      assertFalse(plan.isPlanned());
      assertEquals("Spalte A,Spalte B\r\nx,y\r\n", plan.csvToImport());
    }
  }

  @Test
  void aPassedThroughRowKeepsTheValuesPastItsHeader() throws Exception {
    {
      CsvImportPlan plan = plan("Spalte A;Spalte B\nx;y;z\nu;v;\n", () -> CURRENT_EXPORT, true);

      assertFalse(plan.isPlanned());
      assertEquals("Spalte A,Spalte B\r\nx,y,z\r\nu,v\r\n", plan.csvToImport());
    }
  }

  @Test
  void aRowAPartialFileAddsIsBlankedAndUnknownColumnsAreNamed() throws Exception {
    {
      CsvImportPlan plan =
          plan(
              "FQN,Description,Notes\nsvc.db.sch.t.A_BEZ,x,a\nsvc.db.sch.t.NEW,y,b\n",
              () -> CURRENT_EXPORT,
              true);

      assertEquals(Set.of(3L), plan.blankedRecords(), "the export holds no row for the second");
      assertEquals(
          List.of("name", "displayName", "owner", "entityType", "column.dataType"),
          plan.blankedColumns());
      assertEquals(List.of("Notes"), plan.unclaimedHeaders());
    }
  }

  @Test
  void aFileWithEveryColumnBlanksNoRow() throws Exception {
    {
      CsvImportPlan plan =
          plan(
              String.join(",", HEADERS) + "\nNEW,,,,column,svc.db.sch.t.NEW,INT\n",
              () -> CURRENT_EXPORT,
              true);

      assertTrue(plan.blankedRecords().isEmpty());
      assertTrue(plan.unclaimedHeaders().isEmpty());
    }
  }

  @Test
  void aQuoteThatIsNeverClosedRefusesTheFileInsteadOfImportingTheRestAsOneValue() throws Exception {
    String upload = "FQN,Description\nsvc.db.sch.t.A_BEZ,\"opened\nsvc.db.sch.t.C,changed\n";

    CsvImportPlan plan = plan(upload, () -> CURRENT_EXPORT, true);

    assertTrue(plan.refusal().contains("Record 2 opens a quoted value"), plan.refusal());
    assertFalse(plan.isPlanned());
  }

  @Test
  void aRowAsWideAsTheCapFailsAlone() throws Exception {
    // 4,096 values, the last one not empty: an unquoted separator split a value this far.
    String wide = "svc.db.sch.t.C,changed" + ",".repeat(CsvRows.MAX_COLUMNS - 3) + ",x";
    String upload = "FQN,Description\nsvc.db.sch.t.A_BEZ,new\n" + wide + "\n";

    CsvImportPlan plan = plan(upload, () -> CURRENT_EXPORT, true);
    List<CSVRecord> imported = parse(plan.csvToImport());

    assertEquals(1, plan.overflowingRows());
    assertEquals(2, imported.size(), "header + A_BEZ; the wide row fails first");
    assertEquals("svc.db.sch.t.A_BEZ", imported.get(1).get(HEADERS.indexOf("fullyQualifiedName")));
  }

  @Test
  void aRecordWiderThanAnyLayoutRefusesTheFileBeforeItIsRead() throws Exception {
    CsvImportPlan plan = plan("name*\n" + ",".repeat(CsvRows.MAX_COLUMNS) + "\n", null, false);

    assertTrue(plan.refusal().contains("more than 4096 values"), plan.refusal());
    assertFalse(plan.isPlanned());
  }

  @Test
  void aQuoteInsideAnUnquotedValueDoesNotHideATooWideRecord() throws Exception {
    // A quote inside an unquoted value is a character: it opens nothing, and the count goes on.
    CsvImportPlan plan = plan("name*\nx\"" + ",".repeat(CsvRows.MAX_COLUMNS) + "\n", null, false);

    assertTrue(plan.refusal().contains("more than 4096 values"), plan.refusal());
  }

  @Test
  void aFileTheCatalogFillsPastTheLimitIsRefused() throws Exception {
    // Two columns uploaded, under the limit; each planned row is filled to the export's seven.
    String upload =
        "FQN,Description\nsvc.db.sch.t.A_BEZ,new\nsvc.db.sch.t.B,new\nsvc.db.sch.t.C,new\n";

    CsvImportPlan plan = plan(upload, () -> CURRENT_EXPORT, true, upload.length());

    assertTrue(plan.refusal().contains("Filled with the catalog's values"), plan.refusal());
    assertFalse(plan.isPlanned());
  }

  @Test
  void planningMayReEncodeAFileToAnEighthPastTheLimitButNoFurther() throws Exception {
    // Each row's empty first value is quoted and its line feed becomes CRLF: three characters more
    // per row than the upload, so the planned rows land between the limit and an eighth past it.
    List<String> rows =
        java.util.stream.IntStream.range(0, 1_000)
            .mapToObj(i -> ",,,,column,svc.db.sch.t.C" + i + ",INT")
            .toList();
    String upload = String.join(",", HEADERS) + "\n" + String.join("\n", rows) + "\n";
    long planned = 0;
    for (String row : rows) {
      planned += CsvImportPlan.encode(List.of(row.split(",", -1))).length() + 2;
    }
    long limit = upload.length();
    assertTrue(planned > limit && planned <= limit + limit / 8, planned + " against " + limit);

    assertTrue(plan(upload, null, false, limit).isPlanned(), "within the eighth");

    long tooTight = planned * 8 / 9 - 8;
    CsvImportPlan refused = plan(upload, null, false, tooTight);
    assertTrue(refused.refusal().contains("more than the import limit"), refused.refusal());
  }

  // Sorted by name in a spreadsheet: every table's column rows scattered, its own row last.
  private static final String SORTED_HIERARCHY =
      String.join(
          "\n",
          String.join(",", HEADERS),
          "a,,x,,column,svc.db.sch.t2.a,INT",
          "a,,x,,column,svc.db.sch.t1.a,INT",
          "b,,x,,column,svc.db.sch.t2.b,INT",
          "b,,x,,column,svc.db.sch.t1.b,INT",
          "t1,,x,,table,svc.db.sch.t1,",
          "t2,,x,,table,svc.db.sch.t2,",
          "");

  private static List<String> namesOf(List<CSVRecord> records) {
    int fqn = HEADERS.indexOf("fullyQualifiedName");
    return records.subList(1, records.size()).stream().map(record -> record.get(fqn)).toList();
  }

  @Test
  void aSortedHierarchyImportsEachTableWithItsColumnsRightAfterIt() throws Exception {
    CsvImportPlan plan = plan(SORTED_HIERARCHY, null, false);

    // Each table first, then its columns; tables and columns in the order the file first names
    // them.
    assertEquals(
        List.of(
            "svc.db.sch.t2",
            "svc.db.sch.t2.a",
            "svc.db.sch.t2.b",
            "svc.db.sch.t1",
            "svc.db.sch.t1.a",
            "svc.db.sch.t1.b"),
        namesOf(parse(plan.csvToImport())));
  }

  @Test
  void aHierarchyInExportOrderImportsInItsOwnOrder() throws Exception {
    String exportOrder =
        String.join(
            "\n",
            String.join(",", HEADERS),
            "t1,,x,,table,svc.db.sch.t1,",
            "b,,x,,column,svc.db.sch.t1.b,INT",
            "a,,x,,column,svc.db.sch.t1.a,INT",
            "t0,,x,,table,svc.db.sch.t0,",
            "z,,x,,column,svc.db.sch.t0.z,INT",
            "");

    CsvImportPlan plan = plan(exportOrder, null, false);

    assertEquals(
        List.of(
            "svc.db.sch.t1",
            "svc.db.sch.t1.b",
            "svc.db.sch.t1.a",
            "svc.db.sch.t0",
            "svc.db.sch.t0.z"),
        namesOf(parse(plan.csvToImport())));
  }

  @Test
  void aGroupedImportsResultsComeBackInFileOrder() throws Exception {
    CsvImportPlan plan = plan(SORTED_HIERARCHY, null, false);
    List<CSVRecord> imported = parse(plan.csvToImport());

    List<CSVRecord> merged =
        parse(plan.mergeResults(passed(HEADERS, imported)).getImportResultsCsv());

    int fqn = HEADERS.indexOf("fullyQualifiedName") + 2;
    assertEquals(
        namesOf(parse(SORTED_HIERARCHY)),
        merged.subList(1, merged.size()).stream().map(record -> record.get(fqn)).toList());
  }

  @Test
  void blankedRecordsCountRowsInImportOrder() throws Exception {
    // NEW's table u is named after t, so t's rows import first and NEW becomes record 4.
    CsvImportPlan plan =
        plan(
            "FQN,Description\nsvc.db.sch.t.A_BEZ,x\nsvc.db.sch.u.NEW,y\nsvc.db.sch.t.B,z\n",
            () -> CURRENT_EXPORT,
            true);

    assertEquals(Set.of(4L), plan.blankedRecords());
    assertEquals("svc.db.sch.u.NEW", namesOf(parse(plan.csvToImport())).get(2));
  }

  @Test
  void aStoredProcedureFollowsTheTableOfItsNameWhicheverComesFirst() throws Exception {
    List<String> tableFirst =
        List.of(
            "x,,x,,table,svc.db.sch.x,",
            "c,,x,,column,svc.db.sch.x.c,INT",
            "x,,x,,storedProcedure,svc.db.sch.x,");
    List<String> procedureFirst = List.of(tableFirst.get(2), tableFirst.get(0), tableFirst.get(1));
    int type = HEADERS.indexOf("entityType*");

    for (List<String> rows : List.of(tableFirst, procedureFirst)) {
      String upload = String.join(",", HEADERS) + "\n" + String.join("\n", rows) + "\n";
      List<CSVRecord> imported = parse(plan(upload, null, false).csvToImport());

      assertEquals(
          List.of("table", "column", "storedProcedure"),
          imported.subList(1, imported.size()).stream().map(r -> r.get(type)).toList(),
          rows.toString());
    }
  }

  // Past the rows read for the header, a malformed record is found by the pass over the rows.
  private static final String FIVE_ROWS = "svc.db.sch.t.A_BEZ,x\n".repeat(5);

  @Test
  void aQuoteNeverClosedBelowTheHeaderRowsRefusesTheFile() throws Exception {
    CsvImportPlan plan =
        plan(
            "FQN,Description\n" + FIVE_ROWS + "svc.db.sch.t.C,\"opened\nsvc.db.sch.t.B,y\n",
            () -> CURRENT_EXPORT,
            true);

    assertTrue(plan.refusal().contains("Record 7 opens a quoted value"), plan.refusal());
    assertFalse(plan.isPlanned());
  }

  @Test
  void aQuoteNeverClosedInAFileWhoseHeaderMatchesNothingRefusesTheFile() throws Exception {
    CsvImportPlan plan =
        plan("a,b\n" + "x,y\n".repeat(5) + "z,\"opened\nw,v\n", () -> CURRENT_EXPORT, true);

    assertTrue(plan.refusal().contains("Record 7 opens a quoted value"), plan.refusal());
  }

  @Test
  void aTooWideRecordBelowTheHeaderRowsRefusesTheFile() throws Exception {
    CsvImportPlan plan =
        plan(
            "FQN,Description\n" + FIVE_ROWS + "x" + ",".repeat(CsvRows.MAX_COLUMNS) + "\n",
            () -> CURRENT_EXPORT,
            true);

    assertTrue(plan.refusal().contains("Record 7 has more than"), plan.refusal());
  }

  @Test
  void aFileAnotherLayoutClaimsMoreOfIsRefused() throws Exception {
    // A schema's recursive export carries every header of the schema's own layout, and more.
    List<String> schemaHeaders = DATABASE_SERVICE_HEADERS.subList(0, 12);
    String upload =
        String.join(",", DATABASE_SERVICE_HEADERS) + "\nt,,,,,,,,,,,,table,svc.db.sch.t,,,,,,\n";
    {
      Path file = uploadFile(upload);
      CsvImportPlan plan =
          CsvImportPlanner.plan(
              new CsvImportPlanner.Request(
                  file,
                  schemaHeaders,
                  null,
                  false,
                  new CsvImportPlanner.Importer(List.of("name")),
                  Map.of("databaseSchema", schemaHeaders, "entity", DATABASE_SERVICE_HEADERS)));

      assertTrue(
          plan.refusal().contains("recursive database, schema or service CSV"), plan.refusal());
    }
  }

  @Test
  void aFileWithAnotherLayoutsExactHeaderIsRefusedEvenWhenItsColumnsTie() throws Exception {
    // A database service's export carries 10 of a database's 12 columns, and no others.
    List<String> serviceHeaders =
        List.of(
            "name*",
            "displayName",
            "description",
            "owner",
            "tags",
            "glossaryTerms",
            "tiers",
            "certification",
            "domains",
            "extension");
    List<String> databaseHeaders = DATABASE_SERVICE_HEADERS.subList(0, 12);
    {
      Path file = uploadFile(String.join(",", serviceHeaders) + "\ndb,,,,,,,,,\n");
      CsvImportPlan plan =
          CsvImportPlanner.plan(
              new CsvImportPlanner.Request(
                  file,
                  databaseHeaders,
                  null,
                  false,
                  new CsvImportPlanner.Importer(List.of("name")),
                  Map.of("database", databaseHeaders, "databaseService", serviceHeaders)));

      assertTrue(plan.refusal().contains("a database service CSV"), plan.refusal());
    }
  }

  @Test
  void theImportsOwnHeaderIsPlannedWhenAnotherLayoutSharesIt() throws Exception {
    // A database and a schema write the same header; each imports the other's file, as before.
    List<String> schemaHeaders = DATABASE_SERVICE_HEADERS.subList(0, 12);
    {
      Path file = uploadFile(String.join(",", schemaHeaders) + "\nt,,,,,,,,,,,\n");
      CsvImportPlan plan =
          CsvImportPlanner.plan(
              new CsvImportPlanner.Request(
                  file,
                  schemaHeaders,
                  null,
                  false,
                  new CsvImportPlanner.Importer(List.of("name")),
                  Map.of("database", schemaHeaders, "databaseSchema", schemaHeaders)));

      assertEquals(null, plan.refusal());
    }
  }

  @Test
  void aFileWithoutTheColumnThatIdentifiesItsRowsIsRefused() throws Exception {
    {
      CsvImportPlan plan = plan("name,description\nt,x\n", () -> CURRENT_EXPORT, true);

      assertEquals(
          "The file has no fullyQualifiedName column, which identifies each row.", plan.refusal());
    }
  }

  @Test
  void identicalExportRowsAreOneEntry() throws Exception {
    // An export lists a user once for each team of the hierarchy the user is in.
    String duplicated =
        CURRENT_EXPORT.replace(
            "C,'=SUM(A1),,,column,svc.db.sch.t.C,INT\r\n",
            "C,'=SUM(A1),,,column,svc.db.sch.t.C,INT\r\nC,'=SUM(A1),,,column,svc.db.sch.t.C,INT\r\n");
    {
      CsvImportPlan plan =
          plan("FQN,Description\nsvc.db.sch.t.C,changed\n", () -> duplicated, true);

      assertEquals(0, plan.ambiguousRows());
      assertTrue(plan.csvToImport().contains("changed"));
    }
  }

  @Test
  void valuesUnderABlankHeaderAreNamed() throws Exception {
    {
      CsvImportPlan plan =
          plan("FQN,,Description,\nsvc.db.sch.t.C,lost edit,x,\n", () -> CURRENT_EXPORT, true);

      assertEquals(List.of("column 2 (no header)"), plan.unclaimedHeaders());
    }
  }

  @Test
  void aRowBothAmbiguousAndTooWideFailsOnce() throws Exception {
    String export = CURRENT_EXPORT + "C2,,,,column,svc.db.sch.t.C,BIGINT\r\n";
    {
      CsvImportPlan plan = plan("FQN,Description\nsvc.db.sch.t.C,a,b\n", () -> export, true);

      assertEquals(1, plan.failedRows());
    }
  }

  @Test
  void theFullTwentyColumnServiceLayoutIsDiffed() throws Exception {
    List<String> headers = DATABASE_SERVICE_HEADERS;
    String export =
        String.join(",", headers)
            + "\r\nA,,,,,,Tier.Tier3,,,,,,column,s.d.sc.t.A,varchar(20),VARCHAR,,20,,"
            + "\r\nB,,,,,,,,,,,,column,s.d.sc.t.B,int,INT,,,,\r\n";
    String upload =
        "Entity Type;FQN;Name;Display Name\ncolumn;s.d.sc.t.A;A;Anzeige\ncolumn;s.d.sc.t.B;B;\n";
    {
      Path file = uploadFile(upload);
      CsvImportPlan plan =
          CsvImportPlanner.plan(
              new CsvImportPlanner.Request(file, headers, () -> export, true, HIERARCHY));

      List<CSVRecord> imported = parse(plan.csvToImport());

      assertTrue(plan.hasCurrentState());
      assertEquals(1, plan.unchangedRows());
      assertEquals(
          List.of(
              "A",
              "Anzeige",
              "",
              "",
              "",
              "",
              "Tier.Tier3",
              "",
              "",
              "",
              "",
              "",
              "column",
              "s.d.sc.t.A",
              "varchar(20)",
              "VARCHAR",
              "",
              "20",
              "",
              ""),
          imported.get(1).toList());
    }
  }

  @Test
  void aFileWithOnlyTheNameAndOneEditedColumnUpdatesJustThatColumn() throws Exception {
    // Columns in any order; no entityType, name, owner or dataType.
    String upload =
        String.join(
            "\n",
            "Description;FQN",
            "Neue Beschreibung;svc.db.sch.t.A_BEZ",
            "\"multi\nline \"\"quoted\"\"\";svc.db.sch.t.B",
            "");
    {
      CsvImportPlan plan = plan(upload, () -> CURRENT_EXPORT, true);

      List<CSVRecord> imported = parse(plan.csvToImport());

      assertEquals(HEADERS, imported.getFirst().toList());
      assertEquals(2, imported.size(), "only A_BEZ changed; B's description is as stored");
      assertEquals(
          List.of("A_BEZ", "", "Neue Beschreibung", "", "column", "svc.db.sch.t.A_BEZ", "VARCHAR"),
          imported.get(1).toList());
      assertEquals(1, plan.unchangedRows());
    }
  }

  @Test
  void aKeyTheCatalogHoldsTwiceFailsAndNamesTheColumnThatWouldChoose() throws Exception {
    String export = CURRENT_EXPORT + "t2,,,,storedProcedure,svc.db.sch.t.A_BEZ,\r\n";
    {
      CsvImportPlan plan =
          plan("FQN,Description\nsvc.db.sch.t.A_BEZ,x\nsvc.db.sch.t.C,y\n", () -> export, true);
      List<CSVRecord> imported = parse(plan.csvToImport());

      assertEquals(
          List.of("svc.db.sch.t.C"),
          imported.stream().skip(1).map(row -> row.get(5)).toList(),
          "neither entry is guessed, so neither is changed or has its absent columns cleared");
      assertEquals(1, plan.ambiguousRows());
      assertEquals(1, plan.skippedRows());

      CsvImportResult merged = plan.mergeResults(passed(HEADERS, imported));
      List<CSVRecord> rows = parse(merged.getImportResultsCsv());

      assertEquals("failure", rows.get(1).get(0));
      assertTrue(
          rows.get(1)
              .get(1)
              .contains(
                  "2 entries in the catalog match this row; add the entityType column to choose one"),
          rows.get(1).get(1));
      assertEquals("svc.db.sch.t.A_BEZ", rows.get(1).get(7));
      assertEquals("success", rows.get(2).get(0));
      assertEquals(ApiStatus.PARTIAL_SUCCESS, merged.getStatus());
      assertEquals(2, merged.getNumberOfRowsProcessed());
      assertEquals(1, merged.getNumberOfRowsFailed());
    }
  }

  @Test
  void anExploreExportWithTableColumnRowsImportsAsColumns() throws Exception {
    // Headers and entity types as Explore writes them, saved by Excel with semicolons.
    String upload =
        "Entity Type;Service Name;FQN;Name;Display Name;Description;Owners;Tier\r\n"
            + "tableColumn;svc;svc.db.sch.t.A_BEZ;A_BEZ;Bezugsquelle;;;\r\n"
            + "tableColumn;svc;svc.db.sch.t.C;C;'=SUM(A1);;;\r\n";
    {
      CsvImportPlan plan = plan(upload, () -> CURRENT_EXPORT, true);

      List<CSVRecord> imported = parse(plan.csvToImport());

      assertEquals(2, imported.size(), "C is unchanged once tableColumn reads as column");
      assertEquals(
          List.of("A_BEZ", "Bezugsquelle", "", "", "column", "svc.db.sch.t.A_BEZ", "VARCHAR"),
          imported.get(1).toList());
    }
  }

  @Test
  void aColumnRowIsComparedOnlyOnTheCellsAColumnImportWrites() throws Exception {
    String export =
        String.join(",", DATABASE_SERVICE_HEADERS)
            + "\r\nt,,,user:alice,,,Tier.Tier1,,,,,,table,s.d.sc.t,,,,,,"
            + "\r\nA,,,,,,,,,,,,column,s.d.sc.t.A,varchar(20),VARCHAR,,20,,"
            + "\r\nB,,Kept,,,,,,,,,,column,s.d.sc.t.B,int,INT,,,,\r\n";
    // As Explore writes it: the table's owner and tier repeated on its column rows, and a
    // column name in another case. Only the table's owner and B's description are edits.
    String upload =
        "Entity Type;FQN;Name;Description;Owners;Tier\n"
            + "table;s.d.sc.t;t;;user:bob;Tier.Tier1\n"
            + "tableColumn;s.d.sc.t.A;a;;user:alice;Tier.Tier1\n"
            + "tableColumn;s.d.sc.t.B;B;Changed;user:alice;Tier.Tier1\n";
    {
      CsvImportPlan plan =
          planDatabaseService(upload, export, EntityCsv.COLUMN_ROW_UPDATABLE_HEADERS);
      CsvImportPlan comparingEveryCell = planDatabaseService(upload, export, Map.of());

      List<String> importedFqns =
          parse(plan.csvToImport()).stream().skip(1).map(row -> row.get(13)).toList();

      assertEquals(List.of("s.d.sc.t", "s.d.sc.t.B"), importedFqns);
      assertEquals(1, plan.unchangedRows(), "A differs only in cells a column import ignores");
      assertEquals(0, comparingEveryCell.unchangedRows());
    }
  }

  private static CsvImportPlan planDatabaseService(
      String upload, String export, Map<String, Set<String>> updatable) throws IOException {
    Path file = uploadFile(upload);
    return CsvImportPlanner.plan(
        new CsvImportPlanner.Request(
            file,
            DATABASE_SERVICE_HEADERS,
            () -> export,
            true,
            new CsvImportPlanner.Importer(HIERARCHY.keyHeaders(), updatable)));
  }

  @Test
  void aFlatFileWithoutItsParentColumnMatchesUniqueNamesAndFailsAmbiguousOnes() throws Exception {
    List<String> glossaryHeaders = List.of("parent", "name*", "description", "owner");
    String export =
        "parent,name*,description,owner\r\n"
            + "Finance,revenue,Money in,user:alice\r\n"
            + "Finance,margin,Kept,\r\n"
            + "Sales,margin,Also kept,\r\n";
    String upload = "Description;Name\nMoney earned;revenue\nAmbiguous;margin\nNew;fresh\n";
    {
      Path file = uploadFile(upload);
      CsvImportPlan plan =
          CsvImportPlanner.plan(
              new CsvImportPlanner.Request(
                  file,
                  glossaryHeaders,
                  () -> export,
                  true,
                  new CsvImportPlanner.Importer(List.of("parent", "name"))));

      List<CSVRecord> imported = parse(plan.csvToImport());

      assertEquals(
          List.of("Finance", "revenue", "Money earned", "user:alice"),
          imported.get(1).toList(),
          "a unique name picks up its parent and owner");
      assertEquals(List.of("", "fresh", "New", ""), imported.get(2).toList());
      assertEquals(3, imported.size(), "a name held twice reaches neither term");

      CsvImportResult merged = plan.mergeResults(passed(glossaryHeaders, imported));
      List<CSVRecord> rows = parse(merged.getImportResultsCsv());

      assertEquals(
          List.of("revenue", "margin", "fresh"),
          rows.stream().skip(1).map(row -> row.get(3)).toList(),
          "the failed row is back in file order");
      assertEquals("failure", rows.get(2).get(0));
      assertTrue(rows.get(2).get(1).contains("add the parent column"), rows.get(2).get(1));
      assertEquals(List.of("", "margin", "Ambiguous", ""), rows.get(2).toList().subList(2, 6));
    }
  }

  @Test
  void testCasesThatShareANameAreMatchedByTheEntityTheyTest() throws Exception {
    List<String> testCaseHeaders = List.of("name*", "description", "entityFQN*");
    String export =
        "name*,description,entityFQN*\r\n"
            + "null_check,Orders id,s.d.sc.orders.id\r\n"
            + "null_check,Users id,s.d.sc.users.id\r\n";
    String upload = "Name;Entity FQN;Description\nnull_check;s.d.sc.users.id;Users key\n";
    {
      Path file = uploadFile(upload);
      CsvImportPlan plan =
          CsvImportPlanner.plan(
              new CsvImportPlanner.Request(
                  file,
                  testCaseHeaders,
                  () -> export,
                  true,
                  new CsvImportPlanner.Importer(List.of("entityFQN", "name"))));

      assertEquals(0, plan.ambiguousRows(), "the entity tells the two null_check tests apart");
      assertEquals(
          List.of("null_check", "Users key", "s.d.sc.users.id"),
          parse(plan.csvToImport()).get(1).toList());
    }
  }

  @Test
  void aLayoutItsImporterDoesNotDescribeIsNotCompared() throws Exception {
    {
      Path file =
          uploadFile(String.join(",", HEADERS) + "\nC,'=SUM(A1),,,column,svc.db.sch.t.C,INT\n");
      CsvImportPlan plan =
          CsvImportPlanner.plan(
              new CsvImportPlanner.Request(
                  file,
                  HEADERS,
                  () -> CURRENT_EXPORT,
                  true,
                  CsvImportPlanner.Importer.NOT_COMPARED));

      assertFalse(plan.hasCurrentState());
      assertEquals(0, plan.unchangedRows(), "an unchanged row still goes to the pipeline");
      assertEquals(2, parse(plan.csvToImport()).size());
    }
  }

  @Test
  void aRowWithMoreValuesThanTheHeaderFailsInsteadOfImportingCutShort() throws Exception {
    // Far below the header, an unquoted comma splits a value.
    StringBuilder upload = new StringBuilder("FQN,Description\n");
    for (int i = 0; i < 25_000; i++) {
      upload.append("svc.db.sch.t.N").append(i).append(",new\n");
    }
    upload.append("svc.db.sch.t.C,Amount, in USD\n");
    {
      CsvImportPlan plan = plan(upload.toString(), () -> CURRENT_EXPORT, true);
      List<CSVRecord> imported = parse(plan.csvToImport());

      assertEquals(1, plan.overflowingRows());
      assertEquals(
          List.of(),
          imported.stream().filter(row -> row.get(5).equals("svc.db.sch.t.C")).toList(),
          "the cut-short row never reaches the pipeline");

      CsvImportResult merged = plan.mergeResults(passed(HEADERS, imported));
      CSVRecord failed = parse(merged.getImportResultsCsv()).getLast();

      assertEquals("failure", failed.get(0));
      assertTrue(
          failed.get(1).contains("Field count 3 does not match the expected field count of 2"),
          failed.get(1));
      assertEquals(1, merged.getNumberOfRowsFailed());
    }
  }

  @Test
  void withoutSkippingARowEqualToTheCatalogReportsItsPipelineResult() throws Exception {
    // A non-admin's import: rows are compared to fill absent columns, but none is skipped.
    String export = CURRENT_EXPORT + "t2,,,,storedProcedure,svc.db.sch.t.A_BEZ,\r\n";
    {
      CsvImportPlan plan =
          plan("FQN,Description\nsvc.db.sch.t.A_BEZ,x\nsvc.db.sch.t.C,\n", () -> export, false);
      List<CSVRecord> imported = parse(plan.csvToImport());

      CsvImportResult merged = plan.mergeResults(passed(HEADERS, imported));
      List<CSVRecord> rows = parse(merged.getImportResultsCsv());

      assertEquals(3, rows.size(), "one result row per uploaded row");
      assertEquals("failure", rows.get(1).get(0));
      assertEquals(
          List.of("success", "Entity updated", "svc.db.sch.t.C"),
          List.of(rows.get(2).get(0), rows.get(2).get(1), rows.get(2).get(7)),
          "the equal row went through the pipeline, so its result is the pipeline's");
    }
  }

  // The pipeline's result when every row it was given passed.
  private static CsvImportResult passed(List<String> headers, List<CSVRecord> imported)
      throws IOException {
    StringWriter csv = new StringWriter();
    try (CSVPrinter printer = new CSVPrinter(csv, CSVFormat.DEFAULT)) {
      printer.printRecord(Stream.concat(Stream.of("status", "details"), headers.stream()).toList());
      for (CSVRecord row : imported.subList(1, imported.size())) {
        printer.printRecord(
            Stream.concat(Stream.of("success", "Entity updated"), row.toList().stream()).toList());
      }
    }
    int rows = imported.size() - 1;
    return new CsvImportResult()
        .withStatus(ApiStatus.SUCCESS)
        .withNumberOfRowsProcessed(rows)
        .withNumberOfRowsPassed(rows)
        .withNumberOfRowsFailed(0)
        .withImportResultsCsv(csv.toString());
  }

  private static CsvImportPlan plan(
      String upload, CsvImportPlanner.CurrentState current, boolean skipUnchanged)
      throws IOException {
    return plan(upload, current, skipUnchanged, 0);
  }

  private static CsvImportPlan plan(
      String upload, CsvImportPlanner.CurrentState current, boolean skipUnchanged, long limit)
      throws IOException {
    Path file = uploadFile(upload);
    return CsvImportPlanner.plan(
        new CsvImportPlanner.Request(
            file, HEADERS, current, skipUnchanged, HIERARCHY, Map.of(), limit));
  }

  private static List<CSVRecord> parse(String csv) throws IOException {
    return CSVFormat.DEFAULT.parse(new StringReader(csv)).getRecords();
  }

  private static Path uploadFile(String upload) throws IOException {
    Path file = Files.createTempFile("csv-import-planner-test-", ".csv");
    file.toFile().deleteOnExit();
    Files.writeString(file, upload);
    return file;
  }
}
