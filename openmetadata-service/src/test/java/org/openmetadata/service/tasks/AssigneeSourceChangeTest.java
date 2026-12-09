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

package org.openmetadata.service.tasks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;

class AssigneeSourceChangeTest {
  private static final EntityReference ALICE = user("alice");
  private static final EntityReference BOB = user("bob");

  @Test
  void replacingTheOwnersRecoversTheOnesBeforeTheChange() {
    ChangeEvent event =
        ownersEvent(
            List.of(BOB),
            new ChangeDescription()
                .withFieldsAdded(List.of(ownersField(null, List.of(BOB))))
                .withFieldsDeleted(List.of(ownersField(List.of(ALICE), null))));

    AssigneeSourceChange change =
        AssigneeSourceChange.of(event, AssigneeSourceChange.Author.PERSON).orElseThrow();

    assertTrue(change.ownersChanged());
    assertEquals(Set.of(ALICE.getId()), ids(change.previousOwners()));
  }

  @Test
  void addingAnOwnerKeepsTheOnesAlreadyThere() {
    ChangeEvent event =
        ownersEvent(
            List.of(ALICE, BOB),
            new ChangeDescription().withFieldsAdded(List.of(ownersField(null, List.of(BOB)))));

    assertEquals(
        Set.of(ALICE.getId()),
        ids(
            AssigneeSourceChange.of(event, AssigneeSourceChange.Author.PERSON)
                .orElseThrow()
                .previousOwners()));
  }

  @Test
  void aReviewerChangeIsNoOwnerChange() {
    ChangeEvent event =
        ownersEvent(
            List.of(ALICE),
            new ChangeDescription()
                .withFieldsUpdated(List.of(new FieldChange().withName(Entity.FIELD_REVIEWERS))));

    AssigneeSourceChange change =
        AssigneeSourceChange.of(event, AssigneeSourceChange.Author.PERSON).orElseThrow();

    assertFalse(change.ownersChanged());
    assertEquals("service.db", change.entityFqn());
  }

  @Test
  void otherFieldsCreatesAndTasksChangeNothing() {
    ChangeDescription description =
        new ChangeDescription()
            .withFieldsUpdated(List.of(new FieldChange().withName("description")));
    ChangeDescription owners =
        new ChangeDescription().withFieldsAdded(List.of(ownersField(null, List.of(BOB))));

    assertTrue(
        AssigneeSourceChange.of(
                ownersEvent(List.of(), description), AssigneeSourceChange.Author.PERSON)
            .isEmpty());
    assertTrue(
        AssigneeSourceChange.of(
                ownersEvent(List.of(), owners).withEventType(EventType.ENTITY_CREATED),
                AssigneeSourceChange.Author.PERSON)
            .isEmpty());
    assertTrue(
        AssigneeSourceChange.of(
                ownersEvent(List.of(), owners).withEntityType(Entity.TASK),
                AssigneeSourceChange.Author.PERSON)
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

  private static Set<UUID> ids(List<EntityReference> references) {
    return references.stream().map(EntityReference::getId).collect(Collectors.toSet());
  }
}
