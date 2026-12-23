package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.openmetadata.it.tests.RdfQualityEvidenceFixtures.table;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.it.bootstrap.FusekiTestImage;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.GlossaryTestFactory;
import org.openmetadata.it.factories.UserTestFactory;
import org.openmetadata.it.util.RdfTestUtils;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestLane;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.configuration.rdf.RdfConfiguration;
import org.openmetadata.schema.api.data.CreateDatabase;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.rdf.SparqlQuery;
import org.openmetadata.schema.api.rdf.SparqlRdfDirection;
import org.openmetadata.schema.api.rdf.SparqlRdfTerm;
import org.openmetadata.schema.api.rdf.SparqlRdfTermType;
import org.openmetadata.schema.api.rdf.SparqlResponse;
import org.openmetadata.schema.api.rdf.SparqlTripleTerm;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.TableConstraint;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.fluent.Tables;
import org.openmetadata.sdk.fluent.builders.ColumnBuilder;
import org.openmetadata.sdk.fluent.builders.TestCaseBuilder;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;

/**
 * Integration tests for RDF resource operations.
 *
 * <p>Tests verify that entities are properly stored in the RDF knowledge graph when RDF is enabled.
 * Uses the Fuseki SPARQL endpoint to verify entity creation, updates, and deletion.
 *
 * <p>Runs alone in the rdf lane's isolated fork ({@link TestLane#SERIAL}): its waits give the
 * server's shared RDF live write queue {@link #PROJECTION_TIMEOUT} to deliver its own entities,
 * which holds only while no other class's writes queue ahead of them.
 *
 * <p>Migrated from: org.openmetadata.service.resources.rdf.RdfResourceTest
 */
@Tag(TestLane.RDF)
@Tag(TestLane.SERIAL)
@ExtendWith(TestNamespaceExtension.class)
public class RdfResourceIT {

  private static final String TABLE_RDF_TYPE = "dcat:Dataset";
  // The projection writes asynchronously; RdfTestUtils waits as long for an entity to appear.
  private static final Duration PROJECTION_TIMEOUT = Duration.ofSeconds(30);
  private static final String BASE_URI = "https://open-metadata.org/";
  private static final String OM_NS = BASE_URI + "ontology/";
  private static final String POLICY_FILTER_STATUS = "Knowledge Graph Policy Filter";
  private static final String SPARQL_JSON = "application/sparql-results+json";
  private static final String TRIPLE_TERM_CONSTRUCT =
      """
      PREFIX rdf: <http://www.w3.org/1999/02/22-rdf-syntax-ns#>
      CONSTRUCT { <urn:rdf12:reifier> rdf:reifies <<( <urn:rdf12:s> <urn:rdf12:p> "cat"@ar--rtl )>> }
      WHERE {}
      """;
  private static final HttpClient HTTP_CLIENT =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(30)).build();

  private static boolean enabledServerRdf;

  @BeforeAll
  static void enableRdf() {
    assumeTrue(
        RdfTestUtils.isRdfEnabled(),
        "RDF is disabled for this test run. Use the RDF test profile to execute RdfResourceIT.");
    RdfConfiguration rdfConfig = new RdfConfiguration();
    rdfConfig.setEnabled(true);
    rdfConfig.setBaseUri(URI.create(BASE_URI));
    rdfConfig.setStorageType(RdfConfiguration.StorageType.FUSEKI);
    rdfConfig.setRemoteEndpoint(URI.create(TestSuiteBootstrap.getFusekiEndpoint()));
    rdfConfig.setUsername("admin");
    rdfConfig.setPassword("test-admin");
    rdfConfig.setDataset("openmetadata");
    enabledServerRdf = RdfTestUtils.enableServerRdf(rdfConfig);
  }

  @AfterAll
  static void disableRdf() {
    RdfTestUtils.disableServerRdf(enabledServerRdf);
  }

  @Test
  void testEntityStoredInRdf(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);

    CreateTable createRequest = new CreateTable();
    createRequest.setName(ns.prefix("rdfStorageTable"));
    createRequest.setDatabaseSchema(schema.getFullyQualifiedName());
    createRequest.setDescription("Table for RDF storage test");

    List<Column> columns =
        List.of(
            ColumnBuilder.of("id", "BIGINT").primaryKey().notNull().build(),
            ColumnBuilder.of("name", "VARCHAR").dataLength(255).build());
    createRequest.setColumns(columns);

    Table table = Tables.create(createRequest);
    assertNotNull(table.getId());

    RdfTestUtils.verifyEntityInRdf(table, TABLE_RDF_TYPE);
  }

  @Test
  void testMultipleEntitiesStoredInRdf(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);

    CreateTable createRequest1 = new CreateTable();
    createRequest1.setName(ns.prefix("rdfMulti1"));
    createRequest1.setDatabaseSchema(schema.getFullyQualifiedName());
    createRequest1.setDescription("First table for RDF multi test");
    createRequest1.setColumns(
        List.of(
            ColumnBuilder.of("id", "BIGINT").primaryKey().notNull().build(),
            ColumnBuilder.of("data", "VARCHAR").dataLength(100).build()));

    Table table1 = Tables.create(createRequest1);
    assertNotNull(table1.getId());

    CreateTable createRequest2 = new CreateTable();
    createRequest2.setName(ns.prefix("rdfMulti2"));
    createRequest2.setDatabaseSchema(schema.getFullyQualifiedName());
    createRequest2.setDescription("Second table for RDF multi test");
    createRequest2.setColumns(
        List.of(
            ColumnBuilder.of("id", "BIGINT").primaryKey().notNull().build(),
            ColumnBuilder.of("value", "VARCHAR").dataLength(100).build()));

    Table table2 = Tables.create(createRequest2);
    assertNotNull(table2.getId());

    RdfTestUtils.verifyEntityInRdf(table1, TABLE_RDF_TYPE);
    RdfTestUtils.verifyEntityInRdf(table2, TABLE_RDF_TYPE);
  }

  @Test
  void testEntityDeleteFromRdf(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);

    CreateTable createRequest = new CreateTable();
    createRequest.setName(ns.prefix("rdfDeleteTable"));
    createRequest.setDatabaseSchema(schema.getFullyQualifiedName());
    createRequest.setDescription("Table for RDF delete test");
    createRequest.setColumns(
        List.of(
            ColumnBuilder.of("id", "BIGINT").primaryKey().notNull().build(),
            ColumnBuilder.of("info", "VARCHAR").dataLength(200).build()));

    Table table = Tables.create(createRequest);
    assertNotNull(table.getId());

    RdfTestUtils.verifyEntityInRdf(table, TABLE_RDF_TYPE);

    Tables.delete(
        table.getId().toString(), java.util.Map.of("hardDelete", "true", "recursive", "true"));

    Awaitility.await("table " + table.getId() + " gone from the graph after its hard delete")
        .atMost(PROJECTION_TIMEOUT)
        .pollInterval(Duration.ofMillis(500))
        .untilAsserted(() -> RdfTestUtils.verifyEntityNotInRdf(table.getFullyQualifiedName()));
  }

  @Test
  void aDatabaseIsACatalogContainedByItsServiceAndOwnedByItsOwner(final TestNamespace ns) {
    final DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    final User owner = UserTestFactory.createUser(ns, "rdf_db_owner");
    final Database database =
        SdkClients.adminClient()
            .databases()
            .create(
                new CreateDatabase()
                    .withName(ns.prefix("rdf_db"))
                    .withService(service.getFullyQualifiedName())
                    .withOwners(List.of(owner.getEntityReference())));

    RdfTestUtils.verifyEntityInRdf(database, "dcat:Catalog");
    // The projection writes asynchronously, and these two checks do not wait on their own.
    Awaitility.await("service and owner edges of database " + database.getId())
        .atMost(PROJECTION_TIMEOUT)
        .pollInterval(Duration.ofMillis(500))
        .untilAsserted(
            () -> {
              RdfTestUtils.verifyContainsRelationshipInRdf(
                  service.getEntityReference(), database.getEntityReference());
              RdfTestUtils.verifyOwnerInRdf(
                  database.getFullyQualifiedName(), owner.getEntityReference());
            });
  }

  @Test
  void entityRdfReturns404ForSoftDeletedTableUntilRestored(final TestNamespace namespace) {
    final OpenMetadataClient client = SdkClients.adminClient();
    final Table table = table(namespace);
    client.tables().delete(table.getId().toString());
    assertEntityRdfStatus(Entity.TABLE, table.getId(), 404);

    client.tables().restore(table.getId());
    assertEntityRdfStatus(Entity.TABLE, table.getId(), 200);
  }

  @Test
  void entityRdfReturns404ForSoftDeletedTestCaseUntilRestored(final TestNamespace namespace) {
    final OpenMetadataClient client = SdkClients.adminClient();
    final Table table = table(namespace);
    final TestCase testCase =
        TestCaseBuilder.create(client)
            .name(namespace.prefix("rdf_test"))
            .forColumn(table, "status")
            .testDefinition("columnValuesToBeNotNull")
            .create();
    client.testCases().delete(testCase.getId().toString());
    assertEntityRdfStatus(Entity.TEST_CASE, testCase.getId(), 404);

    client.testCases().restore(testCase.getId());
    assertEntityRdfStatus(Entity.TEST_CASE, testCase.getId(), 200);
  }

  private static void assertEntityRdfStatus(
      final String entityType, final UUID id, final int expectedStatus) {
    final String endpoint = SdkClients.getServerUrl() + "/v1/rdf/entity/" + entityType + "/" + id;
    assertAll(
        Stream.of("", "?format=turtle", "?format=rdfxml", "?format=ntriples")
            .map(
                format ->
                    () -> {
                      final HttpRequest request =
                          HttpRequest.newBuilder(URI.create(endpoint + format))
                              .header("Authorization", "Bearer " + SdkClients.getAdminToken())
                              .GET()
                              .build();
                      final HttpResponse<String> response =
                          HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
                      assertEquals(expectedStatus, response.statusCode(), request.uri().toString());
                    }));
  }

  @Test
  void testEntityUpdateInRdf(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);

    CreateTable createRequest = new CreateTable();
    createRequest.setName(ns.prefix("rdfUpdateTable"));
    createRequest.setDatabaseSchema(schema.getFullyQualifiedName());
    createRequest.setDescription("Table for RDF update test");
    createRequest.setColumns(
        List.of(
            ColumnBuilder.of("id", "BIGINT").primaryKey().notNull().build(),
            ColumnBuilder.of("original", "VARCHAR").dataLength(100).build()));

    Table table = Tables.create(createRequest);
    assertNotNull(table.getId());

    RdfTestUtils.verifyEntityInRdf(table, TABLE_RDF_TYPE);

    table.setDescription("Updated description for RDF test");
    Table updated = Tables.update(table.getId().toString(), table);
    assertNotNull(updated);

    Awaitility.await("table " + updated.getId() + " updated in the graph")
        .atMost(PROJECTION_TIMEOUT)
        .pollInterval(Duration.ofMillis(500))
        .untilAsserted(() -> RdfTestUtils.verifyEntityUpdatedInRdf(updated));
  }

  // ---------------------------------------------------------------------------
  // Phase-1 knowledge-graph fidelity tests (P1.1, P1.2, P1.7, P1.9).
  // These exercise the new column / constraint / SHACL / ontology behavior
  // against the same Fuseki container used by the tests above.
  // ---------------------------------------------------------------------------

  @Test
  void testColumnIsNamedRdfResource(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);

    CreateTable createRequest = new CreateTable();
    createRequest.setName(ns.prefix("rdfColumnUriTable"));
    createRequest.setDatabaseSchema(schema.getFullyQualifiedName());
    createRequest.setColumns(
        List.of(
            ColumnBuilder.of("id", "BIGINT").primaryKey().build(),
            ColumnBuilder.of("email", "VARCHAR").dataLength(255).unique().build()));

    Table table = Tables.create(createRequest);
    assertNotNull(table.getId());

    String idColumnFqn = table.getFullyQualifiedName() + ".id";
    String emailColumnFqn = table.getFullyQualifiedName() + ".email";

    Awaitility.await("columns of table " + table.getId() + " typed as om:Column")
        .atMost(PROJECTION_TIMEOUT)
        .pollInterval(Duration.ofMillis(500))
        .untilAsserted(
            () -> {
              assertTrue(
                  columnIsTypedAsOmColumn(idColumnFqn),
                  "PK column should be a named om:Column resource at the FQN-derived URI");
              assertTrue(
                  columnIsTypedAsOmColumn(emailColumnFqn),
                  "UNIQUE column should be a named om:Column resource at the FQN-derived URI");
            });
  }

  @Test
  void testColumnConstraintFlagsInRdf(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);

    CreateTable createRequest = new CreateTable();
    createRequest.setName(ns.prefix("rdfConstraintTable"));
    createRequest.setDatabaseSchema(schema.getFullyQualifiedName());
    createRequest.setColumns(
        List.of(
            ColumnBuilder.of("id", "BIGINT").primaryKey().build(),
            ColumnBuilder.of("email", "VARCHAR").dataLength(255).unique().build(),
            ColumnBuilder.of("country", "VARCHAR").dataLength(2).notNull().build()));

    Table table = Tables.create(createRequest);
    String idFqn = table.getFullyQualifiedName() + ".id";
    String emailFqn = table.getFullyQualifiedName() + ".email";
    String countryFqn = table.getFullyQualifiedName() + ".country";

    Awaitility.await("column properties of table " + table.getId())
        .atMost(PROJECTION_TIMEOUT)
        .pollInterval(Duration.ofMillis(500))
        .untilAsserted(
            () -> {
              assertTrue(
                  columnHasBooleanProperty(idFqn, "isPrimaryKey", true),
                  "Primary-key column should set om:isPrimaryKey true");
              assertTrue(
                  columnHasBooleanProperty(idFqn, "isNullable", false),
                  "Primary-key column should set om:isNullable false");
              assertTrue(
                  columnHasBooleanProperty(idFqn, "isUnique", true),
                  "Primary-key column should also set om:isUnique true (PKs are unique)");
              assertTrue(
                  columnHasBooleanProperty(emailFqn, "isUnique", true),
                  "UNIQUE column should set om:isUnique true");
              assertTrue(
                  columnHasBooleanProperty(countryFqn, "isNullable", false),
                  "NOT_NULL column should set om:isNullable false");
            });
  }

  @Test
  void testForeignKeyReferencesInRdf(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);

    CreateTable customers = new CreateTable();
    customers.setName(ns.prefix("rdfFkCustomers"));
    customers.setDatabaseSchema(schema.getFullyQualifiedName());
    customers.setColumns(
        List.of(
            ColumnBuilder.of("id", "BIGINT").primaryKey().build(),
            ColumnBuilder.of("name", "VARCHAR").dataLength(255).build()));
    Table customersTable = Tables.create(customers);

    String customerIdFqn = customersTable.getFullyQualifiedName() + ".id";

    CreateTable orders = new CreateTable();
    orders.setName(ns.prefix("rdfFkOrders"));
    orders.setDatabaseSchema(schema.getFullyQualifiedName());
    orders.setColumns(
        List.of(
            ColumnBuilder.of("order_id", "BIGINT").primaryKey().build(),
            ColumnBuilder.of("customer_id", "BIGINT").notNull().build()));

    TableConstraint fk =
        new TableConstraint()
            .withConstraintType(TableConstraint.ConstraintType.FOREIGN_KEY)
            .withColumns(List.of("customer_id"))
            .withReferredColumns(List.of(customerIdFqn))
            .withRelationshipType(TableConstraint.RelationshipType.MANY_TO_ONE);
    orders.setTableConstraints(List.of(fk));

    Table ordersTable = Tables.create(orders);

    String orderCustomerIdFqn = ordersTable.getFullyQualifiedName() + ".customer_id";

    Awaitility.await("foreign key of table " + ordersTable.getId())
        .atMost(PROJECTION_TIMEOUT)
        .pollInterval(Duration.ofMillis(500))
        .untilAsserted(
            () -> {
              assertTrue(
                  columnReferencesColumn(orderCustomerIdFqn, customerIdFqn),
                  "FOREIGN_KEY constraint should produce direct om:references triple between source and referred column");
              assertTrue(
                  tableHasConstraintOfType(ordersTable.getFullyQualifiedName(), "FOREIGN_KEY"),
                  "Table should declare a FOREIGN_KEY om:TableConstraint resource");
            });
  }

  @Test
  void systemStatusReportsThePolicyFilterOfThePinnedFusekiImage() throws Exception {
    HttpRequest request =
        HttpRequest.newBuilder(URI.create(SdkClients.getServerUrl() + "/v1/system/status"))
            .header("Authorization", "Bearer " + SdkClients.getAdminToken())
            .GET()
            .build();

    HttpResponse<String> response = HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofString());

    assertEquals(200, response.statusCode(), response.body());
    // The pinned openmetadata/fuseki image advertises the policy filter.
    JsonNode entry =
        JsonUtils.getObjectMapper().readTree(response.body()).path(POLICY_FILTER_STATUS);
    assertTrue(entry.path("passed").asBoolean(false), response.body());
  }

  @Test
  void testOntologyEndpointServesBumpedVersion() throws Exception {
    String url = SdkClients.getServerUrl() + "/v1/rdf/ontology";
    HttpRequest request =
        HttpRequest.newBuilder()
            .uri(URI.create(url))
            .header("Authorization", "Bearer " + SdkClients.getAdminToken())
            .header("Accept", "text/turtle")
            .GET()
            .build();
    HttpResponse<String> response = HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
    assertNotNull(response);
    assertTrue(
        response.statusCode() == 200,
        "GET /v1/rdf/ontology should return 200, got " + response.statusCode());
    String body = response.body();
    assertTrue(body.contains("2.1.0"), "Ontology document should declare version 2.1.0");
    assertTrue(
        body.contains("om:Column") && body.contains("om:TableConstraint"),
        "Ontology document should declare core om:Column and om:TableConstraint classes");
  }

  @Test
  void testSparqlEndpointAcceptsSparqlJsonMediaType() throws Exception {
    String url = SdkClients.getServerUrl() + "/v1/rdf/sparql";
    String requestBody =
        """
        {
          "query": "SELECT * WHERE { ?s ?p ?o } LIMIT 1",
          "format": "json",
          "inference": "none"
        }
        """;
    HttpRequest request =
        HttpRequest.newBuilder()
            .uri(URI.create(url))
            .header("Authorization", "Bearer " + SdkClients.getAdminToken())
            .header("Accept", SPARQL_JSON)
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(requestBody))
            .build();

    HttpResponse<String> response = HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofString());

    assertEquals(200, response.statusCode());
    assertTrue(response.headers().firstValue("Content-Type").orElse("").startsWith(SPARQL_JSON));
    assertTrue(response.body().contains("\"head\""));
  }

  @Test
  void testSparqlEndpointReturnsRdf12TripleTermsAsTypedTerms() throws Exception {
    HttpResponse<String> response =
        postSparql(
            """
            VERSION \"1.2\"
            SELECT (TRIPLE(<https://example.com/subject>, <https://example.com/predicate>,
                           \"cat\"@ar--rtl) AS ?statement)
            WHERE {}
            """,
            "json",
            SparqlQuery.Inference.NONE);

    assertEquals(200, response.statusCode());
    SparqlResponse parsed = JsonUtils.readValue(response.body(), SparqlResponse.class);
    SparqlRdfTerm statement =
        parsed.getResults().getBindings().getFirst().getAdditionalProperties().get("statement");
    SparqlTripleTerm triple =
        JsonUtils.getObjectMapper().convertValue(statement.getValue(), SparqlTripleTerm.class);

    assertEquals(SparqlRdfTermType.TRIPLE, statement.getType());
    assertEquals("https://example.com/subject", triple.getSubject().getValue());
    assertEquals("ar", triple.getObject().getXmlLang());
    assertEquals(SparqlRdfDirection.RTL, triple.getObject().getItsDir());
  }

  /**
   * Inference runs through a separate repository path that wraps its failures as server errors, so
   * the rejection is exercised with and without it. CUSTOM is the only level the server can answer;
   * the suite enables materialized inference.
   */
  @ParameterizedTest
  @EnumSource(
      value = SparqlQuery.Inference.class,
      names = {"NONE", "CUSTOM"})
  void testSparqlEndpointRejectsJsonLdForATripleTermGraph(SparqlQuery.Inference inference)
      throws Exception {
    HttpResponse<String> turtle = postSparql(TRIPLE_TERM_CONSTRUCT, "turtle", inference);
    HttpResponse<String> jsonLd = postSparql(TRIPLE_TERM_CONSTRUCT, "jsonld", inference);

    assertEquals(200, turtle.statusCode());
    assertTrue(turtle.body().contains("<<("), "Turtle must carry the triple term");
    assertEquals(
        400,
        jsonLd.statusCode(),
        "JSON-LD cannot carry a triple term and must not 500: " + jsonLd.body());
    assertTrue(
        jsonLd.body().contains("turtle"),
        "The rejection must name a serialization that works: " + jsonLd.body());
  }

  /** OpenMetadata no longer runs reasoners in its own process, so these levels are refused. */
  @ParameterizedTest
  @EnumSource(
      value = SparqlQuery.Inference.class,
      names = {"RDFS", "OWL"})
  void testSparqlEndpointReportsReasonerLevelsAsUnavailable(SparqlQuery.Inference inference)
      throws Exception {
    HttpResponse<String> response = postSparql(TRIPLE_TERM_CONSTRUCT, "turtle", inference);

    assertEquals(503, response.statusCode(), response.body());
    assertTrue(response.body().contains("not available"), response.body());
  }

  /**
   * EXISTS carries a whole graph pattern inside an expression, and Fuseki evaluates a SERVICE in it
   * like any other SERVICE. The federation policy has to refuse it before the query is forwarded,
   * or Fuseki sends the request — here to its own ping endpoint, which it can always reach.
   */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "SELECT (EXISTS { SERVICE <%s> { ?s ?p ?o } } AS ?reachable) WHERE { }",
        "SELECT * WHERE { ?s ?p ?o FILTER EXISTS { SERVICE <%s> { ?a ?b ?c } } } LIMIT 1",
        "SELECT * WHERE { ?s ?p ?o NOT EXISTS { SERVICE <%s> { ?a ?b ?c } } } LIMIT 1",
        "SELECT ?s WHERE { ?s ?p ?o } ORDER BY (EXISTS { SERVICE <%s> { ?a ?b ?c } }) LIMIT 2"
      })
  void testSparqlEndpointRefusesServiceHiddenInsideExists(String template) throws Exception {
    HttpResponse<String> response =
        postSparql(
            template.formatted(FusekiTestImage.SELF_PING_URL), "json", SparqlQuery.Inference.NONE);

    assertEquals(403, response.statusCode(), response.body());
    assertTrue(response.body().contains(FusekiTestImage.SELF_PING_URL), response.body());
  }

  @Test
  void testSparqlUpdateEndpointRefusesServiceHiddenInsideExists() throws Exception {
    String update =
        "INSERT { GRAPH <urn:om:it:federation> { <urn:om:it:probe> <urn:om:it:reached> ?x } } "
            + "WHERE { BIND(EXISTS { SERVICE <"
            + FusekiTestImage.SELF_PING_URL
            + "> { ?s ?p ?o } } AS ?x) }";

    HttpResponse<String> response =
        postAsAdmin("/v1/rdf/sparql/update", new SparqlQuery().withQuery(update));

    assertEquals(403, response.statusCode(), response.body());
    assertTrue(response.body().contains(FusekiTestImage.SELF_PING_URL), response.body());
  }

  private static HttpResponse<String> postSparql(
      String query, String format, SparqlQuery.Inference inference) throws Exception {
    return postAsAdmin(
        "/v1/rdf/sparql",
        new SparqlQuery()
            .withQuery(query)
            .withFormat(SparqlQuery.Format.fromValue(format))
            .withInference(inference));
  }

  private static HttpResponse<String> postAsAdmin(String path, SparqlQuery body) throws Exception {
    HttpRequest request =
        HttpRequest.newBuilder()
            .uri(URI.create(SdkClients.getServerUrl() + path))
            .header("Authorization", "Bearer " + SdkClients.getAdminToken())
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(JsonUtils.pojoToJson(body)))
            .build();
    return HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
  }

  @Test
  void testShaclValidateEndpointReturnsReport(TestNamespace ns) throws Exception {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);

    CreateTable createRequest = new CreateTable();
    createRequest.setName(ns.prefix("rdfShaclTable"));
    createRequest.setDatabaseSchema(schema.getFullyQualifiedName());
    createRequest.setColumns(List.of(ColumnBuilder.of("id", "BIGINT").primaryKey().build()));
    Table table = Tables.create(createRequest);

    String entityUri = BASE_URI + "entity/table/" + table.getId();
    String url =
        SdkClients.getServerUrl()
            + "/v1/rdf/validate?entityUri="
            + URLEncoder.encode(entityUri, StandardCharsets.UTF_8);

    HttpRequest request =
        HttpRequest.newBuilder()
            .uri(URI.create(url))
            .header("Authorization", "Bearer " + SdkClients.getAdminToken())
            .header("Accept", "text/turtle")
            .POST(HttpRequest.BodyPublishers.noBody())
            .build();

    Awaitility.await("SHACL report for table " + table.getId())
        .atMost(PROJECTION_TIMEOUT)
        .pollInterval(Duration.ofSeconds(1))
        .untilAsserted(
            () -> {
              HttpResponse<String> response =
                  HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
              assertTrue(
                  response.statusCode() == 200,
                  "POST /v1/rdf/validate should return 200, got " + response.statusCode());
              String body = response.body();
              assertTrue(
                  body.contains("ValidationReport") || body.contains("conforms"),
                  "Response should be a SHACL validation report");
              assertTrue(
                  response.headers().firstValue("OM-SHACL-Conforms").isPresent(),
                  "Endpoint should set OM-SHACL-Conforms header");
            });
  }

  // ---- helpers for the fidelity tests ----

  private boolean columnIsTypedAsOmColumn(String columnFqn) {
    String columnUri =
        BASE_URI + "entity/column/" + URLEncoder.encode(columnFqn, StandardCharsets.UTF_8);
    String sparql =
        String.format(
            "PREFIX om: <%s> "
                + "ASK { GRAPH ?g { <%s> a om:Column ; om:fullyQualifiedName \"%s\" } }",
            OM_NS, columnUri, columnFqn);
    return RdfTestUtils.executeSparqlAsk(sparql);
  }

  private boolean columnHasBooleanProperty(String columnFqn, String predicate, boolean expected) {
    String columnUri =
        BASE_URI + "entity/column/" + URLEncoder.encode(columnFqn, StandardCharsets.UTF_8);
    String sparql =
        String.format(
            "PREFIX om: <%s> "
                + "PREFIX xsd: <http://www.w3.org/2001/XMLSchema#> "
                + "ASK { GRAPH ?g { <%s> om:%s \"%s\"^^xsd:boolean } }",
            OM_NS, columnUri, predicate, expected);
    return RdfTestUtils.executeSparqlAsk(sparql);
  }

  private boolean columnReferencesColumn(String fromFqn, String toFqn) {
    String fromUri =
        BASE_URI + "entity/column/" + URLEncoder.encode(fromFqn, StandardCharsets.UTF_8);
    String toUri = BASE_URI + "entity/column/" + URLEncoder.encode(toFqn, StandardCharsets.UTF_8);
    String sparql =
        String.format(
            "PREFIX om: <%s> ASK { GRAPH ?g { <%s> om:references <%s> } }", OM_NS, fromUri, toUri);
    return RdfTestUtils.executeSparqlAsk(sparql);
  }

  private boolean tableHasConstraintOfType(String tableFqn, String constraintType) {
    String escaped = tableFqn.replace("\\", "\\\\").replace("\"", "\\\"");
    String sparql =
        String.format(
            "PREFIX om: <%s> "
                + "ASK { GRAPH ?g { "
                + "  ?table om:fullyQualifiedName \"%s\" ; "
                + "         om:hasConstraint ?c . "
                + "  ?c om:constraintType \"%s\" . "
                + "} }",
            OM_NS, escaped, constraintType);
    return RdfTestUtils.executeSparqlAsk(sparql);
  }

  /**
   * The RDF route exports a glossary as an ontology for an administrator only. The export itself is
   * covered through the glossary route by {@code GlossaryOntologyExportIT}.
   */
  @Test
  void glossaryExportThroughTheRdfRouteIsForAdministratorsOnly(TestNamespace ns) throws Exception {
    Glossary glossary = GlossaryTestFactory.createSimple(ns);
    String path = "/v1/rdf/glossary/" + glossary.getId() + "/export?format=turtle";

    HttpResponse<String> exported =
        HTTP_CLIENT.send(
            HttpRequest.newBuilder(URI.create(SdkClients.getServerUrl() + path))
                .header("Authorization", "Bearer " + SdkClients.getAdminToken())
                .header("Accept", "text/turtle")
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString());

    assertEquals(200, exported.statusCode(), exported.body());
    assertTrue(exported.body().contains("skos:ConceptScheme"), exported.body());
    assertTrue(exported.body().contains(glossary.getName()), exported.body());
    assertEquals(
        403,
        assertThrows(
                OpenMetadataException.class,
                () ->
                    SdkClients.user2Client()
                        .getHttpClient()
                        .executeForString(HttpMethod.GET, path, null))
            .getStatusCode());
  }
}
