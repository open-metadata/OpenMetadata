package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.openmetadata.it.tests.DomainLineageRebuildIT.storedJson;
import static org.openmetadata.it.tests.DomainLineageSteps.assertEdgeAbsent;
import static org.openmetadata.it.tests.DomainLineageSteps.assetEdges;
import static org.openmetadata.it.tests.DomainLineageSteps.awaitPlatformLineage;

import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.bootstrap.ForkedOperations;
import org.openmetadata.it.tests.DomainLineageRebuildIT.IssueTopology;
import org.openmetadata.it.util.TestLane;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.service.Entity;

/**
 * {@code openmetadata-ops.sh rebuild-domain-lineage}, the ops command that runs the 2.1.2 domain
 * lineage repair, run in its own JVM as an operator would.
 *
 * <p>Serial, and its methods one at a time: the command recounts every domain lineage edge in the
 * server's database, and the documented recovery reindexes every domain and data product, so a
 * concurrent test's domain edges would change under it.
 */
@Tag(TestLane.SERIAL)
@ExtendWith(TestNamespaceExtension.class)
@Execution(ExecutionMode.SAME_THREAD)
public class DomainLineageRebuildCommandIT {

  @Test
  void theOpsCommandRebuildsTheDomainEdgesAndIsAFixedPoint(TestNamespace ns) {
    IssueTopology issue = IssueTopology.create(ns);
    assertEdgeAbsent(issue.d1(), issue.d2());

    assertEquals(
        0,
        ForkedOperations.run("rebuild-domain-lineage"),
        "the ops command failed, see target/forked-ops-*.log");
    String rebuilt = storedJson(Entity.getCollectionDAO(), issue.d1(), issue.d2());
    assertEquals(3, assetEdges(issue.d1(), issue.d2()));
    assertEquals(0, ForkedOperations.run("rebuild-domain-lineage"), "second run");

    assertEquals(rebuilt, storedJson(Entity.getCollectionDAO(), issue.d1(), issue.d2()));
  }

  /**
   * The documented recovery, run as an operator would, makes the repaired edge show in the domain
   * view. The reindex runs with --force: without it a reindex skips mappings it finds unchanged.
   */
  @Test
  void theDocumentedRecoveryShowsTheRepairedEdgeInTheDomainView(TestNamespace ns) {
    IssueTopology issue = IssueTopology.create(ns);
    awaitPlatformLineage(issue.d1(), issue.d2(), false);

    assertEquals(
        0,
        ForkedOperations.run("rebuild-domain-lineage"),
        "the ops command failed, see target/forked-ops-*.log");
    assertEquals(
        0,
        ForkedOperations.run("reindex", "--force", "--entities=domain,dataProduct"),
        "the reindex failed, see target/forked-ops-*.log");

    assertEquals(3, assetEdges(issue.d1(), issue.d2()));
    awaitPlatformLineage(issue.d1(), issue.d2(), true);
  }

  /** An operator's script must see the command fail, here on a database it cannot log in to. */
  @Test
  void theOpsCommandExitsNonZeroWhenItCannotConnectToTheDatabase() {
    int exitCode =
        ForkedOperations.run(
            config -> ((ObjectNode) config.path("database")).put("password", "not-the-password"),
            "rebuild-domain-lineage");

    assertEquals(1, exitCode, "see target/forked-ops-*.log");
  }
}
