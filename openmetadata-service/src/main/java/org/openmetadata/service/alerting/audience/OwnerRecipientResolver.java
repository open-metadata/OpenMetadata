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

package org.openmetadata.service.alerting.audience;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.SubscriptionAction;
import org.openmetadata.schema.entity.events.SubscriptionDestination;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.Entity;
import org.openmetadata.service.alerting.matching.AlertsRuleEvaluator;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.util.EntityUtil.RelationIncludes;

/**
 * Resolves the owners of an entity, users and teams, as recipients. Fetching an entity with the
 * "owners" field resolves inherited ownership, which test cases rely on. A conversation or a task
 * has no owners of its own: its owners are its creator, unless a bot, and the owners of the entity
 * it is about.
 */
public class OwnerRecipientResolver implements RecipientResolutionStrategy {
  private static final String TASK_FIELDS = "about,createdBy";

  /**
   * Reads the stored entity with {@link Include#ALL} so a soft-deleted subject is still found
   * (alerts are evaluated asynchronously, after the entity may have been deleted) while its owners
   * are resolved with {@link Include#NON_DELETED}, mirroring {@link
   * AlertsRuleEvaluator}'s deleted-tolerant subject read (issue #29674).
   */
  private static final RelationIncludes DELETED_TOLERANT_OWNERS =
      new RelationIncludes(Include.ALL, Map.of(Entity.FIELD_OWNERS, Include.NON_DELETED));

  private final UserRecipientResolver users;
  private final TeamRecipientResolver teams;

  public OwnerRecipientResolver(UserRecipientResolver users, TeamRecipientResolver teams) {
    this.users = users;
    this.teams = teams;
  }

  @Override
  public Recipients resolve(
      ChangeEvent event,
      SubscriptionAction action,
      SubscriptionDestination destination,
      AddressDirectory directory) {
    String what = "the " + event.getEntityType() + " of event " + event.getId();
    return switch (typeOf(event.getEntityType())) {
      case Entity.CONVERSATION -> Recipients.from(
          Lookup.of(what, () -> AlertsRuleEvaluator.getConversation(event)),
          conversation ->
              ofActivity(conversation.getCreatedBy(), conversation.getEntityRef(), directory));
      case Entity.TASK -> Recipients.from(
          Lookup.of(what, () -> AlertsRuleEvaluator.getTask(event)),
          task -> ofActivity(task.getCreatedBy(), task.getAbout(), directory));
      default -> Recipients.from(
          Lookup.of(what, () -> AlertsRuleEvaluator.getEntity(event)),
          entity -> of(ownersOf(entity, event.getEntityType()), directory));
    };
  }

  @Override
  public Recipients resolve(
      UUID entityId,
      String entityType,
      SubscriptionAction action,
      SubscriptionDestination destination,
      AddressDirectory directory) {
    String what = entityType + " " + entityId;
    return switch (typeOf(entityType)) {
      case Entity.CONVERSATION -> Recipients.from(
          Lookup.of(what, () -> Entity.getConversationRepository().getEventPayload(entityId)),
          conversation ->
              ofActivity(conversation.getCreatedBy(), conversation.getEntityRef(), directory));
      case Entity.TASK -> Recipients.from(
          Lookup.of(
              what,
              () ->
                  Entity.<Task>getEntity(Entity.TASK, entityId, TASK_FIELDS, Include.NON_DELETED)),
          task -> ofActivity(task.getCreatedBy(), task.getAbout(), directory));
      default -> Recipients.from(stored(entityType, entityId), entity -> of(entity, directory));
    };
  }

  private Recipients ofActivity(
      EntityReference creator, EntityReference subject, AddressDirectory directory) {
    Recipients ofCreator =
        creator == null
            ? Recipients.none()
            : users.resolvePeople(List.of(creator.getId()), directory);
    Recipients ofSubject =
        subject == null
            ? Recipients.none()
            : Recipients.from(
                stored(subject.getType(), subject.getId()), entity -> of(entity, directory));
    return ofCreator.and(ofSubject);
  }

  private Recipients of(EntityInterface<?> entity, AddressDirectory directory) {
    return of(entity.getOwners(), directory);
  }

  private Recipients of(List<EntityReference> owners, AddressDirectory directory) {
    return Principals.of(owners, users, teams, directory);
  }

  /**
   * The owners an event's payload entity carries, falling back to the store when it carries none.
   * Owners are a relationship, stripped from the stored JSON, so a payload built from a bare store
   * read — follow, vote, and bulk-asset change events — has {@code owners = null}. Mirrors {@link
   * AlertsRuleEvaluator}'s owner resolution: the store read is deleted-tolerant so a delete event,
   * which the payload-based strategy serves, does not break.
   */
  private static List<EntityReference> ownersOf(EntityInterface<?> entity, String entityType) {
    List<EntityReference> owners = entity.getOwners();
    if (nullOrEmpty(owners) && supportsOwners(entityType)) {
      EntityInterface<?> stored =
          Entity.getEntityOrNull(
              entityType, entity.getId(), Entity.FIELD_OWNERS, DELETED_TOLERANT_OWNERS);
      if (stored != null) {
        owners = stored.getOwners();
      }
    }
    return owners;
  }

  private static boolean supportsOwners(String entityType) {
    if (entityType == null) {
      return false;
    }
    try {
      return Entity.getEntityRepository(entityType).isSupportsOwners();
    } catch (EntityNotFoundException e) {
      return false;
    }
  }

  private static Lookup<EntityInterface<?>> stored(String entityType, UUID entityId) {
    return Lookup.of(
        entityType + " " + entityId,
        () -> Entity.getEntity(entityType, entityId, "owners", Include.NON_DELETED));
  }

  private static String typeOf(String entityType) {
    return entityType == null ? "" : entityType.toLowerCase(Locale.ROOT);
  }

  @Override
  public SubscriptionDestination.SubscriptionCategory getCategory() {
    return SubscriptionDestination.SubscriptionCategory.OWNERS;
  }
}
