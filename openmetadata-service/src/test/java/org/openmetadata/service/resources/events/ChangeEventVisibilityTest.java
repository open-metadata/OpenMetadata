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
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.feed.Conversation;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.service.Entity;
import org.openmetadata.service.security.ViewPermissionFilter;
import org.openmetadata.service.security.policyevaluator.ConversationResourceContext;
import org.openmetadata.service.security.policyevaluator.ResourceContextInterface;

class ChangeEventVisibilityTest {
  private ViewPermissionFilter viewPermissionFilter;
  private SecurityContext securityContext;
  private Class<? extends EntityInterface<?>> previousTableClass;

  @BeforeEach
  void setUp() {
    viewPermissionFilter = mock(ViewPermissionFilter.class);
    securityContext = mock(SecurityContext.class);
    previousTableClass = EntityInterface.ENTITY_TYPE_TO_CLASS_MAP.get(Entity.TABLE);
    EntityInterface.ENTITY_TYPE_TO_CLASS_MAP.put(Entity.TABLE, Table.class);
  }

  @AfterEach
  void tearDown() {
    if (previousTableClass == null) {
      EntityInterface.ENTITY_TYPE_TO_CLASS_MAP.remove(Entity.TABLE);
    } else {
      EntityInterface.ENTITY_TYPE_TO_CLASS_MAP.put(Entity.TABLE, previousTableClass);
    }
  }

  @Test
  void adminCallerBypassesFiltering() {
    ChangeEventVisibility visibility =
        new ChangeEventVisibility(viewPermissionFilter, sc -> true, (t, id) -> false);
    ChangeEvent event = event(UUID.randomUUID(), Entity.TABLE, EventType.ENTITY_UPDATED);

    List<ChangeEvent> result = visibility.filter(securityContext, List.of(event));

    assertEquals(List.of(event), result);
    verifyNoInteractions(viewPermissionFilter);
  }

  @Test
  void nullOrEmptyInputReturnsEmptyList() {
    ChangeEventVisibility visibility =
        new ChangeEventVisibility(viewPermissionFilter, sc -> false, (t, id) -> false);

    assertTrue(visibility.filter(securityContext, null).isEmpty());
    assertTrue(visibility.filter(securityContext, List.of()).isEmpty());
    verifyNoInteractions(viewPermissionFilter);
  }

  @Test
  void nonAdminRetainsOnlyViewableEntitiesAndDeduplicatesRefs() {
    UUID allowedId = UUID.randomUUID();
    UUID deniedId = UUID.randomUUID();
    ChangeEvent allowedCreated = event(allowedId, Entity.TABLE, EventType.ENTITY_CREATED);
    ChangeEvent allowedUpdated = event(allowedId, Entity.TABLE, EventType.ENTITY_UPDATED);
    ChangeEvent deniedUpdated = event(deniedId, Entity.TABLE, EventType.ENTITY_UPDATED);
    ChangeEvent missingEntityId =
        new ChangeEvent().withEntityType(Entity.TABLE).withEventType(EventType.ENTITY_UPDATED);
    ChangeEvent missingEntityType =
        new ChangeEvent().withEntityId(UUID.randomUUID()).withEventType(EventType.ENTITY_UPDATED);

    when(viewPermissionFilter.viewableIds(eq(securityContext), anyList()))
        .thenReturn(Set.of(allowedId));

    ChangeEventVisibility visibility =
        new ChangeEventVisibility(viewPermissionFilter, sc -> false, (t, id) -> true);
    List<ChangeEvent> result =
        visibility.filter(
            securityContext,
            List.of(
                allowedCreated, allowedUpdated, deniedUpdated, missingEntityId, missingEntityType));

    assertEquals(List.of(allowedCreated, allowedUpdated), result);
    @SuppressWarnings("unchecked")
    ArgumentCaptor<List<EntityReference>> refsCaptor = ArgumentCaptor.forClass(List.class);
    verify(viewPermissionFilter).viewableIds(eq(securityContext), refsCaptor.capture());
    assertEquals(2, refsCaptor.getValue().size());
  }

  @Test
  void conversationEventsUseConversationResourceContextAndFailClosed() {
    UUID allowedId = UUID.randomUUID();
    UUID deniedId = UUID.randomUUID();
    UUID malformedId = UUID.randomUUID();

    ChangeEvent allowedConv =
        event(allowedId, Entity.CONVERSATION, EventType.ENTITY_CREATED)
            .withEntity(new Conversation().withId(allowedId).withAbout("<#E::table::t1>"));
    ChangeEvent deniedConv =
        event(deniedId, Entity.CONVERSATION, EventType.ENTITY_CREATED)
            .withEntity(new Conversation().withId(deniedId).withAbout("<#E::table::t2>"));
    ChangeEvent missingPayload = event(malformedId, Entity.CONVERSATION, EventType.ENTITY_CREATED);

    when(viewPermissionFilter.viewableIds(eq(securityContext), anyList())).thenReturn(Set.of());
    when(viewPermissionFilter.isPermitted(
            eq(securityContext),
            eq(Entity.CONVERSATION),
            eq(List.of(MetadataOperation.VIEW_BASIC)),
            any(ResourceContextInterface.class)))
        .thenAnswer(
            invocation -> {
              ResourceContextInterface ctx = invocation.getArgument(3);
              Conversation c = ((ConversationResourceContext) ctx).conversation();
              return c != null && allowedId.equals(c.getId());
            });

    ChangeEventVisibility visibility =
        new ChangeEventVisibility(viewPermissionFilter, sc -> false, (t, id) -> true);
    List<ChangeEvent> result =
        visibility.filter(securityContext, List.of(allowedConv, deniedConv, missingPayload));

    assertEquals(List.of(allowedConv), result);
  }

  @Test
  void hardDeletedEventEvaluatesSnapshotOnlyWhenAbsentFromRepository() {
    UUID deletedAllowedId = UUID.randomUUID();
    UUID liveDeniedId = UUID.randomUUID();
    UUID domainAId = UUID.randomUUID();
    UUID domainBId = UUID.randomUUID();
    EntityReference serviceRef =
        new EntityReference().withId(UUID.randomUUID()).withType(Entity.DATABASE_SERVICE);
    EntityReference ownerRef =
        new EntityReference().withId(UUID.randomUUID()).withType(Entity.USER);
    TagLabel tag = new TagLabel().withTagFQN("Tier.Tier1");

    Table deletedTable =
        new Table()
            .withId(deletedAllowedId)
            .withName("t_a")
            .withService(serviceRef)
            .withOwners(List.of(ownerRef))
            .withTags(List.of(tag));
    Table liveDeniedTable =
        new Table()
            .withId(liveDeniedId)
            .withName("t_b")
            .withDomains(List.of(new EntityReference().withId(domainBId).withType(Entity.DOMAIN)));

    ChangeEvent deletedAllowed =
        event(deletedAllowedId, Entity.TABLE, EventType.ENTITY_DELETED)
            .withDomains(List.of(domainAId))
            .withEntity(deletedTable);
    ChangeEvent liveDenied =
        event(liveDeniedId, Entity.TABLE, EventType.ENTITY_DELETED).withEntity(liveDeniedTable);
    ChangeEvent emptySnapshotDeleted =
        event(UUID.randomUUID(), Entity.TABLE, EventType.ENTITY_DELETED)
            .withDomains(List.of(domainAId));

    when(viewPermissionFilter.viewableIds(eq(securityContext), anyList())).thenReturn(Set.of());
    when(viewPermissionFilter.isPermitted(
            eq(securityContext),
            eq(Entity.TABLE),
            eq(List.of(MetadataOperation.VIEW_BASIC)),
            any(ResourceContextInterface.class)))
        .thenAnswer(
            invocation -> {
              ResourceContextInterface ctx = invocation.getArgument(3);
              return ctx.getDomains().stream().anyMatch(d -> domainAId.equals(d.getId()))
                  && ctx.getOwners().equals(List.of(ownerRef))
                  && ctx.getTags().equals(List.of(tag))
                  && serviceRef.equals(ctx.getServiceReference());
            });

    ChangeEventVisibility visibility =
        new ChangeEventVisibility(
            viewPermissionFilter, sc -> false, (type, id) -> liveDeniedId.equals(id));
    List<ChangeEvent> result =
        visibility.filter(
            securityContext, List.of(deletedAllowed, liveDenied, emptySnapshotDeleted));

    assertEquals(List.of(deletedAllowed), result);
  }

  private static ChangeEvent event(UUID id, String entityType, EventType eventType) {
    return new ChangeEvent().withEntityId(id).withEntityType(entityType).withEventType(eventType);
  }
}
