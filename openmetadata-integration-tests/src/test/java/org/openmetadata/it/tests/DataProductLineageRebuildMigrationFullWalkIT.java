package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.tests.DataProductLineageRebuildMigrationIT.ROLLUP;
import static org.openmetadata.it.tests.DataProductLineageRebuildMigrationIT.dataProduct;
import static org.openmetadata.it.tests.DataProductLineageRebuildMigrationIT.domain;
import static org.openmetadata.it.tests.DataProductLineageRebuildMigrationIT.store;
import static org.openmetadata.it.tests.DataProductLineageRebuildMigrationIT.stored;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.it.util.TestTags;
import org.openmetadata.schema.entity.domains.DataProduct;
import org.openmetadata.service.migration.utils.v212.DataProductLineageRebuild;

/**
 * The 2.1.2 data product lineage step walks every data product in the database.
 *
 * <p>Runs alone: the full walk rewrites the lineage rollups of every data product on the server,
 * including the ones other classes are asserting on at the same time.
 */
@Tag(TestTags.SERIAL)
@ExtendWith(TestNamespaceExtension.class)
public class DataProductLineageRebuildMigrationFullWalkIT {

  @Test
  void theStepReachesEveryDataProduct(TestNamespace ns) {
    DataProduct looped = dataProduct(ns, "looped", domain(ns));
    store(looped, looped, String.format(ROLLUP, 1));

    int changed =
        TestSuiteBootstrap.getJdbi()
            .withHandle(
                handle ->
                    DataProductLineageRebuild.rebuildAll(
                        handle, TestSuiteBootstrap.getConnectionType()));

    assertTrue(changed >= 1, "the seeded self edge is one of the rows changed");
    assertNull(stored(looped, looped));
  }
}
