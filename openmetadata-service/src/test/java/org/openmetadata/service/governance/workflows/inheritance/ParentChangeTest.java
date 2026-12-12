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

package org.openmetadata.service.governance.workflows.inheritance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;

class ParentChangeTest {
  private static final EntityReference ALICE = user("alice");
  private static final EntityReference BOB = user("bob");

  @Test
  void anOwnerOrReviewerChangeIsReadWithItsEntityAndVersion() {
    ChangeEvent owners =
        ownersEvent(
                List.of(BOB),
                new ChangeDescription()
                    .withFieldsAdded(List.of(ownersField(null, List.of(BOB))))
                    .withFieldsDeleted(List.of(ownersField(List.of(ALICE), null))))
            .withCurrentVersion(0.3);
    ChangeEvent reviewers =
        ownersEvent(
            List.of(ALICE),
            new ChangeDescription()
                .withFieldsUpdated(List.of(new FieldChange().withName(Entity.FIELD_REVIEWERS))));

    ParentChange change = ParentChange.of(owners, ParentChange.Author.PERSON).orElseThrow();

    assertEquals("service.db", change.entityFqn());
    assertEquals(Entity.DATABASE, change.entityType());
    assertEquals(0.3, change.version());
    assertTrue(ParentChange.of(reviewers, ParentChange.Author.PERSON).isPresent());
  }

  @Test
  void aMoveToAnotherParentChangesWhereChildrenInheritFrom() {
    ChangeEvent moved =
        ownersEvent(
            List.of(),
            new ChangeDescription()
                .withFieldsUpdated(List.of(new FieldChange().withName(Entity.FIELD_PARENT))));

    assertTrue(ParentChange.of(moved, ParentChange.Author.PERSON).isPresent());
  }

  @Test
  void aDomainChangeIsSeenBelowButMovesNoAssignees() {
    ChangeEvent domains =
        ownersEvent(
            List.of(),
            new ChangeDescription()
                .withFieldsAdded(List.of(new FieldChange().withName(Entity.FIELD_DOMAINS))));

    ParentChange change = ParentChange.of(domains, ParentChange.Author.PERSON).orElseThrow();

    assertFalse(change.changesAssigneeSources());
    assertEquals(Set.of(Entity.FIELD_DOMAINS), change.inheritedFields());
  }

  @Test
  void aMoveChangesEveryFieldTheChildrenInherit() {
    ChangeEvent moved =
        ownersEvent(
                List.of(),
                new ChangeDescription()
                    .withFieldsUpdated(List.of(new FieldChange().withName(Entity.FIELD_PARENT))))
            .withEntityType(Entity.GLOSSARY_TERM);

    ParentChange change = ParentChange.of(moved, ParentChange.Author.PERSON).orElseThrow();

    assertTrue(change.changesAssigneeSources());
    assertEquals(InheritedFields.inheritableFrom(Entity.GLOSSARY_TERM), change.inheritedFields());
  }

  @Test
  void otherFieldsCreatesAndTasksChangeNothing() {
    ChangeDescription description =
        new ChangeDescription()
            .withFieldsUpdated(List.of(new FieldChange().withName("description")));
    ChangeDescription owners =
        new ChangeDescription().withFieldsAdded(List.of(ownersField(null, List.of(BOB))));

    assertTrue(
        ParentChange.of(ownersEvent(List.of(), description), ParentChange.Author.PERSON).isEmpty());
    assertTrue(
        ParentChange.of(
                ownersEvent(List.of(), owners).withEventType(EventType.ENTITY_CREATED),
                ParentChange.Author.PERSON)
            .isEmpty());
    assertTrue(
        ParentChange.of(
                ownersEvent(List.of(), owners).withEntityType(Entity.TASK),
                ParentChange.Author.PERSON)
            .isEmpty());
  }

  private static ChangeEvent ownersEvent(
      List<EntityReference> ownersAfter, ChangeDescription change) {
    return new ChangeEvent()
        .withEntityType(Entity.DATABASE)
        .withEventType(EventType.ENTITY_UPDATED)
        .withEntityFullyQualifiedName("service.db")
        .withEntity(JsonUtils.pojoToJson(Map.of("owners", ownersAfter)))
        .withChangeDescription(change);
  }

  private static FieldChange ownersField(
      List<EntityReference> before, List<EntityReference> after) {
    return new FieldChange()
        .withName(Entity.FIELD_OWNERS)
        .withOldValue(before == null ? null : JsonUtils.pojoToJson(before))
        .withNewValue(after == null ? null : JsonUtils.pojoToJson(after));
  }

  private static EntityReference user(String name) {
    return new EntityReference().withId(UUID.randomUUID()).withType(Entity.USER).withName(name);
  }
}
