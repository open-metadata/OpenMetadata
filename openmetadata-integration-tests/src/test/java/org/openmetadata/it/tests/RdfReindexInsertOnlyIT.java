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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.Isolated;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.TableTestFactory;
import org.openmetadata.it.util.RdfTestUtils;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.it.util.TestTags;
import org.openmetadata.schema.api.configuration.rdf.RdfConfiguration;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.lineage.AddLineage;
import org.openmetadata.schema.entity.app.AppRunRecord;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.type.EntitiesEdge;
import org.openmetadata.schema.type.LineageDetails;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.ConflictException;
import org.openmetadata.sdk.fluent.Tables;
import org.openmetadata.sdk.fluent.builders.ColumnBuilder;
import org.openmetadata.sdk.network.HttpClient;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.rdf.RdfUpdater;

@Tag(TestTags.RDF)
@Execution(ExecutionMode.SAME_THREAD)
@Isolated
@ExtendWith(TestNamespaceExtension.class)
public class RdfReindexInsertOnlyIT {

  private static final String APP_NAME = "RdfIndexApp";
  private static final String KNOWLEDGE_GRAPH = "https://open-metadata.org/graph/knowledge";
  private static final String BASE_URI = "https://open-metadata.org/";
  private static final int LONG_TERM_LENGTH = 150_000;
  private static final String SQL_QUERY = "SELECT * FROM insert_only_source";

  @BeforeAll
  static void enableLiveProjection() {
    assumeTrue(RdfTestUtils.isRdfEnabled(), "Run with the RDF integration-test profile");
    if (!RdfUpdater.isEnabled()) {
      RdfUpdater.initialize(
          new RdfConfiguration()
              .withEnabled(true)
              .withBaseUri(URI.create(BASE_URI))
              .withStorageType(RdfConfiguration.StorageType.FUSEKI)
              .withRemoteEndpoint(URI.create(TestSuiteBootstrap.getFusekiEndpoint()))
              .withDataset("openmetadata")
              .withUsername("admin")
              .withPassword("test-admin")
              .withMaterializedInferenceEnabled(true));
    }
  }

  @Test
  void recreateRunWritesEntitiesAndDetailedLineageIdempotently(TestNamespace namespace)
      throws Exception {
    assumeTrue(
        RdfTestUtils.isRdfEnabled(),
        "RDF is disabled. Run this test with an RDF integration-test profile.");
    assumeFalse(
        TestSuiteBootstrap.isK8sEnabled(), "App trigger is not compatible with K8s pipelines");

    OpenMetadataClient client = SdkClients.adminClient();
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(namespace);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(namespace, service);
    Table source = createTable(namespace, schema, "insertOnlySource");
    Table target = createTable(namespace, schema, "insertOnlyTarget");
    addDetailedLineage(client, source, target);
    Awaitility.await("live lineage projection")
        .atMost(Duration.ofMinutes(2))
        .untilAsserted(() -> assertCanonicalLineage(source, target));

    HttpClient httpClient = client.getHttpClient();
    waitForCurrentRunCompletion(httpClient);
    seedLegacyProjection(httpClient, source, target);

    AppRunRecord firstRun = triggerAndWait(httpClient, readLatestRunStartTime(httpClient));
    assertExpectedTriples(source, target);
    assertTrue(
        firstRun.getSuccessContext().getStats().getJobStats().getReaderTimeMs() > 0,
        () -> "The run must record the time spent reading entities: " + firstRun);

    AppRunRecord secondRun = triggerAndWait(httpClient, firstRun.getStartTime());
    assertExpectedTriples(source, target);
    assertTrue(secondRun.getStartTime() > firstRun.getStartTime());
    client.lineage().deleteLineage("table:" + source.getId(), "table:" + target.getId());
    Awaitility.await("live lineage deletion after rebuilding")
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(
            () -> {
              assertEquals(
                  0,
                  countTriples(
                      "<" + entityUri(source) + "> ?predicate <" + entityUri(target) + ">"));
              assertEquals(
                  0,
                  countTriples(
                      "<" + entityUri(target) + "> ?predicate <" + entityUri(source) + ">"));
              assertEquals(
                  0,
                  countTriples(
                      "<"
                          + BASE_URI
                          + "lineageDetails/"
                          + source.getId()
                          + "/"
                          + target.getId()
                          + "> ?predicate ?value"));
            });
  }

  /**
   * The recreate run uploads entity graphs as RDF Thrift. Jena 6.3.0 caps a Thrift row at 100 KB,
   * and the image's Graph Store extension lifts that cap (open-metadata/jena#24). Live writes use
   * SPARQL text, which has no such cap, so the test waits for the live write to land before the
   * rebuild clears the graph; otherwise a late live write could restore the description the
   * rebuild failed to upload.
   */
  @Test
  void recreateRunKeepsATermOverOneHundredKilobytes(TestNamespace namespace) throws Exception {
    assumeTrue(
        RdfTestUtils.isRdfEnabled(),
        "RDF is disabled. Run this test with an RDF integration-test profile.");
    assumeFalse(
        TestSuiteBootstrap.isK8sEnabled(), "App trigger is not compatible with K8s pipelines");

    DatabaseService service = DatabaseServiceTestFactory.createPostgres(namespace);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(namespace, service);
    Table table =
        TableTestFactory.createWithDescription(
            namespace, schema.getFullyQualifiedName(), "x".repeat(LONG_TERM_LENGTH));
    Awaitility.await("live projection of the long description")
        .atMost(Duration.ofMinutes(2))
        .untilAsserted(() -> assertEquals(LONG_TERM_LENGTH, longestLiteralLength(table)));
    HttpClient httpClient = SdkClients.adminClient().getHttpClient();
    waitForCurrentRunCompletion(httpClient);

    triggerAndWait(httpClient, readLatestRunStartTime(httpClient));

    assertEquals(
        LONG_TERM_LENGTH,
        longestLiteralLength(table),
        "The rebuilt graph must hold the table's full description; -1 means the table is missing");
  }

  private static long longestLiteralLength(Table table) throws Exception {
    String query =
        "SELECT (MAX(STRLEN(STR(?value))) AS ?length) WHERE { GRAPH <"
            + KNOWLEDGE_GRAPH
            + "> { <"
            + entityUri(table)
            + "> ?predicate ?value . FILTER(isLiteral(?value)) } }";
    JsonNode response =
        SdkClients.adminClient()
            .getHttpClient()
            .execute(
                HttpMethod.POST,
                "/v1/rdf/sparql",
                Map.of("query", query, "format", "json", "inference", "none"),
                JsonNode.class);
    JsonNode bindings = response.path("results").path("bindings");
    assertTrue(bindings.isArray() && !bindings.isEmpty(), "SPARQL length result is missing");
    return bindings.get(0).path("length").path("value").asLong(-1);
  }

  private static Table createTable(
      TestNamespace namespace, DatabaseSchema schema, String tableName) {
    CreateTable request =
        new CreateTable()
            .withName(namespace.prefix(tableName))
            .withDatabaseSchema(schema.getFullyQualifiedName())
            .withDescription("RDF insert-only reindex integration fixture")
            .withColumns(
                List.of(
                    ColumnBuilder.of("id", "BIGINT").primaryKey().notNull().build(),
                    ColumnBuilder.of("value", "VARCHAR").dataLength(255).build()));
    return Tables.create(request);
  }

  private static void addDetailedLineage(OpenMetadataClient client, Table source, Table target) {
    LineageDetails details = new LineageDetails().withSqlQuery(SQL_QUERY);
    AddLineage request =
        new AddLineage()
            .withEdge(
                new EntitiesEdge()
                    .withFromEntity(source.getEntityReference())
                    .withToEntity(target.getEntityReference())
                    .withLineageDetails(details));
    assertNotNull(client.lineage().addLineage(request));
  }

  private static AppRunRecord triggerAndWait(HttpClient httpClient, Long previousRunStartTime) {
    trigger(httpClient);
    AppRunRecord[] completedRun = new AppRunRecord[1];
    Awaitility.await("RDF reindex completion")
        .atMost(Duration.ofMinutes(10))
        .pollDelay(Duration.ofSeconds(2))
        .pollInterval(Duration.ofSeconds(5))
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              AppRunRecord run =
                  httpClient.execute(
                      HttpMethod.GET,
                      "/v1/apps/name/" + APP_NAME + "/runs/latest",
                      null,
                      AppRunRecord.class);
              assertNotNull(run);
              assertNotNull(run.getStatus());
              assertNotNull(run.getStartTime());
              if (previousRunStartTime != null && run.getStartTime() <= previousRunStartTime) {
                throw new AssertionError("Waiting for the newly triggered RDF reindex run");
              }
              assertTrue(isTerminal(run.getStatus().value()));
              completedRun[0] = run;
            });

    AppRunRecord run = completedRun[0];
    assertTrue(
        "completed".equalsIgnoreCase(run.getStatus().value())
            || "success".equalsIgnoreCase(run.getStatus().value()),
        () -> "RDF reindex failed: " + run);
    return run;
  }

  private static void trigger(HttpClient httpClient) {
    Map<String, Object> config = new HashMap<>();
    // CLEAR ALL affects the shared integration dataset. Reindexing all supported
    // entity types restores the complete graph for tests that run afterward.
    config.put("entities", List.of("all"));
    config.put("recreateIndex", true);
    config.put("batchSize", 100);
    config.put("producerThreads", 2);

    Awaitility.await("Trigger " + APP_NAME)
        .atMost(Duration.ofMinutes(2))
        .pollInterval(Duration.ofSeconds(3))
        .ignoreException(ConflictException.class)
        .until(
            () -> {
              httpClient.execute(
                  HttpMethod.POST, "/v1/apps/trigger/" + APP_NAME, config, Void.class);
              return true;
            });
  }

  private static void assertExpectedTriples(Table source, Table target) throws Exception {
    String sourceUri = entityUri(source);
    String targetUri = entityUri(target);
    String detailsUri = BASE_URI + "lineageDetails/" + source.getId() + "/" + target.getId();

    assertEquals(1, countTriples("<" + sourceUri + "> a <http://www.w3.org/ns/dcat#Dataset>"));
    assertEquals(1, countTriples("<" + targetUri + "> a <http://www.w3.org/ns/dcat#Dataset>"));
    assertCanonicalLineage(source, target);
    assertEquals(
        0,
        countInGraph(
            BASE_URI + "graph/ontology",
            "<https://open-metadata.org/ontology/upstream> <http://www.w3.org/2002/07/owl#equivalentProperty> <http://www.w3.org/ns/dcat#qualifiedRelation>"));
    assertEquals(
        1,
        countTriples(
            "<"
                + sourceUri
                + "> <https://open-metadata.org/ontology/hasLineageDetails> <"
                + detailsUri
                + ">"));
    assertEquals(
        1,
        countTriples(
            "<"
                + detailsUri
                + "> <https://open-metadata.org/ontology/sqlQuery> \""
                + SQL_QUERY
                + "\""));
  }

  private static void assertCanonicalLineage(Table source, Table target) throws Exception {
    final String sourceUri = "<" + entityUri(source) + ">";
    final String targetUri = "<" + entityUri(target) + ">";
    assertEquals(
        1, countTriples(targetUri + " <https://open-metadata.org/ontology/upstream> " + sourceUri));
    assertEquals(
        1,
        countTriples(sourceUri + " <https://open-metadata.org/ontology/downstream> " + targetUri));
    assertEquals(
        1, countTriples(targetUri + " <http://www.w3.org/ns/prov#wasDerivedFrom> " + sourceUri));
    assertEquals(
        0, countTriples(sourceUri + " <http://www.w3.org/ns/prov#wasDerivedFrom> " + targetUri));
    assertEquals(
        0, countTriples(sourceUri + " <https://open-metadata.org/ontology/UPSTREAM> " + targetUri));
  }

  private static long countTriples(String triplePattern) throws Exception {
    return countInGraph(KNOWLEDGE_GRAPH, triplePattern);
  }

  private static long countInGraph(String graph, String triplePattern) throws Exception {
    String query =
        "SELECT (COUNT(*) AS ?count) WHERE { GRAPH <" + graph + "> { " + triplePattern + " . } }";
    JsonNode response =
        SdkClients.adminClient()
            .getHttpClient()
            .execute(
                HttpMethod.POST,
                "/v1/rdf/sparql",
                Map.of("query", query, "format", "json", "inference", "none"),
                JsonNode.class);
    assertNotNull(response, "Fuseki did not return a SPARQL result");
    JsonNode bindings = response.path("results").path("bindings");
    assertTrue(bindings.isArray() && !bindings.isEmpty(), "SPARQL count result is missing");
    return bindings.get(0).path("count").path("value").asLong();
  }

  private static void seedLegacyProjection(HttpClient client, Table source, Table target) {
    final String update =
        """
        INSERT DATA {
          GRAPH <https://open-metadata.org/graph/knowledge> {
            <%1$s> <https://open-metadata.org/ontology/UPSTREAM> <%2$s> ;
                <http://www.w3.org/ns/prov#wasDerivedFrom> <%2$s> .
          }
          GRAPH <https://open-metadata.org/graph/ontology> {
            <https://open-metadata.org/ontology/upstream>
                <http://www.w3.org/2002/07/owl#equivalentProperty>
                <http://www.w3.org/ns/dcat#qualifiedRelation> .
          }
        }
        """
            .formatted(entityUri(source), entityUri(target));
    client.execute(HttpMethod.POST, "/v1/rdf/sparql/update", Map.of("query", update), Void.class);
  }

  private static String entityUri(Table table) {
    return BASE_URI + "entity/table/" + table.getId();
  }

  private static Long readLatestRunStartTime(HttpClient httpClient) {
    try {
      AppRunRecord latest =
          httpClient.execute(
              HttpMethod.GET,
              "/v1/apps/name/" + APP_NAME + "/runs/latest",
              null,
              AppRunRecord.class);
      return latest == null ? null : latest.getStartTime();
    } catch (Exception ignored) {
      return null;
    }
  }

  private static void waitForCurrentRunCompletion(HttpClient httpClient) {
    Awaitility.await("Wait for an in-flight " + APP_NAME)
        .atMost(Duration.ofMinutes(10))
        .pollInterval(Duration.ofSeconds(3))
        .ignoreExceptions()
        .until(
            () -> {
              AppRunRecord latest =
                  httpClient.execute(
                      HttpMethod.GET,
                      "/v1/apps/name/" + APP_NAME + "/runs/latest",
                      null,
                      AppRunRecord.class);
              return latest == null
                  || latest.getStatus() == null
                  || isTerminal(latest.getStatus().value());
            });
  }

  private static boolean isTerminal(String status) {
    return "completed".equalsIgnoreCase(status)
        || "success".equalsIgnoreCase(status)
        || "failed".equalsIgnoreCase(status)
        || "activeError".equalsIgnoreCase(status)
        || "stopped".equalsIgnoreCase(status);
  }
}
