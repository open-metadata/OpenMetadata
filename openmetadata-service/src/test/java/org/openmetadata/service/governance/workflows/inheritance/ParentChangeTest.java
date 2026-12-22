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
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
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
  private static final EntityReference CAROL = user("carol");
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
  void aMoveBetweenParentsPassingDownTheSameValuesRestartsNothingBelow() {
    try (MockedStatic<Entity> ignored =
        termMovedBetween(reviewing(ALICE), reviewing(ALICE), List.of())) {
      ParentChange change = ParentChange.of(termMove(), ParentChange.Author.PERSON).orElseThrow();

      // The open tasks below are still refreshed, which writes only what differs; nothing restarts.
      assertTrue(change.changesAssigneeSources());
      assertEquals(Set.of(), change.inheritedFields());
    }
  }

  @Test
  void aMoveNamesTheInheritedFieldsWhoseValueItChanges() {
    try (MockedStatic<Entity> ignored =
        termMovedBetween(reviewing(ALICE), reviewing(ALICE, BOB), List.of())) {
      ParentChange change = ParentChange.of(termMove(), ParentChange.Author.PERSON).orElseThrow();

      assertTrue(change.changesAssigneeSources());
      assertEquals(Set.of(Entity.FIELD_REVIEWERS), change.inheritedFields());
    }
  }

  @Test
  void aMoveLeavesOutAFieldTheEntitySetsItself() {
    Passed left = new Passed(List.of(ALICE), List.of(ALICE));
    Passed joined = new Passed(List.of(ALICE), List.of(BOB));

    try (MockedStatic<Entity> ignored = termMovedBetween(left, joined, List.of(CAROL))) {
      assertEquals(
          Set.of(),
          ParentChange.of(termMove(), ParentChange.Author.PERSON).orElseThrow().inheritedFields());
    }
    try (MockedStatic<Entity> ignored = termMovedBetween(left, joined, List.of())) {
      assertEquals(
          Set.of(Entity.FIELD_OWNERS),
          ParentChange.of(termMove(), ParentChange.Author.PERSON).orElseThrow().inheritedFields());
    }
  }

  @Test
  void aMoveThatCannotBeJudgedChangesEveryFieldTheChildrenInherit() {
    try (MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      entity
          .when(
              () ->
                  Entity.getEntity(
                      eq(Entity.GLOSSARY_TERM), eq(TERM_ID), anyString(), eq(Include.ALL)))
          .thenThrow(EntityNotFoundException.byId(TERM_ID.toString()));

      ParentChange change = ParentChange.of(termMove(), ParentChange.Author.PERSON).orElseThrow();

      assertTrue(change.changesAssigneeSources());
      assertEquals(InheritedFields.inheritableFrom(Entity.GLOSSARY_TERM), change.inheritedFields());
    }
  }

  @Test
  void aMoveOfATypeNothingInheritsFromReadsNothing() {
    ChangeEvent tagMove =
        termMove().withEntityType(Entity.TAG).withEntityFullyQualifiedName("c.new.tag");

    try (MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      ParentChange change = ParentChange.of(tagMove, ParentChange.Author.PERSON).orElseThrow();

      assertEquals(Set.of(), change.inheritedFields());
      entity.verify(
          () -> Entity.getEntity(anyString(), any(UUID.class), anyString(), any(Include.class)),
          never());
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

  /** What a parent passes down to the term under it. */
  private record Passed(List<EntityReference> reviewers, List<EntityReference> owners) {}

  private static Passed reviewing(EntityReference... reviewers) {
    return new Passed(List.of(reviewers), List.of());
  }

  // A term moved from the glossary's root under a term: the glossary passed down what it left,
  // the new parent what it joined. Its repository stands in for the real inheritance with what
  // these cases need: the term holds the parent's reviewers (none of its own), and the parent's
  // owners only while it has none of its own.
  private static MockedStatic<Entity> termMovedBetween(
      Passed left, Passed joined, List<EntityReference> ownOwners) {
    GlossaryTerm moved =
        new GlossaryTerm()
            .withId(TERM_ID)
            .withName("term")
            .withGlossary(GLOSSARY)
            .withParent(NEW_PARENT)
            .withOwners(ownOwners);
    inherit(moved, joined);
    GlossaryTermRepository repository = mock(GlossaryTermRepository.class);
    doAnswer(
            call -> {
              GlossaryTerm term = call.getArgument(0);
              inherit(term, term.getParent() == null ? left : joined);
              return null;
            })
        .when(repository)
        .setInheritedFieldsInternal(any(), any());
    MockedStatic<Entity> entity = mockStatic(Entity.class);
    entity
        .when(
            () ->
                Entity.getEntity(
                    eq(Entity.GLOSSARY_TERM), eq(TERM_ID), anyString(), eq(Include.ALL)))
        .thenReturn(moved);
    entity.when(() -> Entity.getEntityRepository(Entity.GLOSSARY_TERM)).thenReturn(repository);
    return entity;
  }

  private static void inherit(GlossaryTerm term, Passed from) {
    term.setReviewers(inherited(from.reviewers()));
    if (term.getOwners() == null || term.getOwners().isEmpty()) {
      term.setOwners(inherited(from.owners()));
    }
  }

  private static List<EntityReference> inherited(List<EntityReference> references) {
    return references.stream()
        .map(
            reference ->
                new EntityReference()
                    .withId(reference.getId())
                    .withType(reference.getType())
                    .withName(reference.getName())
                    .withInherited(true))
        .toList();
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
