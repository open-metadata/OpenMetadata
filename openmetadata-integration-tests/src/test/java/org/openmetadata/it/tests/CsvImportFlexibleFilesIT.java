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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.bootstrap.SharedEntities;
import org.openmetadata.it.util.ChangeEventLog;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.data.CreateChart;
import org.openmetadata.schema.api.data.CreateDashboard;
import org.openmetadata.schema.api.data.CreateDashboardDataModel;
import org.openmetadata.schema.api.data.CreateDashboardDataModel.DashboardServiceType;
import org.openmetadata.schema.api.data.CreateDatabase;
import org.openmetadata.schema.api.data.CreateDatabaseSchema;
import org.openmetadata.schema.api.data.CreateGlossary;
import org.openmetadata.schema.api.data.CreateGlossaryTerm;
import org.openmetadata.schema.api.data.CreatePipeline;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.services.CreateDashboardService;
import org.openmetadata.schema.api.services.CreateDatabaseService;
import org.openmetadata.schema.api.services.CreateDatabaseService.DatabaseServiceType;
import org.openmetadata.schema.api.services.CreatePipelineService;
import org.openmetadata.schema.api.services.CreatePipelineService.PipelineServiceType;
import org.openmetadata.schema.api.services.DatabaseConnection;
import org.openmetadata.schema.api.teams.CreateTeam;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.data.Chart;
import org.openmetadata.schema.entity.data.Dashboard;
import org.openmetadata.schema.entity.data.DashboardDataModel;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.data.Pipeline;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.services.DashboardService;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.services.PipelineService;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.services.connections.dashboard.MetabaseConnection;
import org.openmetadata.schema.services.connections.database.PostgresConnection;
import org.openmetadata.schema.services.connections.pipeline.AirflowConnection;
import org.openmetadata.schema.type.ApiStatus;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnConstraint;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.DashboardConnection;
import org.openmetadata.schema.type.DataModelType;
import org.openmetadata.schema.type.PipelineConnection;
import org.openmetadata.schema.type.TableConstraint;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.Task;
import org.openmetadata.schema.type.csv.CsvImportResult;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.services.EntityServiceBase;
import org.openmetadata.service.Entity;

/**
 * CSV imports of the files people actually upload: saved by a spreadsheet (semicolons, a generated
 * header row, retitled headers), carrying only the key and the columns being changed, in any column
 * order — for a database service, for services without a database hierarchy, and for a glossary.
 * See ADR:2026-12-03-csv-import-runs-through-duckdb.
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
public class CsvImportFlexibleFilesIT {
  private static final String UNCHANGED = "Entity unchanged";

  @Test
  void partialSpreadsheetFileChangesOnlyItsColumnsAndKeepsConstraints(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    DatabaseService service = databaseService(ns);
    Table table = constrainedTable(ns, service);
    String email = table.getFullyQualifiedName() + ".email";
    long since = System.currentTimeMillis();

    // As Excel saves it: a generated row above the header, retitled headers in another order,
    // semicolons, no name, owner, tags or column.dataType.
    String upload =
        String.join(
            "\r\n",
            "Column1;Column2;Column3",
            "Description;FQN;Entity Type",
            "Neue Beschreibung der E-Mail;" + email + ";tableColumn",
            "Bestellungen;" + table.getFullyQualifiedName() + ";table",
            "");
    CsvImportResult result = importCsv(admin.databaseServices(), service, upload, true);

    assertEquals(ApiStatus.SUCCESS, result.getStatus(), result.getImportResultsCsv());
    Table reloaded =
        admin.tables().getByName(table.getFullyQualifiedName(), "columns,tags,tableConstraints");
    Column emailColumn = column(reloaded, "email");
    assertEquals("Bestellungen", reloaded.getDescription());
    assertEquals("Neue Beschreibung der E-Mail", emailColumn.getDescription());
    assertEquals(ColumnDataType.VARCHAR, emailColumn.getDataType());
    assertEquals(255, emailColumn.getDataLength());
    assertTrue(
        emailColumn.getTags().stream()
            .map(TagLabel::getTagFQN)
            .anyMatch(SharedEntities.get().PERSONAL_DATA_TAG_LABEL.getTagFQN()::equals),
        "the column's tag is kept: the file had no tags column");
    assertEquals(ColumnConstraint.NOT_NULL, column(reloaded, "id").getConstraint());
    assertEquals(table.getTableConstraints(), reloaded.getTableConstraints());
    assertEquals("Order identifier", column(reloaded, "id").getDescription());
    // The column edit, written as one patch of its table, is recorded as a change event.
    ChangeEventLog.awaitUpdateAuthor(
        Entity.TABLE, table.getId(), "columns.email.description", since);
  }

  @Test
  void reimportedExportSkipsUnchangedRowsAndABadRowFailsAlone(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    DatabaseService service = databaseService(ns);
    Table table = constrainedTable(ns, service);
    String exported = admin.databaseServices().exportCsv(service.getFullyQualifiedName(), true);
    String tableRow = ",table," + table.getFullyQualifiedName() + ",";
    String idRow = ",column," + table.getFullyQualifiedName() + ".id,";
    String edited =
        exported
            .lines()
            .map(
                line -> line.contains(idRow) ? line.replace("Order identifier", "Order key") : line)
            // An owner that does not exist fails this row, and only this row.
            .map(line -> line.contains(tableRow) ? withCell(line, 3, "team:NoSuchTeam") : line)
            .reduce("", (csv, line) -> csv + line + "\r\n");

    CsvImportResult result = importCsv(admin.databaseServices(), service, edited, true);

    assertEquals(ApiStatus.PARTIAL_SUCCESS, result.getStatus(), result.getImportResultsCsv());
    assertEquals(1, result.getNumberOfRowsFailed(), result.getImportResultsCsv());
    assertTrue(result.getImportResultsCsv().contains(UNCHANGED), result.getImportResultsCsv());
    assertEquals(
        "Order key",
        column(admin.tables().getByName(table.getFullyQualifiedName(), "columns"), "id")
            .getDescription());
  }

  @Test
  void editingOnlyATableKeepsTheTagsOfItsSkippedColumns(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    DatabaseService service = databaseService(ns);
    Table table = constrainedTable(ns, service);
    String exported = admin.databaseServices().exportCsv(service.getFullyQualifiedName(), true);
    String tableRow = ",table," + table.getFullyQualifiedName() + ",";
    String edited =
        exported
            .lines()
            .map(line -> line.contains(tableRow) ? withCell(line, 2, "Bestellungen") : line)
            .reduce("", (csv, line) -> csv + line + "\r\n");

    CsvImportResult result = importCsv(admin.databaseServices(), service, edited, true);

    assertEquals(ApiStatus.SUCCESS, result.getStatus(), result.getImportResultsCsv());
    Table reloaded = admin.tables().getByName(table.getFullyQualifiedName(), "columns,tags");
    assertEquals("Bestellungen", reloaded.getDescription());
    assertTrue(
        column(reloaded, "email").getTags().stream()
            .map(TagLabel::getTagFQN)
            .anyMatch(SharedEntities.get().PERSONAL_DATA_TAG_LABEL.getTagFQN()::equals),
        "the column rows were skipped as unchanged, so the table's write must keep their tags");
  }

  @Test
  void aChartAndADashboardWithTheSameNameAreEditedApart(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    DashboardService service = dashboardService(ns);
    // Metabase names charts and dashboards by their numeric ids, so the two share a name.
    String name = ns.shortPrefix("42");
    Chart chart =
        admin
            .charts()
            .create(new CreateChart().withName(name).withService(service.getFullyQualifiedName()));
    Dashboard dashboard =
        admin
            .dashboards()
            .create(
                new CreateDashboard().withName(name).withService(service.getFullyQualifiedName()));
    assertEquals(chart.getFullyQualifiedName(), dashboard.getFullyQualifiedName());

    String upload =
        String.join(
            "\n",
            "fullyQualifiedName;description;entityType",
            chart.getFullyQualifiedName() + ";Revenue chart;chart",
            dashboard.getFullyQualifiedName() + ";Revenue dashboard;dashboard",
            "");
    CsvImportResult result = importCsv(admin.dashboardServices(), service, upload, false);

    assertEquals(ApiStatus.SUCCESS, result.getStatus(), result.getImportResultsCsv());
    assertEquals(
        "Revenue chart", admin.charts().getByName(chart.getFullyQualifiedName()).getDescription());
    assertEquals(
        "Revenue dashboard",
        admin.dashboards().getByName(dashboard.getFullyQualifiedName()).getDescription());
  }

  @Test
  void aBadRowInATableImportFailsAloneAndTheRowsAroundItAreWritten(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Table table = constrainedTable(ns, databaseService(ns));
    // The table importer applies every row to the one table and writes it as one patch.
    String upload =
        String.join(
            "\n",
            "column.name,column.description,column.dataType",
            "id,Order key,BIGINT",
            "broken,Not a type,varchar",
            "email,Customer email,VARCHAR",
            "");

    CsvImportResult result =
        JsonUtils.readValue(
            admin.tables().importCsv(table.getFullyQualifiedName(), upload, false),
            CsvImportResult.class);

    assertEquals(ApiStatus.PARTIAL_SUCCESS, result.getStatus(), result.getImportResultsCsv());
    assertEquals(1, result.getNumberOfRowsFailed(), result.getImportResultsCsv());
    assertTrue(
        result.getImportResultsCsv().contains("Invalid dataType 'varchar' for column: broken"),
        result.getImportResultsCsv());
    Table reloaded = admin.tables().getByName(table.getFullyQualifiedName(), "columns");
    assertEquals("Order key", column(reloaded, "id").getDescription());
    assertEquals("Customer email", column(reloaded, "email").getDescription());
    assertEquals(2, reloaded.getColumns().size(), "the bad row added no column");
  }

  @Test
  void aMisspelledColumnInAPartialTableFileFailsAloneEvenAsTheLastRow(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Table table = constrainedTable(ns, databaseService(ns));
    // Without column.dataType the misspelled name reads as a new column with no type.
    String upload =
        String.join(
            "\n",
            "column.name,column.description",
            "id,Order key",
            "email,Customer email",
            "emial,Customer email",
            "");

    CsvImportResult result =
        JsonUtils.readValue(
            admin.tables().importCsv(table.getFullyQualifiedName(), upload, false),
            CsvImportResult.class);

    assertEquals(ApiStatus.PARTIAL_SUCCESS, result.getStatus(), result.getImportResultsCsv());
    assertEquals(3, result.getNumberOfRowsProcessed(), result.getImportResultsCsv());
    assertEquals(2, result.getNumberOfRowsPassed(), result.getImportResultsCsv());
    assertEquals(1, result.getNumberOfRowsFailed(), result.getImportResultsCsv());
    assertTrue(result.getImportResultsCsv().contains("emial"), result.getImportResultsCsv());
    Table reloaded = admin.tables().getByName(table.getFullyQualifiedName(), "columns");
    assertEquals("Order key", column(reloaded, "id").getDescription());
    assertEquals("Customer email", column(reloaded, "email").getDescription());
    assertEquals(2, reloaded.getColumns().size(), "the misspelled row added no column");
  }

  @Test
  void aColumnAddedByAPartialTableFileGoesAfterTheOthers(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    DatabaseSchema schema = schema(ns, databaseService(ns));
    Table table =
        admin
            .tables()
            .create(
                new CreateTable()
                    .withName(ns.shortPrefix("positions"))
                    .withDatabaseSchema(schema.getFullyQualifiedName())
                    .withColumns(
                        List.of(
                            positioned("first", 1),
                            positioned("second", 2),
                            positioned("third", 3))));
    // The second row of the file, yet the new column is the table's fourth.
    String upload =
        String.join(
            "\n",
            "column.name,column.description,column.dataType",
            "third,Third column,INT",
            "fourth,Added from the file,INT",
            "");

    CsvImportResult result =
        JsonUtils.readValue(
            admin.tables().importCsv(table.getFullyQualifiedName(), upload, false),
            CsvImportResult.class);

    assertEquals(ApiStatus.SUCCESS, result.getStatus(), result.getImportResultsCsv());
    Table reloaded = admin.tables().getByName(table.getFullyQualifiedName(), "columns");
    assertEquals(1, column(reloaded, "first").getOrdinalPosition());
    assertEquals(2, column(reloaded, "second").getOrdinalPosition());
    assertEquals(3, column(reloaded, "third").getOrdinalPosition());
    assertEquals(4, column(reloaded, "fourth").getOrdinalPosition());
    assertEquals("Added from the file", column(reloaded, "fourth").getDescription());
  }

  @Test
  void dashboardServiceAssetsAndDataModelColumnsRoundTrip(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    DashboardService service = dashboardService(ns);
    Chart chart =
        admin
            .charts()
            .create(
                new CreateChart()
                    .withName(ns.shortPrefix("chart"))
                    .withService(service.getFullyQualifiedName()));
    Dashboard dashboard =
        admin
            .dashboards()
            .create(
                new CreateDashboard()
                    .withName(ns.shortPrefix("dashboard"))
                    .withService(service.getFullyQualifiedName())
                    .withCharts(List.of(chart.getFullyQualifiedName())));
    DashboardDataModel model =
        admin
            .dashboardDataModels()
            .create(
                new CreateDashboardDataModel()
                    .withName(ns.shortPrefix("model"))
                    .withService(service.getFullyQualifiedName())
                    .withDataModelType(DataModelType.MetabaseDataModel)
                    .withColumns(
                        List.of(new Column().withName("amount").withDataType(ColumnDataType.INT))));
    String amount = model.getFullyQualifiedName() + ".amount";

    String exported = admin.dashboardServices().exportCsv(service.getFullyQualifiedName());
    assertTrue(exported.contains(",chart," + chart.getFullyQualifiedName()), exported);
    assertTrue(exported.contains(",dashboardDataModel.column," + amount), exported);

    String upload =
        String.join(
            "\n",
            "fullyQualifiedName;description;entityType",
            dashboard.getFullyQualifiedName() + ";Weekly revenue;dashboard",
            amount + ";Order amount in EUR;dashboardDataModel.column",
            service.getFullyQualifiedName() + ".missing;Nope;dashboard",
            "other_service.thing;Nope;dashboard",
            "");
    CsvImportResult result = importCsv(admin.dashboardServices(), service, upload, false);

    assertEquals(ApiStatus.PARTIAL_SUCCESS, result.getStatus(), result.getImportResultsCsv());
    assertEquals(2, result.getNumberOfRowsFailed(), result.getImportResultsCsv());
    assertEquals(
        "Weekly revenue",
        admin.dashboards().getByName(dashboard.getFullyQualifiedName()).getDescription());
    assertEquals(
        "Order amount in EUR",
        admin
            .dashboardDataModels()
            .getByName(model.getFullyQualifiedName(), "columns")
            .getColumns()
            .getFirst()
            .getDescription());
  }

  @Test
  void pipelineTasksCanBeDescribedFromCsv(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    PipelineService service =
        ns.trackRoot(
            Entity.PIPELINE_SERVICE,
            admin
                .pipelineServices()
                .create(
                    new CreatePipelineService()
                        .withName(ns.prefix("csv_pipelines"))
                        .withServiceType(PipelineServiceType.Airflow)
                        .withConnection(
                            new PipelineConnection()
                                .withConfig(
                                    new AirflowConnection()
                                        .withHostPort(URI.create("http://localhost:8080"))))));
    Pipeline pipeline =
        admin
            .pipelines()
            .create(
                new CreatePipeline()
                    .withName(ns.shortPrefix("etl"))
                    .withService(service.getFullyQualifiedName())
                    .withTasks(List.of(new Task().withName("extract"))));

    String upload =
        "FQN,Description,Entity Type\n"
            + pipeline.getFullyQualifiedName()
            + ".extract,Pulls orders from the ERP,pipeline.task\n";
    CsvImportResult result = importCsv(admin.pipelineServices(), service, upload, false);

    assertEquals(ApiStatus.SUCCESS, result.getStatus(), result.getImportResultsCsv());
    assertEquals(
        "Pulls orders from the ERP",
        admin
            .pipelines()
            .getByName(pipeline.getFullyQualifiedName(), "tasks")
            .getTasks()
            .getFirst()
            .getDescription());
  }

  @Test
  void aPartialGlossaryFileThatMovesATermFailsTheRowRatherThanClearingTheTerm(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Glossary glossary =
        ns.trackRoot(
            Entity.GLOSSARY,
            admin
                .glossaries()
                .create(
                    new CreateGlossary()
                        .withName(ns.prefix("csv_moves"))
                        .withDescription("CSV import test")));
    GlossaryTerm finance = term(admin, glossary, "finance", null);
    GlossaryTerm sales = term(admin, glossary, "sales", null);
    GlossaryTerm revenue = term(admin, glossary, "revenue", finance.getFullyQualifiedName());
    // The export has no row with this parent and name, yet the importer finds the term by name.
    String upload = "parent,name\n" + sales.getFullyQualifiedName() + ",revenue\n";

    CsvImportResult result =
        JsonUtils.readValue(
            admin.glossaries().importCsv(glossary.getName(), upload, false), CsvImportResult.class);

    assertEquals(ApiStatus.FAILURE, result.getStatus(), result.getImportResultsCsv());
    assertTrue(
        result.getImportResultsCsv().contains("would clear the columns the file lacks"),
        result.getImportResultsCsv());
    GlossaryTerm reloaded = admin.glossaryTerms().getByName(revenue.getFullyQualifiedName());
    assertEquals("Money in", reloaded.getDescription());
    assertEquals(List.of("income"), reloaded.getSynonyms());
  }

  @Test
  void aPartialUserFileNamingAUserOfAnotherTeamFailsTheRowRatherThanClearingTheUser(
      TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Team home = groupTeam(admin, "csvhome" + ns.shortPrefix());
    Team other = groupTeam(admin, "csvother" + ns.shortPrefix());
    String name = "csvkept" + ns.shortPrefix();
    admin
        .users()
        .create(
            new CreateUser()
                .withName(name)
                .withEmail(name + "@test.com")
                .withDescription("Keeps this")
                .withTeams(List.of(home.getId())));
    // The other team's export has no row for this user, yet the importer finds the user by name.
    String upload =
        "name,email,teams\n" + name + "," + name + "@test.com," + other.getName() + "\n";

    CsvImportResult result =
        JsonUtils.readValue(
            admin
                .getHttpClient()
                .executeForString(
                    HttpMethod.PUT,
                    "/v1/users/import?team=" + other.getName() + "&dryRun=false",
                    upload),
            CsvImportResult.class);

    assertEquals(ApiStatus.FAILURE, result.getStatus(), result.getImportResultsCsv());
    assertTrue(
        result.getImportResultsCsv().contains("would clear the columns the file lacks"),
        result.getImportResultsCsv());
    assertEquals("Keeps this", admin.users().getByName(name).getDescription());
  }

  @Test
  void aTableFileMayNameItsColumnsWithoutTheColumnPrefix(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Table table = constrainedTable(ns, databaseService(ns));
    // "Notes" matches no column of the layout, so it is not imported.
    String upload = "column.name,Description,Notes\nid,Order key,ignored\n";
    long since = System.currentTimeMillis();

    CsvImportResult result =
        JsonUtils.readValue(
            admin.tables().importCsv(table.getFullyQualifiedName(), upload, false),
            CsvImportResult.class);

    assertEquals(ApiStatus.SUCCESS, result.getStatus(), result.getImportResultsCsv());
    Table reloaded = admin.tables().getByName(table.getFullyQualifiedName(), "columns");
    assertEquals("Order key", column(reloaded, "id").getDescription());
    ChangeEventLog.awaitUpdateAuthor(Entity.TABLE, table.getId(), "columns.id.description", since);
  }

  @Test
  void aSchemaFileImportedOnATableIsRejectedAndLeavesItsColumns(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Table table = constrainedTable(ns, databaseService(ns));
    String schemaFqn = table.getDatabaseSchema().getFullyQualifiedName();
    // A schema export: its "name" must not be read as the table file's column.name.
    String upload =
        String.join(
            "\n",
            "name*,displayName,description,owner,tags,glossaryTerms,tiers,certification,"
                + "retentionPeriod,sourceUrl,domains,extension,entityType*,fullyQualifiedName,"
                + "column.dataTypeDisplay,column.dataType,column.arrayDataType,column.dataLength,"
                + "storedProcedure.code,storedProcedure.language",
            "other,,,,,,,,,,,,table," + schemaFqn + ".other,,,,,,",
            "id,,Another table's key,,,,,,,,,,column," + schemaFqn + ".other.id,,INT,,,,",
            "extra,,Another table's column,,,,,,,,,,column," + schemaFqn + ".other.extra,,INT,,,,",
            "");

    CsvImportResult result =
        JsonUtils.readValue(
            admin.tables().importCsv(table.getFullyQualifiedName(), upload, false),
            CsvImportResult.class);

    assertEquals(ApiStatus.ABORTED, result.getStatus(), result.getAbortReason());
    Table reloaded = admin.tables().getByName(table.getFullyQualifiedName(), "columns");
    assertEquals(2, reloaded.getColumns().size(), "no column was added");
    assertEquals(column(table, "id").getDescription(), column(reloaded, "id").getDescription());
  }

  @Test
  void aPartialSchemaFileNamingAnotherSchemasColumnFailsTheRowRatherThanClearingIt(
      TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Table table = constrainedTable(ns, databaseService(ns));
    DatabaseSchema target =
        admin
            .databaseSchemas()
            .create(
                new CreateDatabaseSchema()
                    .withName(ns.shortPrefix("target"))
                    .withDatabase(table.getDatabase().getFullyQualifiedName()));
    String email = table.getFullyQualifiedName() + ".email";
    // The target schema's export has no row for another schema's column, yet the importer finds it.
    String upload =
        "name,entityType,fullyQualifiedName,description\nemail,column," + email + ",Changed\n";

    CsvImportResult result = importCsv(admin.databaseSchemas(), target, upload, true);

    assertEquals(ApiStatus.FAILURE, result.getStatus(), result.getImportResultsCsv());
    assertTrue(
        result.getImportResultsCsv().contains("would clear the columns the file lacks"),
        result.getImportResultsCsv());
    Column kept =
        column(admin.tables().getByName(table.getFullyQualifiedName(), "columns,tags"), "email");
    assertTrue(
        kept.getTags().stream()
            .map(TagLabel::getTagFQN)
            .anyMatch(SharedEntities.get().PERSONAL_DATA_TAG_LABEL.getTagFQN()::equals),
        "the column keeps its tag");
    assertEquals(255, kept.getDataLength());
    assertEquals(null, kept.getDescription(), "the row changed nothing");
  }

  @Test
  void glossaryImportMatchesTermsByNameFromASpreadsheetFile(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Glossary glossary =
        ns.trackRoot(
            Entity.GLOSSARY,
            admin
                .glossaries()
                .create(
                    new CreateGlossary()
                        .withName(ns.prefix("csv_glossary"))
                        .withDescription("CSV import test")));
    GlossaryTerm term =
        admin
            .glossaryTerms()
            .create(
                new CreateGlossaryTerm()
                    .withName("revenue")
                    .withGlossary(glossary.getFullyQualifiedName())
                    .withDescription("Money in"));

    CsvImportResult result =
        JsonUtils.readValue(
            admin
                .glossaries()
                .importCsv(glossary.getName(), "Description;Name\nMoney earned;revenue\n", false),
            CsvImportResult.class);

    assertEquals(ApiStatus.SUCCESS, result.getStatus(), result.getImportResultsCsv());
    assertEquals(
        "Money earned",
        admin.glossaryTerms().getByName(term.getFullyQualifiedName()).getDescription());
  }

  private static CsvImportResult importCsv(
      EntityServiceBase<?> client, EntityInterface<?> service, String csv, boolean recursive) {
    return JsonUtils.readValue(
        client.importCsv(service.getFullyQualifiedName(), csv, false, recursive),
        CsvImportResult.class);
  }

  private static DatabaseService databaseService(TestNamespace ns) {
    return ns.trackRoot(
        Entity.DATABASE_SERVICE,
        SdkClients.adminClient()
            .databaseServices()
            .create(
                new CreateDatabaseService()
                    .withName(ns.prefix("csv_db_svc"))
                    .withServiceType(DatabaseServiceType.Postgres)
                    .withConnection(
                        new DatabaseConnection()
                            .withConfig(
                                new PostgresConnection()
                                    .withHostPort("localhost:5432")
                                    .withUsername("test")))));
  }

  private static DashboardService dashboardService(TestNamespace ns) {
    return ns.trackRoot(
        Entity.DASHBOARD_SERVICE,
        SdkClients.adminClient()
            .dashboardServices()
            .create(
                new CreateDashboardService()
                    .withName(ns.prefix("csv_dash_svc"))
                    .withServiceType(DashboardServiceType.Metabase)
                    .withConnection(
                        new DashboardConnection()
                            .withConfig(
                                new MetabaseConnection()
                                    .withHostPort(URI.create("http://localhost:3000"))
                                    .withUsername("test")))));
  }

  private static GlossaryTerm term(
      OpenMetadataClient admin, Glossary glossary, String name, String parent) {
    return admin
        .glossaryTerms()
        .create(
            new CreateGlossaryTerm()
                .withName(name)
                .withGlossary(glossary.getFullyQualifiedName())
                .withParent(parent)
                .withDescription("revenue".equals(name) ? "Money in" : "A term")
                .withSynonyms("revenue".equals(name) ? List.of("income") : null));
  }

  private static Team groupTeam(OpenMetadataClient admin, String name) {
    return admin
        .teams()
        .create(new CreateTeam().withName(name).withTeamType(CreateTeam.TeamType.GROUP));
  }

  private static DatabaseSchema schema(TestNamespace ns, DatabaseService service) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Database database =
        admin
            .databases()
            .create(
                new CreateDatabase()
                    .withName(ns.shortPrefix("db"))
                    .withService(service.getFullyQualifiedName()));
    return admin
        .databaseSchemas()
        .create(
            new CreateDatabaseSchema()
                .withName(ns.shortPrefix("schema"))
                .withDatabase(database.getFullyQualifiedName()));
  }

  private static Column positioned(String name, int position) {
    return new Column()
        .withName(name)
        .withDataType(ColumnDataType.INT)
        .withOrdinalPosition(position);
  }

  private static Table constrainedTable(TestNamespace ns, DatabaseService service) {
    OpenMetadataClient admin = SdkClients.adminClient();
    DatabaseSchema schema = schema(ns, service);
    return admin
        .tables()
        .create(
            new CreateTable()
                .withName(ns.shortPrefix("orders"))
                .withDatabaseSchema(schema.getFullyQualifiedName())
                .withColumns(
                    List.of(
                        new Column()
                            .withName("id")
                            .withDataType(ColumnDataType.BIGINT)
                            .withConstraint(ColumnConstraint.NOT_NULL)
                            .withDescription("Order identifier"),
                        new Column()
                            .withName("email")
                            .withDataType(ColumnDataType.VARCHAR)
                            .withDataLength(255)
                            .withTags(List.of(SharedEntities.get().PERSONAL_DATA_TAG_LABEL))))
                .withTableConstraints(
                    List.of(
                        new TableConstraint()
                            .withConstraintType(TableConstraint.ConstraintType.PRIMARY_KEY)
                            .withColumns(List.of("id")))));
  }

  private static Column column(Table table, String name) {
    return table.getColumns().stream()
        .filter(column -> name.equals(column.getName()))
        .findFirst()
        .orElseThrow();
  }

  /** Sets the owner cell (the fourth) of an exported row. */
  // For a row whose cells before and at the given column hold no quoted commas.
  private static String withCell(String line, int column, String value) {
    int start = nthComma(line, column);
    int end = nthComma(line, column + 1);
    return line.substring(0, start + 1) + value + line.substring(end);
  }

  private static int nthComma(String line, int n) {
    int index = -1;
    for (int found = 0; found < n; found++) {
      index = line.indexOf(',', index + 1);
    }
    return index;
  }
}
