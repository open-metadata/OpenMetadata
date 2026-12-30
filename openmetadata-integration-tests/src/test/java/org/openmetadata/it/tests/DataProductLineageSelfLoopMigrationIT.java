package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.util.ScratchDatabase;
import org.openmetadata.it.util.ScratchTables;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.domains.CreateDataProduct;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.entity.domains.DataProduct;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.migration.utils.v212.DataProductLineageSelfLoopRepair;

/**
 * Released versions wrote data product lineage edges from a product to itself. The 2.1.2 step
 * deletes those rollup rows and keeps every other data product edge.
 *
 * <p>The step runs on a scratch database, where this test writes the edges released versions left.
 */
@ExtendWith(TestNamespaceExtension.class)
public class DataProductLineageSelfLoopMigrationIT {

  private static final int UPSTREAM = Relationship.UPSTREAM.ordinal();
  private static final String RELATIONSHIPS = "entity_relationship";
  private static final String DATA_PRODUCTS = "data_product_entity";
  private static final String ROLLUP = "{\"source\":\"ChildAssets\",\"assetEdges\":%d}";

  @Test
  void deletesOnlyTheRollupEdgesFromAProductToItself(TestNamespace ns) {
    Domain domain = domain(ns);
    DataProduct looped = dataProduct(ns, "looped", domain);
    DataProduct loopedAgain = dataProduct(ns, "looped_again", domain);
    DataProduct drawn = dataProduct(ns, "drawn", domain);
    List<String> ids =
        Stream.of(looped, loopedAgain, drawn).map(product -> product.getId().toString()).toList();

    ScratchDatabase.withDatabase(
        scratch -> {
          ScratchTables.create(scratch, RELATIONSHIPS);
          CollectionDAO dao = scratch.attach(CollectionDAO.class);
          seed(dao, looped, looped, String.format(ROLLUP, 2));
          seed(dao, loopedAgain, loopedAgain, String.format(ROLLUP, 1));
          seed(dao, drawn, drawn, "{\"source\":\"Manual\",\"createdBy\":\"admin\"}");
          seed(dao, looped, drawn, String.format(ROLLUP, 1));
          String drawnBefore = storedJson(dao, drawn, drawn);
          String crossBefore = storedJson(dao, looped, drawn);

          assertEquals(2, DataProductLineageSelfLoopRepair.delete(scratch, ids));

          assertNull(stored(dao, looped, looped));
          assertNull(stored(dao, loopedAgain, loopedAgain));
          assertEquals(drawnBefore, storedJson(dao, drawn, drawn), "an edge an admin drew is kept");
          assertEquals(
              crossBefore, storedJson(dao, looped, drawn), "an edge between two products is kept");
          assertEquals(
              0,
              DataProductLineageSelfLoopRepair.delete(scratch, ids),
              "a repaired product needs nothing on a second run");
        });
  }

  @Test
  void theStepReachesEveryDataProduct(TestNamespace ns) {
    DataProduct looped = dataProduct(ns, "looped", domain(ns));

    ScratchDatabase.withDatabase(
        scratch -> {
          ScratchTables.create(scratch, RELATIONSHIPS, DATA_PRODUCTS);
          ScratchTables.copyRows(scratch, DATA_PRODUCTS, "id", List.of(looped.getId().toString()));
          CollectionDAO dao = scratch.attach(CollectionDAO.class);
          seed(dao, looped, looped, String.format(ROLLUP, 1));

          assertEquals(
              1,
              DataProductLineageSelfLoopRepair.deleteAll(scratch),
              "the seeded edge is the one deleted");
          assertNull(stored(dao, looped, looped));
        });
  }

  private static Domain domain(TestNamespace ns) {
    return ns.trackRoot(
        Entity.DOMAIN,
        SdkClients.adminClient()
            .domains()
            .create(
                new CreateDomain()
                    .withName(ns.prefix("domain"))
                    .withDescription("Data product lineage self-loop repair")
                    .withDomainType(CreateDomain.DomainType.AGGREGATE)));
  }

  private static DataProduct dataProduct(TestNamespace ns, String name, Domain domain) {
    return SdkClients.adminClient()
        .dataProducts()
        .create(
            new CreateDataProduct()
                .withName(ns.prefix(name))
                .withDescription("Data product lineage self-loop repair")
                .withDomains(List.of(domain.getFullyQualifiedName())));
  }

  private static void seed(
      CollectionDAO dao, DataProduct from, DataProduct to, String lineageJson) {
    dao.relationshipDAO()
        .insert(
            from.getId(),
            to.getId(),
            Entity.DATA_PRODUCT,
            Entity.DATA_PRODUCT,
            UPSTREAM,
            lineageJson);
  }

  private static CollectionDAO.EntityRelationshipObject stored(
      CollectionDAO dao, DataProduct from, DataProduct to) {
    return dao.relationshipDAO().getRecord(from.getId(), to.getId(), UPSTREAM);
  }

  private static String storedJson(CollectionDAO dao, DataProduct from, DataProduct to) {
    CollectionDAO.EntityRelationshipObject row = stored(dao, from, to);
    assertNotNull(row, "a stored data product edge is expected");
    return row.getJson();
  }
}
