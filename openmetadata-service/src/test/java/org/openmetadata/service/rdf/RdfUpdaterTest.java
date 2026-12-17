/*
 *  Copyright 2025 Collate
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
package org.openmetadata.service.rdf;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.rdf.RdfReasoningFreshness;
import org.openmetadata.schema.api.rdf.RdfReasoningInput;
import org.openmetadata.schema.api.rdf.RdfSourceRevision;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityRelationship;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.CoreRelationshipDAOs.EntityRelationshipObject;
import org.openmetadata.service.rdf.reasoning.ReasoningFreshness;
import org.openmetadata.service.util.PostCommitActionQueue;

@Isolated
class RdfUpdaterTest {
  private final List<RdfLiveWrite> submitted = new ArrayList<>();
  private AutoCloseable capturedQueue;

  @BeforeEach
  void setUp() {
    capturedQueue = RdfUpdater.captureWrites(submitted::addAll);
  }

  @AfterEach
  void tearDown() throws Exception {
    PostCommitActionQueue.clear();
    capturedQueue.close();
  }

  @Test
  void capturesOnlyEntityIdentityForDurableReplay() {
    final Table table = new Table().withId(UUID.randomUUID()).withName("original");
    PostCommitActionQueue.begin();
    RdfUpdater.updateEntity(table);
    table.setName("changed");
    assertTrue(submitted.isEmpty());

    PostCommitActionQueue.run(PostCommitActionQueue.drain());

    final RdfLiveWrite.EntityUpdate update =
        assertInstanceOf(RdfLiveWrite.EntityUpdate.class, submitted.getFirst());
    assertEquals(table.getId(), update.entityId());
    final String payload = JsonUtils.pojoToJson(update);
    assertFalse(payload.contains("original"));
    assertFalse(payload.contains("changed"));
  }

  @Test
  void discardedTransactionDoesNotEnqueueLiveWrites() {
    PostCommitActionQueue.begin();
    RdfUpdater.addGlossaryTermRelation(UUID.randomUUID(), UUID.randomUUID(), "relatedTo");
    PostCommitActionQueue.clear();
    assertTrue(submitted.isEmpty());
  }

  @Test
  void postCommitWritesRetainEntityAndRelationshipOrder() {
    final UUID id = UUID.randomUUID();
    PostCommitActionQueue.begin();
    RdfUpdater.updateEntity(new Table().withId(id).withName("table"));
    RdfUpdater.addGlossaryTermRelation(id, UUID.randomUUID(), "relatedTo");
    RdfUpdater.deleteEntity(new EntityReference().withType(Entity.TABLE).withId(id));

    PostCommitActionQueue.run(PostCommitActionQueue.drain());

    assertEquals(
        List.of(
            RdfLiveWrite.EntityUpdate.class,
            RdfLiveWrite.GlossaryRelationChange.class,
            RdfLiveWrite.EntityDelete.class),
        submitted.stream().map(Object::getClass).toList());
  }

  @ParameterizedTest
  @CsvSource({
    "glossaryTerm,glossaryTerm,RELATED_TO,false",
    "glossaryTerm,glossaryTerm,CONTAINS,true",
    "table,glossaryTerm,RELATED_TO,true",
    "dashboard,aiChart,CONTAINS,false",
    "aiChart,dashboard,CONTAINS,false"
  })
  void genericRelationshipHooksPreserveTypedOwnershipAndExcludedEntities(
      final String from, final String to, final Relationship type, final boolean expected) {
    final EntityRelationship relationship =
        new EntityRelationship()
            .withFromId(UUID.randomUUID())
            .withToId(UUID.randomUUID())
            .withFromEntity(from)
            .withToEntity(to)
            .withRelationshipType(type);
    RdfUpdater.addRelationship(relationship);
    RdfUpdater.removeRelationship(relationship);
    assertEquals(expected ? 2 : 0, submitted.size());
    if (expected) {
      assertFalse(((RdfLiveWrite.RelationshipChange) submitted.getFirst()).remove());
      assertTrue(((RdfLiveWrite.RelationshipChange) submitted.getLast()).remove());
    }
  }

  @Test
  void cascadeProjectsEveryProjectableEntityInOneDeferredEnqueue() {
    final Table first = new Table().withId(UUID.randomUUID()).withName("first");
    final Table second = new Table().withId(UUID.randomUUID()).withName("second");
    PostCommitActionQueue.begin();
    RdfUpdater.updateEntities(List.of(first, second));

    final List<Runnable> deferred = PostCommitActionQueue.drain();
    assertEquals(1, deferred.size());
    assertTrue(submitted.isEmpty());
    PostCommitActionQueue.run(deferred);

    assertEquals(
        List.of(first.getId(), second.getId()),
        submitted.stream().map(write -> ((RdfLiveWrite.EntityUpdate) write).entityId()).toList());
  }

  @Test
  void assetsWhoseBindingsChangedAreReprojectedFromTheDatabaseAfterTheCommit() {
    final UUID table = UUID.randomUUID();
    final UUID topic = UUID.randomUUID();
    PostCommitActionQueue.begin();
    RdfUpdater.refreshEntities(
        List.of(
            new EntityReference().withType(Entity.TABLE).withId(table),
            new EntityReference().withType(Entity.ONTOLOGY_CONCEPT).withId(UUID.randomUUID()),
            new EntityReference().withType(Entity.TOPIC).withId(topic)));
    assertTrue(submitted.isEmpty());

    PostCommitActionQueue.run(PostCommitActionQueue.drain());

    assertEquals(
        List.of(
            new RdfLiveWrite.EntityUpdate(Entity.TABLE, table),
            new RdfLiveWrite.EntityUpdate(Entity.TOPIC, topic)),
        submitted);
  }

  @Test
  void aSoftDeletedEntityLeavesTheGraph() {
    final Table table = new Table().withId(UUID.randomUUID()).withName("t").withDeleted(true);
    RdfUpdater.updateEntity(table);
    RdfUpdater.updateEntities(List.of(table));
    assertEquals(
        List.of(
            new RdfLiveWrite.EntityDelete(Entity.getEntityTypeFromObject(table), table.getId()),
            new RdfLiveWrite.EntityDelete(Entity.getEntityTypeFromObject(table), table.getId())),
        submitted);
  }

  @Test
  void aCascadeRestoreIsPlannedOnceAfterItCommits() throws ReflectiveOperationException {
    final List<List<UUID>> planned = new ArrayList<>();
    final Field plannerField = RdfUpdater.class.getDeclaredField("restorePlanner");
    plannerField.setAccessible(true);
    final Object originalPlanner = plannerField.get(null);
    plannerField.set(null, recordingPlanner(planned));
    EntityInterface.CANONICAL_ENTITY_NAME_MAP.put("table", Entity.TABLE);
    final Table schemaChild = new Table().withId(UUID.randomUUID()).withName("child");
    final Table root = new Table().withId(UUID.randomUUID()).withName("root");
    try {
      PostCommitActionQueue.begin();
      RdfUpdater.restoring(
          () -> {
            RdfUpdater.recordRestored(List.of(schemaChild));
            RdfUpdater.restoring(
                () -> {
                  RdfUpdater.recordRestored(List.of(root));
                  return null;
                });
            return null;
          });
      assertTrue(planned.isEmpty());

      PostCommitActionQueue.run(PostCommitActionQueue.drain());

      assertEquals(List.of(List.of(schemaChild.getId(), root.getId())), planned);
    } finally {
      plannerField.set(null, originalPlanner);
    }
  }

  @Test
  void aRestoreWhosePlanFailsStillReturnsAndMarksTheProjectionDegraded()
      throws ReflectiveOperationException {
    final Field plannerField = RdfUpdater.class.getDeclaredField("restorePlanner");
    plannerField.setAccessible(true);
    final Object originalPlanner = plannerField.get(null);
    plannerField.set(
        null,
        new RdfRestorePlanner(
            recordingSources(new ArrayList<>()),
            (type, ids) -> {
              throw new IllegalStateException("liveness unavailable");
            }));
    EntityInterface.CANONICAL_ENTITY_NAME_MAP.put("table", Entity.TABLE);
    final Table table = new Table().withId(UUID.randomUUID()).withName("restored");
    RdfProjectionHealth.markReady();
    try {
      final String response =
          RdfUpdater.restoring(
              () -> {
                RdfUpdater.recordRestored(List.of(table));
                return "restored";
              });

      assertEquals("restored", response);
      assertTrue(RdfProjectionHealth.isDegraded());
    } finally {
      plannerField.set(null, originalPlanner);
      RdfProjectionHealth.markReady();
    }
  }

  private static RdfRestorePlanner recordingPlanner(final List<List<UUID>> planned) {
    return new RdfRestorePlanner(recordingSources(planned), (type, ids) -> Set.copyOf(ids));
  }

  private static RdfRestorePlanner.Sources recordingSources(final List<List<UUID>> planned) {
    return new RdfRestorePlanner.Sources() {
      @Override
      public List<EntityRelationshipObject> relationshipsOf(
          final String entityType, final List<UUID> entityIds) {
        planned.add(entityIds);
        return List.of();
      }

      @Override
      public Set<RdfEntityLiveness.Endpoint> labelledEntities(
          final String labelType, final List<UUID> labelIds) {
        return Set.of();
      }

      @Override
      public List<RdfRestorePlanner.GlossaryRelation> glossaryRelations(
          final Collection<UUID> termIds) {
        return List.of();
      }
    };
  }

  /** A null type is any type: the bulk delete reads its rows unless the known end rules it out. */
  @ParameterizedTest
  @CsvSource(
      nullValues = "null",
      value = {
        "team,user,HAS,true",
        "null,user,HAS,true",
        "team,null,HAS,true",
        "glossaryTerm,glossaryTerm,RELATED_TO,false",
        "glossaryTerm,null,RELATED_TO,true",
        "null,aiChart,CONTAINS,false",
        "ontology,null,HAS,false"
      })
  void aBulkDeleteReadsTheRowsItClearsOnlyForShapesTheGraphMirrors(
      final String from, final String to, final Relationship type, final boolean expected)
      throws Exception {
    assertEquals(expected, RdfUpdater.mirrorsRelationship(from, to, type));
    try (final var ignored = RdfUpdater.captureWrites(null)) {
      assertFalse(RdfUpdater.mirrorsRelationship(from, to, type));
    }
  }

  /** A cleared row is queued as a refresh, which the writer checks against the database. */
  @Test
  void aClearedRowIsQueuedAsARefreshNotARemoval() {
    final EntityRelationship cleared =
        new EntityRelationship()
            .withFromId(UUID.randomUUID())
            .withToId(UUID.randomUUID())
            .withFromEntity("team")
            .withToEntity("user")
            .withRelationshipType(Relationship.HAS);
    RdfUpdater.refreshRelationships(List.of(cleared));
    assertEquals(1, submitted.size());
    assertFalse(((RdfLiveWrite.RelationshipChange) submitted.getFirst()).remove());
  }

  @Test
  void excludedDeletesAreNotEnqueued() {
    RdfUpdater.deleteEntity(new EntityReference().withType("aiChart").withId(UUID.randomUUID()));
    assertTrue(submitted.isEmpty());
  }

  @Test
  void typedGlossaryRemovalIsCaptured() {
    final UUID fromId = UUID.randomUUID();
    final UUID toId = UUID.randomUUID();
    RdfUpdater.removeGlossaryTermRelation(fromId, toId, "broader");
    assertEquals(
        List.of(new RdfLiveWrite.GlossaryRelationChange(fromId, toId, "broader", true)), submitted);
  }

  @Test
  void anUntrackedWriteThatCannotBeRecordedLeavesReasoningFreshnessUnknown()
      throws ReflectiveOperationException {
    final AtomicLong failures = new AtomicLong();
    final RdfLiveWriteStore store = mock(RdfLiveWriteStore.class);
    when(store.recordUntrackedWrite()).thenThrow(new IllegalStateException("SQL unavailable"));
    doAnswer(
            invocation -> {
              failures.incrementAndGet();
              return null;
            })
        .when(store)
        .markDegraded(anyString());
    when(store.isDegraded()).thenAnswer(invocation -> failures.get() > 0);
    final Field storeField = RdfUpdater.class.getDeclaredField("liveWriteStore");
    storeField.setAccessible(true);
    final Object originalStore = storeField.get(null);
    storeField.set(null, store);
    RdfProjectionHealth.initialize(store);
    try {
      final UUID generation = UUID.randomUUID();
      final RdfReasoningInput input =
          new RdfReasoningInput()
              .withSourceRevision(
                  new RdfSourceRevision()
                      .withDatasetGeneration(generation)
                      .withLiveWriteWatermark(0L));

      RdfUpdater.recordUntrackedWrite();

      assertTrue(RdfProjectionHealth.isDegraded());
      assertEquals(
          RdfReasoningFreshness.UNKNOWN,
          ReasoningFreshness.of(
              input,
              new ReasoningFreshness.Serving(
                  generation, 0, RdfProjectionHealth.isDegraded(), null, null)));
    } finally {
      storeField.set(null, originalStore);
      RdfProjectionHealth.initialize(null);
      RdfProjectionHealth.markReady();
    }
  }

  @Test
  void disabledUpdaterDoesNotCaptureWrites() throws Exception {
    try (final var ignored = RdfUpdater.captureWrites(null)) {
      RdfUpdater.updateEntity(new Table().withId(UUID.randomUUID()).withName("table"));
      RdfUpdater.addGlossaryTermRelation(UUID.randomUUID(), UUID.randomUUID(), "relatedTo");
      assertFalse(RdfUpdater.isEnabled());
      assertTrue(submitted.isEmpty());
    }
  }
}
