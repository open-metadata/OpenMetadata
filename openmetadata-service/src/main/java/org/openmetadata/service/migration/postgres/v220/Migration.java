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

package org.openmetadata.service.migration.postgres.v220;

import static org.openmetadata.service.jdbi3.locator.ConnectionType.POSTGRES;
import static org.openmetadata.service.migration.utils.DataMigrationStep.runOnce;

import org.openmetadata.service.migration.api.MigrationProcessImpl;
import org.openmetadata.service.migration.utils.MigrationFile;
import org.openmetadata.service.migration.utils.v220.FileColumnSearchSettingsMigration;
import org.openmetadata.service.migration.utils.v220.McpServerConnectionMaskMigration;
import org.openmetadata.service.migration.utils.v220.OntologyShapePolicyRules;
import org.openmetadata.service.migration.utils.v220.PersonalDateRecognizerMigration;
import org.openmetadata.service.migration.utils.v220.RbacPreferencesMigration;
import org.openmetadata.service.migration.utils.v220.ReindexScheduleMigration;

public class Migration extends MigrationProcessImpl {

  public Migration(final MigrationFile migrationFile) {
    super(migrationFile);
  }

  @Override
  public void runDataMigration() {
    runOnce(
        migrationDAO,
        getVersion(),
        PersonalDateRecognizerMigration.STEP_NAME,
        () -> PersonalDateRecognizerMigration.migrate(handle, POSTGRES));
    runOnce(
        migrationDAO,
        getVersion(),
        FileColumnSearchSettingsMigration.STEP_NAME,
        () -> FileColumnSearchSettingsMigration.migrate(handle, POSTGRES));
    // Seeded policies are created only when missing, so the ontology author and reviewer policies
    // of an installed catalog gain the shape resource here. Idempotent.
    runOnce(
        migrationDAO,
        getVersion(),
        OntologyShapePolicyRules.STEP_NAME,
        () -> OntologyShapePolicyRules.addShapeResource(handle, POSTGRES));
    runOnce(
        migrationDAO,
        getVersion(),
        RbacPreferencesMigration.STEP_NAME,
        () -> RbacPreferencesMigration.migrate(handle, POSTGRES));
    runOnce(
        migrationDAO,
        getVersion(),
        McpServerConnectionMaskMigration.STEP_NAME,
        () -> McpServerConnectionMaskMigration.migrate(handle, POSTGRES));
    // Live writes and the scheduled search and RDF repairs keep both projections current; installs
    // still on a shipped weekly full reindex move to on-demand runs. A schedule an operator chose,
    // including the old weekly one chosen again after the upgrade, is kept.
    ReindexScheduleMigration.retireOnce(migrationDAO, getVersion(), handle, POSTGRES);
  }
}
