package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.jdbi.v3.core.Handle;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.util.ScratchDatabase;
import org.openmetadata.it.util.ScratchTables;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.data.CreateMetric;
import org.openmetadata.schema.api.domains.CreateDataProduct;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.lineage.AddLineage;
import org.openmetadata.schema.entity.data.Metric;
import org.openmetadata.schema.entity.domains.DataProduct;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.type.EntitiesEdge;
import org.openmetadata.schema.type.LineageDetails;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.migration.utils.v212.DataProductLineageRebuild;

/**
 * Released versions left data product lineage rollups wrong: edges from a product to itself, counts
 * lost on consolidated edits, and rollups CSV imports never followed. The 2.1.2 step recounts them
 * from the asset edges and keeps every edge an admin drew.
 *
 * <p>The step runs on a scratch database holding a copy of the relationship rows of this test's own
 * products and assets, where the released rollups are then written.
 */
@ExtendWith(TestNamespaceExtension.class)
public class DataProductLineageRebuildMigrationIT {

  private static final int UPSTREAM = Relationship.UPSTREAM.ordinal();
  static final String ROLLUP = "{\"source\":\"ChildAssets\",\"createdAt\":42,\"assetEdges\":%d}";
  static final String RELATIONSHIPS = "entity_relationship";
  static final String DATA_PRODUCTS = "data_product_entity";
  private static final String DRAWN = "{\"source\":\"Manual\",\"description\":\"drawn\"%s}";

  @Test
  void recountsTheRollupsAndKeepsTheDrawnEdges(TestNamespace ns) {
    Domain domain = domain(ns);
    DataProduct a = dataProduct(ns, "a", domain);
    DataProduct b = dataProduct(ns, "b", domain);
    DataProduct c = dataProduct(ns, "c", domain);
    DataProduct d = dataProduct(ns, "d", domain);
    Metric a1 = metric(ns, "a1", domain, a);
    Metric a2 = metric(ns, "a2", domain, a);
    Metric b1 = metric(ns, "b1", domain, b);
    Metric b2 = metric(ns, "b2", domain, b);
    Metric c1 = metric(ns, "c1", domain, c);
    Metric d1 = metric(ns, "d1", domain, d);
    putEdge(a1, b1);
    putEdge(a2, b2);
    putEdge(a1, a2);
    putEdge(a1, c1);
    putEdge(d1, a1);
    List<String> ids = idsOf(a, b, c, d);

    withCopyOf(
        idsOf(a, b, c, d, a1, a2, b1, b2, c1, d1),
        scratch -> {
          CollectionDAO dao = scratch.attach(CollectionDAO.class);
          storeReleasedRollups(dao, a, b, c, d);
          String drawnSelf = stored(dao, d, d).getJson();

          assertEquals(6, rebuild(scratch, ids));

          LineageDetails recounted = details(dao, a, b);
          assertEquals(2, recounted.getAssetEdges(), "a1 -> b1 and a2 -> b2");
          assertEquals(42L, recounted.getCreatedAt(), "a recounted rollup keeps its creation");
          LineageDetails inserted = details(dao, a, c);
          assertEquals(LineageDetails.Source.CHILD_ASSETS, inserted.getSource());
          assertEquals(1, inserted.getAssetEdges(), "the missing rollup of a1 -> c1 is written");
          assertNull(stored(dao, a, a), "a product feeds itself no edge");
          assertNull(stored(dao, b, c), "no asset edge connects b and c");
          LineageDetails released = details(dao, c, d);
          assertNull(released.getAssetEdges(), "no asset edge connects c and d");
          assertEquals("drawn", released.getDescription(), "an edge an admin drew stays");
          LineageDetails counted = details(dao, d, a);
          assertEquals(1, counted.getAssetEdges(), "d1 -> a1 runs under the drawn edge");
          assertEquals(LineageDetails.Source.MANUAL, counted.getSource());
          assertEquals(drawnSelf, stored(dao, d, d).getJson(), "a self edge an admin drew is kept");
          assertEquals(0, rebuild(scratch, ids), "a rebuilt product needs nothing on a second run");
        });
  }

  /** The rollups as released versions left them, written over the ones the server keeps. */
  private static void storeReleasedRollups(
      CollectionDAO dao, DataProduct a, DataProduct b, DataProduct c, DataProduct d) {
    store(dao, a, b, String.format(ROLLUP, 5));
    dao.relationshipDAO()
        .delete(a.getId(), Entity.DATA_PRODUCT, c.getId(), Entity.DATA_PRODUCT, UPSTREAM);
    store(dao, a, a, String.format(ROLLUP, 2));
    store(dao, b, c, String.format(ROLLUP, 1));
    store(dao, c, d, String.format(DRAWN, ",\"assetEdges\":3"));
    store(dao, d, a, String.format(DRAWN, ""));
    store(dao, d, d, String.format(DRAWN, ""));
  }

  /** A scratch database holding the relationship rows that start at the given ids. */
  static void withCopyOf(List<String> fromIds, Consumer<Handle> body) {
    ScratchDatabase.withDatabase(
        scratch -> {
          ScratchTables.create(scratch, RELATIONSHIPS, DATA_PRODUCTS);
          ScratchTables.copyRows(scratch, RELATIONSHIPS, "fromId", fromIds);
          body.accept(scratch);
        });
  }

  static List<String> idsOf(EntityInterface<?>... entities) {
    return Stream.of(entities).map(entity -> entity.getId().toString()).toList();
  }

  private static int rebuild(Handle scratch, List<String> dataProductIds) {
    return DataProductLineageRebuild.rebuild(
        scratch, TestSuiteBootstrap.getConnectionType(), dataProductIds);
  }

  static Domain domain(TestNamespace ns) {
    return ns.trackRoot(
        Entity.DOMAIN,
        SdkClients.adminClient()
            .domains()
            .create(
                new CreateDomain()
                    .withName(ns.prefix("domain"))
                    .withDescription("Data product lineage rebuild")
                    .withDomainType(CreateDomain.DomainType.AGGREGATE)));
  }

  static DataProduct dataProduct(TestNamespace ns, String name, Domain domain) {
    return SdkClients.adminClient()
        .dataProducts()
        .create(
            new CreateDataProduct()
                .withName(ns.prefix(name))
                .withDescription("Data product lineage rebuild")
                .withDomains(List.of(domain.getFullyQualifiedName())));
  }

  private static Metric metric(TestNamespace ns, String name, Domain domain, DataProduct product) {
    return ns.trackRoot(
        Entity.METRIC,
        SdkClients.adminClient()
            .metrics()
            .create(
                new CreateMetric()
                    .withName(ns.prefix(name))
                    .withDescription("Data product lineage rebuild")
                    .withDomains(List.of(domain.getFullyQualifiedName()))
                    .withDataProducts(List.of(product.getFullyQualifiedName()))));
  }

  private static void putEdge(EntityInterface<?> from, EntityInterface<?> to) {
    SdkClients.adminClient()
        .lineage()
        .addLineage(
            new AddLineage()
                .withEdge(
                    new EntitiesEdge()
                        .withFromEntity(from.getEntityReference())
                        .withToEntity(to.getEntityReference())
                        .withLineageDetails(new LineageDetails())));
  }

  static void store(CollectionDAO dao, DataProduct from, DataProduct to, String lineageJson) {
    dao.relationshipDAO()
        .insert(
            from.getId(),
            to.getId(),
            Entity.DATA_PRODUCT,
            Entity.DATA_PRODUCT,
            UPSTREAM,
            lineageJson);
  }

  static CollectionDAO.EntityRelationshipObject stored(
      CollectionDAO dao, DataProduct from, DataProduct to) {
    return dao.relationshipDAO().getRecord(from.getId(), to.getId(), UPSTREAM);
  }

  private static LineageDetails details(CollectionDAO dao, DataProduct from, DataProduct to) {
    CollectionDAO.EntityRelationshipObject row = stored(dao, from, to);
    assertNotNull(row, "a stored data product edge is expected");
    return JsonUtils.readValue(row.getJson(), LineageDetails.class);
  }
}
