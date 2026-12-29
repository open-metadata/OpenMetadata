/*
 *  Copyright 2021 Collate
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

package org.openmetadata.service.resources.events;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import jakarta.ws.rs.core.SecurityContext;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.feed.Conversation;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.resources.events.ChangeEventVisibility.Checks;
import org.openmetadata.service.security.ViewPermissionFilter;
import org.openmetadata.service.security.policyevaluator.ResourceContextInterface;

class ChangeEventVisibilityTest {
  private static final String RECOGNIZER_FEEDBACK = "recognizerFeedback";
  private static final List<MetadataOperation> VIEW_BASIC = List.of(MetadataOperation.VIEW_BASIC);

  private final Map<String, Class<? extends EntityInterface<?>>> previousClasses = new HashMap<>();
  private ViewPermissionFilter viewPermissionFilter;
  private SecurityContext securityContext;
  private List<String> storedIdQueries;
  private Set<UUID> stored;
  private List<Conversation> conversationChecks;
  private Predicate<Conversation> conversationReadable;
  private Map<String, EntityRepository<?>> repositories;

  @BeforeEach
  void setUp() {
    viewPermissionFilter = mock(ViewPermissionFilter.class);
    securityContext = mock(SecurityContext.class);
    storedIdQueries = new ArrayList<>();
    stored = Set.of();
    conversationChecks = new ArrayList<>();
    conversationReadable = conversation -> false;
    repositories = new HashMap<>();
    registerClass(Entity.TABLE, Table.class);
    registerClass(Entity.DOMAIN, Domain.class);
    repositories.put(Entity.TABLE, repository(Entity.TABLE));
    repositories.put(Entity.GLOSSARY_TERM, repository(Entity.GLOSSARY_TERM));
  }

  @AfterEach
  void tearDown() {
    previousClasses.forEach(
        (type, previous) -> {
          if (previous == null) {
            EntityInterface.ENTITY_TYPE_TO_CLASS_MAP.remove(type);
          } else {
            EntityInterface.ENTITY_TYPE_TO_CLASS_MAP.put(type, previous);
          }
        });
  }

  @Test
  void adminCallerBypassesFiltering() {
    final ChangeEvent event = event(UUID.randomUUID(), Entity.TABLE, EventType.ENTITY_UPDATED);

    final List<ChangeEvent> result =
        visibility(true, type -> true).filter(securityContext, List.of(event));

    assertEquals(List.of(event), result);
    verifyNoInteractions(viewPermissionFilter);
  }

  @Test
  void nullOrEmptyInputReturnsEmptyList() {
    final ChangeEventVisibility visibility = visibility(false, type -> true);

    assertTrue(visibility.filter(securityContext, null).isEmpty());
    assertTrue(visibility.filter(securityContext, List.of()).isEmpty());
    verifyNoInteractions(viewPermissionFilter);
  }

  @Test
  void callerNoRuleCanRefuseReadsEveryEventUnchecked() {
    final UUID deletedId = UUID.randomUUID();
    final List<ChangeEvent> events =
        List.of(
            event(deletedId, Entity.TABLE, EventType.ENTITY_CREATED),
            event(deletedId, Entity.TABLE, EventType.ENTITY_UPDATED),
            event(deletedId, Entity.TABLE, EventType.ENTITY_DELETED),
            event(UUID.randomUUID(), RECOGNIZER_FEEDBACK, EventType.ENTITY_CREATED));

    final List<ChangeEvent> result =
        visibility(false, type -> false).filter(securityContext, events);

    assertEquals(events, result);
    verifyNoInteractions(viewPermissionFilter);
    assertTrue(storedIdQueries.isEmpty());
  }

  @Test
  void onlyTypesARuleCouldRefuseAreChecked() {
    final ChangeEvent table = event(UUID.randomUUID(), Entity.TABLE, EventType.ENTITY_UPDATED);
    final ChangeEvent glossaryTerm =
        event(UUID.randomUUID(), Entity.GLOSSARY_TERM, EventType.ENTITY_UPDATED);
    stored = Set.of(glossaryTerm.getEntityId());
    when(viewPermissionFilter.viewableIds(eq(securityContext), anyList())).thenReturn(Set.of());

    final List<ChangeEvent> result =
        visibility(false, Entity.GLOSSARY_TERM::equals)
            .filter(securityContext, List.of(table, glossaryTerm));

    assertEquals(List.of(table), result);
    assertEquals(List.of(Entity.GLOSSARY_TERM), checkedTypes());
  }

  @Test
  void eventOfATypeWithoutARepositoryIsDroppedBeforeTheViewCheck() {
    final ChangeEvent feedback =
        event(UUID.randomUUID(), RECOGNIZER_FEEDBACK, EventType.ENTITY_CREATED);
    final ChangeEvent table = event(UUID.randomUUID(), Entity.TABLE, EventType.ENTITY_UPDATED);
    when(viewPermissionFilter.viewableIds(eq(securityContext), anyList()))
        .thenReturn(Set.of(table.getEntityId()));

    final List<ChangeEvent> result =
        visibility(false, type -> true).filter(securityContext, List.of(feedback, table));

    assertEquals(List.of(table), result);
    assertEquals(List.of(Entity.TABLE), checkedTypes());
  }

  @Test
  void nonAdminRetainsOnlyViewableEntitiesAndDeduplicatesRefs() {
    final UUID allowedId = UUID.randomUUID();
    final UUID deniedId = UUID.randomUUID();
    final ChangeEvent allowedCreated = event(allowedId, Entity.TABLE, EventType.ENTITY_CREATED);
    final ChangeEvent allowedUpdated = event(allowedId, Entity.TABLE, EventType.ENTITY_UPDATED);
    final ChangeEvent deniedUpdated = event(deniedId, Entity.TABLE, EventType.ENTITY_UPDATED);
    final ChangeEvent missingEntityId =
        new ChangeEvent().withEntityType(Entity.TABLE).withEventType(EventType.ENTITY_UPDATED);
    final ChangeEvent missingEntityType =
        new ChangeEvent().withEntityId(UUID.randomUUID()).withEventType(EventType.ENTITY_UPDATED);
    stored = Set.of(allowedId, deniedId);
    when(viewPermissionFilter.viewableIds(eq(securityContext), anyList()))
        .thenReturn(Set.of(allowedId));

    final List<ChangeEvent> result =
        visibility(false, type -> true)
            .filter(
                securityContext,
                List.of(
                    allowedCreated,
                    allowedUpdated,
                    deniedUpdated,
                    missingEntityId,
                    missingEntityType));

    assertEquals(List.of(allowedCreated, allowedUpdated), result);
    assertEquals(2, checkedReferences().size());
  }

  @Test
  void conversationIsCheckedOnlyWhenARuleCouldRefuseItOrItsSubject() {
    final ChangeEvent onTable = conversationEvent(Entity.TABLE);
    final ChangeEvent onGlossaryTerm = conversationEvent(Entity.GLOSSARY_TERM);
    final ChangeEvent missingPayload =
        event(UUID.randomUUID(), Entity.CONVERSATION, EventType.ENTITY_CREATED);
    conversationReadable = conversation -> false;

    final List<ChangeEvent> result =
        visibility(false, Entity.GLOSSARY_TERM::equals)
            .filter(securityContext, List.of(onTable, onGlossaryTerm, missingPayload));

    assertEquals(List.of(onTable), result);
    assertEquals(1, conversationChecks.size());
    assertEquals(Entity.GLOSSARY_TERM, conversationChecks.getFirst().getEntityRef().getType());
  }

  @Test
  void conversationTheCallerMayReadIsKept() {
    final ChangeEvent readable = conversationEvent(Entity.TABLE);
    final UUID readableId = readable.getEntityId();
    conversationReadable = conversation -> readableId.equals(conversation.getId());

    final List<ChangeEvent> result =
        visibility(false, type -> true)
            .filter(securityContext, List.of(readable, conversationEvent(Entity.TABLE)));

    assertEquals(List.of(readable), result);
  }

  @Test
  void conversationWhoseCheckFailsIsDroppedAndThePageStillReturns() {
    final ChangeEvent failing = conversationEvent(Entity.TABLE);
    final ChangeEvent readable = conversationEvent(Entity.TABLE);
    final UUID failingId = failing.getEntityId();
    conversationReadable =
        conversation -> {
          if (failingId.equals(conversation.getId())) {
            throw new IllegalStateException("policy lookup failed");
          }
          return true;
        };

    final List<ChangeEvent> result =
        visibility(false, type -> true).filter(securityContext, List.of(failing, readable));

    assertEquals(List.of(readable), result);
  }

  @Test
  void earlierEventOfAHardDeletedEntityIsHiddenEvenWithoutDomainsInItsCopy() {
    final UUID domainB = UUID.randomUUID();
    final UUID deletedId = UUID.randomUUID();
    // A vote or follow event stores the entity as find() loads it: no domains, owners or tags.
    final ChangeEvent vote =
        event(deletedId, Entity.TABLE, EventType.ENTITY_UPDATED)
            .withEntity(new Table().withId(deletedId).withName("t_b"));
    final ChangeEvent hardDeleted =
        event(deletedId, Entity.TABLE, EventType.ENTITY_DELETED)
            .withDomains(List.of(domainB))
            .withEntity(new Table().withId(deletedId).withName("t_b"));
    repositories.put(Entity.TABLE, repository(Entity.TABLE));
    when(viewPermissionFilter.viewableIds(eq(securityContext), anyList())).thenReturn(Set.of());
    when(viewPermissionFilter.isPermitted(
            eq(securityContext), eq(Entity.TABLE), eq(VIEW_BASIC), any()))
        .thenAnswer(
            invocation -> {
              final ResourceContextInterface context = invocation.getArgument(3);
              return context.getDomains() == null || context.getDomains().isEmpty();
            });

    final List<ChangeEvent> result =
        visibility(false, type -> true).filter(securityContext, List.of(vote, hardDeleted));

    assertTrue(result.isEmpty());
  }

  @Test
  void onlyTheDeleteEventOfAHardDeletedEntityIsJudgedOnItsSnapshot() {
    final UUID domainA = UUID.randomUUID();
    final UUID deletedId = UUID.randomUUID();
    final UUID liveDeniedId = UUID.randomUUID();
    final Table deleted = new Table().withId(deletedId).withName("t_a");
    final ChangeEvent created =
        event(deletedId, Entity.TABLE, EventType.ENTITY_CREATED)
            .withDomains(List.of(domainA))
            .withEntity(deleted);
    final ChangeEvent hardDeleted =
        event(deletedId, Entity.TABLE, EventType.ENTITY_DELETED)
            .withDomains(List.of(domainA))
            .withEntity(deleted);
    final ChangeEvent liveDenied =
        event(liveDeniedId, Entity.TABLE, EventType.ENTITY_UPDATED)
            .withDomains(List.of(domainA))
            .withEntity(new Table().withId(liveDeniedId).withName("t_b"));
    final ChangeEvent noSnapshot =
        event(UUID.randomUUID(), Entity.TABLE, EventType.ENTITY_DELETED)
            .withDomains(List.of(domainA));
    stored = Set.of(liveDeniedId);
    repositories.put(Entity.TABLE, repository(Entity.TABLE));
    when(viewPermissionFilter.viewableIds(eq(securityContext), anyList())).thenReturn(Set.of());
    permitSnapshotsIn(Entity.TABLE, domainA);

    final List<ChangeEvent> result =
        visibility(false, type -> true)
            .filter(securityContext, List.of(created, hardDeleted, liveDenied, noSnapshot));

    assertEquals(List.of(hardDeleted), result);
    assertEquals(List.of(Entity.TABLE), storedIdQueries);
  }

  @Test
  void deletedDomainIsItsOwnDomainAndKeepsItsSnapshotTags() {
    final UUID domainId = UUID.randomUUID();
    final TagLabel tag = new TagLabel().withTagFQN("Tier.Tier1");
    final ChangeEvent deleted =
        event(domainId, Entity.DOMAIN, EventType.ENTITY_DELETED)
            .withEntity(new Domain().withId(domainId).withName("d").withTags(List.of(tag)));
    final EntityRepository<?> domains = repository(Entity.DOMAIN);
    when(domains.getAllTags(any())).thenReturn(List.of(tag));
    repositories.put(Entity.DOMAIN, domains);
    when(viewPermissionFilter.viewableIds(eq(securityContext), anyList())).thenReturn(Set.of());
    when(viewPermissionFilter.isPermitted(
            eq(securityContext), eq(Entity.DOMAIN), eq(VIEW_BASIC), any()))
        .thenAnswer(
            invocation -> {
              final ResourceContextInterface context = invocation.getArgument(3);
              return context.getDomains().stream().anyMatch(d -> domainId.equals(d.getId()))
                  && context.getTags().equals(List.of(tag));
            });

    final List<ChangeEvent> result =
        visibility(false, type -> true).filter(securityContext, List.of(deleted));

    assertEquals(List.of(deleted), result);
  }

  private ChangeEventVisibility visibility(boolean admin, Predicate<String> mayHide) {
    return new ChangeEventVisibility(
        viewPermissionFilter,
        new Checks(
            context -> admin,
            (context, type) -> mayHide.test(type),
            (type, ids) -> {
              storedIdQueries.add(type);
              return Set.copyOf(ids.stream().filter(stored::contains).toList());
            },
            (context, conversation) -> {
              conversationChecks.add(conversation);
              return conversationReadable.test(conversation);
            },
            repositories::get));
  }

  private void permitSnapshotsIn(String entityType, UUID domainId) {
    when(viewPermissionFilter.isPermitted(
            eq(securityContext), eq(entityType), eq(VIEW_BASIC), any()))
        .thenAnswer(
            invocation -> {
              final ResourceContextInterface context = invocation.getArgument(3);
              return context.getDomains().stream().anyMatch(d -> domainId.equals(d.getId()));
            });
  }

  private List<EntityReference> checkedReferences() {
    @SuppressWarnings("unchecked")
    final ArgumentCaptor<List<EntityReference>> captor = ArgumentCaptor.forClass(List.class);
    verify(viewPermissionFilter).viewableIds(eq(securityContext), captor.capture());
    return captor.getValue();
  }

  private List<String> checkedTypes() {
    return checkedReferences().stream().map(EntityReference::getType).distinct().toList();
  }

  private static EntityRepository<?> repository(String entityType) {
    final EntityRepository<?> repository = mock(EntityRepository.class);
    when(repository.getEntityType()).thenReturn(entityType);
    return repository;
  }

  private void registerClass(String entityType, Class<? extends EntityInterface<?>> entityClass) {
    previousClasses.put(entityType, EntityInterface.ENTITY_TYPE_TO_CLASS_MAP.get(entityType));
    EntityInterface.ENTITY_TYPE_TO_CLASS_MAP.put(entityType, entityClass);
  }

  private static ChangeEvent conversationEvent(String aboutType) {
    final UUID id = UUID.randomUUID();
    final EntityReference about =
        new EntityReference().withId(UUID.randomUUID()).withType(aboutType);
    return event(id, Entity.CONVERSATION, EventType.ENTITY_CREATED)
        .withEntity(new Conversation().withId(id).withEntityRef(about));
  }

  private static ChangeEvent event(UUID id, String entityType, EventType eventType) {
    return new ChangeEvent().withEntityId(id).withEntityType(entityType).withEventType(eventType);
  }
}
