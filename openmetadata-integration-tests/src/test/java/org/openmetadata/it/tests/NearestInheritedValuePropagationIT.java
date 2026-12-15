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
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.stream.StreamSupport;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.bootstrap.SharedEntities;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateDatabase;
import org.openmetadata.schema.api.data.CreateDatabaseSchema;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.api.tests.CreateTestCase;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.tests.TestCaseParameterValue;
import org.openmetadata.schema.type.EntityReference;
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

  private static String search(String method, String path) throws Exception {
    try (Rest5Client client = TestSuiteBootstrap.createSearchClient()) {
      return new String(
          client.performRequest(new Request(method, path)).getEntity().getContent().readAllBytes(),
          StandardCharsets.UTF_8);
    }
  }
}
