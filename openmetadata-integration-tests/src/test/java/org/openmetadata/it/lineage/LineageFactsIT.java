package org.openmetadata.it.lineage;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.PipelineServiceTestFactory;
import org.openmetadata.it.factories.TableTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreatePipeline;
import org.openmetadata.schema.api.lineage.AddLineage;
import org.openmetadata.schema.entity.data.Pipeline;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.ColumnLineage;
import org.openmetadata.schema.type.EntitiesEdge;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.LineageDetails;
import org.openmetadata.schema.type.LineageDetails.Source;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;

/**
 * What the lineage tables hold after a write to the lineage API. No endpoint reads them yet, so
 * these tests look at the rows.
 */
@ExtendWith(TestNamespaceExtension.class)
class LineageFactsIT {
  private static final String FACTS =
      """
      SELECT CONCAT(e.source, ' ', COALESCE(q.body, '-'), ' ',
                    CASE WHEN e.via_key = 0 THEN 'alone' ELSE 'piped' END, ' ',
                    (SELECT COUNT(*) FROM lineage_column_edge m WHERE m.edge_key = e.edge_key))
      FROM lineage_edge e
      JOIN lineage_node f ON f.node_key = e.from_key
      JOIN lineage_node t ON t.node_key = e.to_key
      LEFT JOIN lineage_edge_detail d ON d.edge_key = e.edge_key
      LEFT JOIN lineage_text q ON q.text_key = d.sql_key
      WHERE f.entity_id = :from AND t.entity_id = :to
      ORDER BY e.source
      """;

  private record Tables(Table from, Table to) {}

  @Test
  void twoSourcesOfOneEdge_areBothKept(final TestNamespace ns) {
    final Tables edge = tables(ns);
    report(edge, new LineageDetails().withSource(Source.VIEW_LINEAGE).withSqlQuery("view"));
    report(edge, new LineageDetails().withSource(Source.QUERY_LINEAGE).withSqlQuery("query"));
    report(edge, new LineageDetails().withSource(Source.VIEW_LINEAGE).withSqlQuery("newer"));

    assertEquals(List.of("2 newer alone 0", "3 query alone 0"), facts(edge));
  }

  @Test
  void whatEachSourceSays_canBeAskedFor(final TestNamespace ns) {
    final Tables edge = tables(ns);
    report(edge, new LineageDetails().withSource(Source.QUERY_LINEAGE).withSqlQuery("query"));
    report(edge, new LineageDetails().withSource(Source.MANUAL).withSqlQuery("person"));

    final JsonNode answer =
        SdkClients.adminClient()
            .getHttpClient()
            .execute(
                HttpMethod.GET,
                "/v1/lineage/getLineageEdge/%s/%s?fields=facts"
                    .formatted(edge.from().getId(), edge.to().getId()),
                null,
                JsonNode.class);

    assertEquals(List.of("person", "query"), answer.get("facts").findValuesAsText("sqlQuery"));
  }

  @Test
  void aConnector_replacesABotsManualEdge_andKeepsAPersons(final TestNamespace ns) {
    final Tables edge = tables(ns);
    final LineageDetails manual = new LineageDetails().withSource(Source.MANUAL);
    report(SdkClients.botClient(), edge, manual.withSqlQuery("bot"));
    report(edge, manual.withSqlQuery("person"));
    report(
        SdkClients.botClient(),
        edge,
        new LineageDetails().withSource(Source.DBT_LINEAGE).withSqlQuery("dbt"));

    assertEquals(List.of("1 person alone 0", "6 dbt alone 0"), facts(edge));
  }

  @Test
  void aMappingRemovedInAnEdit_leavesEverySource(final TestNamespace ns) {
    final Tables edge = tables(ns);
    report(edge, mapped(edge).withSource(Source.QUERY_LINEAGE));
    report(edge, mapped(edge).withSource(Source.VIEW_LINEAGE));

    patch(edge, "[{\"op\":\"replace\",\"path\":\"/columnsLineage\",\"value\":[]}]");

    assertEquals(List.of("2 - alone 0", "3 - alone 0"), facts(edge));
  }

  @Test
  void aMappingRemovedInTheUi_leavesEverySource(final TestNamespace ns) {
    final Tables edge = tables(ns);
    report(edge, mapped(edge).withSource(Source.QUERY_LINEAGE));
    report(edge, mapped(edge).withSource(Source.VIEW_LINEAGE));

    report(
        edge, new LineageDetails().withSource(Source.VIEW_LINEAGE).withColumnsLineage(List.of()));

    assertEquals(List.of("2 - alone 0", "3 - alone 0"), facts(edge));
  }

  @Test
  void aMappingAConnectorNoLongerReports_staysWithTheOtherSource(final TestNamespace ns) {
    final Tables edge = tables(ns);
    report(SdkClients.botClient(), edge, mapped(edge).withSource(Source.QUERY_LINEAGE));
    report(SdkClients.botClient(), edge, mapped(edge).withSource(Source.VIEW_LINEAGE));

    report(
        SdkClients.botClient(),
        edge,
        new LineageDetails().withSource(Source.VIEW_LINEAGE).withColumnsLineage(List.of()));

    assertEquals(List.of("2 - alone 0", "3 - alone 1"), facts(edge));
  }

  @Test
  void aDeletedPipeline_takesWhatItReported_andLeavesWhatOnlyNamedIt(final TestNamespace ns) {
    final Tables edge = tables(ns);
    final Pipeline reporting = pipeline(ns, "reporting");
    final Pipeline named = pipeline(ns, "named");
    report(edge, runBy(reporting).withSource(Source.PIPELINE_LINEAGE));
    report(edge, runBy(named).withSource(Source.MANUAL).withSqlQuery("person"));

    delete(reporting);
    delete(named);

    assertEquals(List.of("1 person alone 0"), facts(edge));
  }

  @Test
  void deletingBySource_keepsAnEdgeAnotherSourceReported(final TestNamespace ns) {
    final Tables edge = tables(ns);
    report(edge, new LineageDetails().withSource(Source.VIEW_LINEAGE));
    report(edge, new LineageDetails().withSource(Source.QUERY_LINEAGE));

    deleteBySource(edge, Source.VIEW_LINEAGE);

    assertEquals(List.of("3 - alone 0"), facts(edge));
  }

  @Test
  void aHardDeletedTable_takesItsEdges(final TestNamespace ns) {
    final Tables edge = tables(ns);
    report(edge, mapped(edge).withSource(Source.VIEW_LINEAGE));

    SdkClients.adminClient()
        .tables()
        .delete(edge.from().getId().toString(), Map.of("hardDelete", "true", "recursive", "true"));

    assertEquals(List.of(), facts(edge));
  }

  private static Tables tables(final TestNamespace ns) {
    final String schema = DatabaseSchemaTestFactory.createSimple(ns).getFullyQualifiedName();
    return new Tables(
        TableTestFactory.createWithName(ns, schema, "from"),
        TableTestFactory.createWithName(ns, schema, "to"));
  }

  private static LineageDetails mapped(final Tables edge) {
    final String from = edge.from().getColumns().getFirst().getFullyQualifiedName();
    final String to = edge.to().getColumns().getFirst().getFullyQualifiedName();
    return new LineageDetails()
        .withColumnsLineage(
            List.of(new ColumnLineage().withFromColumns(List.of(from)).withToColumn(to)));
  }

  private static LineageDetails runBy(final Pipeline pipeline) {
    return new LineageDetails().withPipeline(reference(pipeline.getId(), Entity.PIPELINE));
  }

  private static Pipeline pipeline(final TestNamespace ns, final String name) {
    return SdkClients.adminClient()
        .pipelines()
        .create(
            new CreatePipeline()
                .withName(ns.prefix(name))
                .withService(
                    PipelineServiceTestFactory.createAirflow(ns, name).getFullyQualifiedName()));
  }

  private static void delete(final Pipeline pipeline) {
    SdkClients.adminClient()
        .pipelines()
        .delete(pipeline.getId().toString(), Map.of("hardDelete", "true"));
  }

  private static void report(final Tables edge, final LineageDetails details) {
    report(SdkClients.adminClient(), edge, details);
  }

  private static void report(
      final OpenMetadataClient author, final Tables edge, final LineageDetails details) {
    author
        .lineage()
        .addLineage(
            new AddLineage()
                .withEdge(
                    new EntitiesEdge()
                        .withFromEntity(reference(edge.from().getId(), Entity.TABLE))
                        .withToEntity(reference(edge.to().getId(), Entity.TABLE))
                        .withLineageDetails(details)));
  }

  private static EntityReference reference(final UUID id, final String type) {
    return new EntityReference().withId(id).withType(type);
  }

  private static void patch(final Tables edge, final String jsonPatch) {
    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.PATCH,
            "/v1/lineage/table/" + edge.from().getId() + "/table/" + edge.to().getId(),
            JsonUtils.readTree(jsonPatch),
            RequestOptions.builder().header("Content-Type", "application/json-patch+json").build());
  }

  private static void deleteBySource(final Tables edge, final Source source) {
    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.DELETE,
            "/v1/lineage/table/" + edge.to().getId() + "/type/" + source.value(),
            null);
  }

  private static List<String> facts(final Tables edge) {
    return TestSuiteBootstrap.getJdbi()
        .withHandle(
            handle ->
                handle
                    .createQuery(FACTS)
                    .bind("from", edge.from().getId().toString())
                    .bind("to", edge.to().getId().toString())
                    .mapTo(String.class)
                    .list());
  }
}
