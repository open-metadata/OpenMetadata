package org.openmetadata.service.alerting.matching;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mockStatic;

import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.MockedStatic;
import org.openmetadata.schema.entity.feed.Announcement;
import org.openmetadata.schema.entity.feed.Thread;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.ThreadType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;

// #30555: scoping filters must match a thread against its parent entity, never pass it through.
class AlertsRuleEvaluatorThreadScopeTest {

  private static final String TERM_FQN = "glossary.term";
  private static final String OWN_FQN = "ITEM-00042";
  private static final String OTHER_TERM_FQN = "glossary.otherTerm";
  private static final UUID TERM_ID = UUID.randomUUID();

  @Test
  void matchAnyEntityFqn_threadAboutListedEntity_returnsTrue() {
    AlertsRuleEvaluator evaluator = evaluatorForThreadAbout(termRef(TERM_FQN));
    assertTrue(evaluator.matchAnyEntityFqn(List.of(TERM_FQN)));
  }

  @Test
  void matchAnyEntityFqn_threadAboutOtherEntity_returnsFalse() {
    AlertsRuleEvaluator evaluator = evaluatorForThreadAbout(termRef(TERM_FQN));
    assertFalse(evaluator.matchAnyEntityFqn(List.of(OTHER_TERM_FQN)));
  }

  @Test
  void matchAnyEntityFqn_threadAboutDescendantOfListedEntity_returnsTrue() {
    AlertsRuleEvaluator evaluator = evaluatorForThreadAbout(termRef("glossary.term.child"));
    assertTrue(evaluator.matchAnyEntityFqn(List.of("glossary.term")));
  }

  @Test
  void matchAnyEntityFqn_threadAboutSiblingWithSharedPrefix_returnsFalse() {
    AlertsRuleEvaluator evaluator = evaluatorForThreadAbout(termRef("glossary.termOther"));
    assertFalse(evaluator.matchAnyEntityFqn(List.of("glossary.term")));
  }

  @Test
  void matchAnyEntityId_threadAboutListedEntity_returnsTrue() {
    AlertsRuleEvaluator evaluator = evaluatorForThreadAbout(termRef(TERM_FQN));
    assertTrue(evaluator.matchAnyEntityId(List.of(TERM_ID.toString())));
  }

  @Test
  void matchAnyEntityId_threadAboutOtherEntity_returnsFalse() {
    AlertsRuleEvaluator evaluator = evaluatorForThreadAbout(termRef(TERM_FQN));
    assertFalse(evaluator.matchAnyEntityId(List.of(UUID.randomUUID().toString())));
  }

  @Test
  void matchAnyEntityId_malformedFilterValue_isSkippedInsteadOfThrowing() {
    AlertsRuleEvaluator evaluator = evaluatorForThreadAbout(termRef(TERM_FQN));
    assertFalse(evaluator.matchAnyEntityId(List.of("not-a-uuid")));
    assertTrue(evaluator.matchAnyEntityId(List.of("not-a-uuid", TERM_ID.toString())));
  }

  @Test
  void matchAnySource_threadAboutListedEntityType_returnsTrue() {
    AlertsRuleEvaluator evaluator = evaluatorForThreadAbout(termRef(TERM_FQN));
    assertTrue(evaluator.matchAnySource(List.of("glossaryTerm")));
  }

  @Test
  void matchAnySource_threadAboutOtherEntityType_returnsFalse() {
    AlertsRuleEvaluator evaluator = evaluatorForThreadAbout(termRef(TERM_FQN));
    assertFalse(evaluator.matchAnySource(List.of("table")));
  }

  @Test
  void scopingFilters_threadWithoutEntityRef_returnFalse() {
    AlertsRuleEvaluator evaluator = evaluatorForThreadAbout(null);
    assertFalse(evaluator.matchAnyEntityFqn(List.of(TERM_FQN)));
    assertFalse(evaluator.matchAnyEntityId(List.of(TERM_ID.toString())));
    assertFalse(evaluator.matchAnySource(List.of("glossaryTerm")));
    assertFalse(evaluator.matchAnyOwnerName(List.of("admin")));
    assertFalse(evaluator.matchAnyDomain(List.of("domain")));
  }

  @ParameterizedTest
  @MethodSource("eventsAboutATerm")
  void matchAnyEntityFqn_taskOrAnnouncement_readsTheAssetItIsAbout(ChangeEvent event) {
    try (MockedStatic<Entity> ignored = taskAndAnnouncementTypes()) {
      AlertsRuleEvaluator evaluator = new AlertsRuleEvaluator(event);

      assertTrue(evaluator.matchAnyEntityFqn(List.of(TERM_FQN)));
      assertTrue(evaluator.matchAnyEntityFqn(List.of("glossary")));
      assertTrue(evaluator.matchAnyEntityFqn(List.of(OWN_FQN)));
      assertFalse(evaluator.matchAnyEntityFqn(List.of("glossary.termOther")));
      assertFalse(evaluator.matchAnySource(List.of("glossaryTerm")));
      assertTrue(evaluator.matchAnySource(List.of(event.getEntityType())));
    }
  }

  private static Stream<ChangeEvent> eventsAboutATerm() {
    return Stream.of(
        eventOf(
            Entity.TASK, new Task().withFullyQualifiedName(OWN_FQN).withAbout(termRef(TERM_FQN))),
        eventOf(
            Entity.ANNOUNCEMENT,
            new Announcement()
                .withFullyQualifiedName(OWN_FQN)
                .withEntityLink("<#E::glossaryTerm::" + TERM_FQN + ">")));
  }

  @ParameterizedTest
  @MethodSource("eventsAboutNothing")
  void matchAnyEntityFqn_taskOrAnnouncementAboutNothing_returnsFalse(ChangeEvent event) {
    try (MockedStatic<Entity> ignored = taskAndAnnouncementTypes()) {
      assertFalse(new AlertsRuleEvaluator(event).matchAnyEntityFqn(List.of(TERM_FQN)));
    }
  }

  private static MockedStatic<Entity> taskAndAnnouncementTypes() {
    MockedStatic<Entity> entity = mockStatic(Entity.class);
    entity.when(() -> Entity.getEntityClassFromType(Entity.TASK)).thenReturn(Task.class);
    entity
        .when(() -> Entity.getEntityClassFromType(Entity.ANNOUNCEMENT))
        .thenReturn(Announcement.class);
    return entity;
  }

  private static Stream<ChangeEvent> eventsAboutNothing() {
    return Stream.of(
        eventOf(Entity.TASK, new Task().withFullyQualifiedName(OWN_FQN)),
        eventOf(Entity.ANNOUNCEMENT, new Announcement().withFullyQualifiedName(OWN_FQN)));
  }

  private static ChangeEvent eventOf(String entityType, Object entity) {
    return new ChangeEvent()
        .withId(UUID.randomUUID())
        .withEventType(EventType.ENTITY_CREATED)
        .withEntityType(entityType)
        .withEntity(JsonUtils.pojoToJson(entity));
  }

  private static AlertsRuleEvaluator evaluatorForThreadAbout(EntityReference parent) {
    Thread thread =
        new Thread()
            .withId(UUID.randomUUID())
            .withType(ThreadType.Conversation)
            .withEntityRef(parent);
    ChangeEvent event =
        new ChangeEvent()
            .withId(UUID.randomUUID())
            .withEventType(EventType.THREAD_CREATED)
            .withEntityType(Entity.THREAD)
            .withEntity(thread);
    return new AlertsRuleEvaluator(event);
  }

  private static EntityReference termRef(String fqn) {
    return new EntityReference()
        .withId(TERM_ID)
        .withType("glossaryTerm")
        .withFullyQualifiedName(fqn);
  }
}
