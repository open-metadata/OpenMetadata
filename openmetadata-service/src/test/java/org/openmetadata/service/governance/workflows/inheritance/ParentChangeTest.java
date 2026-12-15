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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.GlossaryTermRepository;

class ParentChangeTest {
  private static final EntityReference ALICE = user("alice");
  private static final EntityReference BOB = user("bob");
  private static final UUID TERM_ID = UUID.randomUUID();
  private static final EntityReference GLOSSARY =
      new EntityReference().withId(UUID.randomUUID()).withType(Entity.GLOSSARY).withName("g");
  private static final EntityReference NEW_PARENT =
      new EntityReference()
          .withId(UUID.randomUUID())
          .withType(Entity.GLOSSARY_TERM)
          .withName("new")
          .withFullyQualifiedName("g.new");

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
  void aMoveBetweenParentsPassingDownTheSameValuesReachesNobody() {
    try (MockedStatic<Entity> ignored = termMovedBetween(List.of(ALICE), List.of(ALICE))) {
      assertTrue(ParentChange.of(termMove(), ParentChange.Author.PERSON).isEmpty());
    }
  }

  @Test
  void aMoveStandsForTheInheritedFieldsWhoseValueItChanges() {
    try (MockedStatic<Entity> ignored = termMovedBetween(List.of(ALICE), List.of(ALICE, BOB))) {
      ParentChange change = ParentChange.of(termMove(), ParentChange.Author.PERSON).orElseThrow();

      assertTrue(change.changesAssigneeSources());
      assertEquals(Set.of(Entity.FIELD_REVIEWERS), change.inheritedFields());
    }
  }

  @Test
  void aMoveThatCannotBeJudgedChangesEveryFieldTheChildrenInherit() {
    try (MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      entity
          .when(() -> Entity.getEntity(Entity.GLOSSARY_TERM, TERM_ID, "", Include.ALL))
          .thenThrow(EntityNotFoundException.byId(TERM_ID.toString()));

      ParentChange change = ParentChange.of(termMove(), ParentChange.Author.PERSON).orElseThrow();

      assertTrue(change.changesAssigneeSources());
      assertEquals(InheritedFields.inheritableFrom(Entity.GLOSSARY_TERM), change.inheritedFields());
    }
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

  // A term moved from the glossary's root under a term: the glossary passed down the reviewers
  // it left, the new parent those it joined.
  private static MockedStatic<Entity> termMovedBetween(
      List<EntityReference> left, List<EntityReference> joined) {
    GlossaryTerm moved =
        new GlossaryTerm()
            .withId(TERM_ID)
            .withName("term")
            .withGlossary(GLOSSARY)
            .withParent(NEW_PARENT);
    GlossaryTermRepository repository = mock(GlossaryTermRepository.class);
    when(repository.getParentEntity(any(), anyString()))
        .thenAnswer(
            call ->
                call.<GlossaryTerm>getArgument(0).getParent() == null
                    ? new Glossary().withId(GLOSSARY.getId()).withName("g").withReviewers(left)
                    : new GlossaryTerm()
                        .withId(NEW_PARENT.getId())
                        .withName("new")
                        .withReviewers(joined));
    MockedStatic<Entity> entity = mockStatic(Entity.class);
    entity
        .when(() -> Entity.getEntity(Entity.GLOSSARY_TERM, TERM_ID, "", Include.ALL))
        .thenReturn(moved);
    entity.when(() -> Entity.getEntityRepository(Entity.GLOSSARY_TERM)).thenReturn(repository);
    return entity;
  }

  private static ChangeEvent termMove() {
    return new ChangeEvent()
        .withEntityType(Entity.GLOSSARY_TERM)
        .withEntityId(TERM_ID)
        .withEventType(EventType.ENTITY_UPDATED)
        .withEntityFullyQualifiedName("g.new.term")
        .withChangeDescription(
            new ChangeDescription()
                .withFieldsAdded(
                    List.of(
                        new FieldChange()
                            .withName(Entity.FIELD_PARENT)
                            .withNewValue(JsonUtils.pojoToJson(NEW_PARENT)))));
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
