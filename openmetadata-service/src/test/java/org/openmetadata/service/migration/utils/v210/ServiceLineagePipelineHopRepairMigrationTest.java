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

package org.openmetadata.service.migration.utils.v210;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.openmetadata.schema.entity.data.Pipeline;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.LineageDetails;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.CollectionDAO;

class ServiceLineagePipelineHopRepairMigrationTest {

  private static final int UPSTREAM = Relationship.UPSTREAM.ordinal();

  /**
   * Three pipeline-annotated child edges share a service pair (fromService -> pipelineService ->
   * toService). The existing hop rows carry the backfill's hard-coded assetEdges=1. The repair must
   * recompute each hop's refcount to 3 from the child edges themselves.
   */
  @Test
  void repairRecomputesAssetEdgesFromChildEdgesForExistingHopRows() {
    UUID fromServiceId = UUID.randomUUID();
    UUID toServiceId = UUID.randomUUID();
    UUID pipelineServiceId = UUID.randomUUID();

    TestTopology topo =
        new TestTopology()
            .withServices(fromServiceId, toServiceId, pipelineServiceId)
            .withChildEdges(3)
            .withExistingHops(fromServiceId, pipelineServiceId, toServiceId, 1);

    topo.runRepair();

    assertEquals(
        3,
        topo.assetEdgesOf(fromServiceId, pipelineServiceId),
        "fromService -> pipelineService hop must count the 3 contributing child edges");
    assertEquals(
        3,
        topo.assetEdgesOf(pipelineServiceId, toServiceId),
        "pipelineService -> toService hop must count the 3 contributing child edges");
  }

  /** A hop row the backfill never created is inserted with the recomputed count. */
  @Test
  void repairCreatesMissingHopRows() {
    UUID fromServiceId = UUID.randomUUID();
    UUID toServiceId = UUID.randomUUID();
    UUID pipelineServiceId = UUID.randomUUID();

    TestTopology topo =
        new TestTopology()
            .withServices(fromServiceId, toServiceId, pipelineServiceId)
            .withChildEdges(2);

    assertNull(
        topo.edgeRow(fromServiceId, pipelineServiceId),
        "precondition: the fromService -> pipelineService hop does not exist");

    topo.runRepair();

    assertEquals(
        2,
        topo.assetEdgesOf(fromServiceId, pipelineServiceId),
        "the missing hop must be created with the correct count");
    assertEquals(
        2,
        topo.assetEdgesOf(pipelineServiceId, toServiceId),
        "the missing hop must be created with the correct count");
  }

  /** A second run reads the same child rows, arrives at the same target, and changes nothing. */
  @Test
  void repairIsIdempotent() {
    UUID fromServiceId = UUID.randomUUID();
    UUID toServiceId = UUID.randomUUID();
    UUID pipelineServiceId = UUID.randomUUID();

    TestTopology topo =
        new TestTopology()
            .withServices(fromServiceId, toServiceId, pipelineServiceId)
            .withChildEdges(3)
            .withExistingHops(fromServiceId, pipelineServiceId, toServiceId, 1);

    topo.runRepair();
    int upsertsAfterFirstRun = topo.upserts();
    assertEquals(3, topo.assetEdgesOf(fromServiceId, pipelineServiceId));

    topo.runRepair();

    assertEquals(
        upsertsAfterFirstRun,
        topo.upserts(),
        "a second run must not rewrite a hop whose count already matches");
    assertEquals(3, topo.assetEdgesOf(fromServiceId, pipelineServiceId), "count must remain 3");
  }

  /** Plain (non-pipeline-annotated) child edges do not contribute to pipeline-service hops. */
  @Test
  void repairSkipsNonPipelineAnnotatedEdges() {
    UUID fromServiceId = UUID.randomUUID();
    UUID toServiceId = UUID.randomUUID();
    UUID pipelineServiceId = UUID.randomUUID();

    TestTopology topo =
        new TestTopology()
            .withServices(fromServiceId, toServiceId, pipelineServiceId)
            .withChildEdges(2)
            .withPlainChildEdge()
            .withExistingHops(fromServiceId, pipelineServiceId, toServiceId, 1);

    topo.runRepair();

    assertEquals(
        2,
        topo.assetEdgesOf(fromServiceId, pipelineServiceId),
        "only the 2 pipeline-annotated edges must be counted");
  }

  /**
   * Drives the keyset walk over more rows than a single batch holds, so a scan that skipped or
   * looped on a batch boundary would leave the wrong count.
   */
  @Test
  void repairWalksEveryBatch() {
    UUID fromServiceId = UUID.randomUUID();
    UUID toServiceId = UUID.randomUUID();
    UUID pipelineServiceId = UUID.randomUUID();

    TestTopology topo =
        new TestTopology()
            .withServices(fromServiceId, toServiceId, pipelineServiceId)
            .withChildEdges(650)
            .withExistingHops(fromServiceId, pipelineServiceId, toServiceId, 1);

    topo.runRepair();

    assertTrue(topo.queries() >= 2, "keyset walk spanned more than one batch");
    assertEquals(
        650,
        topo.assetEdgesOf(fromServiceId, pipelineServiceId),
        "all 650 contributing child edges must be counted across batch boundaries");
    assertEquals(
        650,
        topo.assetEdgesOf(pipelineServiceId, toServiceId),
        "all 650 contributing child edges must be counted across batch boundaries");
  }

  /**
   * A plain (un-annotated) child edge can land on the same row as a pipeline-service hop: a plain
   * pipeline -> table edge projects onto the pipelineService -> toService row. The runtime
   * refcount on that row tracks both the annotated children that feed the hop and the plain
   * children that feed the direct edge, so the repair must count both or deleting the plain edge
   * would drop the shared row's refcount below 1 while the annotated children still need it.
   */
  @Test
  void repairCountsPlainEdgesSharingAHopRow() {
    UUID fromServiceId = UUID.randomUUID();
    UUID toServiceId = UUID.randomUUID();
    UUID pipelineServiceId = UUID.randomUUID();

    TestTopology topo =
        new TestTopology()
            .withServices(fromServiceId, toServiceId, pipelineServiceId)
            .withChildEdges(2)
            .withPlainEdgeOnSecondHop()
            .withExistingHops(fromServiceId, pipelineServiceId, toServiceId, 1);

    topo.runRepair();

    assertEquals(
        2,
        topo.assetEdgesOf(fromServiceId, pipelineServiceId),
        "the first hop is not shared with a plain edge, so it counts only the 2 annotated children");
    assertEquals(
        3,
        topo.assetEdgesOf(pipelineServiceId, toServiceId),
        "the second hop is shared by a plain edge, so it counts 2 annotated + 1 plain = 3");
  }

  /**
   * A hop that fails a transient read/write must leave the step unrecorded so {@code runOnce}
   * retries it on the next {@code migrate}; otherwise the warning's promised re-run is skipped
   * because the marker is already recorded. The repair throws after collecting failures, and the
   * already-repaired hops are idempotent so a re-run re-applies them without harm.
   */
  @Test
  void repairThrowsWhenAHopFailsSoRunOnceCanRetryIt() {
    UUID fromServiceId = UUID.randomUUID();
    UUID toServiceId = UUID.randomUUID();
    UUID pipelineServiceId = UUID.randomUUID();

    TestTopology topo =
        new TestTopology()
            .withServices(fromServiceId, toServiceId, pipelineServiceId)
            .withChildEdges(2)
            .withExistingHops(fromServiceId, pipelineServiceId, toServiceId, 1);

    topo.failGetRecord(fromServiceId, pipelineServiceId);

    IllegalStateException ex = assertThrows(IllegalStateException.class, topo::runRepair);
    assertTrue(
        ex.getMessage().contains("could not be repaired"),
        "the exception must report the failed hop count so operators can correlate it");
  }

  /**
   * A child edge whose from endpoint was hard-deleted throws EntityNotFoundException out of
   * serviceOf -> Entity.getEntity. The pre-fix scan had no per-record catch, so this single poisoned
   * row aborted the whole {@code migrate} run (and blocked the upgrade on every retry). The repair
   * must skip the dangling edge with a warning and still repair the hop from the two surviving valid
   * child edges.
   */
  @Test
  void repairSkipsDanglingFromEndpointAndContinues() {
    UUID fromServiceId = UUID.randomUUID();
    UUID toServiceId = UUID.randomUUID();
    UUID pipelineServiceId = UUID.randomUUID();

    TestTopology topo =
        new TestTopology()
            .withServices(fromServiceId, toServiceId, pipelineServiceId)
            .withChildEdges(2)
            .withDanglingFromChildEdge()
            .withExistingHops(fromServiceId, pipelineServiceId, toServiceId, 1);

    topo.runRepair();

    assertEquals(
        2,
        topo.assetEdgesOf(fromServiceId, pipelineServiceId),
        "the dangling edge must be skipped, not abort the scan, so the hop counts only the 2 valid edges");
    assertEquals(
        2,
        topo.assetEdgesOf(pipelineServiceId, toServiceId),
        "the dangling edge must be skipped, so the second hop also counts only the 2 valid edges");
  }

  /**
   * A non-orphan failure while classifying an edge (e.g. a transient DB error) must abort the step
   * rather than skip the edge, so no lowered refcount is written and runOnce retries the step.
   */
  @Test
  void repairPropagatesNonOrphanFailureWithoutWritingHops() {
    UUID fromServiceId = UUID.randomUUID();
    UUID toServiceId = UUID.randomUUID();
    UUID pipelineServiceId = UUID.randomUUID();

    TestTopology topo =
        new TestTopology()
            .withServices(fromServiceId, toServiceId, pipelineServiceId)
            .withChildEdges(2)
            .withTransientFailureChildEdge()
            .withExistingHops(fromServiceId, pipelineServiceId, toServiceId, 1);

    RuntimeException ex = assertThrows(RuntimeException.class, topo::runRepair);
    assertEquals("simulated transient read failure", ex.getMessage());
    assertEquals(0, topo.upserts(), "no hop may be rewritten from a partial scan");
    assertEquals(1, topo.assetEdgesOf(fromServiceId, pipelineServiceId));
  }

  /** Same as above, but the to endpoint is the dangling one (the second serviceOf throw path). */
  @Test
  void repairSkipsDanglingToEndpointAndContinues() {
    UUID fromServiceId = UUID.randomUUID();
    UUID toServiceId = UUID.randomUUID();
    UUID pipelineServiceId = UUID.randomUUID();

    TestTopology topo =
        new TestTopology()
            .withServices(fromServiceId, toServiceId, pipelineServiceId)
            .withChildEdges(2)
            .withDanglingToChildEdge()
            .withExistingHops(fromServiceId, pipelineServiceId, toServiceId, 1);

    topo.runRepair();

    assertEquals(
        2,
        topo.assetEdgesOf(fromServiceId, pipelineServiceId),
        "the dangling-to edge must be skipped, so the hop counts only the 2 valid edges");
    assertEquals(
        2,
        topo.assetEdgesOf(pipelineServiceId, toServiceId),
        "the dangling-to edge must be skipped, so the second hop counts only the 2 valid edges");
  }

  /**
   * A child edge with a null json column: JsonUtils.readValue returns null (no exception) and the
   * pre-fix tally NPE'd at details.getPipeline(). The repair must skip the null-json edge and still
   * repair the hop from the two surviving valid child edges.
   */
  @Test
  void repairSkipsNullJsonEdgeAndContinues() {
    UUID fromServiceId = UUID.randomUUID();
    UUID toServiceId = UUID.randomUUID();
    UUID pipelineServiceId = UUID.randomUUID();

    TestTopology topo =
        new TestTopology()
            .withServices(fromServiceId, toServiceId, pipelineServiceId)
            .withChildEdges(2)
            .withNullJsonChildEdge()
            .withExistingHops(fromServiceId, pipelineServiceId, toServiceId, 1);

    topo.runRepair();

    assertEquals(
        2,
        topo.assetEdgesOf(fromServiceId, pipelineServiceId),
        "the null-json edge must be skipped, so the hop counts only the 2 valid edges");
    assertEquals(
        2,
        topo.assetEdgesOf(pipelineServiceId, toServiceId),
        "the null-json edge must be skipped, so the second hop counts only the 2 valid edges");
  }

  /**
   * Mixes dangling-from, dangling-to, and null-json poisoned records in among valid child edges
   * across more than one keyset batch, so neither a poisoned record nor a batch boundary can abort
   * the scan or skew the count. The hop refcount must reflect only the surviving valid edges.
   */
  @Test
  void repairSkipsMixedPoisonedAndValidEdgesAcrossBatchBoundary() {
    UUID fromServiceId = UUID.randomUUID();
    UUID toServiceId = UUID.randomUUID();
    UUID pipelineServiceId = UUID.randomUUID();

    TestTopology topo =
        new TestTopology()
            .withServices(fromServiceId, toServiceId, pipelineServiceId)
            .withChildEdges(650)
            .withDanglingFromChildEdge()
            .withDanglingToChildEdge()
            .withNullJsonChildEdge()
            .withExistingHops(fromServiceId, pipelineServiceId, toServiceId, 1);

    topo.runRepair();

    assertTrue(topo.queries() >= 2, "the mixed topology still spans more than one batch");
    assertEquals(
        650,
        topo.assetEdgesOf(fromServiceId, pipelineServiceId),
        "only the 650 valid edges must be counted; all 3 poisoned records must be skipped");
    assertEquals(
        650,
        topo.assetEdgesOf(pipelineServiceId, toServiceId),
        "only the 650 valid edges must be counted; all 3 poisoned records must be skipped");
  }

  /**
   * A pipeline-annotated child edge whose pipeline entity was hard-deleted (Entity.getEntity throws
   * ENFE), but whose pipeline reference still carries an FQN naming the pipeline service. The
   * resolvePipelineService -> pipelineServiceFromFqn fallback must resolve the service, so the edge
   * still contributes to the hop count (idempotent resilience, matching the file's own
   * deleted-pipeline policy).
   */
  @Test
  void repairRecoversPipelineServiceFromFqnWhenPipelineDeleted() {
    UUID fromServiceId = UUID.randomUUID();
    UUID toServiceId = UUID.randomUUID();
    UUID pipelineServiceId = UUID.randomUUID();

    TestTopology topo =
        new TestTopology()
            .withServices(fromServiceId, toServiceId, pipelineServiceId)
            .withChildEdges(2)
            .withDeletedPipelineRecoveredViaFqnChildEdge()
            .withExistingHops(fromServiceId, pipelineServiceId, toServiceId, 1);

    topo.runRepair();

    assertEquals(
        3,
        topo.assetEdgesOf(fromServiceId, pipelineServiceId),
        "the deleted-pipeline edge must still contribute via FQN fallback, so the hop counts 3");
    assertEquals(
        3,
        topo.assetEdgesOf(pipelineServiceId, toServiceId),
        "the deleted-pipeline edge must still contribute via FQN fallback, so the second hop counts 3");
  }

  /**
   * A pipeline-annotated child edge whose pipeline AND pipeline service are both gone. The FQN
   * fallback catches the second ENFE and returns null, so the edge is skipped and must not
   * contribute to the hop count.
   */
  @Test
  void repairSkipsEdgeWhenDeletedPipelineServiceAlsoGone() {
    UUID fromServiceId = UUID.randomUUID();
    UUID toServiceId = UUID.randomUUID();
    UUID pipelineServiceId = UUID.randomUUID();

    TestTopology topo =
        new TestTopology()
            .withServices(fromServiceId, toServiceId, pipelineServiceId)
            .withChildEdges(2)
            .withDeletedPipelineAndServiceChildEdge()
            .withExistingHops(fromServiceId, pipelineServiceId, toServiceId, 1);

    topo.runRepair();

    assertEquals(
        2,
        topo.assetEdgesOf(fromServiceId, pipelineServiceId),
        "the doubly-orphaned edge must be skipped, so the hop counts only the 2 valid edges");
    assertEquals(
        2,
        topo.assetEdgesOf(pipelineServiceId, toServiceId),
        "the doubly-orphaned edge must be skipped, so the second hop counts only the 2 valid edges");
  }

  /**
   * A child edge whose from entity type has no "service" field (Entity.entityHasField returns false).
   * serviceOf returns null early, so the edge is skipped and must not contribute to the hop count.
   */
  @Test
  void repairSkipsEdgeWithNonServiceFromEndpointType() {
    UUID fromServiceId = UUID.randomUUID();
    UUID toServiceId = UUID.randomUUID();
    UUID pipelineServiceId = UUID.randomUUID();

    TestTopology topo =
        new TestTopology()
            .withServices(fromServiceId, toServiceId, pipelineServiceId)
            .withChildEdges(2)
            .withNonServiceFromEndpointChildEdge()
            .withExistingHops(fromServiceId, pipelineServiceId, toServiceId, 1);

    topo.runRepair();

    assertEquals(
        2,
        topo.assetEdgesOf(fromServiceId, pipelineServiceId),
        "the non-service-type edge must be skipped, so the hop counts only the 2 valid edges");
    assertEquals(
        2,
        topo.assetEdgesOf(pipelineServiceId, toServiceId),
        "the non-service-type edge must be skipped, so the second hop counts only the 2 valid edges");
  }

  // --- Test infrastructure ---

  private static final class TestTopology {
    private final InMemoryRelationships store = new InMemoryRelationships();
    private final Map<UUID, EntityReference> entityServices = new HashMap<>();
    // Entity ids that were hard-deleted: production Entity.getEntity throws EntityNotFoundException
    // for these (the pre-fix scan had no per-record catch, so one such row aborted the upgrade).
    private final Set<UUID> danglingEndpoints = new HashSet<>();
    // Entity ids whose lookup fails with a non-orphan error (e.g. a transient DB failure).
    private final Set<UUID> transientFailureEndpoints = new HashSet<>();
    // FQN root (pipeline service name) -> service ref, for resolving a deleted pipeline's service
    // from
    // the FQN carried on the edge reference (resolvePipelineService -> pipelineServiceFromFqn).
    private final Map<String, EntityReference> fqnPipelineServices = new HashMap<>();
    // Entity types for which Entity.entityHasField returns false (no "service" field), covering the
    // early-return branch in serviceOf and resolvePipelineService.
    private final Set<String> nonServiceTypes = new HashSet<>();
    private UUID fromServiceId;
    private UUID toServiceId;
    private UUID pipelineServiceId;

    int queries() {
      return store.queries;
    }

    int upserts() {
      return store.upserts;
    }

    TestTopology withServices(UUID from, UUID to, UUID pipeline) {
      this.fromServiceId = from;
      this.toServiceId = to;
      this.pipelineServiceId = pipeline;
      return this;
    }

    TestTopology withChildEdges(int count) {
      for (int i = 0; i < count; i++) {
        UUID fromTable = UUID.randomUUID();
        UUID toTable = UUID.randomUUID();
        UUID pipeline = UUID.randomUUID();
        entityServices.put(fromTable, serviceRef(fromServiceId, Entity.DATABASE_SERVICE));
        entityServices.put(toTable, serviceRef(toServiceId, Entity.DATABASE_SERVICE));
        entityServices.put(pipeline, serviceRef(pipelineServiceId, Entity.PIPELINE_SERVICE));
        store.add(childEdge(fromTable, toTable, pipeline));
      }
      return this;
    }

    TestTopology withPlainChildEdge() {
      UUID fromTable = UUID.randomUUID();
      UUID toTable = UUID.randomUUID();
      entityServices.put(fromTable, serviceRef(fromServiceId, Entity.DATABASE_SERVICE));
      entityServices.put(toTable, serviceRef(toServiceId, Entity.DATABASE_SERVICE));
      store.add(plainChildEdge(fromTable, toTable));
      return this;
    }

    /**
     * A plain (un-annotated) edge from a pipeline (in pipelineServiceId) to a table (in
     * toServiceId) that projects onto the pipelineService -> toService row, the same row as the
     * second hop, so its refcount must include this plain edge.
     */
    TestTopology withPlainEdgeOnSecondHop() {
      UUID pipeline = UUID.randomUUID();
      UUID toTable = UUID.randomUUID();
      entityServices.put(pipeline, serviceRef(pipelineServiceId, Entity.PIPELINE_SERVICE));
      entityServices.put(toTable, serviceRef(toServiceId, Entity.DATABASE_SERVICE));
      store.add(plainEdge(pipeline, Entity.PIPELINE, toTable, Entity.TABLE));
      return this;
    }

    /**
     * A pipeline-annotated child edge whose from endpoint was hard-deleted. Production
     * Entity.getEntity throws EntityNotFoundException for it; before the fix this one row aborted the
     * whole scan (and the upgrade). The edge feeds the same hop as the valid child edges.
     */
    TestTopology withDanglingFromChildEdge() {
      UUID danglingFrom = UUID.randomUUID();
      UUID toTable = UUID.randomUUID();
      UUID pipeline = UUID.randomUUID();
      // danglingFrom is intentionally NOT registered in entityServices, simulating a hard-deleted
      // row: Entity.getEntity throws rather than returning null.
      entityServices.put(toTable, serviceRef(toServiceId, Entity.DATABASE_SERVICE));
      entityServices.put(pipeline, serviceRef(pipelineServiceId, Entity.PIPELINE_SERVICE));
      store.add(childEdge(danglingFrom, toTable, pipeline));
      danglingEndpoints.add(danglingFrom);
      return this;
    }

    /**
     * A pipeline-annotated child edge whose to endpoint was hard-deleted (the toId serviceOf throw
     * path). Mirrors {@link #withDanglingFromChildEdge()} for the second serviceOf call.
     */
    TestTopology withDanglingToChildEdge() {
      UUID fromTable = UUID.randomUUID();
      UUID danglingTo = UUID.randomUUID();
      UUID pipeline = UUID.randomUUID();
      entityServices.put(fromTable, serviceRef(fromServiceId, Entity.DATABASE_SERVICE));
      entityServices.put(pipeline, serviceRef(pipelineServiceId, Entity.PIPELINE_SERVICE));
      store.add(childEdge(fromTable, danglingTo, pipeline));
      danglingEndpoints.add(danglingTo);
      return this;
    }

    /** A pipeline-annotated child edge whose from endpoint lookup fails with a transient error. */
    TestTopology withTransientFailureChildEdge() {
      UUID failingFrom = UUID.randomUUID();
      UUID toTable = UUID.randomUUID();
      UUID pipeline = UUID.randomUUID();
      entityServices.put(toTable, serviceRef(toServiceId, Entity.DATABASE_SERVICE));
      entityServices.put(pipeline, serviceRef(pipelineServiceId, Entity.PIPELINE_SERVICE));
      store.add(childEdge(failingFrom, toTable, pipeline));
      transientFailureEndpoints.add(failingFrom);
      return this;
    }

    /**
     * A child edge with a null json column: JsonUtils.readValue returns null (no exception), and the
     * pre-fix tally dereferenced details.getPipeline() and NPE'd. The poisoned record must be
     * skipped, not crash the scan.
     */
    TestTopology withNullJsonChildEdge() {
      UUID fromTable = UUID.randomUUID();
      UUID toTable = UUID.randomUUID();
      entityServices.put(fromTable, serviceRef(fromServiceId, Entity.DATABASE_SERVICE));
      entityServices.put(toTable, serviceRef(toServiceId, Entity.DATABASE_SERVICE));
      store.add(nullJsonEdge(fromTable, toTable));
      return this;
    }

    /**
     * A pipeline-annotated child edge whose pipeline entity was hard-deleted (Entity.getEntity throws
     * ENFE), but whose pipeline reference still carries an FQN that names the pipeline service. The
     * resolvePipelineService catch falls back to pipelineServiceFromFqn, which resolves the service
     * via Entity.getEntityReferenceByName, so the edge must still contribute to the hop count.
     */
    TestTopology withDeletedPipelineRecoveredViaFqnChildEdge() {
      UUID fromTable = UUID.randomUUID();
      UUID toTable = UUID.randomUUID();
      UUID pipeline = UUID.randomUUID();
      entityServices.put(fromTable, serviceRef(fromServiceId, Entity.DATABASE_SERVICE));
      entityServices.put(toTable, serviceRef(toServiceId, Entity.DATABASE_SERVICE));
      // pipeline is deleted — do NOT register it in entityServices; mark it dangling.
      danglingEndpoints.add(pipeline);
      // FQN root names the pipeline service, so pipelineServiceFromFqn can still resolve it.
      String fqn = pipelineServiceId + ".deletedPipeline";
      fqnPipelineServices.put(
          pipelineServiceId.toString(), serviceRef(pipelineServiceId, Entity.PIPELINE_SERVICE));
      store.add(childEdgeWithPipelineFqn(fromTable, toTable, pipeline, fqn));
      return this;
    }

    /**
     * A pipeline-annotated child edge whose pipeline entity was hard-deleted AND whose pipeline
     * service is also gone (Entity.getEntityReferenceByName throws ENFE). pipelineServiceFromFqn
     * catches and returns null, so the edge is skipped and must not contribute to the hop count.
     */
    TestTopology withDeletedPipelineAndServiceChildEdge() {
      UUID fromTable = UUID.randomUUID();
      UUID toTable = UUID.randomUUID();
      UUID pipeline = UUID.randomUUID();
      entityServices.put(fromTable, serviceRef(fromServiceId, Entity.DATABASE_SERVICE));
      entityServices.put(toTable, serviceRef(toServiceId, Entity.DATABASE_SERVICE));
      danglingEndpoints.add(pipeline);
      // FQN names a service that does NOT exist — not registered in fqnPipelineServices, so
      // getEntityReferenceByName throws ENFE and pipelineServiceFromFqn returns null.
      String fqn = "goneService.deletedPipeline";
      store.add(childEdgeWithPipelineFqn(fromTable, toTable, pipeline, fqn));
      return this;
    }

    /**
     * A child edge whose from entity type has no "service" field (Entity.entityHasField returns
     * false), covering the early-return branch in serviceOf. The edge is skipped and must not
     * contribute to the hop count.
     */
    TestTopology withNonServiceFromEndpointChildEdge() {
      UUID fromEntity = UUID.randomUUID();
      UUID toTable = UUID.randomUUID();
      UUID pipeline = UUID.randomUUID();
      String nonServiceType = "glossaryTerm";
      nonServiceTypes.add(nonServiceType);
      entityServices.put(toTable, serviceRef(toServiceId, Entity.DATABASE_SERVICE));
      entityServices.put(pipeline, serviceRef(pipelineServiceId, Entity.PIPELINE_SERVICE));
      store.add(childEdge(fromEntity, toTable, pipeline, nonServiceType, Entity.TABLE));
      return this;
    }

    /** Makes the next {@code getRecord} for this pair throw, simulating a transient read failure. */
    void failGetRecord(UUID fromId, UUID toId) {
      store.failGetRecord(fromId, toId);
    }

    TestTopology withExistingHops(
        UUID fromService, UUID pipelineService, UUID toService, int assetEdges) {
      store.add(
          serviceHopRow(
              fromService,
              Entity.DATABASE_SERVICE,
              pipelineService,
              Entity.PIPELINE_SERVICE,
              assetEdges));
      store.add(
          serviceHopRow(
              pipelineService,
              Entity.PIPELINE_SERVICE,
              toService,
              Entity.DATABASE_SERVICE,
              assetEdges));
      return this;
    }

    int assetEdgesOf(UUID fromId, UUID toId) {
      CollectionDAO.EntityRelationshipObject row = edgeRow(fromId, toId);
      assertNotNull(row, "expected service edge " + fromId + " -> " + toId + " is missing");
      LineageDetails details = JsonUtils.readValue(row.getJson(), LineageDetails.class);
      return details.getAssetEdges() == null ? 0 : details.getAssetEdges();
    }

    CollectionDAO.EntityRelationshipObject edgeRow(UUID fromId, UUID toId) {
      return store.getRecord(fromId, toId, UPSTREAM);
    }

    void runRepair() {
      try (MockedStatic<Entity> entityStatic = mockStatic(Entity.class)) {
        entityStatic
            .when(() -> Entity.entityHasField(anyString(), eq(Entity.FIELD_SERVICE)))
            .thenAnswer(
                inv -> {
                  String type = inv.getArgument(0);
                  return !nonServiceTypes.contains(type);
                });
        entityStatic
            .when(
                () ->
                    Entity.getEntity(
                        anyString(), any(UUID.class), eq(Entity.FIELD_SERVICE), eq(Include.ALL)))
            .thenAnswer(
                inv -> {
                  String type = inv.getArgument(0);
                  UUID id = inv.getArgument(1);
                  // Production throws for a hard-deleted entity; the pre-fix scan had no catch.
                  if (danglingEndpoints.contains(id)) {
                    throw new EntityNotFoundException(type + " instance for " + id + " not found");
                  }
                  if (transientFailureEndpoints.contains(id)) {
                    throw new RuntimeException("simulated transient read failure");
                  }
                  EntityReference svc = entityServices.get(id);
                  if (svc == null) {
                    return null;
                  }
                  if (Entity.PIPELINE.equals(type)) {
                    Pipeline p = new Pipeline();
                    p.setService(svc);
                    return p;
                  }
                  Table t = new Table();
                  t.setService(svc);
                  return t;
                });
        entityStatic
            .when(
                () ->
                    Entity.getEntityReferenceByName(
                        eq(Entity.PIPELINE_SERVICE), anyString(), eq(Include.ALL)))
            .thenAnswer(
                inv -> {
                  String serviceName = inv.getArgument(1);
                  EntityReference svc = fqnPipelineServices.get(serviceName);
                  if (svc == null) {
                    throw new EntityNotFoundException(
                        "pipelineService instance for " + serviceName + " not found");
                  }
                  return svc;
                });
        ServiceLineagePipelineHopRepairMigration.repairPipelineServiceHopRefcounts(
            store.collectionDAO);
      }
    }

    private CollectionDAO.EntityRelationshipObject childEdge(
        UUID fromTable, UUID toTable, UUID pipeline) {
      return childEdge(fromTable, toTable, pipeline, Entity.TABLE, Entity.TABLE);
    }

    private CollectionDAO.EntityRelationshipObject childEdge(
        UUID fromId, UUID toId, UUID pipeline, String fromEntity, String toEntity) {
      LineageDetails details =
          new LineageDetails()
              .withSource(LineageDetails.Source.PIPELINE_LINEAGE)
              .withPipeline(new EntityReference().withId(pipeline).withType(Entity.PIPELINE));
      return CollectionDAO.EntityRelationshipObject.builder()
          .fromId(fromId.toString())
          .toId(toId.toString())
          .fromEntity(fromEntity)
          .toEntity(toEntity)
          .relation(UPSTREAM)
          .relationType("")
          .json(JsonUtils.pojoToJson(details))
          .build();
    }

    private CollectionDAO.EntityRelationshipObject childEdgeWithPipelineFqn(
        UUID fromTable, UUID toTable, UUID pipeline, String pipelineFqn) {
      LineageDetails details =
          new LineageDetails()
              .withSource(LineageDetails.Source.PIPELINE_LINEAGE)
              .withPipeline(
                  new EntityReference()
                      .withId(pipeline)
                      .withType(Entity.PIPELINE)
                      .withFullyQualifiedName(pipelineFqn));
      return CollectionDAO.EntityRelationshipObject.builder()
          .fromId(fromTable.toString())
          .toId(toTable.toString())
          .fromEntity(Entity.TABLE)
          .toEntity(Entity.TABLE)
          .relation(UPSTREAM)
          .relationType("")
          .json(JsonUtils.pojoToJson(details))
          .build();
    }

    private CollectionDAO.EntityRelationshipObject plainChildEdge(UUID fromTable, UUID toTable) {
      return plainEdge(fromTable, Entity.TABLE, toTable, Entity.TABLE);
    }

    private CollectionDAO.EntityRelationshipObject plainEdge(
        UUID fromId, String fromEntity, UUID toId, String toEntity) {
      LineageDetails details = new LineageDetails().withSource(LineageDetails.Source.MANUAL);
      return CollectionDAO.EntityRelationshipObject.builder()
          .fromId(fromId.toString())
          .toId(toId.toString())
          .fromEntity(fromEntity)
          .toEntity(toEntity)
          .relation(UPSTREAM)
          .relationType("")
          .json(JsonUtils.pojoToJson(details))
          .build();
    }

    private CollectionDAO.EntityRelationshipObject nullJsonEdge(UUID fromTable, UUID toTable) {
      return CollectionDAO.EntityRelationshipObject.builder()
          .fromId(fromTable.toString())
          .toId(toTable.toString())
          .fromEntity(Entity.TABLE)
          .toEntity(Entity.TABLE)
          .relation(UPSTREAM)
          .relationType("")
          .json(null)
          .build();
    }

    private CollectionDAO.EntityRelationshipObject serviceHopRow(
        UUID fromId, String fromType, UUID toId, String toType, int assetEdges) {
      LineageDetails details =
          new LineageDetails()
              .withSource(LineageDetails.Source.CHILD_ASSETS)
              .withPipeline(null)
              .withAssetEdges(assetEdges);
      return CollectionDAO.EntityRelationshipObject.builder()
          .fromId(fromId.toString())
          .toId(toId.toString())
          .fromEntity(fromType)
          .toEntity(toType)
          .relation(UPSTREAM)
          .relationType("")
          .json(JsonUtils.pojoToJson(details))
          .build();
    }

    private static EntityReference serviceRef(UUID id, String type) {
      return new EntityReference().withId(id).withType(type);
    }
  }

  /** An in-memory entity_relationship table that honors the keyset seek and upsert semantics. */
  private static final class InMemoryRelationships {
    private final NavigableMap<RelKey, CollectionDAO.EntityRelationshipObject> rows =
        new TreeMap<>();
    private final CollectionDAO.EntityRelationshipDAO dao;
    private final CollectionDAO collectionDAO;
    private int queries;
    private int upserts;

    InMemoryRelationships() {
      dao = mock(CollectionDAO.EntityRelationshipDAO.class);
      when(dao.getAllRelationshipsAfter(anyString(), anyString(), anyInt(), anyString(), anyInt()))
          .thenAnswer(
              invocation ->
                  page(
                      new RelKey(
                          invocation.getArgument(0),
                          invocation.getArgument(1),
                          invocation.getArgument(2),
                          invocation.getArgument(3)),
                      invocation.getArgument(4)));
      when(dao.getRecord(any(UUID.class), any(UUID.class), anyInt()))
          .thenAnswer(
              invocation -> {
                RelKey key =
                    new RelKey(
                        invocation.getArgument(0).toString(),
                        invocation.getArgument(1).toString(),
                        invocation.getArgument(2),
                        "");
                return rows.get(key);
              });
      doAnswer(invocation -> upsert(invocation.getArguments()))
          .when(dao)
          .insert(
              any(UUID.class), any(UUID.class), anyString(), anyString(), anyInt(), anyString());
      collectionDAO = mock(CollectionDAO.class);
      when(collectionDAO.relationshipDAO()).thenReturn(dao);
    }

    void add(CollectionDAO.EntityRelationshipObject row) {
      rows.put(RelKey.of(row), row);
    }

    /** Makes {@code getRecord} throw for this pair, simulating a transient read failure. */
    void failGetRecord(UUID fromId, UUID toId) {
      when(dao.getRecord(eq(fromId), eq(toId), eq(UPSTREAM)))
          .thenThrow(new RuntimeException("simulated read failure"));
    }

    CollectionDAO.EntityRelationshipObject getRecord(UUID fromId, UUID toId, int relation) {
      return rows.get(new RelKey(fromId.toString(), toId.toString(), relation, ""));
    }

    private List<CollectionDAO.EntityRelationshipObject> page(RelKey after, int limit) {
      queries++;
      return rows.tailMap(after, false).values().stream().limit(limit).toList();
    }

    private Object upsert(Object[] args) {
      upserts++;
      UUID fromId = (UUID) args[0];
      UUID toId = (UUID) args[1];
      RelKey key = new RelKey(fromId.toString(), toId.toString(), (int) args[4], "");
      rows.put(
          key,
          CollectionDAO.EntityRelationshipObject.builder()
              .fromId(fromId.toString())
              .toId(toId.toString())
              .fromEntity((String) args[2])
              .toEntity((String) args[3])
              .relation((int) args[4])
              .relationType("")
              .json((String) args[5])
              .build());
      return null;
    }
  }

  private record RelKey(String fromId, String toId, int relation, String relationType)
      implements Comparable<RelKey> {
    private static RelKey of(CollectionDAO.EntityRelationshipObject row) {
      String relationType = row.getRelationType() == null ? "" : row.getRelationType();
      return new RelKey(row.getFromId(), row.getToId(), row.getRelation(), relationType);
    }

    @Override
    public int compareTo(RelKey other) {
      return Comparator.comparing(RelKey::fromId)
          .thenComparing(RelKey::toId)
          .thenComparingInt(RelKey::relation)
          .thenComparing(RelKey::relationType)
          .compare(this, other);
    }
  }
}
