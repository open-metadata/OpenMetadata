package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.openmetadata.it.tests.DataProductLineageRebuildMigrationIT.DATA_PRODUCTS;
import static org.openmetadata.it.tests.DataProductLineageRebuildMigrationIT.ROLLUP;
import static org.openmetadata.it.tests.DataProductLineageRebuildMigrationIT.dataProduct;
import static org.openmetadata.it.tests.DataProductLineageRebuildMigrationIT.domain;
import static org.openmetadata.it.tests.DataProductLineageRebuildMigrationIT.idsOf;
import static org.openmetadata.it.tests.DataProductLineageRebuildMigrationIT.store;
import static org.openmetadata.it.tests.DataProductLineageRebuildMigrationIT.stored;
import static org.openmetadata.it.tests.DataProductLineageRebuildMigrationIT.withCopyOf;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.util.ScratchTables;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.entity.domains.DataProduct;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.migration.utils.v212.DataProductLineageRebuild;

/**
 * The 2.1.2 data product lineage step walks every data product in the database. It walks a scratch
 * database holding a copy of this test's own data product, so the walk reaches that product alone.
 */
@ExtendWith(TestNamespaceExtension.class)
public class DataProductLineageRebuildMigrationFullWalkIT {

  @Test
  void theStepReachesEveryDataProduct(TestNamespace ns) {
    DataProduct looped = dataProduct(ns, "looped", domain(ns));

    withCopyOf(
        idsOf(looped),
        scratch -> {
          ScratchTables.copyRows(scratch, DATA_PRODUCTS, "id", idsOf(looped));
          CollectionDAO dao = scratch.attach(CollectionDAO.class);
          store(dao, looped, looped, String.format(ROLLUP, 1));

          int changed =
              DataProductLineageRebuild.rebuildAll(scratch, TestSuiteBootstrap.getConnectionType());

          assertEquals(1, changed, "the seeded self edge is the one row changed");
          assertNull(stored(dao, looped, looped));
        });
  }
}
