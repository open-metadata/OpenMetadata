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

package org.openmetadata.service.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.service.Entity;
import org.openmetadata.service.search.scripts.SoftDeleteScript;

class SearchVersionGuardTest {
  private static final Table ENTITY =
      new Table().withId(UUID.randomUUID()).withName("orders").withVersion(0.3).withUpdatedAt(30L);

  @Test
  void aPartialUpdateIsStampedWithTheEntityState() {
    final SearchDocumentUpdate partial =
        new SearchDocumentUpdate(
            "ctx._source.description = params.description", Map.of("description", "d"));

    final SearchDocumentUpdate guarded = SearchVersionGuard.apply(partial, ENTITY, 40L);

    assertEquals(
        Map.of("description", "d", "version", 0.3, "updatedAt", 30L, "sourceReadAt", 40L),
        guarded.parameters());
    assertTrue(guarded.script().contains(partial.script()));
  }

  @Test
  void aFollowIsAppliedWhateverItsReadTime() {
    final EntityReference follower = new EntityReference().withId(UUID.randomUUID());
    final FieldChange followed =
        new FieldChange().withName(Entity.FIELD_FOLLOWERS).withNewValue(List.of(follower));
    final SearchDocumentUpdate follow =
        SearchPartialUpdate.prepare(
            ENTITY, new ChangeDescription().withFieldsAdded(List.of(followed)));

    assertEquals(follow, SearchVersionGuard.apply(follow, ENTITY, 40L));
    assertEquals(
        Map.of("followersToAdd", List.of(follower.getId().toString())), follow.parameters());
  }

  @Test
  void aFollowTogetherWithAnotherChangeIsOrderedByItsReadTime() {
    final EntityReference follower = new EntityReference().withId(UUID.randomUUID());
    final ChangeDescription changes =
        new ChangeDescription()
            .withFieldsAdded(
                List.of(
                    new FieldChange()
                        .withName(Entity.FIELD_FOLLOWERS)
                        .withNewValue(List.of(follower)),
                    new FieldChange().withName(Entity.FIELD_DESCRIPTION).withNewValue("d")));

    final SearchDocumentUpdate guarded =
        SearchVersionGuard.apply(SearchPartialUpdate.prepare(ENTITY, changes), ENTITY, 40L);

    assertEquals(40L, guarded.parameters().get(SearchVersionGuard.SOURCE_READ_AT));
  }

  @Test
  void aFullDocumentKeepsItsOwnStateAndUpsertMode() {
    final Map<String, Object> document = Map.of("name", "t", "version", 0.2, "updatedAt", 20L);
    final SearchDocumentUpdate full =
        new SearchDocumentUpdate(SearchClient.DEFAULT_UPDATE_SCRIPT, document, true);

    final SearchDocumentUpdate guarded = SearchVersionGuard.apply(full, ENTITY, 40L);

    assertEquals(
        Map.of("name", "t", "version", 0.2, "updatedAt", 20L, "sourceReadAt", 40L),
        guarded.parameters());
    assertTrue(guarded.scriptedUpsert());
  }

  @Test
  void onlyTheEntityOwnSoftDeleteIsOrdered() {
    final SoftDeleteScript own = SoftDeleteScript.forEntity(true, ENTITY, 40L);
    final SoftDeleteScript descendants = new SoftDeleteScript(true);

    assertEquals(Map.of("version", 0.3, "updatedAt", 30L, "sourceReadAt", 40L), own.params());
    assertTrue(own.painless().contains(descendants.painless()));
    assertEquals(Map.of(), descendants.params());
  }

  @Test
  void aQueuedSoftDeleteIsOrderedByWhenItWasQueued() {
    final AtomicReference<SoftDeleteScript> queued = new AtomicReference<>();

    SearchVersionGuard.readAt(40L, () -> queued.set(SoftDeleteScript.forEntity(true, ENTITY)))
        .run();

    assertEquals(40L, queued.get().params().get(SearchVersionGuard.SOURCE_READ_AT));
  }
}
