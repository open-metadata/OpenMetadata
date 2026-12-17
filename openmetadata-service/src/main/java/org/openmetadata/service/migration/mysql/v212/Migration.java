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

package org.openmetadata.service.migration.mysql.v212;

import static org.openmetadata.service.jdbi3.locator.ConnectionType.MYSQL;
import static org.openmetadata.service.migration.utils.DataMigrationStep.runOnce;

import org.openmetadata.service.migration.api.MigrationProcessImpl;
import org.openmetadata.service.migration.utils.MigrationFile;
import org.openmetadata.service.migration.utils.v212.DashboardChartLineageBackfill;
import org.openmetadata.service.migration.utils.v212.DataContractEntityIdIndex;
import org.openmetadata.service.migration.utils.v212.DataProductLineageRebuild;
import org.openmetadata.service.migration.utils.v212.DataProductLineageSelfLoopRepair;
import org.openmetadata.service.migration.utils.v212.DomainLineageRebuild;
import org.openmetadata.service.migration.utils.v212.LogicalTestSuitePipelineMigration;
import org.openmetadata.service.migration.utils.v212.PipelineRunIdCollationAlignment;
import org.openmetadata.service.migration.utils.v212.PipelineStatusTableMigration;
import org.openmetadata.service.migration.utils.v212.RelationshipTypeRepair;
import org.openmetadata.service.migration.utils.v212.ServiceAndDomainOwnersStrategyMigration;

public class Migration extends MigrationProcessImpl {

  public Migration(final MigrationFile migrationFile) {
    super(migrationFile);
  }

  @Override
  public void runDataMigration() {
    // First: the schema no longer has cascadeOwners, so a stored workflow that still carries it
    // cannot be read; no later step may read one before it is gone.
    runOnce(
        migrationDAO,
        getVersion(),
        ServiceAndDomainOwnersStrategyMigration.STEP_NAME,
        () -> ServiceAndDomainOwnersStrategyMigration.migrate(handle, MYSQL));
    // 2.1.0 stored relationship types without the checks a 2.1 write runs, so some could not be
    // saved, blocked a seed type, or were named by term links with no type behind them.
    runOnce(
        migrationDAO,
        getVersion(),
        RelationshipTypeRepair.STEP_NAME,
        () -> RelationshipTypeRepair.repair(handle, MYSQL));
    runOnce(
        migrationDAO,
        getVersion(),
        LogicalTestSuitePipelineMigration.STEP_NAME,
        () -> LogicalTestSuitePipelineMigration.migrate(handle, MYSQL));
    // Contract lookups by entity id scanned every stored contract; validating a schema contract's
    // tables stores one per table.
    runOnce(
        migrationDAO,
        getVersion(),
        DataContractEntityIdIndex.STEP_NAME,
        () -> DataContractEntityIdIndex.addOnMySql(handle));
    // The server now keeps the Dashboard to Chart lineage edges. Released versions drew them from
    // ingestion with a source an override run deletes. This runs before the lineage rebuilds below
    // so their counts include the edges it adds.
    runOnce(
        migrationDAO,
        getVersion(),
        DashboardChartLineageBackfill.STEP_NAME,
        () -> DashboardChartLineageBackfill.backfillAll(handle, MYSQL));
    // Domain lineage was never moved when an asset's domains changed after its lineage existed, so
    // it is recounted from the edges before the live delta runs over it. The step logs the reindex
    // the lineage views need.
    runOnce(
        migrationDAO,
        getVersion(),
        DomainLineageRebuild.STEP_NAME,
        () -> DomainLineageRebuild.rebuild(collectionDAO));
    // Released versions wrote data product lineage edges from a product to itself.
    runOnce(
        migrationDAO,
        getVersion(),
        DataProductLineageSelfLoopRepair.STEP_NAME,
        () -> DataProductLineageSelfLoopRepair.deleteAll(handle));
    runOnce(
        migrationDAO,
        getVersion(),
        DataProductLineageRebuild.STEP_NAME,
        () -> DataProductLineageRebuild.rebuildAll(handle, MYSQL));
    // Before the move, while the run table is empty: its pipelineId must compare with
    // pipeline_entity.id, which keeps the collation the database had when it was first set up.
    runOnce(
        migrationDAO,
        getVersion(),
        PipelineRunIdCollationAlignment.STEP_NAME,
        () -> PipelineRunIdCollationAlignment.alignOnMySql(handle));
    runOnce(
        migrationDAO,
        getVersion(),
        PipelineStatusTableMigration.STEP_NAME,
        () -> PipelineStatusTableMigration.moveRuns(handle, MYSQL));
  }
}
