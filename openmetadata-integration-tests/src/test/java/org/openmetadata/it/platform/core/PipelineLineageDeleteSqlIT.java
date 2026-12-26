package org.openmetadata.it.platform.core;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.jdbi.v3.core.Handle;
import org.junit.jupiter.api.Test;
import org.openmetadata.it.util.ScratchDatabase;
import org.openmetadata.it.util.ScratchTables;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.LineageDetails;
import org.openmetadata.schema.type.LineageDetails.Source;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.locator.ConnectionType;

/**
 * Store test of {@code deleteLineageBySourcePipeline}, on its own copy of the relationship table.
 * MySQL chooses the plan that locked unrelated rows only when the table holds almost no lineage,
 * which the shared server's table, filled by every other test, cannot promise.
 */
class PipelineLineageDeleteSqlIT {
  private static final int UPSTREAM = Relationship.UPSTREAM.ordinal();
  private static final int CONTAINS = Relationship.CONTAINS.ordinal();
  private static final UUID PIPELINE = UUID.fromString("11111111-1111-4111-8111-111111111111");
  private static final UUID OTHER_PIPELINE =
      UUID.fromString("22222222-2222-4222-8222-222222222222");

  /**
   * A lineage write adds a table edge and then its service edge in one transaction. A delete that
   * waits for the first blocks the second, and MySQL ends one of the two with a deadlock. The delete
   * is retried, so a request would not show it; a delete that never waits cannot be part of one.
   */
  @Test
  void deletingAPipelinesLineageNeverWaitsForAnUnrelatedLineageWrite() {
    ScratchDatabase.withJdbi(
        jdbi -> {
          jdbi.useHandle(handle -> ScratchTables.create(handle, "entity_relationship"));
          try (Handle writer = jdbi.open();
              Handle deleter = jdbi.open()) {
            deleter.execute(failAfterWaitingOneSecondForALock());
            writer.begin();
            insertEdge(writer, Entity.TABLE, UUID.randomUUID(), UPSTREAM, "table edge", null);

            assertDoesNotThrow(
                () -> deletePipelineLineage(deleter),
                "the delete waited for a lineage row of unrelated tables");

            insertEdge(
                writer, Entity.DATABASE_SERVICE, UUID.randomUUID(), UPSTREAM, "service edge", null);
            writer.commit();
            assertEquals(Set.of("table edge", "service edge"), edgesLeft(deleter));
          }
        });
  }

  @Test
  void deletesTheEdgesThePipelineReportedAndThoseThatEndAtItAndNoOthers() {
    ScratchDatabase.withDatabase(
        handle -> {
          ScratchTables.create(handle, "entity_relationship");
          final UUID table = UUID.randomUUID();
          insertEdge(handle, Entity.TABLE, table, UPSTREAM, "reported", PIPELINE);
          insertEdge(handle, Entity.PIPELINE, PIPELINE, UPSTREAM, "ends at it", null);
          insertEdge(handle, Entity.PIPELINE, PIPELINE, UPSTREAM, "both", PIPELINE);
          insertEdge(handle, Entity.TABLE, table, UPSTREAM, "other pipeline", OTHER_PIPELINE);
          insertEdge(handle, Entity.TABLE, table, UPSTREAM, "no pipeline", null);
          insertEdge(handle, Entity.TABLE, table, CONTAINS, "reported, not lineage", PIPELINE);
          insertEdge(handle, Entity.PIPELINE, PIPELINE, CONTAINS, "ends at it, not lineage", null);
          insertEdge(
              handle, Entity.TABLE, table, UPSTREAM, "reported by hand", PIPELINE, Source.MANUAL);
          insertEdge(
              handle,
              Entity.PIPELINE,
              PIPELINE,
              UPSTREAM,
              "ends at it by hand",
              null,
              Source.MANUAL);

          deletePipelineLineage(handle);

          assertEquals(
              Set.of(
                  "other pipeline",
                  "no pipeline",
                  "reported, not lineage",
                  "ends at it, not lineage",
                  "reported by hand",
                  "ends at it by hand"),
              edgesLeft(handle));
        });
  }

  private static void deletePipelineLineage(final Handle handle) {
    handle
        .attach(CollectionDAO.EntityRelationshipDAO.class)
        .deleteLineageBySourcePipeline(PIPELINE, Source.PIPELINE_LINEAGE.value(), UPSTREAM);
  }

  private static void insertEdge(
      final Handle handle,
      final String type,
      final UUID toId,
      final int relation,
      final String name,
      final UUID pipelineId) {
    insertEdge(handle, type, toId, relation, name, pipelineId, Source.PIPELINE_LINEAGE);
  }

  private static void insertEdge(
      final Handle handle,
      final String type,
      final UUID toId,
      final int relation,
      final String name,
      final UUID pipelineId,
      final Source source) {
    final EntityReference pipeline =
        pipelineId == null
            ? null
            : new EntityReference().withId(pipelineId).withType(Entity.PIPELINE);
    final LineageDetails details =
        new LineageDetails().withDescription(name).withSource(source).withPipeline(pipeline);
    handle
        .attach(CollectionDAO.EntityRelationshipDAO.class)
        .insert(UUID.randomUUID(), toId, type, type, relation, JsonUtils.pojoToJson(details));
  }

  private static Set<String> edgesLeft(final Handle handle) {
    return handle
        .createQuery("SELECT json FROM entity_relationship")
        .mapTo(String.class)
        .map(json -> JsonUtils.readValue(json, LineageDetails.class).getDescription())
        .collect(Collectors.toSet());
  }

  private static String failAfterWaitingOneSecondForALock() {
    return ScratchDatabase.dialect() == ConnectionType.MYSQL
        ? "SET SESSION innodb_lock_wait_timeout = 1"
        : "SET lock_timeout = '1s'";
  }
}
