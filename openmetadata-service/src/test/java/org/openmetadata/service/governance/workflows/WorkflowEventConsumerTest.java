/*
 *  Copyright 2024 Collate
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

package org.openmetadata.service.governance.workflows;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.openmetadata.service.governance.workflows.Workflow.CHANGED_BY_BOT_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.GLOBAL_NAMESPACE;
import static org.openmetadata.service.governance.workflows.WorkflowVariableHandler.getNamespacedVariableName;

import java.sql.SQLException;
import java.util.Arrays;
import java.util.Collections;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.apache.ibatis.exceptions.PersistenceException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.entity.events.SubscriptionDestination;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.service.Entity;
import org.openmetadata.service.events.consumer.EventPublisherException;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.governance.approval.GovernanceApprovalRegistry;
import org.openmetadata.service.governance.workflows.inheritance.ParentChange;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class WorkflowEventConsumerTest {

  @Mock private EventSubscription eventSubscription;
  @Mock private SubscriptionDestination subscriptionDestination;
  @Mock private WorkflowHandler workflowHandler;

  private WorkflowEventConsumer consumer;

  @BeforeEach
  void setUp() {
    when(subscriptionDestination.getType())
        .thenReturn(SubscriptionDestination.SubscriptionType.GOVERNANCE_WORKFLOW_CHANGE_EVENT);
    when(subscriptionDestination.getId()).thenReturn(UUID.randomUUID());

    consumer = new WorkflowEventConsumer(eventSubscription, subscriptionDestination);
  }

  @Test
  void testSendMessage_SkipsGovernanceBotEvents() {
    ChangeEvent event = createChangeEvent("governance-bot", EventType.ENTITY_UPDATED);

    try (MockedStatic<WorkflowHandler> mockedHandler = mockStatic(WorkflowHandler.class)) {
      mockedHandler.when(WorkflowHandler::getInstance).thenReturn(workflowHandler);

      assertDoesNotThrow(() -> consumer.sendMessage(event, Collections.emptySet()));

      verify(workflowHandler, never()).triggerWithSignal(anyString(), anyMap());
    }
  }

  @Test
  void testSendMessage_SkipsGovernanceBotImpersonatedEvents() {
    ChangeEvent event = createChangeEvent("admin", EventType.ENTITY_UPDATED);
    event.setImpersonatedBy("governance-bot");

    try (MockedStatic<WorkflowHandler> mockedHandler = mockStatic(WorkflowHandler.class)) {
      mockedHandler.when(WorkflowHandler::getInstance).thenReturn(workflowHandler);

      assertDoesNotThrow(() -> consumer.sendMessage(event, Collections.emptySet()));

      verify(workflowHandler, never()).triggerWithSignal(anyString(), anyMap());
    }
  }

  @Test
  void testSendMessage_SkipsBotUserEvents() {
    ChangeEvent event = createChangeEvent("ingestion-bot", EventType.ENTITY_UPDATED);

    try (MockedStatic<WorkflowHandler> mockedHandler = mockStatic(WorkflowHandler.class);
        MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      mockedHandler.when(WorkflowHandler::getInstance).thenReturn(workflowHandler);
      mockedEntity
          .when(() -> Entity.findByNameOrNull(eq(Entity.USER), eq("ingestion-bot"), any()))
          .thenReturn(new User().withName("ingestion-bot").withIsBot(true));

      assertDoesNotThrow(() -> consumer.sendMessage(event, Collections.emptySet()));

      verify(workflowHandler, never()).triggerWithSignal(anyString(), anyMap());
    }
  }

  @Test
  void testSendMessage_BotAWorkflowListsStartsWorkflowsNamingTheBot() {
    ChangeEvent event = createChangeEvent("kpler-bot", EventType.ENTITY_UPDATED);

    try (MockedStatic<WorkflowHandler> mockedHandler = mockStatic(WorkflowHandler.class);
        MockedStatic<Entity> mockedEntity = mockStatic(Entity.class);
        MockedStatic<GovernanceApprovalRegistry> registry =
            mockStatic(GovernanceApprovalRegistry.class)) {
      mockedHandler.when(WorkflowHandler::getInstance).thenReturn(workflowHandler);
      mockBotUser(mockedEntity, "kpler-bot");
      mockedEntity
          .when(() -> Entity.getEntityReferenceById(anyString(), any(UUID.class), any()))
          .thenReturn(createEntityReference());
      registry
          .when(() -> GovernanceApprovalRegistry.isTriggeringBotOf("table", "kpler-bot"))
          .thenReturn(true);

      assertDoesNotThrow(() -> consumer.sendMessage(event, Collections.emptySet()));

      verify(workflowHandler, times(1))
          .triggerWithSignal(
              eq("table-entityUpdated"),
              argThat(
                  variables ->
                      "kpler-bot"
                          .equals(
                              variables.get(
                                  getNamespacedVariableName(
                                      GLOBAL_NAMESPACE, CHANGED_BY_BOT_VARIABLE)))));
    }
  }

  @Test
  void testSendMessage_WorkflowAutomationNeverStartsWorkflowsEvenIfListed() {
    ChangeEvent event = createChangeEvent("alice", EventType.ENTITY_UPDATED);
    event.setImpersonatedBy(WorkflowEventConsumer.GOVERNANCE_BOT);

    try (MockedStatic<WorkflowHandler> mockedHandler = mockStatic(WorkflowHandler.class);
        MockedStatic<GovernanceApprovalRegistry> registry =
            mockStatic(GovernanceApprovalRegistry.class)) {
      mockedHandler.when(WorkflowHandler::getInstance).thenReturn(workflowHandler);
      registry
          .when(() -> GovernanceApprovalRegistry.isTriggeringBotOf(anyString(), anyString()))
          .thenReturn(true);

      assertDoesNotThrow(() -> consumer.sendMessage(event, Collections.emptySet()));

      verify(workflowHandler, never()).triggerWithSignal(anyString(), anyMap());
    }
  }

  @Test
  void testSendMessage_PersonsChangeCarriesNoBot() {
    ChangeEvent event = createChangeEvent("alice", EventType.ENTITY_UPDATED);

    try (MockedStatic<WorkflowHandler> mockedHandler = mockStatic(WorkflowHandler.class);
        MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      mockedHandler.when(WorkflowHandler::getInstance).thenReturn(workflowHandler);
      mockedEntity
          .when(() -> Entity.findByNameOrNull(eq(Entity.USER), eq("alice"), any()))
          .thenReturn(new User().withName("alice").withIsBot(false));
      mockedEntity
          .when(() -> Entity.getEntityReferenceById(anyString(), any(UUID.class), any()))
          .thenReturn(createEntityReference());

      assertDoesNotThrow(() -> consumer.sendMessage(event, Collections.emptySet()));

      verify(workflowHandler, times(1))
          .triggerWithSignal(
              eq("table-entityUpdated"),
              argThat(
                  variables ->
                      !variables.containsKey(
                          getNamespacedVariableName(GLOBAL_NAMESPACE, CHANGED_BY_BOT_VARIABLE))));
    }
  }

  @Test
  void testSendMessage_BotCreatingAnAutomationProposalStartsItsWorkflows() {
    ChangeEvent event = createBotProposal("ingestion-bot", EventType.ENTITY_CREATED);

    try (MockedStatic<WorkflowHandler> mockedHandler = mockStatic(WorkflowHandler.class);
        MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      mockedHandler.when(WorkflowHandler::getInstance).thenReturn(workflowHandler);
      mockBotUser(mockedEntity, "ingestion-bot");
      mockedEntity
          .when(() -> Entity.getEntityReferenceById(anyString(), any(UUID.class), any()))
          .thenReturn(createEntityReference());

      assertDoesNotThrow(() -> consumer.sendMessage(event, Collections.emptySet()));

      verify(workflowHandler, times(1))
          .triggerWithSignal(eq("glossaryTerm-entityCreated"), anyMap());
    }
  }

  @Test
  void testSendMessage_AutomationProposalStoredAsAnObjectStartsItsWorkflows() {
    ChangeEvent event = createBotProposal("ingestion-bot", EventType.ENTITY_CREATED);
    event.setEntity(Map.of("name", "Revenue", "provider", "automation"));

    try (MockedStatic<WorkflowHandler> mockedHandler = mockStatic(WorkflowHandler.class);
        MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      mockedHandler.when(WorkflowHandler::getInstance).thenReturn(workflowHandler);
      mockBotUser(mockedEntity, "ingestion-bot");
      mockedEntity
          .when(() -> Entity.getEntityReferenceById(anyString(), any(UUID.class), any()))
          .thenReturn(createEntityReference());

      assertDoesNotThrow(() -> consumer.sendMessage(event, Collections.emptySet()));

      verify(workflowHandler, times(1))
          .triggerWithSignal(eq("glossaryTerm-entityCreated"), anyMap());
    }
  }

  @Test
  void testSendMessage_BotEditOfAnAutomationTermIsStillSkipped() {
    ChangeEvent event = createBotProposal("ingestion-bot", EventType.ENTITY_UPDATED);

    try (MockedStatic<WorkflowHandler> mockedHandler = mockStatic(WorkflowHandler.class);
        MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      mockedHandler.when(WorkflowHandler::getInstance).thenReturn(workflowHandler);
      mockBotUser(mockedEntity, "ingestion-bot");

      assertDoesNotThrow(() -> consumer.sendMessage(event, Collections.emptySet()));

      verify(workflowHandler, never()).triggerWithSignal(anyString(), anyMap());
    }
  }

  @Test
  void testSendMessage_BotCreatingAnEntityOfItsOwnIsStillSkipped() {
    ChangeEvent event = createBotProposal("ingestion-bot", EventType.ENTITY_CREATED);
    event.setEntity("{\"name\":\"Revenue\",\"provider\":\"user\"}");

    try (MockedStatic<WorkflowHandler> mockedHandler = mockStatic(WorkflowHandler.class);
        MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      mockedHandler.when(WorkflowHandler::getInstance).thenReturn(workflowHandler);
      mockBotUser(mockedEntity, "ingestion-bot");

      assertDoesNotThrow(() -> consumer.sendMessage(event, Collections.emptySet()));

      verify(workflowHandler, never()).triggerWithSignal(anyString(), anyMap());
    }
  }

  @Test
  void testSendMessage_WorkflowCreatingAnAutomationEntityIsStillSkipped() {
    assertNoWorkflowStarts(createBotProposal("governance-bot", EventType.ENTITY_CREATED));
  }

  @Test
  void testSendMessage_WorkflowCreatingAnAutomationEntityForABotIsStillSkipped() {
    ChangeEvent event = createBotProposal("ingestion-bot", EventType.ENTITY_CREATED);
    event.setImpersonatedBy("governance-bot");

    assertNoWorkflowStarts(event);
  }

  // The entity resolves, so only the bot rules can keep the workflows from starting.
  private void assertNoWorkflowStarts(ChangeEvent event) {
    try (MockedStatic<WorkflowHandler> mockedHandler = mockStatic(WorkflowHandler.class);
        MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      mockedHandler.when(WorkflowHandler::getInstance).thenReturn(workflowHandler);
      mockBotUser(mockedEntity, "ingestion-bot");
      mockedEntity
          .when(() -> Entity.getEntityReferenceById(anyString(), any(UUID.class), any()))
          .thenReturn(createEntityReference());

      assertDoesNotThrow(() -> consumer.sendMessage(event, Collections.emptySet()));

      verify(workflowHandler, never()).triggerWithSignal(anyString(), anyMap());
    }
  }

  @Test
  void testSendMessage_BotImpersonatingUserIsTheUsersChange() {
    ChangeEvent event = createChangeEvent("alice", EventType.ENTITY_UPDATED);
    event.setImpersonatedBy("ingestion-bot");

    try (MockedStatic<WorkflowHandler> mockedHandler = mockStatic(WorkflowHandler.class);
        MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      mockedHandler.when(WorkflowHandler::getInstance).thenReturn(workflowHandler);
      mockedEntity
          .when(() -> Entity.findByNameOrNull(eq(Entity.USER), eq("alice"), any()))
          .thenReturn(new User().withName("alice").withIsBot(false));
      mockedEntity
          .when(() -> Entity.getEntityReferenceById(anyString(), any(UUID.class), any()))
          .thenReturn(createEntityReference());

      assertDoesNotThrow(() -> consumer.sendMessage(event, Collections.emptySet()));

      verify(workflowHandler, times(1)).triggerWithSignal(eq("table-entityUpdated"), anyMap());
    }
  }

  @Test
  void testSendMessage_SuccessfulTrigger() {
    ChangeEvent event = createChangeEvent("admin", EventType.ENTITY_UPDATED);
    EntityReference entityRef = createEntityReference();

    try (MockedStatic<WorkflowHandler> mockedHandler = mockStatic(WorkflowHandler.class);
        MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {

      mockedHandler.when(WorkflowHandler::getInstance).thenReturn(workflowHandler);
      mockedEntity
          .when(() -> Entity.getEntityReferenceById(anyString(), any(UUID.class), any()))
          .thenReturn(entityRef);

      doNothing().when(workflowHandler).triggerWithSignal(anyString(), anyMap());

      assertDoesNotThrow(() -> consumer.sendMessage(event, Collections.emptySet()));

      verify(workflowHandler, times(1)).triggerWithSignal(eq("table-entityUpdated"), anyMap());
    }
  }

  @Test
  void testSendMessage_DoesNotReplayPartiallyDeliveredSignalOnDeadlock() {
    ChangeEvent event = createChangeEvent("admin", EventType.ENTITY_UPDATED);
    EntityReference entityRef = createEntityReference();

    AtomicInteger callCount = new AtomicInteger(0);

    try (MockedStatic<WorkflowHandler> mockedHandler = mockStatic(WorkflowHandler.class);
        MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {

      mockedHandler.when(WorkflowHandler::getInstance).thenReturn(workflowHandler);
      mockedEntity
          .when(() -> Entity.getEntityReferenceById(anyString(), any(UUID.class), any()))
          .thenReturn(entityRef);

      doAnswer(
              invocation -> {
                int count = callCount.incrementAndGet();
                if (count < 3) {
                  throw new PersistenceException(
                      new SQLException("Deadlock found when trying to get lock"));
                }
                return null;
              })
          .when(workflowHandler)
          .triggerWithSignal(anyString(), anyMap());

      assertThrows(
          EventPublisherException.class, () -> consumer.sendMessage(event, Collections.emptySet()));

      assertEquals(1, callCount.get());
    }
  }

  @Test
  void testSendMessage_DoesNotReplayPartiallyDeliveredSignalOnOptimisticLockingFailure() {
    ChangeEvent event = createChangeEvent("admin", EventType.ENTITY_UPDATED);
    EntityReference entityRef = createEntityReference();

    AtomicInteger callCount = new AtomicInteger(0);

    try (MockedStatic<WorkflowHandler> mockedHandler = mockStatic(WorkflowHandler.class);
        MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {

      mockedHandler.when(WorkflowHandler::getInstance).thenReturn(workflowHandler);
      mockedEntity
          .when(() -> Entity.getEntityReferenceById(anyString(), any(UUID.class), any()))
          .thenReturn(entityRef);

      doAnswer(
              invocation -> {
                int count = callCount.incrementAndGet();
                if (count < 2) {
                  throw new RuntimeException("was updated by another transaction concurrently");
                }
                return null;
              })
          .when(workflowHandler)
          .triggerWithSignal(anyString(), anyMap());

      assertThrows(
          EventPublisherException.class, () -> consumer.sendMessage(event, Collections.emptySet()));

      assertEquals(1, callCount.get());
    }
  }

  @Test
  void testSendMessage_DoesNotRetryNonTransientErrors() {
    ChangeEvent event = createChangeEvent("admin", EventType.ENTITY_UPDATED);
    EntityReference entityRef = createEntityReference();

    try (MockedStatic<WorkflowHandler> mockedHandler = mockStatic(WorkflowHandler.class);
        MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {

      mockedHandler.when(WorkflowHandler::getInstance).thenReturn(workflowHandler);
      mockedEntity
          .when(() -> Entity.getEntityReferenceById(anyString(), any(UUID.class), any()))
          .thenReturn(entityRef);

      doThrow(new RuntimeException("Some non-transient error"))
          .when(workflowHandler)
          .triggerWithSignal(anyString(), anyMap());

      assertThrows(
          EventPublisherException.class, () -> consumer.sendMessage(event, Collections.emptySet()));

      verify(workflowHandler, times(1)).triggerWithSignal(anyString(), anyMap());
    }
  }

  @Test
  void testSendMessage_PropagatesExhaustedSubscriberRetries() {
    ChangeEvent event = createChangeEvent("admin", EventType.ENTITY_UPDATED);
    EntityReference entityRef = createEntityReference();

    AtomicInteger callCount = new AtomicInteger(0);

    try (MockedStatic<WorkflowHandler> mockedHandler = mockStatic(WorkflowHandler.class);
        MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {

      mockedHandler.when(WorkflowHandler::getInstance).thenReturn(workflowHandler);
      mockedEntity
          .when(() -> Entity.getEntityReferenceById(anyString(), any(UUID.class), any()))
          .thenReturn(entityRef);

      doAnswer(
              invocation -> {
                callCount.incrementAndGet();
                throw new PersistenceException(new SQLException("Deadlock found"));
              })
          .when(workflowHandler)
          .triggerWithSignal(anyString(), anyMap());

      assertThrows(
          EventPublisherException.class, () -> consumer.sendMessage(event, Collections.emptySet()));

      assertEquals(1, callCount.get());
    }
  }

  @Test
  void testSendMessage_SkipsGracefullyWhenEntityDeleted() {
    ChangeEvent event = createChangeEvent("admin", EventType.ENTITY_CREATED);

    try (MockedStatic<WorkflowHandler> mockedHandler = mockStatic(WorkflowHandler.class);
        MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {

      mockedHandler.when(WorkflowHandler::getInstance).thenReturn(workflowHandler);
      mockedEntity
          .when(() -> Entity.getEntityReferenceById(anyString(), any(UUID.class), any()))
          .thenThrow(EntityNotFoundException.byMessage("table instance for test-id not found"));

      assertDoesNotThrow(() -> consumer.sendMessage(event, Collections.emptySet()));

      verify(workflowHandler, never()).triggerWithSignal(anyString(), anyMap());
    }
  }

  @Test
  void testSendMessage_SafetyNetCatchesEntityNotFoundFromTrigger() {
    ChangeEvent event = createChangeEvent("admin", EventType.ENTITY_UPDATED);
    EntityReference entityRef = createEntityReference();

    try (MockedStatic<WorkflowHandler> mockedHandler = mockStatic(WorkflowHandler.class);
        MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {

      mockedHandler.when(WorkflowHandler::getInstance).thenReturn(workflowHandler);
      mockedEntity
          .when(() -> Entity.getEntityReferenceById(anyString(), any(UUID.class), any()))
          .thenReturn(entityRef);

      doThrow(EntityNotFoundException.byMessage("table instance for test-id not found"))
          .when(workflowHandler)
          .triggerWithSignal(anyString(), anyMap());

      assertDoesNotThrow(() -> consumer.sendMessage(event, Collections.emptySet()));
    }
  }

  @Test
  void testSendMessage_SkipsInvalidEventTypes() {
    ChangeEvent event = createChangeEvent("admin", EventType.ENTITY_DELETED);

    try (MockedStatic<WorkflowHandler> mockedHandler = mockStatic(WorkflowHandler.class)) {
      mockedHandler.when(WorkflowHandler::getInstance).thenReturn(workflowHandler);

      assertDoesNotThrow(() -> consumer.sendMessage(event, Collections.emptySet()));

      verify(workflowHandler, never()).triggerWithSignal(anyString(), anyMap());
    }
  }

  // The workflow-builder "Data Asset" picker is driven by the keys of
  // WorkflowTriggerFieldsRegistry.entitySpecific, and event-based workflows only fire for entity
  // types in WorkflowEventConsumer.validEntityTypes. Every pickable type must therefore be
  // event-triggerable; otherwise a workflow saved against the orphaned type silently never
  // starts. This guard fails the moment the two sources drift (e.g. a picker entity type is added
  // that the backend consumer cannot trigger), keeping picker-entity-types ⊆ validEntityTypes.
  static Stream<String> workflowPickerEntityTypes() {
    return WorkflowTriggerFieldsRegistry.getConfig().entitySpecific().keySet().stream();
  }

  @ParameterizedTest(name = "triggers for picker entity type: {0}")
  @MethodSource("workflowPickerEntityTypes")
  void testSendMessage_TriggersForEveryPickerEntityType(String entityType) {
    ChangeEvent event = createChangeEvent("admin", EventType.ENTITY_UPDATED, entityType);

    try (MockedStatic<WorkflowHandler> mockedHandler = mockStatic(WorkflowHandler.class);
        MockedStatic<Entity> mockedEntity = mockStatic(Entity.class)) {
      mockedHandler.when(WorkflowHandler::getInstance).thenReturn(workflowHandler);
      mockedEntity
          .when(() -> Entity.getEntityReferenceById(anyString(), any(UUID.class), any()))
          .thenReturn(createEntityReference());
      doNothing().when(workflowHandler).triggerWithSignal(anyString(), anyMap());

      assertDoesNotThrow(() -> consumer.sendMessage(event, Collections.emptySet()));

      verify(workflowHandler, times(1))
          .triggerWithSignal(eq(entityType + "-entityUpdated"), anyMap());
    }
  }

  @Test
  void testGetEnabled() {
    when(subscriptionDestination.getEnabled()).thenReturn(true);
    assertTrue(consumer.getEnabled());

    when(subscriptionDestination.getEnabled()).thenReturn(false);
    assertFalse(consumer.getEnabled());
  }

  @Test
  void testGetSubscriptionDestination() {
    assertEquals(subscriptionDestination, consumer.getSubscriptionDestination());
  }

  @Test
  void testGetEventSubscriptionForDestination() {
    assertEquals(eventSubscription, consumer.getEventSubscriptionForDestination());
  }

  private ChangeEvent createChangeEvent(String userName, EventType eventType) {
    return createChangeEvent(userName, eventType, "table");
  }

  // As the REST filter stores it: the masked entity as a JSON string.
  private ChangeEvent createBotProposal(String userName, EventType eventType) {
    ChangeEvent event = createChangeEvent(userName, eventType, Entity.GLOSSARY_TERM);
    event.setEntity("{\"name\":\"Revenue\",\"provider\":\"automation\"}");
    return event;
  }

  private static void mockBotUser(MockedStatic<Entity> mockedEntity, String botName) {
    mockedEntity
        .when(() -> Entity.findByNameOrNull(eq(Entity.USER), eq(botName), any()))
        .thenReturn(new User().withName(botName).withIsBot(true));
  }

  private ChangeEvent createChangeEvent(String userName, EventType eventType, String entityType) {
    ChangeEvent event = new ChangeEvent();
    event.setUserName(userName);
    event.setEventType(eventType);
    event.setEntityType(entityType);
    event.setEntityId(UUID.randomUUID());
    event.setEntityFullyQualifiedName("test.db.schema." + entityType);
    return event;
  }

  private EntityReference createEntityReference() {
    EntityReference ref = new EntityReference();
    ref.setId(UUID.randomUUID());
    ref.setType("table");
    ref.setName("table");
    ref.setFullyQualifiedName("test.db.schema.table");
    return ref;
  }

  // A follow or a vote changes no field a workflow triggers on, so it starts no run; an edit, and
  // any
  // create, still does.
  @Test
  void changesNoTriggerField_followOrVote_true_editOrCreate_false() {
    assertTrue(WorkflowEventConsumer.changesNoTriggerField(updateOf("followers")));
    assertTrue(WorkflowEventConsumer.changesNoTriggerField(updateOf("votes")));
    assertFalse(WorkflowEventConsumer.changesNoTriggerField(updateOf("tags")));
    assertFalse(WorkflowEventConsumer.changesNoTriggerField(updateOf("followers", "description")));
    assertFalse(
        WorkflowEventConsumer.changesNoTriggerField(
            updateOf("followers").withEventType(EventType.ENTITY_CREATED)));
    assertFalse(
        WorkflowEventConsumer.changesNoTriggerField(
            new ChangeEvent().withEventType(EventType.ENTITY_UPDATED).withEntityType("table")));
  }

  private static ChangeEvent updateOf(String... fields) {
    return new ChangeEvent()
        .withEventType(EventType.ENTITY_UPDATED)
        .withEntityType("table")
        .withChangeDescription(
            new ChangeDescription()
                .withFieldsUpdated(
                    Arrays.stream(fields).map(name -> new FieldChange().withName(name)).toList()));
  }

  @Test
  void aBotsParentChangeKeepsTheBotForTheTypesBelowToCheck() {
    ChangeEvent event = new ChangeEvent().withUserName("sync-bot");

    ParentChange.Author author =
        WorkflowEventConsumer.parentChangeAuthor(event, WorkflowEventConsumer.Author.OTHER_BOT);

    assertTrue(author.startsWorkflows());
    assertEquals("sync-bot", author.triggeringBot());
  }

  @Test
  void workflowAutomationsParentChangeStartsNothingBelow() {
    ChangeEvent event = new ChangeEvent().withUserName(WorkflowEventConsumer.GOVERNANCE_BOT);

    assertFalse(
        WorkflowEventConsumer.parentChangeAuthor(event, WorkflowEventConsumer.Author.OTHER_BOT)
            .startsWorkflows());
  }

  @Test
  void aPersonsParentChangeNamesNoBot() {
    ParentChange.Author author =
        WorkflowEventConsumer.parentChangeAuthor(
            new ChangeEvent().withUserName("alice"), WorkflowEventConsumer.Author.PERSON);

    assertTrue(author.startsWorkflows());
    assertEquals(null, author.triggeringBot());
  }
}
