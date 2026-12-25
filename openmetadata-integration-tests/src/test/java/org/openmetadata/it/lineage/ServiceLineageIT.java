package org.openmetadata.it.lineage;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.TableTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.lineage.AddLineage;
import org.openmetadata.schema.api.lineage.EsLineageData;
import org.openmetadata.schema.api.lineage.SearchLineageResult;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.type.EntitiesEdge;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;

/** The lineage between services, which is counted from that of their assets when it is asked for. */
@ExtendWith(TestNamespaceExtension.class)
class ServiceLineageIT {
  private static final Duration UNTIL_INDEXED = Duration.ofSeconds(60);

  @Test
  void twoServices_areJoinedByAsManyEdgesAsTheirAssets(final TestNamespace ns) {
    final DatabaseService source = DatabaseServiceTestFactory.createPostgres(ns);
    final DatabaseService target = DatabaseServiceTestFactory.createSnowflake(ns);
    final Table order = table(ns, source, "order");
    link(order, table(ns, target, "daily"));
    link(order, table(ns, target, "weekly"));

    awaitEdges(source, List.of(2));
  }

  @Test
  void anEdgeThatIsRemoved_leavesTheServicesAtOnce(final TestNamespace ns) {
    final DatabaseService source = DatabaseServiceTestFactory.createPostgres(ns);
    final Table order = table(ns, source, "order");
    final Table daily = table(ns, DatabaseServiceTestFactory.createSnowflake(ns), "daily");
    link(order, daily);
    awaitEdges(source, List.of(1));

    unlink(order, daily);

    assertEquals(List.of(), edgesLeaving(source));
  }

  @Test
  void aDeletedAsset_isNotCounted(final TestNamespace ns) {
    final DatabaseService source = DatabaseServiceTestFactory.createPostgres(ns);
    final DatabaseService target = DatabaseServiceTestFactory.createSnowflake(ns);
    final Table order = table(ns, source, "order");
    final Table daily = table(ns, target, "daily");
    link(order, daily);
    link(order, table(ns, target, "weekly"));
    awaitEdges(source, List.of(2));

    SdkClients.adminClient().tables().delete(daily.getId().toString());

    awaitEdges(source, List.of(1));
  }

  // The services are drawn from search, which hears of a new one a moment later.
  private static void awaitEdges(final DatabaseService from, final List<Integer> assetEdges) {
    Awaitility.await()
        .atMost(UNTIL_INDEXED)
        .ignoreExceptions()
        .untilAsserted(() -> assertEquals(assetEdges, edgesLeaving(from)));
  }

  private static List<Integer> edgesLeaving(final DatabaseService service) {
    return SdkClients.adminClient()
        .getHttpClient()
        .execute(
            HttpMethod.GET,
            "/v1/lineage/getLineage?fqn=%s&type=%s&upstreamDepth=0&downstreamDepth=1"
                .formatted(service.getFullyQualifiedName(), Entity.DATABASE_SERVICE),
            null,
            SearchLineageResult.class)
        .getDownstreamEdges()
        .values()
        .stream()
        .map(EsLineageData::getAssetEdges)
        .toList();
  }

  private static Table table(
      final TestNamespace ns, final DatabaseService service, final String name) {
    final String schema =
        DatabaseSchemaTestFactory.createSimpleWithName(
                name + "_" + UUID.randomUUID().toString().substring(0, 8), ns, service)
            .getFullyQualifiedName();
    return TableTestFactory.createWithName(ns, schema, name);
  }

  private static void link(final Table from, final Table to) {
    SdkClients.adminClient()
        .lineage()
        .addLineage(
            new AddLineage()
                .withEdge(
                    new EntitiesEdge()
                        .withFromEntity(reference(from))
                        .withToEntity(reference(to))));
  }

  private static void unlink(final Table from, final Table to) {
    SdkClients.adminClient()
        .getHttpClient()
        .execute(
            HttpMethod.DELETE,
            "/v1/lineage/table/%s/table/%s".formatted(from.getId(), to.getId()),
            null,
            Void.class);
  }

  private static EntityReference reference(final Table table) {
    return new EntityReference().withId(table.getId()).withType(Entity.TABLE);
  }
}
