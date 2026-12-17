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
import static org.openmetadata.it.tests.NearestInheritedFixtures.apiTableDomains;
import static org.openmetadata.it.tests.NearestInheritedFixtures.apiTableOwners;
import static org.openmetadata.it.tests.NearestInheritedFixtures.apiTestCaseOwners;
import static org.openmetadata.it.tests.NearestInheritedFixtures.createDataProduct;
import static org.openmetadata.it.tests.NearestInheritedFixtures.createDatabase;
import static org.openmetadata.it.tests.NearestInheritedFixtures.createDomain;
import static org.openmetadata.it.tests.NearestInheritedFixtures.createSchema;
import static org.openmetadata.it.tests.NearestInheritedFixtures.createTable;
import static org.openmetadata.it.tests.NearestInheritedFixtures.createTableInDataProduct;
import static org.openmetadata.it.tests.NearestInheritedFixtures.createTestCase;
import static org.openmetadata.it.tests.NearestInheritedFixtures.ids;
import static org.openmetadata.it.tests.NearestInheritedFixtures.refIds;
import static org.openmetadata.it.tests.NearestInheritedSearchAssertions.DOMAINS;
import static org.openmetadata.it.tests.NearestInheritedSearchAssertions.OWNERS;
import static org.openmetadata.it.tests.NearestInheritedSearchAssertions.assertEntryStays;
import static org.openmetadata.it.tests.NearestInheritedSearchAssertions.awaitColumnDomains;
import static org.openmetadata.it.tests.NearestInheritedSearchAssertions.awaitColumnOwners;
import static org.openmetadata.it.tests.NearestInheritedSearchAssertions.awaitEntry;
import static org.openmetadata.it.tests.NearestInheritedSearchAssertions.entryOwnersMatching;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.bootstrap.SharedEntities;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateDatabase;
import org.openmetadata.schema.api.data.CreateStoredProcedure;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.data.StoredProcedureCode;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.StoredProcedure;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.domains.DataProduct;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.StoredProcedureLanguage;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.fluent.builders.ColumnBuilder;
import org.openmetadata.service.Entity;

/**
 * An entity with no owner or domain of its own takes the one of its nearest ancestor that has one,
 * and only where its type inherits that field. A change further up the tree must reach, in search,
 * only the entries that inherit it through the changed entity, so that each entry says what the API
 * says. This class covers the database
 * hierarchy: services, databases, schemas, tables and columns, stored procedures, test suites and
 * test cases.
 */
@ExtendWith(TestNamespaceExtension.class)
public class NearestInheritedDatabaseValuePropagationIT {
  private static final ObjectMapper MAPPER = new ObjectMapper();

  @Test
  void aTableOwnerSetRightAfterADatabaseOwnerIsTheOneItsTestCasesKeepInSearch(
      final TestNamespace ns) throws Exception {
    final OpenMetadataClient client = SdkClients.adminClient();
    final EntityReference databaseOwner = SharedEntities.get().USER1_REF;
    final EntityReference tableOwner = SharedEntities.get().USER3_REF;
    final DatabaseService service =
        DatabaseServiceTestFactory.createPostgresWithName(ns.shortPrefix("service"), ns);
    final Database database = createDatabase(client, ns, service, "race_db", List.of());
    final DatabaseSchema schema =
        createSchema(client, ns, database, "race_schema", null, List.of());
    final Table table = createTable(client, ns, schema, "race_table");
    final TestCase testCase = createTestCase(client, ns, table, "race_case");

    final String databaseId = database.getId().toString();
    client
        .databases()
        .update(
            databaseId,
            client.databases().get(databaseId, OWNERS).withOwners(List.of(databaseOwner)));
    final String tableId = table.getId().toString();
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
  void databaseOwnerChangesAcrossManyOwnedTables(final TestNamespace ns) throws Exception {
    final OpenMetadataClient client = SdkClients.adminClient();
    final EntityReference databaseOwner = SharedEntities.get().USER1_REF;
    final EntityReference tableOwner = SharedEntities.get().USER2_REF;
    final DatabaseService service =
        DatabaseServiceTestFactory.createPostgresWithName(ns.shortPrefix("service"), ns);
    final Database database = createDatabase(client, ns, service, "db", List.of());
    final DatabaseSchema schema = createSchema(client, ns, database, "schema", null, List.of());
    final List<CreateTable> ownedTables =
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
      final List<CreateTable> batch =
          ownedTables.subList(start, Math.min(start + 100, ownedTables.size()));
      assertEquals(batch.size(), client.tables().bulkCreateOrUpdate(batch).getNumberOfRowsPassed());
    }
    final Table assigned =
        client.tables().getByName(schema.getFullyQualifiedName() + ".assigned_256");
    final Table open = createTable(client, ns, schema, "open");
    final TestCase assignedTest = createTestCase(client, ns, assigned, "assigned_test");
    final TestCase openTest = createTestCase(client, ns, open, "open_test");
    final String databaseId = database.getId().toString();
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
    final Map<String, List<String>> tableOwners =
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
  void aDatabaseOwnerReachesStoredProceduresTestSuitesAndDeletedTables(final TestNamespace ns)
      throws Exception {
    final OpenMetadataClient client = SdkClients.adminClient();
    final EntityReference databaseOwner = SharedEntities.get().USER1_REF;
    final DatabaseService service =
        DatabaseServiceTestFactory.createPostgresWithName(ns.shortPrefix("service"), ns);
    final Database database = createDatabase(client, ns, service, "sp_db", List.of());
    final DatabaseSchema schema = createSchema(client, ns, database, "sp_schema", null, List.of());
    final StoredProcedure procedure =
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
    final Table tested = createTable(client, ns, schema, "tested");
    createTestCase(client, ns, tested, "row_count");
    final UUID basicSuite =
        client.tables().get(tested.getId().toString(), "testSuite").getTestSuite().getId();
    final Table deleted = createTable(client, ns, schema, "deleted");
    client.tables().delete(deleted.getId().toString());

    final Database current = client.databases().get(database.getId().toString(), OWNERS);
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
  void aDatabaseOwnerReachesOnlyTheEntriesThatInheritItThroughTheDatabase(final TestNamespace ns)
      throws Exception {
    final OpenMetadataClient client = SdkClients.adminClient();
    final EntityReference databaseOwner = SharedEntities.get().USER1_REF;
    final EntityReference schemaOwner = SharedEntities.get().USER2_REF;
    final DatabaseService service =
        DatabaseServiceTestFactory.createPostgresWithName(ns.shortPrefix("service"), ns);
    final Database database = createDatabase(client, ns, service, "db", List.of());
    final DatabaseSchema ownedSchema =
        createSchema(client, ns, database, "owned_schema", List.of(schemaOwner), List.of());
    final DatabaseSchema openSchema =
        createSchema(client, ns, database, "open_schema", null, List.of());
    final Table underOwnedSchema = createTable(client, ns, ownedSchema, "under_owned");
    final Table underOpenSchema = createTable(client, ns, openSchema, "under_open");

    final Database withOwner = client.databases().get(database.getId().toString(), OWNERS);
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
  void removingTheDatabaseOwnerPreservesTheNearerSchemaOwner(final TestNamespace ns)
      throws Exception {
    final OpenMetadataClient client = SdkClients.adminClient();
    final EntityReference databaseOwner = SharedEntities.get().USER1_REF;
    final EntityReference schemaOwner = SharedEntities.get().USER2_REF;
    final DatabaseService service =
        DatabaseServiceTestFactory.createPostgresWithName(ns.shortPrefix("service"), ns);
    final Database database =
        client
            .databases()
            .create(
                new CreateDatabase()
                    .withName(ns.shortPrefix("db"))
                    .withService(service.getFullyQualifiedName())
                    .withOwners(List.of(databaseOwner)));
    final DatabaseSchema ownedSchema =
        createSchema(client, ns, database, "owned_schema", List.of(schemaOwner), List.of());
    final DatabaseSchema openSchema =
        createSchema(client, ns, database, "open_schema", null, List.of());
    final Table underOwnedSchema = createTable(client, ns, ownedSchema, "under_owned");
    final Table underOpenSchema = createTable(client, ns, openSchema, "under_open");
    awaitEntry(Entity.TABLE, underOwnedSchema.getId(), OWNERS, ids(schemaOwner));
    awaitEntry(Entity.TABLE, underOpenSchema.getId(), OWNERS, ids(databaseOwner));

    final Database owned = client.databases().get(database.getId().toString(), OWNERS);
    client.databases().update(database.getId().toString(), owned.withOwners(List.of()));

    assertEquals(ids(schemaOwner), apiTableOwners(client, underOwnedSchema));
    assertEquals(List.of(), apiTableOwners(client, underOpenSchema));
    awaitEntry(Entity.TABLE, underOpenSchema.getId(), OWNERS, List.of());
    assertEntryStays(Entity.TABLE, underOwnedSchema.getId(), OWNERS, ids(schemaOwner));
  }

  @Test
  void aDeletedSchemaOwnerDoesNotInterruptDatabaseOwnerInheritance(final TestNamespace ns)
      throws Exception {
    final OpenMetadataClient client = SdkClients.adminClient();
    final String ownerName = ns.shortPrefix("owner");
    final User schemaOwner =
        ns.trackRoot(
            Entity.USER,
            client
                .users()
                .create(
                    new CreateUser()
                        .withName(ownerName)
                        .withEmail(ownerName + "@test.openmetadata.org")));
    final DatabaseService service =
        DatabaseServiceTestFactory.createPostgresWithName(ns.shortPrefix("service"), ns);
    final Database database = createDatabase(client, ns, service, "db", List.of());
    final DatabaseSchema schema =
        createSchema(
            client, ns, database, "schema", List.of(schemaOwner.getEntityReference()), List.of());
    final Table table = createTable(client, ns, schema, "table");
    awaitEntry(Entity.TABLE, table.getId(), OWNERS, List.of(schemaOwner.getId().toString()));

    client.users().delete(schemaOwner.getId());
    assertEquals(List.of(), apiTableOwners(client, table));

    final EntityReference databaseOwner = SharedEntities.get().USER1_REF;
    final Database current = client.databases().get(database.getId().toString(), OWNERS);
    client
        .databases()
        .update(database.getId().toString(), current.withOwners(List.of(databaseOwner)));

    assertEquals(ids(databaseOwner), apiTableOwners(client, table));
    awaitEntry(Entity.TABLE, table.getId(), OWNERS, ids(databaseOwner));
  }

  @Test
  void aDatabaseOwnerLeavesTestCasesWithTheOwnerOfTheirTable(final TestNamespace ns)
      throws Exception {
    final OpenMetadataClient client = SdkClients.adminClient();
    final EntityReference databaseOwner = SharedEntities.get().USER1_REF;
    final EntityReference tableOwner = SharedEntities.get().USER3_REF;
    final DatabaseService service =
        DatabaseServiceTestFactory.createPostgresWithName(ns.shortPrefix("service"), ns);
    final Database database = createDatabase(client, ns, service, "tc_db", List.of());
    final DatabaseSchema schema = createSchema(client, ns, database, "tc_schema", null, List.of());
    final Table ownedTable = createTable(client, ns, schema, "owned_table");
    final Table owned = client.tables().get(ownedTable.getId().toString(), OWNERS);
    client.tables().update(ownedTable.getId().toString(), owned.withOwners(List.of(tableOwner)));
    final Table openTable = createTable(client, ns, schema, "open_table");
    final TestCase onOwnedTable = createTestCase(client, ns, ownedTable, "on_owned");
    final TestCase onOpenTable = createTestCase(client, ns, openTable, "on_open");

    final Database withOwner = client.databases().get(database.getId().toString(), OWNERS);
    client
        .databases()
        .update(database.getId().toString(), withOwner.withOwners(List.of(databaseOwner)));

    assertEquals(ids(tableOwner), apiTestCaseOwners(client, onOwnedTable));
    assertEquals(ids(databaseOwner), apiTestCaseOwners(client, onOpenTable));
    awaitEntry(Entity.TEST_CASE, onOpenTable.getId(), OWNERS, ids(databaseOwner));
    assertEntryStays(Entity.TEST_CASE, onOwnedTable.getId(), OWNERS, ids(tableOwner));
  }

  /**
   * A data product move leaves the table's {@code updatedAt}, so a reconcile page of its database
   * that read the table before the move must not write the old domain over the table's document or
   * its column documents. The move follows the database's domain change at once, which is as close
   * as a test gets to the page's read and write; the unit test forces the interleaving.
   */
  @Test
  void aTableMovedByADataProductRightAfterItsDatabaseDomainChangedKeepsTheMovedDomainInSearch(
      final TestNamespace ns) throws Exception {
    final OpenMetadataClient client = SdkClients.adminClient();
    final Domain held = createDomain(client, ns, "held_domain");
    final Domain movedTo = createDomain(client, ns, "moved_domain");
    final Domain databaseDomain = createDomain(client, ns, "db_move_domain");
    final DatabaseService service =
        DatabaseServiceTestFactory.createPostgresWithName(ns.shortPrefix("service"), ns);
    final Database database = createDatabase(client, ns, service, "move_db", List.of());
    final DatabaseSchema schema =
        createSchema(client, ns, database, "move_schema", null, List.of());
    final DataProduct dataProduct = createDataProduct(client, ns, "move_product", held);
    final Table table =
        createTableInDataProduct(client, ns, schema, "move_table", held, dataProduct);
    awaitEntry(Entity.TABLE, table.getId(), DOMAINS, ids(held));

    final String databaseId = database.getId().toString();
    client
        .databases()
        .update(
            databaseId,
            client
                .databases()
                .get(databaseId, DOMAINS)
                .withDomains(List.of(databaseDomain.getEntityReference())));
    final ArrayNode domains = MAPPER.createArrayNode();
    domains.addObject().put("id", movedTo.getId().toString()).put("type", Entity.DOMAIN);
    final ArrayNode patch = MAPPER.createArrayNode();
    patch.addObject().put("op", "add").put("path", "/domains").set("value", domains);
    client.dataProducts().patch(dataProduct.getId(), patch);

    assertEquals(ids(movedTo), apiTableDomains(client, table));
    awaitEntry(Entity.TABLE, table.getId(), DOMAINS, ids(movedTo));
    assertEntryStays(Entity.TABLE, table.getId(), DOMAINS, ids(movedTo));
    awaitColumnDomains(table.getId(), ids(movedTo));
  }

  @Test
  void aDatabaseDomainReachesOnlyTheEntriesThatInheritItThroughTheDatabase(final TestNamespace ns)
      throws Exception {
    final OpenMetadataClient client = SdkClients.adminClient();
    final Domain databaseDomain = createDomain(client, ns, "db_domain");
    final Domain schemaDomain = createDomain(client, ns, "schema_domain");
    final DatabaseService service =
        DatabaseServiceTestFactory.createPostgresWithName(ns.shortPrefix("service"), ns);
    final Database database = createDatabase(client, ns, service, "dom_db", List.of());
    final DatabaseSchema ownedSchema =
        createSchema(
            client,
            ns,
            database,
            "dom_owned_schema",
            null,
            List.of(schemaDomain.getFullyQualifiedName()));
    final DatabaseSchema openSchema =
        createSchema(client, ns, database, "dom_open_schema", null, List.of());
    final Table underOwnedSchema = createTable(client, ns, ownedSchema, "dom_under_owned");
    final Table underOpenSchema = createTable(client, ns, openSchema, "dom_under_open");

    final Database withDomain = client.databases().get(database.getId().toString(), DOMAINS);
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

    final Database inDomain = client.databases().get(database.getId().toString(), DOMAINS);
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
  void aServiceChangeReachesOnlyTheEntriesThatInheritItThroughTheService(final TestNamespace ns)
      throws Exception {
    final OpenMetadataClient client = SdkClients.adminClient();
    final EntityReference serviceOwner = SharedEntities.get().USER1_REF;
    final Domain serviceDomain = createDomain(client, ns, "svc_domain");
    final Domain databaseDomain = createDomain(client, ns, "svc_db_domain");
    final Domain schemaDomain = createDomain(client, ns, "svc_schema_domain");
    final DatabaseService service =
        DatabaseServiceTestFactory.createPostgresWithName(ns.shortPrefix("service"), ns);
    final Database openDatabase = createDatabase(client, ns, service, "svc_open_db", List.of());
    final Database domainDatabase =
        createDatabase(
            client, ns, service, "svc_domain_db", List.of(databaseDomain.getFullyQualifiedName()));
    final DatabaseSchema openSchema =
        createSchema(client, ns, openDatabase, "svc_open_schema", null, List.of());
    final DatabaseSchema domainSchema =
        createSchema(
            client,
            ns,
            openDatabase,
            "svc_domain_schema",
            null,
            List.of(schemaDomain.getFullyQualifiedName()));
    final DatabaseSchema underDomainDatabase =
        createSchema(client, ns, domainDatabase, "svc_under_db_schema", null, List.of());
    final Table open = createTable(client, ns, openSchema, "svc_open");
    final Table underDomainSchema = createTable(client, ns, domainSchema, "svc_under_schema");
    final Table underDomainDb = createTable(client, ns, underDomainDatabase, "svc_under_db");

    final DatabaseService current =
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
}
