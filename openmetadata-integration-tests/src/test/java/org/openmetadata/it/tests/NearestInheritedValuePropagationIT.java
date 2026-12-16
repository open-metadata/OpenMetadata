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

package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import es.co.elastic.clients.transport.rest5_client.low_level.Request;
import es.co.elastic.clients.transport.rest5_client.low_level.Rest5Client;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;
import java.util.stream.StreamSupport;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.bootstrap.SharedEntities;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.factories.APIServiceTestFactory;
import org.openmetadata.it.factories.DashboardServiceTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.DriveServiceTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.classification.CreateClassification;
import org.openmetadata.schema.api.classification.CreateTag;
import org.openmetadata.schema.api.data.CreateAPICollection;
import org.openmetadata.schema.api.data.CreateAPIEndpoint;
import org.openmetadata.schema.api.data.CreateChart;
import org.openmetadata.schema.api.data.CreateDashboard;
import org.openmetadata.schema.api.data.CreateDatabase;
import org.openmetadata.schema.api.data.CreateDatabaseSchema;
import org.openmetadata.schema.api.data.CreateDirectory;
import org.openmetadata.schema.api.data.CreateFile;
import org.openmetadata.schema.api.data.CreateGlossary;
import org.openmetadata.schema.api.data.CreateGlossaryTerm;
import org.openmetadata.schema.api.data.CreateSpreadsheet;
import org.openmetadata.schema.api.data.CreateStoredProcedure;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.data.CreateWorksheet;
import org.openmetadata.schema.api.data.StoredProcedureCode;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.api.tests.CreateTestCase;
import org.openmetadata.schema.entity.classification.Classification;
import org.openmetadata.schema.entity.classification.Tag;
import org.openmetadata.schema.entity.data.APICollection;
import org.openmetadata.schema.entity.data.APIEndpoint;
import org.openmetadata.schema.entity.data.Chart;
import org.openmetadata.schema.entity.data.Dashboard;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Directory;
import org.openmetadata.schema.entity.data.File;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.data.Spreadsheet;
import org.openmetadata.schema.entity.data.StoredProcedure;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.data.Worksheet;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.services.ApiService;
import org.openmetadata.schema.entity.services.DashboardService;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.services.DriveService;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.tests.TestCaseParameterValue;
import org.openmetadata.schema.type.APIRequestMethod;
import org.openmetadata.schema.type.ChartType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.StoredProcedureLanguage;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.fluent.builders.ColumnBuilder;
import org.openmetadata.service.Entity;
import org.openmetadata.service.search.SearchRepository;

/**
 * An entity with no owner or domain of its own takes the one of its nearest ancestor that has one,
 * and only where its type inherits that field. A change further up the tree must reach, in search,
 * only the entries that inherit it through the changed entity, so that each entry says what the API
 * says.
 */
@ExtendWith(TestNamespaceExtension.class)
public class NearestInheritedValuePropagationIT {
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final String OWNERS = "owners";
  private static final String DOMAINS = "domains";
  private static final Duration UNCHANGED_FOR = Duration.ofSeconds(3);

  @Test
  void dashboardServiceDomainsPropagateWithoutOwners(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    DashboardService service = DashboardServiceTestFactory.createMetabase(ns);
    String serviceId = service.getId().toString();
    Dashboard dashboard =
        client
            .dashboards()
            .create(
                new CreateDashboard()
                    .withName(ns.shortPrefix("dashboard"))
                    .withService(service.getFullyQualifiedName()));
    Domain domain = createDomain(client, ns, "dashboard_domain");
    DashboardService current = client.dashboardServices().get(serviceId, "owners,domains");
    client
        .dashboardServices()
        .update(
            serviceId,
            current
                .withOwners(List.of(SharedEntities.get().USER1_REF))
                .withDomains(List.of(domain.getEntityReference())));

    Dashboard response = client.dashboards().get(dashboard.getId().toString(), "owners,domains");
    assertEquals(List.of(), refIds(response.getOwners()));
    assertEquals(ids(domain), refIds(response.getDomains()));
    awaitEntry(Entity.DASHBOARD, dashboard.getId(), DOMAINS, ids(domain));
    assertEntryStays(Entity.DASHBOARD, dashboard.getId(), OWNERS, List.of());
  }

  @Test
  void apiEndpointsFollowTheDomainOfTheirCollection(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    ApiService service = APIServiceTestFactory.createRest(ns);
    Domain nearer = createDomain(client, ns, "collection_domain");
    Domain serviceDomain = createDomain(client, ns, "api_domain");
    APICollection open = createCollection(client, ns, service, "open_collection", List.of());
    APICollection assigned =
        createCollection(
            client, ns, service, "assigned_collection", List.of(nearer.getFullyQualifiedName()));
    APIEndpoint openEndpoint = createEndpoint(client, ns, open);
    APIEndpoint assignedEndpoint = createEndpoint(client, ns, assigned);
    String serviceId = service.getId().toString();
    ApiService current = client.apiServices().get(serviceId, "owners,domains");
    client
        .apiServices()
        .update(
            serviceId,
            current
                .withOwners(List.of(SharedEntities.get().USER1_REF))
                .withDomains(List.of(serviceDomain.getEntityReference())));

    APIEndpoint openResponse =
        client.apiEndpoints().get(openEndpoint.getId().toString(), "owners,domains");
    APIEndpoint assignedResponse =
        client.apiEndpoints().get(assignedEndpoint.getId().toString(), "owners,domains");
    assertEquals(List.of(), refIds(openResponse.getOwners()));
    assertEquals(ids(serviceDomain), refIds(openResponse.getDomains()));
    assertEquals(ids(nearer), refIds(assignedResponse.getDomains()));
    awaitEntry(Entity.API_ENDPOINT, openEndpoint.getId(), DOMAINS, ids(serviceDomain));
    assertEntryStays(Entity.API_ENDPOINT, assignedEndpoint.getId(), DOMAINS, ids(nearer));
    assertEntryStays(Entity.API_ENDPOINT, openEndpoint.getId(), OWNERS, List.of());
    assertEntryStays(Entity.API_COLLECTION, open.getId(), OWNERS, List.of());
  }

  @Test
  void aCollectionDomainSetRightAfterAServiceDomainIsTheOneEndpointsKeepInSearch(TestNamespace ns)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    ApiService service = APIServiceTestFactory.createRest(ns);
    Domain serviceDomain = createDomain(client, ns, "api_race_domain");
    Domain collectionDomain = createDomain(client, ns, "collection_race_domain");
    APICollection collection = createCollection(client, ns, service, "race_collection", List.of());
    List<APIEndpoint> endpoints =
        IntStream.range(0, 6)
            .mapToObj(index -> createEndpoint(client, ns, collection, "endpoint" + index))
            .toList();

    String serviceId = service.getId().toString();
    client
        .apiServices()
        .update(
            serviceId,
            client
                .apiServices()
                .get(serviceId, DOMAINS)
                .withDomains(List.of(serviceDomain.getEntityReference())));
    String collectionId = collection.getId().toString();
    client
        .apiCollections()
        .update(
            collectionId,
            client
                .apiCollections()
                .get(collectionId, DOMAINS)
                .withDomains(List.of(collectionDomain.getEntityReference())));

    for (APIEndpoint endpoint : endpoints) {
      assertEquals(
          ids(collectionDomain),
          refIds(client.apiEndpoints().get(endpoint.getId().toString(), DOMAINS).getDomains()));
      awaitEntry(Entity.API_ENDPOINT, endpoint.getId(), DOMAINS, ids(collectionDomain));
    }
    for (APIEndpoint endpoint : endpoints) {
      assertEntryStays(Entity.API_ENDPOINT, endpoint.getId(), DOMAINS, ids(collectionDomain));
    }

    client
        .apiCollections()
        .update(
            collectionId,
            client.apiCollections().get(collectionId, DOMAINS).withDomains(List.of()));
    for (APIEndpoint endpoint : endpoints) {
      awaitEntry(Entity.API_ENDPOINT, endpoint.getId(), DOMAINS, ids(serviceDomain));
    }
  }

  @Test
  void aTableOwnerSetRightAfterADatabaseOwnerIsTheOneItsTestCasesKeepInSearch(TestNamespace ns)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    EntityReference databaseOwner = SharedEntities.get().USER1_REF;
    EntityReference tableOwner = SharedEntities.get().USER3_REF;
    DatabaseService service =
        DatabaseServiceTestFactory.createPostgresWithName(ns.shortPrefix("service"), ns);
    Database database = createDatabase(client, ns, service, "race_db", List.of());
    DatabaseSchema schema = createSchema(client, ns, database, "race_schema", null, List.of());
    Table table = createTable(client, ns, schema, "race_table");
    TestCase testCase = createTestCase(client, ns, table, "race_case");

    String databaseId = database.getId().toString();
    client
        .databases()
        .update(
            databaseId,
            client.databases().get(databaseId, OWNERS).withOwners(List.of(databaseOwner)));
    String tableId = table.getId().toString();
    client
        .tables()
        .update(tableId, client.tables().get(tableId, OWNERS).withOwners(List.of(tableOwner)));

    assertEquals(ids(tableOwner), apiTestCaseOwners(client, testCase));
    awaitEntry(Entity.TEST_CASE, testCase.getId(), OWNERS, ids(tableOwner));
    assertEntryStays(Entity.TEST_CASE, testCase.getId(), OWNERS, ids(tableOwner));
    awaitColumnOwners(table.getId(), ids(tableOwner));

    client.tables().update(tableId, client.tables().get(tableId, OWNERS).withOwners(List.of()));
    assertEquals(ids(databaseOwner), apiTestCaseOwners(client, testCase));
    awaitEntry(Entity.TEST_CASE, testCase.getId(), OWNERS, ids(databaseOwner));
  }

  @Test
  void aSpreadsheetDomainSetRightAfterAServiceDomainIsTheOneItsWorksheetsKeepInSearch(
      TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    DriveService service =
        ns.trackRoot(Entity.DRIVE_SERVICE, DriveServiceTestFactory.createGoogleDrive(ns, "drive"));
    Domain serviceDomain = createDomain(client, ns, "drive_race_domain");
    Domain spreadsheetDomain = createDomain(client, ns, "spreadsheet_race_domain");
    Spreadsheet spreadsheet =
        client
            .spreadsheets()
            .create(
                new CreateSpreadsheet()
                    .withName("race")
                    .withService(service.getFullyQualifiedName()));
    Worksheet worksheet =
        client
            .worksheets()
            .create(
                new CreateWorksheet()
                    .withName("worksheet")
                    .withSpreadsheet(spreadsheet.getFullyQualifiedName()));

    String serviceId = service.getId().toString();
    client
        .driveServices()
        .update(
            serviceId,
            client
                .driveServices()
                .get(serviceId, DOMAINS)
                .withDomains(List.of(serviceDomain.getEntityReference())));
    String spreadsheetId = spreadsheet.getId().toString();
    client
        .spreadsheets()
        .update(
            spreadsheetId,
            client
                .spreadsheets()
                .get(spreadsheetId, DOMAINS)
                .withDomains(List.of(spreadsheetDomain.getEntityReference())));

    assertEquals(ids(spreadsheetDomain), apiWorksheetDomains(client, worksheet));
    awaitEntry(Entity.WORKSHEET, worksheet.getId(), DOMAINS, ids(spreadsheetDomain));
    assertEntryStays(Entity.WORKSHEET, worksheet.getId(), DOMAINS, ids(spreadsheetDomain));
  }

  private static APICollection createCollection(
      OpenMetadataClient client,
      TestNamespace ns,
      ApiService service,
      String name,
      List<String> domains) {
    return client
        .apiCollections()
        .create(
            new CreateAPICollection()
                .withName(ns.shortPrefix(name))
                .withService(service.getFullyQualifiedName())
                .withEndpointURL(URI.create("https://example.test/api"))
                .withDomains(domains));
  }

  private static APIEndpoint createEndpoint(
      OpenMetadataClient client, TestNamespace ns, APICollection collection) {
    return createEndpoint(client, ns, collection, "endpoint");
  }

  private static APIEndpoint createEndpoint(
      OpenMetadataClient client, TestNamespace ns, APICollection collection, String name) {
    return client
        .apiEndpoints()
        .create(
            new CreateAPIEndpoint()
                .withName(ns.shortPrefix(name))
                .withApiCollection(collection.getFullyQualifiedName())
                .withEndpointURL(URI.create("https://example.test/api/data"))
                .withRequestMethod(APIRequestMethod.GET));
  }

  @Test
  void aGlossaryOwnerReachesNestedTermsThroughTheirParent(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary =
        ns.trackRoot(
            Entity.GLOSSARY,
            client
                .glossaries()
                .create(
                    new CreateGlossary()
                        .withName(ns.shortPrefix("glossary"))
                        .withDescription("Terms")));
    EntityReference glossaryOwner = SharedEntities.get().USER1_REF;
    EntityReference termOwner = SharedEntities.get().USER2_REF;
    GlossaryTerm assigned = createTerm(client, glossary, "assigned", null, List.of(termOwner));
    GlossaryTerm open = createTerm(client, glossary, "open", null, List.of());
    GlossaryTerm protectedTerm =
        createTerm(client, glossary, "assigned_child", assigned, List.of());
    GlossaryTerm inheritingTerm = createTerm(client, glossary, "open_child", open, List.of());
    String glossaryId = glossary.getId().toString();
    client
        .glossaries()
        .update(
            glossaryId,
            client.glossaries().get(glossaryId, OWNERS).withOwners(List.of(glossaryOwner)));

    assertEquals(ids(glossaryOwner), apiTermOwners(client, inheritingTerm));
    assertEquals(ids(termOwner), apiTermOwners(client, protectedTerm));
    awaitEntry(Entity.GLOSSARY_TERM, inheritingTerm.getId(), OWNERS, ids(glossaryOwner));
    assertEntryStays(Entity.GLOSSARY_TERM, protectedTerm.getId(), OWNERS, ids(termOwner));

    String termId = assigned.getId().toString();
    client
        .glossaryTerms()
        .update(termId, client.glossaryTerms().get(termId, OWNERS).withOwners(List.of()));
    assertEquals(ids(glossaryOwner), apiTermOwners(client, protectedTerm));
    awaitEntry(Entity.GLOSSARY_TERM, protectedTerm.getId(), OWNERS, ids(glossaryOwner));
  }

  @Test
  void nestedTagsInheritOwnersFromTheirClassification(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    EntityReference tagOwner = SharedEntities.get().USER2_REF;
    EntityReference classificationOwner = SharedEntities.get().USER1_REF;
    Classification classification =
        ns.trackRoot(
            Entity.CLASSIFICATION,
            client
                .classifications()
                .create(
                    new CreateClassification()
                        .withName(ns.shortPrefix("classification"))
                        .withDescription("Classification")));
    Tag parent =
        client
            .tags()
            .create(
                new CreateTag()
                    .withName("parent")
                    .withDescription("Parent")
                    .withClassification(classification.getFullyQualifiedName())
                    .withOwners(List.of(tagOwner)));
    Tag child =
        client
            .tags()
            .create(
                new CreateTag()
                    .withName("child")
                    .withDescription("Child")
                    .withClassification(classification.getFullyQualifiedName())
                    .withParent(parent.getFullyQualifiedName()));
    String classificationId = classification.getId().toString();
    client
        .classifications()
        .update(
            classificationId,
            client
                .classifications()
                .get(classificationId, OWNERS)
                .withOwners(List.of(classificationOwner)));

    assertEquals(
        ids(classificationOwner),
        refIds(client.tags().get(child.getId().toString(), OWNERS).getOwners()));
    awaitEntry(Entity.TAG, child.getId(), OWNERS, ids(classificationOwner));
    assertEntryStays(Entity.TAG, parent.getId(), OWNERS, ids(tagOwner));
  }

  @Test
  void driveDescendantsKeepTheirNearestDomain(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    DriveService service =
        ns.trackRoot(Entity.DRIVE_SERVICE, DriveServiceTestFactory.createGoogleDrive(ns, "drive"));
    Domain directoryDomain = createDomain(client, ns, "directory_domain");
    Domain serviceDomain = createDomain(client, ns, "drive_domain");
    Directory directory =
        client
            .directories()
            .create(
                new CreateDirectory()
                    .withName("root")
                    .withService(service.getFullyQualifiedName())
                    .withDomains(List.of(directoryDomain.getFullyQualifiedName())));
    Directory nested =
        client
            .directories()
            .create(
                new CreateDirectory()
                    .withName("nested")
                    .withService(service.getFullyQualifiedName())
                    .withParent(directory.getFullyQualifiedName()));
    File file =
        client
            .files()
            .create(
                new CreateFile()
                    .withName("file")
                    .withService(service.getFullyQualifiedName())
                    .withDirectory(nested.getFullyQualifiedName()));
    Worksheet protectedSheet = createWorksheet(client, service, nested, "protected");
    Worksheet openSheet = createWorksheet(client, service, null, "open");
    String serviceId = service.getId().toString();
    client
        .driveServices()
        .update(
            serviceId,
            client
                .driveServices()
                .get(serviceId, "owners,domains")
                .withOwners(List.of(SharedEntities.get().USER1_REF))
                .withDomains(List.of(serviceDomain.getEntityReference())));

    assertEquals(ids(directoryDomain), apiWorksheetDomains(client, protectedSheet));
    assertEquals(ids(serviceDomain), apiWorksheetDomains(client, openSheet));
    awaitEntry(Entity.WORKSHEET, openSheet.getId(), DOMAINS, ids(serviceDomain));
    assertEntryStays(Entity.WORKSHEET, openSheet.getId(), OWNERS, List.of());
    assertEntryStays(Entity.WORKSHEET, protectedSheet.getId(), DOMAINS, ids(directoryDomain));
    assertEntryStays(Entity.FILE, file.getId(), DOMAINS, ids(directoryDomain));

    String directoryId = directory.getId().toString();
    client
        .directories()
        .update(directoryId, client.directories().get(directoryId, DOMAINS).withDomains(List.of()));
    assertEquals(ids(serviceDomain), apiWorksheetDomains(client, protectedSheet));
    awaitEntry(Entity.WORKSHEET, protectedSheet.getId(), DOMAINS, ids(serviceDomain));
    awaitEntry(Entity.DIRECTORY, nested.getId(), DOMAINS, ids(serviceDomain));
    awaitEntry(Entity.FILE, file.getId(), DOMAINS, ids(serviceDomain));
  }

  private static Worksheet createWorksheet(
      OpenMetadataClient client, DriveService service, Directory directory, String name) {
    Spreadsheet spreadsheet =
        client
            .spreadsheets()
            .create(
                new CreateSpreadsheet()
                    .withName(name)
                    .withService(service.getFullyQualifiedName())
                    .withParent(directory == null ? null : directory.getEntityReference()));
    return client
        .worksheets()
        .create(
            new CreateWorksheet()
                .withName("worksheet")
                .withSpreadsheet(spreadsheet.getFullyQualifiedName()));
  }

  private static List<String> apiWorksheetDomains(OpenMetadataClient client, Worksheet worksheet) {
    return refIds(client.worksheets().get(worksheet.getId().toString(), DOMAINS).getDomains());
  }

  @Test
  void databaseOwnerChangesAcrossManyOwnedTables(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    EntityReference databaseOwner = SharedEntities.get().USER1_REF;
    EntityReference tableOwner = SharedEntities.get().USER2_REF;
    DatabaseService service =
        DatabaseServiceTestFactory.createPostgresWithName(ns.shortPrefix("service"), ns);
    Database database = createDatabase(client, ns, service, "db", List.of());
    DatabaseSchema schema = createSchema(client, ns, database, "schema", null, List.of());
    List<CreateTable> ownedTables =
        IntStream.range(0, 257)
            .mapToObj(
                index ->
                    new CreateTable()
                        .withName("assigned_" + index)
                        .withDatabaseSchema(schema.getFullyQualifiedName())
                        .withOwners(List.of(tableOwner))
                        .withColumns(List.of(ColumnBuilder.of("id", "BIGINT").build())))
            .toList();
    for (int start = 0; start < ownedTables.size(); start += 100) {
      List<CreateTable> batch =
          ownedTables.subList(start, Math.min(start + 100, ownedTables.size()));
      assertEquals(batch.size(), client.tables().bulkCreateOrUpdate(batch).getNumberOfRowsPassed());
    }
    Table assigned = client.tables().getByName(schema.getFullyQualifiedName() + ".assigned_256");
    Table open = createTable(client, ns, schema, "open");
    TestCase assignedTest = createTestCase(client, ns, assigned, "assigned_test");
    TestCase openTest = createTestCase(client, ns, open, "open_test");
    String databaseId = database.getId().toString();
    client
        .databases()
        .update(
            databaseId,
            client.databases().get(databaseId, OWNERS).withOwners(List.of(databaseOwner)));

    assertEquals(ids(tableOwner), apiTestCaseOwners(client, assignedTest));
    assertEquals(ids(databaseOwner), apiTestCaseOwners(client, openTest));
    awaitEntry(Entity.TEST_CASE, openTest.getId(), OWNERS, ids(databaseOwner));
    assertEntryStays(Entity.TEST_CASE, assignedTest.getId(), OWNERS, ids(tableOwner));
    // The tables span three pages; every page, and the column documents of each, took the change.
    Map<String, List<String>> tableOwners =
        entryOwnersMatching(Entity.TABLE, "databaseSchema.id", schema.getId());
    assertEquals(258, tableOwners.size());
    tableOwners.forEach(
        (id, owners) ->
            assertEquals(
                id.equals(open.getId().toString()) ? ids(databaseOwner) : ids(tableOwner),
                owners,
                "owners of table " + id));
    awaitColumnOwners(open.getId(), ids(databaseOwner));
    awaitColumnOwners(assigned.getId(), ids(tableOwner));
  }

  @Test
  void aDatabaseOwnerReachesStoredProceduresTestSuitesAndDeletedTables(TestNamespace ns)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    EntityReference databaseOwner = SharedEntities.get().USER1_REF;
    DatabaseService service =
        DatabaseServiceTestFactory.createPostgresWithName(ns.shortPrefix("service"), ns);
    Database database = createDatabase(client, ns, service, "sp_db", List.of());
    DatabaseSchema schema = createSchema(client, ns, database, "sp_schema", null, List.of());
    StoredProcedure procedure =
        client
            .storedProcedures()
            .create(
                new CreateStoredProcedure()
                    .withName(ns.shortPrefix("procedure"))
                    .withDatabaseSchema(schema.getFullyQualifiedName())
                    .withStoredProcedureCode(
                        new StoredProcedureCode()
                            .withCode("SELECT 1")
                            .withLanguage(StoredProcedureLanguage.SQL)));
    Table tested = createTable(client, ns, schema, "tested");
    createTestCase(client, ns, tested, "row_count");
    UUID basicSuite =
        client.tables().get(tested.getId().toString(), "testSuite").getTestSuite().getId();
    Table deleted = createTable(client, ns, schema, "deleted");
    client.tables().delete(deleted.getId().toString());

    Database current = client.databases().get(database.getId().toString(), OWNERS);
    client
        .databases()
        .update(database.getId().toString(), current.withOwners(List.of(databaseOwner)));

    assertEquals(
        ids(databaseOwner),
        refIds(client.storedProcedures().get(procedure.getId().toString(), OWNERS).getOwners()));
    assertEquals(
        ids(databaseOwner),
        refIds(client.testSuites().get(basicSuite.toString(), OWNERS).getOwners()));
    assertEquals(
        ids(databaseOwner),
        refIds(client.tables().get(deleted.getId().toString(), OWNERS, "deleted").getOwners()));
    awaitEntry(Entity.STORED_PROCEDURE, procedure.getId(), OWNERS, ids(databaseOwner));
    awaitEntry(Entity.TEST_SUITE, basicSuite, OWNERS, ids(databaseOwner));
    awaitEntry(Entity.TABLE, deleted.getId(), OWNERS, ids(databaseOwner));
  }

  @Test
  void aDashboardOwnerAndDomainStayOffItsCharts(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    EntityReference dashboardOwner = SharedEntities.get().USER1_REF;
    DashboardService service = DashboardServiceTestFactory.createMetabase(ns);
    Chart chart =
        client
            .charts()
            .create(
                new CreateChart()
                    .withName(ns.shortPrefix("chart"))
                    .withService(service.getFullyQualifiedName())
                    .withChartType(ChartType.Bar));
    Dashboard dashboard =
        client
            .dashboards()
            .create(
                new CreateDashboard()
                    .withName(ns.shortPrefix("dashboard"))
                    .withService(service.getFullyQualifiedName())
                    .withCharts(List.of(chart.getFullyQualifiedName())));
    Domain domain = createDomain(client, ns, "dashboard_only_domain");
    Dashboard current = client.dashboards().get(dashboard.getId().toString(), "owners,domains");
    client
        .dashboards()
        .update(
            dashboard.getId().toString(),
            current
                .withOwners(List.of(dashboardOwner))
                .withDomains(List.of(domain.getEntityReference())));

    Chart response = client.charts().get(chart.getId().toString(), "owners,domains");
    assertEquals(List.of(), refIds(response.getOwners()));
    assertEquals(List.of(), refIds(response.getDomains()));
    awaitEntry(Entity.DASHBOARD, dashboard.getId(), OWNERS, ids(dashboardOwner));
    awaitEntry(Entity.DASHBOARD, dashboard.getId(), DOMAINS, ids(domain));
    assertEntryStays(Entity.CHART, chart.getId(), OWNERS, List.of());
    assertEntryStays(Entity.CHART, chart.getId(), DOMAINS, List.of());
  }

  private static GlossaryTerm createTerm(
      OpenMetadataClient client,
      Glossary glossary,
      String name,
      GlossaryTerm parent,
      List<EntityReference> owners) {
    return client
        .glossaryTerms()
        .create(
            new CreateGlossaryTerm()
                .withName(name)
                .withDescription("Term")
                .withGlossary(glossary.getFullyQualifiedName())
                .withParent(parent == null ? null : parent.getFullyQualifiedName())
                .withOwners(owners));
  }

  private static List<String> apiTermOwners(OpenMetadataClient client, GlossaryTerm term) {
    return refIds(client.glossaryTerms().get(term.getId().toString(), OWNERS).getOwners());
  }

  @Test
  void aDatabaseOwnerReachesOnlyTheEntriesThatInheritItThroughTheDatabase(TestNamespace ns)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    EntityReference databaseOwner = SharedEntities.get().USER1_REF;
    EntityReference schemaOwner = SharedEntities.get().USER2_REF;
    DatabaseService service =
        DatabaseServiceTestFactory.createPostgresWithName(ns.shortPrefix("service"), ns);
    Database database = createDatabase(client, ns, service, "db", List.of());
    DatabaseSchema ownedSchema =
        createSchema(client, ns, database, "owned_schema", List.of(schemaOwner), List.of());
    DatabaseSchema openSchema = createSchema(client, ns, database, "open_schema", null, List.of());
    Table underOwnedSchema = createTable(client, ns, ownedSchema, "under_owned");
    Table underOpenSchema = createTable(client, ns, openSchema, "under_open");

    Database withOwner = client.databases().get(database.getId().toString(), OWNERS);
    client
        .databases()
        .update(database.getId().toString(), withOwner.withOwners(List.of(databaseOwner)));

    assertEquals(ids(schemaOwner), apiTableOwners(client, underOwnedSchema));
    assertEquals(ids(databaseOwner), apiTableOwners(client, underOpenSchema));
    awaitEntry(Entity.TABLE, underOpenSchema.getId(), OWNERS, ids(databaseOwner));
    awaitEntry(Entity.DATABASE_SCHEMA, openSchema.getId(), OWNERS, ids(databaseOwner));
    assertEntryStays(Entity.TABLE, underOwnedSchema.getId(), OWNERS, ids(schemaOwner));
    assertEntryStays(Entity.DATABASE_SCHEMA, ownedSchema.getId(), OWNERS, ids(schemaOwner));
  }

  @Test
  void removingTheDatabaseOwnerPreservesTheNearerSchemaOwner(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    EntityReference databaseOwner = SharedEntities.get().USER1_REF;
    EntityReference schemaOwner = SharedEntities.get().USER2_REF;
    DatabaseService service =
        DatabaseServiceTestFactory.createPostgresWithName(ns.shortPrefix("service"), ns);
    Database database =
        client
            .databases()
            .create(
                new CreateDatabase()
                    .withName(ns.shortPrefix("db"))
                    .withService(service.getFullyQualifiedName())
                    .withOwners(List.of(databaseOwner)));
    DatabaseSchema ownedSchema =
        createSchema(client, ns, database, "owned_schema", List.of(schemaOwner), List.of());
    DatabaseSchema openSchema = createSchema(client, ns, database, "open_schema", null, List.of());
    Table underOwnedSchema = createTable(client, ns, ownedSchema, "under_owned");
    Table underOpenSchema = createTable(client, ns, openSchema, "under_open");
    awaitEntry(Entity.TABLE, underOwnedSchema.getId(), OWNERS, ids(schemaOwner));
    awaitEntry(Entity.TABLE, underOpenSchema.getId(), OWNERS, ids(databaseOwner));

    Database owned = client.databases().get(database.getId().toString(), OWNERS);
    client.databases().update(database.getId().toString(), owned.withOwners(List.of()));

    assertEquals(ids(schemaOwner), apiTableOwners(client, underOwnedSchema));
    assertEquals(List.of(), apiTableOwners(client, underOpenSchema));
    awaitEntry(Entity.TABLE, underOpenSchema.getId(), OWNERS, List.of());
    assertEntryStays(Entity.TABLE, underOwnedSchema.getId(), OWNERS, ids(schemaOwner));
  }

  @Test
  void aDeletedSchemaOwnerDoesNotInterruptDatabaseOwnerInheritance(TestNamespace ns)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    String ownerName = ns.shortPrefix("owner");
    User schemaOwner =
        ns.trackRoot(
            Entity.USER,
            client
                .users()
                .create(
                    new CreateUser()
                        .withName(ownerName)
                        .withEmail(ownerName + "@test.openmetadata.org")));
    DatabaseService service =
        DatabaseServiceTestFactory.createPostgresWithName(ns.shortPrefix("service"), ns);
    Database database = createDatabase(client, ns, service, "db", List.of());
    DatabaseSchema schema =
        createSchema(
            client, ns, database, "schema", List.of(schemaOwner.getEntityReference()), List.of());
    Table table = createTable(client, ns, schema, "table");
    awaitEntry(Entity.TABLE, table.getId(), OWNERS, List.of(schemaOwner.getId().toString()));

    client.users().delete(schemaOwner.getId());
    assertEquals(List.of(), apiTableOwners(client, table));

    EntityReference databaseOwner = SharedEntities.get().USER1_REF;
    Database current = client.databases().get(database.getId().toString(), OWNERS);
    client
        .databases()
        .update(database.getId().toString(), current.withOwners(List.of(databaseOwner)));

    assertEquals(ids(databaseOwner), apiTableOwners(client, table));
    awaitEntry(Entity.TABLE, table.getId(), OWNERS, ids(databaseOwner));
  }

  @Test
  void aDatabaseOwnerLeavesTestCasesWithTheOwnerOfTheirTable(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    EntityReference databaseOwner = SharedEntities.get().USER1_REF;
    EntityReference tableOwner = SharedEntities.get().USER3_REF;
    DatabaseService service =
        DatabaseServiceTestFactory.createPostgresWithName(ns.shortPrefix("service"), ns);
    Database database = createDatabase(client, ns, service, "tc_db", List.of());
    DatabaseSchema schema = createSchema(client, ns, database, "tc_schema", null, List.of());
    Table ownedTable = createTable(client, ns, schema, "owned_table");
    Table owned = client.tables().get(ownedTable.getId().toString(), OWNERS);
    client.tables().update(ownedTable.getId().toString(), owned.withOwners(List.of(tableOwner)));
    Table openTable = createTable(client, ns, schema, "open_table");
    TestCase onOwnedTable = createTestCase(client, ns, ownedTable, "on_owned");
    TestCase onOpenTable = createTestCase(client, ns, openTable, "on_open");

    Database withOwner = client.databases().get(database.getId().toString(), OWNERS);
    client
        .databases()
        .update(database.getId().toString(), withOwner.withOwners(List.of(databaseOwner)));

    assertEquals(ids(tableOwner), apiTestCaseOwners(client, onOwnedTable));
    assertEquals(ids(databaseOwner), apiTestCaseOwners(client, onOpenTable));
    awaitEntry(Entity.TEST_CASE, onOpenTable.getId(), OWNERS, ids(databaseOwner));
    assertEntryStays(Entity.TEST_CASE, onOwnedTable.getId(), OWNERS, ids(tableOwner));
  }

  @Test
  void aDatabaseDomainReachesOnlyTheEntriesThatInheritItThroughTheDatabase(TestNamespace ns)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Domain databaseDomain = createDomain(client, ns, "db_domain");
    Domain schemaDomain = createDomain(client, ns, "schema_domain");
    DatabaseService service =
        DatabaseServiceTestFactory.createPostgresWithName(ns.shortPrefix("service"), ns);
    Database database = createDatabase(client, ns, service, "dom_db", List.of());
    DatabaseSchema ownedSchema =
        createSchema(
            client,
            ns,
            database,
            "dom_owned_schema",
            null,
            List.of(schemaDomain.getFullyQualifiedName()));
    DatabaseSchema openSchema =
        createSchema(client, ns, database, "dom_open_schema", null, List.of());
    Table underOwnedSchema = createTable(client, ns, ownedSchema, "dom_under_owned");
    Table underOpenSchema = createTable(client, ns, openSchema, "dom_under_open");

    Database withDomain = client.databases().get(database.getId().toString(), DOMAINS);
    client
        .databases()
        .update(
            database.getId().toString(),
            withDomain.withDomains(List.of(databaseDomain.getEntityReference())));

    assertEquals(ids(schemaDomain), apiTableDomains(client, underOwnedSchema));
    assertEquals(ids(databaseDomain), apiTableDomains(client, underOpenSchema));
    awaitEntry(Entity.TABLE, underOpenSchema.getId(), DOMAINS, ids(databaseDomain));
    assertEntryStays(Entity.TABLE, underOwnedSchema.getId(), DOMAINS, ids(schemaDomain));
    assertEntryStays(Entity.DATABASE_SCHEMA, ownedSchema.getId(), DOMAINS, ids(schemaDomain));

    Database inDomain = client.databases().get(database.getId().toString(), DOMAINS);
    client.databases().update(database.getId().toString(), inDomain.withDomains(List.of()));

    assertEquals(ids(schemaDomain), apiTableDomains(client, underOwnedSchema));
    assertEquals(List.of(), apiTableDomains(client, underOpenSchema));
    awaitEntry(Entity.TABLE, underOpenSchema.getId(), DOMAINS, List.of());
    assertEntryStays(Entity.TABLE, underOwnedSchema.getId(), DOMAINS, ids(schemaDomain));
  }

  /**
   * Service, database, schema, table. A database inherits its service's domain but not its owner, so
   * the service's owner reaches nothing below it; its domain reaches every entry except those under
   * a database or schema with a domain of its own.
   */
  @Test
  void aServiceChangeReachesOnlyTheEntriesThatInheritItThroughTheService(TestNamespace ns)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    EntityReference serviceOwner = SharedEntities.get().USER1_REF;
    Domain serviceDomain = createDomain(client, ns, "svc_domain");
    Domain databaseDomain = createDomain(client, ns, "svc_db_domain");
    Domain schemaDomain = createDomain(client, ns, "svc_schema_domain");
    DatabaseService service =
        DatabaseServiceTestFactory.createPostgresWithName(ns.shortPrefix("service"), ns);
    Database openDatabase = createDatabase(client, ns, service, "svc_open_db", List.of());
    Database domainDatabase =
        createDatabase(
            client, ns, service, "svc_domain_db", List.of(databaseDomain.getFullyQualifiedName()));
    DatabaseSchema openSchema =
        createSchema(client, ns, openDatabase, "svc_open_schema", null, List.of());
    DatabaseSchema domainSchema =
        createSchema(
            client,
            ns,
            openDatabase,
            "svc_domain_schema",
            null,
            List.of(schemaDomain.getFullyQualifiedName()));
    DatabaseSchema underDomainDatabase =
        createSchema(client, ns, domainDatabase, "svc_under_db_schema", null, List.of());
    Table open = createTable(client, ns, openSchema, "svc_open");
    Table underDomainSchema = createTable(client, ns, domainSchema, "svc_under_schema");
    Table underDomainDb = createTable(client, ns, underDomainDatabase, "svc_under_db");

    DatabaseService current =
        client.databaseServices().get(service.getId().toString(), "owners,domains");
    client
        .databaseServices()
        .update(
            service.getId().toString(),
            current
                .withOwners(List.of(serviceOwner))
                .withDomains(List.of(serviceDomain.getEntityReference())));

    assertEquals(List.of(), apiTableOwners(client, open));
    assertEquals(ids(serviceDomain), apiTableDomains(client, open));
    assertEquals(ids(schemaDomain), apiTableDomains(client, underDomainSchema));
    assertEquals(ids(databaseDomain), apiTableDomains(client, underDomainDb));
    awaitEntry(Entity.TABLE, open.getId(), DOMAINS, ids(serviceDomain));
    awaitEntry(Entity.DATABASE, openDatabase.getId(), DOMAINS, ids(serviceDomain));
    assertEntryStays(Entity.DATABASE, openDatabase.getId(), OWNERS, List.of());
    assertEntryStays(Entity.DATABASE_SCHEMA, openSchema.getId(), OWNERS, List.of());
    assertEntryStays(Entity.TABLE, open.getId(), OWNERS, List.of());
    assertEntryStays(Entity.TABLE, underDomainSchema.getId(), DOMAINS, ids(schemaDomain));
    assertEntryStays(Entity.TABLE, underDomainDb.getId(), DOMAINS, ids(databaseDomain));
  }

  private static Database createDatabase(
      OpenMetadataClient client,
      TestNamespace ns,
      DatabaseService service,
      String name,
      List<String> domains) {
    return client
        .databases()
        .create(
            new CreateDatabase()
                .withName(ns.shortPrefix(name))
                .withService(service.getFullyQualifiedName())
                .withDomains(domains));
  }

  private static DatabaseSchema createSchema(
      OpenMetadataClient client,
      TestNamespace ns,
      Database database,
      String name,
      List<EntityReference> owners,
      List<String> domains) {
    return client
        .databaseSchemas()
        .create(
            new CreateDatabaseSchema()
                .withName(ns.shortPrefix(name))
                .withDatabase(database.getFullyQualifiedName())
                .withOwners(owners)
                .withDomains(domains));
  }

  private static Table createTable(
      OpenMetadataClient client, TestNamespace ns, DatabaseSchema schema, String name) {
    return client
        .tables()
        .create(
            new CreateTable()
                .withName(ns.shortPrefix(name))
                .withDatabaseSchema(schema.getFullyQualifiedName())
                .withColumns(List.of(ColumnBuilder.of("id", "BIGINT").build())));
  }

  private static TestCase createTestCase(
      OpenMetadataClient client, TestNamespace ns, Table table, String name) {
    CreateTestCase request = new CreateTestCase();
    request.setName(ns.shortPrefix(name));
    request.setEntityLink("<#E::table::" + table.getFullyQualifiedName() + ">");
    request.setTestDefinition("tableRowCountToEqual");
    request.setParameterValues(
        List.of(new TestCaseParameterValue().withName("value").withValue("100")));
    return client.testCases().create(request);
  }

  private static Domain createDomain(OpenMetadataClient client, TestNamespace ns, String name) {
    return ns.trackRoot(
        Entity.DOMAIN,
        client
            .domains()
            .create(
                new CreateDomain()
                    .withName(ns.shortPrefix(name))
                    .withDomainType(CreateDomain.DomainType.AGGREGATE)
                    .withDescription("Nearest inherited value propagation")));
  }

  private static List<String> apiTableOwners(OpenMetadataClient client, Table table) {
    return refIds(client.tables().get(table.getId().toString(), OWNERS).getOwners());
  }

  private static List<String> apiTableDomains(OpenMetadataClient client, Table table) {
    return refIds(client.tables().get(table.getId().toString(), DOMAINS).getDomains());
  }

  private static List<String> apiTestCaseOwners(OpenMetadataClient client, TestCase testCase) {
    return refIds(client.testCases().get(testCase.getId().toString(), OWNERS).getOwners());
  }

  private static List<String> refIds(List<EntityReference> refs) {
    return refs == null ? List.of() : refs.stream().map(ref -> ref.getId().toString()).toList();
  }

  private static List<String> ids(EntityReference ref) {
    return List.of(ref.getId().toString());
  }

  private static List<String> ids(Domain domain) {
    return List.of(domain.getId().toString());
  }

  private static void awaitEntry(String entityType, UUID id, String field, List<String> expected) {
    Awaitility.await("%s %s of %s in search".formatted(entityType, field, id))
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofMillis(500))
        .ignoreExceptions()
        .untilAsserted(() -> assertEquals(expected, entryIds(entityType, id, field)));
  }

  // The change has reached this entry's siblings by now; it must not reach this one.
  private static void assertEntryStays(
      String entityType, UUID id, String field, List<String> expected) {
    Awaitility.await("%s %s of %s stays in search".formatted(entityType, field, id))
        .during(UNCHANGED_FOR)
        .atMost(UNCHANGED_FOR.plusSeconds(5))
        .pollInterval(Duration.ofMillis(250))
        .untilAsserted(() -> assertEquals(expected, entryIds(entityType, id, field)));
  }

  private static List<String> entryIds(String entityType, UUID id, String field) throws Exception {
    SearchRepository repository = Entity.getSearchRepository();
    String index =
        repository.getIndexMapping(entityType).getIndexName(repository.getClusterAlias());
    JsonNode doc = MAPPER.readTree(search("GET", "/%s/_doc/%s".formatted(index, id)));
    return StreamSupport.stream(doc.path("_source").path(field).spliterator(), false)
        .map(ref -> ref.path("id").asText())
        .toList();
  }

  private static Map<String, List<String>> entryOwnersMatching(
      String entityType, String field, UUID value) throws Exception {
    JsonNode hits =
        MAPPER
            .readTree(
                search(
                    "POST",
                    "/%s/_search".formatted(indexOf(entityType)),
                    """
                    {"size": 1000, "_source": ["id", "owners"],
                     "query": {"term": {"%s": "%s"}}}
                    """
                        .formatted(field, value)))
            .path("hits")
            .path("hits");
    Map<String, List<String>> owners = new LinkedHashMap<>();
    for (JsonNode hit : hits) {
      owners.put(
          hit.path("_id").asText(),
          StreamSupport.stream(hit.path("_source").path(OWNERS).spliterator(), false)
              .map(ref -> ref.path("id").asText())
              .toList());
    }
    return owners;
  }

  private static void awaitColumnOwners(UUID tableId, List<String> expected) {
    Awaitility.await("column owners of table %s in search".formatted(tableId))
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofMillis(500))
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              Map<String, List<String>> columns =
                  entryOwnersMatching(Entity.TABLE_COLUMN, "table.id", tableId);
              assertEquals(1, columns.size());
              columns.values().forEach(owners -> assertEquals(expected, owners));
            });
  }

  private static String indexOf(String entityType) {
    SearchRepository repository = Entity.getSearchRepository();
    return repository.getIndexMapping(entityType).getIndexName(repository.getClusterAlias());
  }

  private static String search(String method, String path) throws Exception {
    return search(method, path, null);
  }

  private static String search(String method, String path, String body) throws Exception {
    Request request = new Request(method, path);
    if (body != null) {
      request.setJsonEntity(body);
    }
    try (Rest5Client client = TestSuiteBootstrap.createSearchClient()) {
      return new String(
          client.performRequest(request).getEntity().getContent().readAllBytes(),
          StandardCharsets.UTF_8);
    }
  }
}
