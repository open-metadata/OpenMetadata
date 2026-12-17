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

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.service.Entity.CONVERSATION;
import static org.openmetadata.service.Entity.DOMAIN;

import jakarta.ws.rs.core.SecurityContext;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.feed.Conversation;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.DefaultAuthorizer;
import org.openmetadata.service.security.ViewPermissionFilter;
import org.openmetadata.service.security.policyevaluator.ConversationResourceContext;
import org.openmetadata.service.security.policyevaluator.ResourceContextInterface;

/** Filters change events according to the caller's {@link MetadataOperation#VIEW_BASIC} access. */
@Slf4j
public class ChangeEventVisibility {
  private static final List<MetadataOperation> VIEW_BASIC_ONLY =
      List.of(MetadataOperation.VIEW_BASIC);

  @FunctionalInterface
  interface EntityExistenceChecker {
    boolean exists(String entityType, UUID entityId);
  }

  private final ViewPermissionFilter viewPermissionFilter;
  private final Predicate<SecurityContext> adminCheck;
  private final EntityExistenceChecker existenceChecker;

  public ChangeEventVisibility(Authorizer authorizer) {
    this(
        new ViewPermissionFilter(authorizer),
        sc -> DefaultAuthorizer.getSubjectContext(sc).isAdmin(),
        ChangeEventVisibility::entityExistsInRepository);
  }

  ChangeEventVisibility(
      ViewPermissionFilter viewPermissionFilter,
      Predicate<SecurityContext> adminCheck,
      EntityExistenceChecker existenceChecker) {
    this.viewPermissionFilter = viewPermissionFilter;
    this.adminCheck = adminCheck;
    this.existenceChecker = existenceChecker;
  }

  public boolean isAdmin(SecurityContext securityContext) {
    return adminCheck.test(securityContext);
  }

  public List<ChangeEvent> filter(SecurityContext securityContext, List<ChangeEvent> events) {
    List<ChangeEvent> visible = Collections.emptyList();
    if (!nullOrEmpty(events)) {
      if (isAdmin(securityContext)) {
        visible = events;
      } else {
        Set<UUID> viewableIds =
            viewPermissionFilter.viewableIds(securityContext, collectEntityReferences(events));
        visible = retainVisibleEvents(securityContext, events, viewableIds);
      }
    }
    return visible;
  }

  private List<EntityReference> collectEntityReferences(List<ChangeEvent> events) {
    Set<UUID> seen = new HashSet<>();
    List<EntityReference> refs = new ArrayList<>();
    for (ChangeEvent event : events) {
      if (isBatchCheckable(event) && seen.add(event.getEntityId())) {
        refs.add(new EntityReference().withId(event.getEntityId()).withType(event.getEntityType()));
      }
    }
    return refs;
  }

  private static boolean isBatchCheckable(ChangeEvent event) {
    return event != null
        && event.getEntityId() != null
        && !nullOrEmpty(event.getEntityType())
        && !CONVERSATION.equalsIgnoreCase(event.getEntityType());
  }

  private List<ChangeEvent> retainVisibleEvents(
      SecurityContext securityContext, List<ChangeEvent> events, Set<UUID> viewableIds) {
    List<ChangeEvent> visible = new ArrayList<>();
    for (ChangeEvent event : events) {
      if (isEventVisible(securityContext, event, viewableIds)) {
        visible.add(event);
      }
    }
    return visible;
  }

  private boolean isEventVisible(
      SecurityContext securityContext, ChangeEvent event, Set<UUID> viewableIds) {
    boolean visible = false;
    if (event != null && event.getEntityId() != null && !nullOrEmpty(event.getEntityType())) {
      if (CONVERSATION.equalsIgnoreCase(event.getEntityType())) {
        visible = isConversationVisible(securityContext, event);
      } else if (viewableIds.contains(event.getEntityId())) {
        visible = true;
      } else if (event.getEventType() == EventType.ENTITY_DELETED) {
        visible = isHardDeletedEventVisible(securityContext, event);
      }
    }
    return visible;
  }

  private boolean isConversationVisible(SecurityContext securityContext, ChangeEvent event) {
    boolean visible = false;
    if (event.getEntity() != null) {
      try {
        Conversation conversation =
            JsonUtils.readOrConvertValueLenient(event.getEntity(), Conversation.class);
        visible =
            conversation != null
                && viewPermissionFilter.isPermitted(
                    securityContext,
                    CONVERSATION,
                    VIEW_BASIC_ONLY,
                    new ConversationResourceContext(conversation));
      } catch (Exception e) {
        LOG.warn("Failed to authorize conversation change event {}", event.getEntityId(), e);
        visible = false;
      }
    }
    return visible;
  }

  private boolean isHardDeletedEventVisible(SecurityContext securityContext, ChangeEvent event) {
    boolean visible = false;
    if (!existenceChecker.exists(event.getEntityType(), event.getEntityId())) {
      ResourceContextInterface snapshotContext = snapshotResourceContext(event);
      visible =
          snapshotContext != null
              && viewPermissionFilter.isPermitted(
                  securityContext, event.getEntityType(), VIEW_BASIC_ONLY, snapshotContext);
    }
    return visible;
  }

  private ResourceContextInterface snapshotResourceContext(ChangeEvent event) {
    ResourceContextInterface context = null;
    Class<? extends EntityInterface<?>> entityClass =
        Entity.getEntityClassFromType(event.getEntityType());
    if (entityClass != null && event.getEntity() != null) {
      try {
        EntityInterface<?> entity =
            JsonUtils.readOrConvertValueLenient(event.getEntity(), entityClass);
        if (entity != null) {
          context =
              new SnapshotResourceContext(
                  event.getEntityType(),
                  entity,
                  resolveDomains(event, entity),
                  resolveTags(event.getEntityType(), entity));
        }
      } catch (Exception e) {
        LOG.warn(
            "Failed to parse deleted snapshot for {} {}",
            event.getEntityType(),
            event.getEntityId(),
            e);
        context = null;
      }
    }
    return context;
  }

  private static List<EntityReference> resolveDomains(
      ChangeEvent event, EntityInterface<?> entity) {
    List<EntityReference> domains;
    if (!nullOrEmpty(entity.getDomains())) {
      domains = entity.getDomains();
    } else if (!nullOrEmpty(event.getDomains())) {
      domains =
          event.getDomains().stream()
              .filter(Objects::nonNull)
              .map(id -> new EntityReference().withId(id).withType(DOMAIN))
              .toList();
    } else {
      domains = Collections.emptyList();
    }
    return domains;
  }

  private static List<TagLabel> resolveTags(String entityType, EntityInterface<?> entity) {
    EntityRepository<? extends EntityInterface<?>> repository = lookupRepository(entityType);
    return repository != null
        ? listOrEmpty(repository.getAllTags(entity))
        : listOrEmpty(entity.getTags());
  }

  private static boolean entityExistsInRepository(String entityType, UUID entityId) {
    boolean exists = false;
    EntityRepository<? extends EntityInterface<?>> repository = lookupRepository(entityType);
    if (repository != null) {
      try {
        repository.find(entityId, Include.ALL);
        exists = true;
      } catch (EntityNotFoundException ignored) {
        exists = false;
      } catch (Exception e) {
        LOG.warn("Unable to verify entity presence for {} {}", entityType, entityId, e);
        exists = true;
      }
    }
    return exists;
  }

  private static EntityRepository<? extends EntityInterface<?>> lookupRepository(
      String entityType) {
    EntityRepository<? extends EntityInterface<?>> repository = null;
    try {
      repository = Entity.getEntityRepository(entityType);
    } catch (EntityNotFoundException ignored) {
      repository = null;
    }
    return repository;
  }

  private record SnapshotResourceContext(
      String resource,
      EntityInterface<?> entity,
      List<EntityReference> domains,
      List<TagLabel> tags)
      implements ResourceContextInterface {
    @Override
    public String getResource() {
      return resource;
    }

    @Override
    public List<EntityReference> getOwners() {
      return listOrEmpty(entity.getOwners());
    }

    @Override
    public List<TagLabel> getTags() {
      return tags;
    }

    @Override
    public EntityInterface<?> getEntity() {
      return entity;
    }

    @Override
    public List<EntityReference> getDomains() {
      return domains;
    }
  }
}
