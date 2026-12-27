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
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.jdbi.v3.core.JdbiException;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.feed.Conversation;
import org.openmetadata.schema.exception.JsonParsingException;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.EntityDAO;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.DefaultAuthorizer;
import org.openmetadata.service.security.ViewPermissionFilter;
import org.openmetadata.service.security.policyevaluator.ResourceContext;
import org.openmetadata.service.security.policyevaluator.ResourceContextInterface;
import org.openmetadata.service.security.policyevaluator.RowDecisionGate;

/**
 * Keeps the change events a non-admin caller may read. Events of a type no rule of the caller can
 * refuse are kept unchecked (e.g. a bot granted ViewAll on All); the rest are checked as a read of
 * their entity, and an entity no longer stored is judged on the snapshot its delete event carries
 * (ADR:2026-12-23-the-change-event-feed-returns-only-events-of-entities-the-caller-may-view).
 */
@Slf4j
public class ChangeEventVisibility {
  private static final List<MetadataOperation> VIEW_BASIC_ONLY =
      List.of(MetadataOperation.VIEW_BASIC);

  /** Whether a rule could refuse the caller an entity of the type. */
  @FunctionalInterface
  interface TypeGate {
    boolean mayHide(SecurityContext securityContext, String entityType);
  }

  /** The ids, among those given, whose entity of the type is still stored. */
  @FunctionalInterface
  interface StoredIds {
    Set<UUID> of(String entityType, List<UUID> ids);
  }

  /** Whether the caller may read a conversation, as {@code GET /v1/conversations/{id}} decides. */
  @FunctionalInterface
  interface ConversationAccess {
    boolean canRead(SecurityContext securityContext, Conversation conversation);
  }

  /** What deciding an event needs besides the caller's view of live entities. */
  record Checks(
      Predicate<SecurityContext> isAdmin,
      TypeGate typeGate,
      StoredIds storedIds,
      ConversationAccess conversationAccess,
      Function<String, EntityRepository<?>> repositories) {}

  private final ViewPermissionFilter viewPermissionFilter;
  private final Checks checks;

  public ChangeEventVisibility(Authorizer authorizer) {
    this(new ViewPermissionFilter(authorizer), defaultChecks(authorizer));
  }

  ChangeEventVisibility(ViewPermissionFilter viewPermissionFilter, Checks checks) {
    this.viewPermissionFilter = viewPermissionFilter;
    this.checks = checks;
  }

  private static Checks defaultChecks(Authorizer authorizer) {
    return new Checks(
        securityContext -> DefaultAuthorizer.getSubjectContext(securityContext).isAdmin(),
        (securityContext, entityType) ->
            RowDecisionGate.mayDiffer(
                DefaultAuthorizer.getSubjectContext(securityContext), entityType, VIEW_BASIC_ONLY),
        ChangeEventVisibility::storedIds,
        (securityContext, conversation) ->
            Entity.getConversationRepository().canRead(securityContext, authorizer, conversation),
        ChangeEventVisibility::lookupRepository);
  }

  public boolean isAdmin(SecurityContext securityContext) {
    return checks.isAdmin().test(securityContext);
  }

  public List<ChangeEvent> filter(SecurityContext securityContext, List<ChangeEvent> events) {
    final List<ChangeEvent> given = listOrEmpty(events);
    return given.isEmpty() || isAdmin(securityContext)
        ? given
        : retainReadable(securityContext, given);
  }

  private List<ChangeEvent> retainReadable(
      SecurityContext securityContext, List<ChangeEvent> events) {
    final Predicate<String> mayHide = typesThatMayHide(securityContext);
    final List<ChangeEvent> wellFormed =
        events.stream().filter(ChangeEventVisibility::isWellFormed).toList();
    final List<ChangeEvent> entityChecked =
        wellFormed.stream()
            .filter(event -> !isConversation(event) && mayHide.test(event.getEntityType()))
            // A type with no repository cannot be checked, so its events are left out unchecked.
            .filter(event -> checks.repositories().apply(event.getEntityType()) != null)
            .toList();
    final Set<ChangeEvent> readable = readableOfChecked(securityContext, entityChecked);
    return wellFormed.stream()
        .filter(event -> isKept(securityContext, event, mayHide, readable))
        .toList();
  }

  private boolean isKept(
      SecurityContext securityContext,
      ChangeEvent event,
      Predicate<String> mayHide,
      Set<ChangeEvent> readable) {
    final boolean kept;
    if (isConversation(event)) {
      kept = isConversationReadable(securityContext, event, mayHide);
    } else {
      kept = !mayHide.test(event.getEntityType()) || readable.contains(event);
    }
    return kept;
  }

  /** One answer per type for the whole page, as other mixed listings ask it. */
  private Predicate<String> typesThatMayHide(SecurityContext securityContext) {
    final Map<String, Boolean> byType = new HashMap<>();
    return type ->
        byType.computeIfAbsent(type, key -> checks.typeGate().mayHide(securityContext, key));
  }

  /**
   * The events, of those whose type a rule could refuse, the caller may read: the entity is live
   * and viewable, or it is no longer stored and its snapshot is viewable. A live entity the caller
   * may not view is never judged on a snapshot.
   */
  private Set<ChangeEvent> readableOfChecked(
      SecurityContext securityContext, List<ChangeEvent> events) {
    final Set<ChangeEvent> readable = Collections.newSetFromMap(new IdentityHashMap<>());
    if (!events.isEmpty()) {
      final Set<UUID> viewable =
          viewPermissionFilter.viewableIds(securityContext, references(events));
      final List<ChangeEvent> deletesNotViewable =
          events.stream()
              .filter(event -> event.getEventType() == EventType.ENTITY_DELETED)
              .filter(event -> !viewable.contains(event.getEntityId()))
              .toList();
      final Map<String, Set<UUID>> stored = storedByType(deletesNotViewable);
      events.stream()
          .filter(
              event ->
                  viewable.contains(event.getEntityId())
                      || isSnapshotReadable(securityContext, event, stored))
          .forEach(readable::add);
    }
    return readable;
  }

  private static List<EntityReference> references(List<ChangeEvent> events) {
    return events.stream()
        .map(
            event ->
                new EntityReference().withId(event.getEntityId()).withType(event.getEntityType()))
        .filter(distinctBy(EntityReference::getId))
        .toList();
  }

  /** One existence query per type, not one per event. */
  private Map<String, Set<UUID>> storedByType(List<ChangeEvent> events) {
    final Map<String, List<UUID>> idsByType =
        events.stream()
            .collect(
                Collectors.groupingBy(
                    ChangeEvent::getEntityType,
                    Collectors.mapping(ChangeEvent::getEntityId, Collectors.toList())));
    final Map<String, Set<UUID>> stored = new HashMap<>();
    idsByType.forEach(
        (type, ids) -> stored.put(type, checks.storedIds().of(type, List.copyOf(Set.copyOf(ids)))));
    return stored;
  }

  private boolean isSnapshotReadable(
      SecurityContext securityContext, ChangeEvent event, Map<String, Set<UUID>> stored) {
    // Only a hard delete's copy is loaded with domains, owners and tags; an earlier event may
    // carry none (e.g. a follow or vote event), so it is not judged on its own copy.
    final boolean absent =
        event.getEventType() == EventType.ENTITY_DELETED
            && !stored.getOrDefault(event.getEntityType(), Set.of()).contains(event.getEntityId());
    final ResourceContextInterface snapshot = absent ? snapshotContext(event) : null;
    return snapshot != null
        && viewPermissionFilter.isPermitted(
            securityContext, event.getEntityType(), VIEW_BASIC_ONLY, snapshot);
  }

  /**
   * A conversation is read as its own endpoint reads it, which also needs the entity it is about.
   * Neither check runs when no rule could refuse the conversation or its subject.
   */
  private boolean isConversationReadable(
      SecurityContext securityContext, ChangeEvent event, Predicate<String> mayHide) {
    final Conversation conversation = parse(event, Conversation.class);
    final EntityReference about = conversation == null ? null : conversation.getEntityRef();
    final boolean unchecked =
        conversation != null
            && !mayHide.test(CONVERSATION)
            && (about == null || about.getType() == null || !mayHide.test(about.getType()));
    return unchecked || (conversation != null && canRead(securityContext, conversation));
  }

  // A row whose check fails is hidden, not the whole page, as ViewPermissionFilter does.
  private boolean canRead(SecurityContext securityContext, Conversation conversation) {
    boolean readable = false;
    try {
      readable = checks.conversationAccess().canRead(securityContext, conversation);
    } catch (RuntimeException e) {
      LOG.debug("Hiding conversation change event {}: {}", conversation.getId(), e.getMessage());
    }
    return readable;
  }

  private ResourceContextInterface snapshotContext(ChangeEvent event) {
    final EntityRepository<?> repository = checks.repositories().apply(event.getEntityType());
    final Class<? extends EntityInterface<?>> entityClass =
        Entity.getEntityClassFromType(event.getEntityType());
    final EntityInterface<?> entity = entityClass == null ? null : parse(event, entityClass);
    return repository == null || entity == null
        ? null
        : SnapshotContext.of(event.getEntityType(), withEventDomains(entity, event), repository);
  }

  /** The event's domains stand in for a snapshot written without them. */
  private static EntityInterface<?> withEventDomains(EntityInterface<?> entity, ChangeEvent event) {
    if (nullOrEmpty(entity.getDomains()) && !nullOrEmpty(event.getDomains())) {
      entity.setDomains(
          event.getDomains().stream()
              .filter(Objects::nonNull)
              .map(id -> new EntityReference().withId(id).withType(DOMAIN))
              .toList());
    }
    return entity;
  }

  private static <E> E parse(ChangeEvent event, Class<E> type) {
    E parsed = null;
    if (event.getEntity() != null) {
      try {
        parsed = JsonUtils.readOrConvertValueLenient(event.getEntity(), type);
      } catch (JsonParsingException | IllegalArgumentException e) {
        LOG.warn(
            "Unreadable {} payload in change event {}", type.getSimpleName(), event.getId(), e);
      }
    }
    return parsed;
  }

  private static boolean isWellFormed(ChangeEvent event) {
    return event != null && event.getEntityId() != null && !nullOrEmpty(event.getEntityType());
  }

  private static boolean isConversation(ChangeEvent event) {
    return CONVERSATION.equalsIgnoreCase(event.getEntityType());
  }

  private static <T, K> Predicate<T> distinctBy(Function<T, K> key) {
    final Set<K> seen = new HashSet<>();
    return item -> seen.add(key.apply(item));
  }

  /**
   * Ids still stored. A failed lookup counts every id as stored, so the event is hidden rather than
   * judged on a snapshot of an entity that may still exist.
   */
  private static Set<UUID> storedIds(String entityType, List<UUID> ids) {
    final EntityRepository<?> repository = lookupRepository(entityType);
    Set<UUID> stored = Set.of();
    if (repository != null) {
      final EntityDAO<?> dao = repository.getDao();
      try {
        stored =
            dao
                .findExistingIds(dao.getTableName(), ids.stream().map(UUID::toString).toList())
                .stream()
                .map(UUID::fromString)
                .collect(Collectors.toSet());
      } catch (JdbiException e) {
        LOG.warn("Existence check failed for {} change events; hiding them", entityType, e);
        stored = Set.copyOf(ids);
      }
    }
    return stored;
  }

  private static EntityRepository<?> lookupRepository(String entityType) {
    EntityRepository<?> repository = null;
    try {
      repository = Entity.getEntityRepository(entityType);
    } catch (EntityNotFoundException e) {
      LOG.debug("No entity repository for change event type {}", entityType);
    }
    return repository;
  }

  /**
   * An entity no longer stored, judged as a read of it is (a domain is its own domain, a service its
   * own service, a data contract takes its governed entity's domains) but on the tags its snapshot
   * carries, since the stored tags went with the entity.
   */
  static final class SnapshotContext<T extends EntityInterface<?>> extends ResourceContext<T> {
    private final EntityRepository<T> repository;

    private SnapshotContext(String resource, T entity, EntityRepository<T> repository) {
      super(resource, entity, repository);
      this.repository = repository;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    static ResourceContextInterface of(
        String resource, EntityInterface<?> entity, EntityRepository<?> repository) {
      return new SnapshotContext(resource, entity, repository);
    }

    @Override
    public List<TagLabel> getTags() {
      return listOrEmpty(repository.getAllTags(getEntity()));
    }
  }
}
