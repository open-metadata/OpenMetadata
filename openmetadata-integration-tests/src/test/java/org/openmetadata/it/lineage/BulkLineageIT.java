package org.openmetadata.it.lineage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.PipelineServiceTestFactory;
import org.openmetadata.it.factories.TableTestFactory;
import org.openmetadata.it.util.DenyPolicyPrincipals;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreatePipeline;
import org.openmetadata.schema.api.lineage.BulkLineageRequest;
import org.openmetadata.schema.api.lineage.LineageReplaceScope;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.ApiStatus;
import org.openmetadata.schema.type.ColumnLineage;
import org.openmetadata.schema.type.EntitiesEdge;
import org.openmetadata.schema.type.EntityLineage;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.LineageDetails;
import org.openmetadata.schema.type.LineageDetails.Source;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.api.BulkOperationResult;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.ForbiddenException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;

/** What {@code PUT /v1/lineage/bulk} stores, rejects and removes. */
@ExtendWith(TestNamespaceExtension.class)
class BulkLineageIT {
  private static final String UPSTREAM =
      """
      SELECT f.entity_id, v.entity_id FROM lineage_edge e
      JOIN lineage_node f ON f.node_key = e.from_key
      JOIN lineage_node t ON t.node_key = e.to_key
      LEFT JOIN lineage_node v ON v.node_key = e.via_key
      WHERE t.entity_id = :to
      """;
  private static final String ROWS =
      "SELECT fromId FROM entity_relationship WHERE toId = :to AND relation = 13";

  @Test
  void aScopedBatch_replacesWhatItsSourceReportedIntoTheTarget(final TestNamespace ns) {
    final String schema = schema(ns);
    final EntityReference target = table(ns, schema, "target");
    final EntityReference dropped = table(ns, schema, "dropped");
    final EntityReference kept = table(ns, schema, "kept");
    final EntityReference others = table(ns, schema, "others");
    write(null, edge(others, target, Source.QUERY_LINEAGE, null));
    write(
        scope(target, Source.VIEW_LINEAGE),
        edge(dropped, target, Source.VIEW_LINEAGE, null),
        edge(kept, target, Source.VIEW_LINEAGE, null));

    final BulkOperationResult result =
        write(scope(target, Source.VIEW_LINEAGE), edge(kept, target, Source.VIEW_LINEAGE, null));

    assertEquals(ApiStatus.SUCCESS, result.getStatus());
    assertEquals(names(kept, others), upstreamRows(target));
    assertEquals(names(kept, others), upstreamFacts(target));
  }

  @Test
  void aBatch_keepsTwoPipelinesOfOnePair_untilItStopsReportingOne(final TestNamespace ns) {
    final String schema = schema(ns);
    final EntityReference source = table(ns, schema, "source");
    final EntityReference target = table(ns, schema, "target");
    final EntityReference nightly = pipeline(ns, "nightly");
    final EntityReference hourly = pipeline(ns, "hourly");
    final LineageReplaceScope scope = scope(target, Source.PIPELINE_LINEAGE);

    write(
        scope,
        edge(source, target, Source.PIPELINE_LINEAGE, nightly),
        edge(source, target, Source.PIPELINE_LINEAGE, hourly));
    assertEquals(names(nightly, hourly), pipelines(target));

    write(scope, edge(source, target, Source.PIPELINE_LINEAGE, hourly));
    assertEquals(names(hourly), pipelines(target));
  }

  @Test
  void aRejectedEdge_isReported_andKeepsWhatIsStoredForIt(final TestNamespace ns) {
    final String schema = schema(ns);
    final EntityReference target = table(ns, schema, "target");
    final EntityReference refused = table(ns, schema, "refused");
    final EntityReference good = table(ns, schema, "good");
    final LineageReplaceScope scope = scope(target, Source.VIEW_LINEAGE);
    final EntitiesEdge gone =
        edge(
            new EntityReference().withId(UUID.randomUUID()).withType(Entity.TABLE),
            target,
            Source.VIEW_LINEAGE,
            null);
    write(scope, edge(refused, target, Source.VIEW_LINEAGE, null));

    final BulkOperationResult result =
        write(
            scope,
            edge(good, target, Source.VIEW_LINEAGE, null),
            edge(refused, target, Source.DBT_LINEAGE, null),
            gone);

    assertEquals(ApiStatus.PARTIAL_SUCCESS, result.getStatus());
    assertEquals(
        List.of(400, 404), result.getFailedRequest().stream().map(it -> it.getStatus()).toList());
    assertEquals(names(good, refused), upstreamFacts(target));
    assertEquals(names(good, refused), upstreamRows(target));
  }

  @Test
  void aBatchThatExtends_keepsTheColumnsItDoesNotName(final TestNamespace ns) {
    final String schema = schema(ns);
    final Table source = TableTestFactory.createWithName(ns, schema, "source");
    final Table target = TableTestFactory.createWithName(ns, schema, "target");

    extend(source, target, "id");
    extend(source, target, "name");

    assertEquals(
        List.of(source.getFullyQualifiedName() + ".id", source.getFullyQualifiedName() + ".name"),
        SdkClients.adminClient()
            .getHttpClient()
            .execute(
                HttpMethod.GET,
                "/v1/lineage/table/" + source.getId() + "?downstreamDepth=1",
                null,
                EntityLineage.class)
            .getDownstreamEdges()
            .getFirst()
            .getLineageDetails()
            .getColumnsLineage()
            .stream()
            .flatMap(line -> line.getFromColumns().stream())
            .sorted()
            .toList());
  }

  private static void extend(final Table source, final Table target, final String column) {
    final EntitiesEdge edge =
        edge(source.getEntityReference(), target.getEntityReference(), Source.QUERY_LINEAGE, null);
    edge.getLineageDetails()
        .setColumnsLineage(
            List.of(
                new ColumnLineage()
                    .withFromColumns(List.of(source.getFullyQualifiedName() + "." + column))
                    .withToColumn(target.getFullyQualifiedName() + "." + column)));
    SdkClients.adminClient()
        .getHttpClient()
        .execute(
            HttpMethod.PUT,
            "/v1/lineage/bulk",
            new BulkLineageRequest().withEdges(List.of(edge)).withExtend(true),
            BulkOperationResult.class);
  }

  @Test
  void aCallerWhoMayNotEditLineage_storesAndRemovesNothing(final TestNamespace ns) {
    final String schema = schema(ns);
    final EntityReference target = table(ns, schema, "target");
    final EntityReference stored = table(ns, schema, "stored");
    final EntityReference other = table(ns, schema, "other");
    write(null, edge(stored, target, Source.VIEW_LINEAGE, null));
    final OpenMetadataClient denied =
        DenyPolicyPrincipals.clientDenied(ns, Entity.TABLE, MetadataOperation.EDIT_LINEAGE);

    final BulkOperationResult result =
        write(denied, null, edge(other, target, Source.VIEW_LINEAGE, null));
    assertThrows(ForbiddenException.class, () -> write(denied, scope(target, Source.VIEW_LINEAGE)));

    assertEquals(ApiStatus.FAILURE, result.getStatus());
    assertEquals(403, result.getFailedRequest().getFirst().getStatus());
    assertEquals(names(stored), upstreamRows(target));
    assertEquals(names(stored), upstreamFacts(target));
  }

  private static BulkOperationResult write(
      final LineageReplaceScope scope, final EntitiesEdge... edges) {
    return write(SdkClients.adminClient(), scope, edges);
  }

  private static BulkOperationResult write(
      final OpenMetadataClient caller,
      final LineageReplaceScope scope,
      final EntitiesEdge... edges) {
    return caller
        .getHttpClient()
        .execute(
            HttpMethod.PUT,
            "/v1/lineage/bulk",
            new BulkLineageRequest().withEdges(List.of(edges)).withReplaceScope(scope),
            BulkOperationResult.class);
  }

  private static LineageReplaceScope scope(final EntityReference target, final Source source) {
    return new LineageReplaceScope().withTarget(target).withSource(source);
  }

  private static EntitiesEdge edge(
      final EntityReference from,
      final EntityReference to,
      final Source source,
      final EntityReference pipeline) {
    return new EntitiesEdge()
        .withFromEntity(from)
        .withToEntity(to)
        .withLineageDetails(new LineageDetails().withSource(source).withPipeline(pipeline));
  }

  private static String schema(final TestNamespace ns) {
    return DatabaseSchemaTestFactory.createSimple(ns).getFullyQualifiedName();
  }

  private static EntityReference table(
      final TestNamespace ns, final String schema, final String name) {
    return new EntityReference()
        .withId(TableTestFactory.createWithName(ns, schema, name).getId())
        .withType(Entity.TABLE);
  }

  private static EntityReference pipeline(final TestNamespace ns, final String name) {
    final String service =
        PipelineServiceTestFactory.createAirflow(ns, name).getFullyQualifiedName();
    return new EntityReference()
        .withId(
            SdkClients.adminClient()
                .pipelines()
                .create(new CreatePipeline().withName(ns.prefix(name)).withService(service))
                .getId())
        .withType(Entity.PIPELINE);
  }

  private static List<String> names(final EntityReference... assets) {
    return Arrays.stream(assets).map(asset -> asset.getId().toString()).sorted().toList();
  }

  private static List<String> upstreamRows(final EntityReference target) {
    return read(ROWS, target, 1);
  }

  private static List<String> upstreamFacts(final EntityReference target) {
    return read(UPSTREAM, target, 1);
  }

  private static List<String> pipelines(final EntityReference target) {
    return read(UPSTREAM, target, 2);
  }

  private static List<String> read(
      final String sql, final EntityReference target, final int column) {
    return TestSuiteBootstrap.getJdbi()
        .withHandle(
            handle ->
                handle
                    .createQuery(sql)
                    .bind("to", target.getId().toString())
                    .map((rs, ctx) -> rs.getString(column))
                    .list())
        .stream()
        .sorted()
        .toList();
  }
}
