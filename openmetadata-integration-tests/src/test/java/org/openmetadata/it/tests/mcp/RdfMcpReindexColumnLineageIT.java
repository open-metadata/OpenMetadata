/*
 *  Copyright 2021 Collate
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

package org.openmetadata.it.tests.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.openmetadata.it.tests.mcp.RdfMcpKnowledgeGraphIT.BASE_URI;
import static org.openmetadata.it.tests.mcp.RdfMcpKnowledgeGraphIT.DOWNSTREAM_PATH;
import static org.openmetadata.it.tests.mcp.RdfMcpKnowledgeGraphIT.PAGE_SIZE;
import static org.openmetadata.it.tests.mcp.RdfMcpKnowledgeGraphIT.call;
import static org.openmetadata.it.tests.mcp.RdfMcpKnowledgeGraphIT.page;
import static org.openmetadata.it.tests.mcp.RdfMcpKnowledgeGraphIT.readPublishedTemplate;

import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Isolated;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.tests.mcp.RdfMcpKnowledgeGraphIT.Paged;
import org.openmetadata.it.tests.mcp.RdfMcpKnowledgeGraphIT.ToolOutcome;
import org.openmetadata.it.util.RdfAccessFixtures;
import org.openmetadata.it.util.RdfTestUtils;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.it.util.TestTags;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.lineage.AddLineage;
import org.openmetadata.schema.entity.app.AppRunRecord;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.ColumnLineage;
import org.openmetadata.schema.type.EntitiesEdge;
import org.openmetadata.schema.type.LineageDetails;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.ConflictException;
import org.openmetadata.sdk.fluent.Tables;
import org.openmetadata.sdk.fluent.builders.ColumnBuilder;
import org.openmetadata.sdk.network.HttpClient;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;

/**
 * The column lineage that a real {@code RdfIndexApp} reindex projects is found by the query the
 * {@code sparql_query} tool publishes, so the synthetic graph {@link RdfMcpKnowledgeGraphIT} pages
 * through matches real output.
 *
 * <p>Runs alone: the reindex recreates the index and so clears the shared RDF dataset that every
 * class in the {@code rdf} lane reads. It needs the RDF store, which only the {@code rdf} lane
 * starts, so it is {@code @Isolated} in that concurrent lane instead of tagged {@link
 * TestTags#SERIAL}, whose lane runs without RDF.
 */
@Tag(TestTags.RDF)
@Isolated
@ExtendWith(TestNamespaceExtension.class)
public class RdfMcpReindexColumnLineageIT extends McpTestBase {
  private static final String FIXTURE_PREFIX = "rdfmcpreindex";
  private static final Set<AppRunRecord.Status> FAILED_RUN_STATUSES =
      EnumSet.of(AppRunRecord.Status.FAILED, AppRunRecord.Status.ACTIVE_ERROR);
  private static final Set<AppRunRecord.Status> FINISHED_RUN_STATUSES =
      EnumSet.of(AppRunRecord.Status.COMPLETED, AppRunRecord.Status.SUCCESS);
  private static final String APP_NAME = RdfAccessFixtures.RDF_INDEX_APP;
  private static final String LATEST_RUN_PATH = "/v1/apps/name/" + APP_NAME + "/runs/latest";

  private static RdfAccessFixtures access;
  private static String grantedToken;
  private static String queryTemplate;

  @BeforeAll
  static void setUp() throws Exception {
    assumeTrue(RdfTestUtils.isRdfEnabled(), "Requires the RDF integration-test profile");
    access = new RdfAccessFixtures(FIXTURE_PREFIX);
    access.markProjectionReady();
    final var grant = access.allowRole(MetadataOperation.EXECUTE_SPARQL_QUERY, Entity.RDF);
    grantedToken = "Bearer " + access.userToken("granted", List.of(grant.getId()));
    queryTemplate = readPublishedTemplate(grantedToken);
  }

  @AfterAll
  static void tearDown() {
    if (access != null) {
      access.close();
    }
  }

  /**
   * A real lineage edge with column mappings, projected by a real reindex, is found by the same
   * published query.
   */
  @Test
  void columnLineageProjectedByARealReindexIsFoundByThePublishedQuery(TestNamespace namespace)
      throws Exception {
    assumeFalse(
        TestSuiteBootstrap.isK8sEnabled(), "App trigger is not compatible with K8s pipelines");
    final OpenMetadataClient client = SdkClients.adminClient();
    final DatabaseService service = DatabaseServiceTestFactory.createPostgres(namespace);
    final DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(namespace, service);
    final Table source = createTable(namespace, schema, "kgSource");
    final Table target = createTable(namespace, schema, "kgTarget", nestedColumn());
    final String sourceColumn = source.getColumns().getFirst().getFullyQualifiedName();
    final String targetColumn = target.getColumns().getFirst().getFullyQualifiedName();
    addColumnLineage(client, source, target, sourceColumn, targetColumn);

    triggerReindexAndWait(client.getHttpClient());
    access.markProjectionReady();

    final Paged paged =
        page(queryTemplate, grantedToken, sourceColumn, DOWNSTREAM_PATH, "", PAGE_SIZE);
    assertThat(paged.columns()).containsExactly(targetColumn);
    assertThat(paged.assets()).containsExactly(BASE_URI + "entity/table/" + target.getId());
    assertThat(childColumnsProjectedFor(target.getFullyQualifiedName() + ".payload"))
        .containsExactly(target.getFullyQualifiedName() + ".payload.kind");
  }

  /** Reads the child columns the live projection holds for one parent column, through MCP. */
  private static List<String> childColumnsProjectedFor(final String parentColumnFqn)
      throws Exception {
    final String query =
        "PREFIX om: <"
            + BASE_URI
            + "ontology/> SELECT ?childFqn WHERE { "
            + "?parent om:fullyQualifiedName \""
            + parentColumnFqn
            + "\" . "
            + "?parent om:hasChildColumn ?child . ?child om:fullyQualifiedName ?childFqn } ORDER BY ?childFqn";
    final ToolOutcome outcome = call(grantedToken, "sparql_query", Map.of("query", query));
    assertThat(outcome.error()).as(outcome.payload().toString()).isFalse();
    final List<String> children = new ArrayList<>();
    OBJECT_MAPPER
        .readTree(outcome.payload().path("body").asText())
        .path("results")
        .path("bindings")
        .forEach(row -> children.add(row.path("childFqn").path("value").asText()));
    return children;
  }

  private static Table createTable(
      final TestNamespace namespace, final DatabaseSchema schema, final String name) {
    return createTable(namespace, schema, name, null);
  }

  private static Table createTable(
      final TestNamespace namespace,
      final DatabaseSchema schema,
      final String name,
      final Column extraColumn) {
    final List<Column> columns = new ArrayList<>();
    columns.add(ColumnBuilder.of("id", "BIGINT").primaryKey().notNull().build());
    if (extraColumn != null) {
      columns.add(extraColumn);
    }
    return Tables.create(
        new CreateTable()
            .withName(namespace.prefix(name))
            .withDatabaseSchema(schema.getFullyQualifiedName())
            .withDescription("RDF MCP knowledge graph integration fixture")
            .withColumns(columns));
  }

  /** A struct column with one child, to see whether a real reindex projects {@code om:hasChildColumn}. */
  private static Column nestedColumn() {
    return new Column()
        .withName("payload")
        .withDataType(ColumnDataType.STRUCT)
        .withChildren(List.of(new Column().withName("kind").withDataType(ColumnDataType.STRING)));
  }

  private static void addColumnLineage(
      final OpenMetadataClient client,
      final Table source,
      final Table target,
      final String sourceColumn,
      final String targetColumn) {
    final ColumnLineage mapping =
        new ColumnLineage().withFromColumns(List.of(sourceColumn)).withToColumn(targetColumn);
    final EntitiesEdge edge =
        new EntitiesEdge()
            .withFromEntity(source.getEntityReference())
            .withToEntity(target.getEntityReference())
            .withLineageDetails(new LineageDetails().withColumnsLineage(List.of(mapping)));
    assertThat(client.lineage().addLineage(new AddLineage().withEdge(edge))).isNotNull();
  }

  private static void triggerReindexAndWait(final HttpClient httpClient) {
    final Long previousStart = latestRunStart(httpClient);
    final Map<String, Object> config = new HashMap<>();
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
    Awaitility.await("RDF reindex completion")
        .atMost(Duration.ofMinutes(10))
        .pollDelay(Duration.ofSeconds(2))
        .pollInterval(Duration.ofSeconds(5))
        .ignoreExceptions()
        .until(() -> isNewSuccessfulRun(httpClient, previousStart));
  }

  private static boolean isNewSuccessfulRun(final HttpClient httpClient, final Long previousStart) {
    final AppRunRecord run =
        httpClient.execute(HttpMethod.GET, LATEST_RUN_PATH, null, AppRunRecord.class);
    final boolean isNew = previousStart == null || run.getStartTime() > previousStart;
    if (isNew && FAILED_RUN_STATUSES.contains(run.getStatus())) {
      throw new AssertionError("RDF reindex failed: " + run);
    }
    return isNew && FINISHED_RUN_STATUSES.contains(run.getStatus());
  }

  /** The server answers 204, which the client returns as null, when the app has never run. */
  private static Long latestRunStart(final HttpClient httpClient) {
    final AppRunRecord latest =
        httpClient.execute(HttpMethod.GET, LATEST_RUN_PATH, null, AppRunRecord.class);
    return latest == null ? null : latest.getStartTime();
  }
}
