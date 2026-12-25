package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.tests.DomainLineageSteps.assertEdgeAbsent;
import static org.openmetadata.it.tests.DomainLineageSteps.assetEdges;

import java.util.List;
import org.jdbi.v3.core.Jdbi;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.tests.DomainLineageRebuildIT.IssueTopology;
import org.openmetadata.it.util.TestLane;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.service.OpenMetadataApplicationConfig;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.migration.MigrationConfiguration;
import org.openmetadata.service.migration.api.MigrationWorkflow;
import org.openmetadata.service.migration.utils.v212.DomainLineageRebuild;
import org.openmetadata.service.migration.utils.v220.KnowledgeBaseLineageBackfill;

/**
 * An upgrade from 2.1.1 runs the 2.1.2 domain lineage repair.
 *
 * <p>Serial: it sets the server's migration log back to 2.1.1 and runs the migration workflow on the
 * server's own database, which re-runs every native migration after 2.1.1 and recounts every domain
 * lineage edge on the server, other classes' included.
 */
@Tag(TestLane.SERIAL)
@ExtendWith(TestNamespaceExtension.class)
public class DomainLineageUpgradeIT {

  private static final String REBUILD_VERSION = "2.1.2";
  private static final String LAST_RELEASED_VERSION = "2.1.1";
  private static final List<String> DISCOVERY_INDEXES =
      List.of(
          "idx_stored_procedure_entity_fqnhash_pattern",
          "idx_pipeline_entity_fqnhash_pattern",
          "idx_llm_model_entity_fqnhash_pattern",
          "idx_mcp_server_entity_fqnhash_pattern",
          "idx_test_suite_fqnhash_pattern",
          "idx_tag_fqnhash_pattern",
          "idx_ai_framework_control_entity_fqnhash_pattern");

  /**
   * 2.1.0 and 2.1.1 have shipped, so a database upgraded to 2.1.1 never reads their folders again.
   * The migration log is set back to that state (2.1.1 the last version applied, nothing after it
   * recorded) and the migration workflow, with the real native migration folders, recounts the
   * domain edge such a database is missing. Every later version is forgotten, not only 2.1.2, so
   * the test keeps meaning "upgrade from 2.1.1" as new versions are added.
   */
  @Test
  void anUpgradeFrom211RunsTheRebuild(TestNamespace ns) {
    IssueTopology issue = IssueTopology.create(ns);
    assertEdgeAbsent(issue.d1(), issue.d2());
    Jdbi jdbi = TestSuiteBootstrap.getJdbi();
    String latestVersion = lastAppliedVersion(jdbi);
    forgetVersionsAfter(jdbi, LAST_RELEASED_VERSION);
    assertEquals(LAST_RELEASED_VERSION, lastAppliedVersion(jdbi));

    upgrade(jdbi);

    assertEquals(3, assetEdges(issue.d1(), issue.d2()));
    assertEquals(latestVersion, lastAppliedVersion(jdbi));
    assertTrue(
        isRecorded(
            jdbi, "data-migration-step:" + REBUILD_VERSION + ":" + DomainLineageRebuild.STEP_NAME),
        "the rebuild step is recorded under 2.1.2");
    assertTrue(
        isRecorded(jdbi, "data-migration-step:2.2.0:" + KnowledgeBaseLineageBackfill.STEP_NAME),
        "the knowledge base lineage step is recorded under 2.2.0");
    if (TestSuiteBootstrap.getConnectionType() == ConnectionType.POSTGRES) {
      DISCOVERY_INDEXES.forEach(
          index -> assertTrue(isValidIndex(jdbi, index), index + " is built and valid"));
    }
  }

  // The 2.x versions sort as strings the same way they sort as versions.
  private static void forgetVersionsAfter(Jdbi jdbi, String version) {
    jdbi.useHandle(
        handle -> {
          handle
              .createUpdate(
                  "DELETE FROM SERVER_MIGRATION_SQL_LOGS WHERE version LIKE '2.%' AND version > :version")
              .bind("version", version)
              .execute();
          handle
              .createUpdate(
                  "DELETE FROM SERVER_CHANGE_LOG WHERE version LIKE '2.%' AND version > :version")
              .bind("version", version)
              .execute();
        });
  }

  // The 2.x versions sort as strings the same way they sort as versions.
  private static String lastAppliedVersion(Jdbi jdbi) {
    return jdbi.withHandle(
        handle ->
            handle
                .createQuery("SELECT MAX(version) FROM SERVER_CHANGE_LOG WHERE version LIKE '2.%'")
                .mapTo(String.class)
                .one());
  }

  private static void upgrade(Jdbi jdbi) {
    OpenMetadataApplicationConfig config = TestSuiteBootstrap.createApplicationConfigCopy();
    MigrationConfiguration paths = config.getMigrationConfiguration();
    MigrationWorkflow workflow =
        new MigrationWorkflow(
            jdbi,
            paths.getNativePath(),
            TestSuiteBootstrap.getConnectionType(),
            "",
            paths.getFlywayPath(),
            config,
            false);
    workflow.loadMigrations();
    workflow.runMigrationWorkflows(false);
  }

  private static boolean isRecorded(Jdbi jdbi, String checksum) {
    return jdbi.withHandle(
            handle ->
                handle
                    .createQuery(
                        "SELECT COUNT(*) FROM SERVER_MIGRATION_SQL_LOGS WHERE checksum = :checksum")
                    .bind("checksum", checksum)
                    .mapTo(Integer.class)
                    .one())
        == 1;
  }

  private static boolean isValidIndex(Jdbi jdbi, String name) {
    return jdbi.withHandle(
        handle ->
            handle
                    .createQuery(
                        "SELECT COUNT(*) FROM pg_index i JOIN pg_class c ON c.oid = i.indexrelid"
                            + " WHERE c.relname = :name AND i.indisvalid")
                    .bind("name", name)
                    .mapTo(Integer.class)
                    .one()
                == 1);
  }
}
