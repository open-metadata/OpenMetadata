/*
 *  Copyright 2026 Collate.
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

import static org.openmetadata.service.Entity.FIELD_DOMAINS;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Function;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.security.policyevaluator.DomainAccessFilter;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

/**
 * Narrows a page of change events for a subject holding {@code DomainOnlyAccessRole}, the same way
 * {@link DomainAccessFilter} narrows entity lists. Each event carries the full entity body, so an
 * event is only returned when its entity is one the subject could read directly (#40424).
 *
 * <p>The entity's domains are taken from the event's body when it has them (those references carry
 * the FQN needed for the sub-domain check), then from the event's domain ids, then from the entity
 * as stored now. When none of these tells us the domains, the event is dropped: returning an
 * unknown entity to a domain-scoped caller is the leak this filter exists to stop. See
 * ADR:2026-12-12-a-domain-scoped-caller-gets-only-the-events-of-entities-it-can-read.
 */
@Slf4j
final class ChangeEventDomainFilter {

  private final SubjectContext subject;
  private final Function<UUID, EntityReference> domainById;
  private final BiFunction<String, UUID, List<EntityReference>> storedDomains;
  // one page often repeats the same few domains, so look each up once
  private final Map<UUID, Optional<EntityReference>> domainCache = new HashMap<>();

  ChangeEventDomainFilter(
      SubjectContext subject,
      Function<UUID, EntityReference> domainById,
      BiFunction<String, UUID, List<EntityReference>> storedDomains) {
    this.subject = subject;
    this.domainById = domainById;
    this.storedDomains = storedDomains;
  }

  static List<ChangeEvent> retainAccessible(List<ChangeEvent> events, SubjectContext subject) {
    if (!DomainAccessFilter.shouldApply(subject)) {
      return events;
    }
    return new ChangeEventDomainFilter(
            subject,
            ChangeEventDomainFilter::lookUpDomain,
            ChangeEventDomainFilter::lookUpStoredDomains)
        .retain(events);
  }

  List<ChangeEvent> retain(List<ChangeEvent> events) {
    List<ChangeEvent> visible = new ArrayList<>();
    for (ChangeEvent event : events) {
      List<EntityReference> domains = domainsOf(event);
      if (domains != null && subject.hasDomains(domains)) {
        visible.add(event);
      }
    }
    return visible;
  }

  /** Returns the entity's domains, an empty list for a domainless entity, or null if unknown. */
  List<EntityReference> domainsOf(ChangeEvent event) {
    List<EntityReference> fromBody = domainsInBody(event.getEntity());
    if (fromBody != null) {
      return fromBody;
    }
    if (event.getDomains() != null) {
      List<EntityReference> resolved = new ArrayList<>();
      for (UUID id : event.getDomains()) {
        Optional<EntityReference> ref =
            domainCache.computeIfAbsent(id, key -> Optional.ofNullable(safeDomain(key)));
        if (ref.isEmpty()) {
          return null; // a domain we can't name can't be checked against the hierarchy
        }
        resolved.add(ref.get());
      }
      return resolved;
    }
    if (event.getEntityType() == null || event.getEntityId() == null) {
      return null;
    }
    try {
      return storedDomains.apply(event.getEntityType(), event.getEntityId());
    } catch (Exception e) {
      LOG.debug(
          "Dropping event {} for a domain-scoped caller: domains of {} {} unknown",
          event.getId(),
          event.getEntityType(),
          event.getEntityId(),
          e);
      return null;
    }
  }

  // Only trust the body when every domain reference in it has an FQN.
  private static List<EntityReference> domainsInBody(Object body) {
    if (body == null) {
      return null;
    }
    JsonNode node;
    try {
      node = body instanceof String json ? JsonUtils.readTree(json) : JsonUtils.valueToTree(body);
    } catch (Exception e) {
      return null;
    }
    if (node == null || !node.isObject() || !node.has(FIELD_DOMAINS)) {
      return null;
    }
    List<EntityReference> refs =
        JsonUtils.convertValue(
            node.get(FIELD_DOMAINS), new TypeReference<List<EntityReference>>() {});
    if (refs == null) {
      return List.of();
    }
    for (EntityReference ref : refs) {
      if (ref == null || ref.getFullyQualifiedName() == null) {
        return null;
      }
    }
    return refs;
  }

  private EntityReference safeDomain(UUID id) {
    try {
      return domainById.apply(id);
    } catch (Exception e) {
      return null;
    }
  }

  private static EntityReference lookUpDomain(UUID id) {
    return Entity.getEntityReferenceById(Entity.DOMAIN, id, Include.ALL);
  }

  private static List<EntityReference> lookUpStoredDomains(String entityType, UUID id) {
    EntityRepository<? extends EntityInterface<?>> repository =
        Entity.getEntityRepository(entityType);
    if (!repository.isSupportsDomains()) {
      return List.of(); // this type never carries a domain, so it is visible to every domain
    }
    EntityInterface<?> entity = Entity.getEntity(entityType, id, FIELD_DOMAINS, Include.ALL);
    return entity.getDomains() == null ? List.of() : entity.getDomains();
  }
}
