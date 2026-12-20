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

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.service.Entity.FIELD_DOMAINS;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Function;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.data.DataContract;
import org.openmetadata.schema.exception.JsonParsingException;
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
 * <p>The domains recorded with the event (in its body, else its domain ids) are resolved by id to
 * their current names, so a renamed domain still matches the subject's domains. With nothing
 * recorded, the entity as stored now decides. A domain and a data contract are always decided the
 * way a direct read decides them: a domain by itself, a contract by the entity it governs. When
 * the domains can't be told, the event is dropped: returning an unknown entity to a domain-scoped
 * caller is the leak this filter exists to stop. See
 * ADR:2026-12-12-a-domain-scoped-caller-gets-only-the-events-of-entities-it-can-read.
 */
@Slf4j
final class ChangeEventDomainFilter {

  private static final int DOMAIN_CACHE_SIZE = 256;
  private static final TypeReference<List<EntityReference>> DOMAIN_REFS = new TypeReference<>() {};

  private final SubjectContext subject;
  private final Function<UUID, EntityReference> domainById;
  private final BiFunction<String, UUID, List<EntityReference>> storedDomains;
  // one page often repeats the same few domains, so look each up once
  private final Cache<UUID, Optional<EntityReference>> domainCache =
      Caffeine.newBuilder().maximumSize(DOMAIN_CACHE_SIZE).build();

  ChangeEventDomainFilter(
      SubjectContext subject,
      Function<UUID, EntityReference> domainById,
      BiFunction<String, UUID, List<EntityReference>> storedDomains) {
    this.subject = subject;
    this.domainById = domainById;
    this.storedDomains = storedDomains;
  }

  static List<ChangeEvent> retainAccessible(List<ChangeEvent> events, SubjectContext subject) {
    return DomainAccessFilter.shouldApply(subject)
        ? new ChangeEventDomainFilter(
                subject,
                ChangeEventDomainFilter::lookUpDomain,
                ChangeEventDomainFilter::lookUpStoredDomains)
            .retain(events)
        : events;
  }

  List<ChangeEvent> retain(List<ChangeEvent> events) {
    return events.stream().filter(this::isVisible).toList();
  }

  /** Returns the entity's current domains, an empty list for a domainless entity, or null. */
  List<EntityReference> domainsOf(ChangeEvent event) {
    final List<EntityReference> recorded =
        isDecidedByStoredEntity(event.getEntityType()) ? null : recordedDomains(event);
    return recorded != null ? currentDomains(recorded) : storedDomainsOf(event);
  }

  private boolean isVisible(ChangeEvent event) {
    final List<EntityReference> domains = domainsOf(event);
    return domains != null && subject.hasDomains(domains);
  }

  // A domain's or a contract's own body never names the domain a direct read checks.
  private static boolean isDecidedByStoredEntity(String entityType) {
    return Entity.DOMAIN.equals(entityType) || Entity.DATA_CONTRACT.equals(entityType);
  }

  private static List<EntityReference> recordedDomains(ChangeEvent event) {
    final List<EntityReference> fromBody = domainsInBody(event.getEntity());
    return fromBody != null ? fromBody : domainsFromIds(event.getDomains());
  }

  private static List<EntityReference> domainsFromIds(List<UUID> ids) {
    return ids == null
        ? null
        : ids.stream().map(id -> new EntityReference().withId(id).withType(Entity.DOMAIN)).toList();
  }

  private static List<EntityReference> domainsInBody(Object body) {
    final JsonNode node = bodyAsTree(body);
    return node != null && node.isObject() && node.has(FIELD_DOMAINS)
        ? readDomains(node.get(FIELD_DOMAINS))
        : null;
  }

  private static JsonNode bodyAsTree(Object body) {
    JsonNode node;
    try {
      node = body instanceof String json ? JsonUtils.readTree(json) : JsonUtils.valueToTree(body);
    } catch (JsonParsingException | IllegalArgumentException e) {
      LOG.debug("Change event body could not be read for its domains", e);
      node = null;
    }
    return node;
  }

  // An explicit null records nothing, so the event's domain ids or the stored entity decide.
  private static List<EntityReference> readDomains(JsonNode domains) {
    List<EntityReference> refs = null;
    if (domains != null && !domains.isNull()) {
      try {
        refs = listOrEmpty(JsonUtils.convertValue(domains, DOMAIN_REFS));
      } catch (IllegalArgumentException e) {
        LOG.debug("Change event body has unreadable domains", e);
      }
    }
    return refs;
  }

  // Null when any recorded domain can't be named, since it can't be checked against the hierarchy.
  private List<EntityReference> currentDomains(List<EntityReference> recorded) {
    final List<EntityReference> current = recorded.stream().map(this::currentDomain).toList();
    return current.contains(null) ? null : current;
  }

  // A renamed domain keeps its id, and the subject's domains carry the current name.
  private EntityReference currentDomain(EntityReference recorded) {
    EntityReference current;
    if (recorded == null) {
      current = null;
    } else if (recorded.getId() != null) {
      current =
          domainCache.get(recorded.getId(), id -> Optional.ofNullable(safeDomain(id))).orElse(null);
    } else {
      current = recorded.getFullyQualifiedName() == null ? null : recorded;
    }
    return current;
  }

  private EntityReference safeDomain(UUID id) {
    EntityReference domain;
    try {
      domain = domainById.apply(id);
    } catch (RuntimeException e) {
      // one unreadable event is dropped rather than failing the whole page
      LOG.debug("Domain {} of a change event could not be looked up", id, e);
      domain = null;
    }
    return domain;
  }

  private List<EntityReference> storedDomainsOf(ChangeEvent event) {
    List<EntityReference> domains = null;
    if (event.getEntityType() != null && event.getEntityId() != null) {
      try {
        domains = storedDomains.apply(event.getEntityType(), event.getEntityId());
      } catch (RuntimeException e) {
        // one unreadable event is dropped rather than failing the whole page
        LOG.debug(
            "Dropping event {} for a domain-scoped caller: domains of {} {} unknown",
            event.getId(),
            event.getEntityType(),
            event.getEntityId(),
            e);
      }
    }
    return domains;
  }

  private static EntityReference lookUpDomain(UUID id) {
    return Entity.getEntityReferenceById(Entity.DOMAIN, id, Include.ALL);
  }

  // Mirrors ResourceContext.getDomains(), which decides direct reads.
  private static List<EntityReference> lookUpStoredDomains(String entityType, UUID id) {
    return switch (entityType) {
      case Entity.DOMAIN -> List.of(lookUpDomain(id));
      case Entity.DATA_CONTRACT -> governedEntityDomains(id);
      default -> entityDomains(entityType, id);
    };
  }

  // Null when the contract governs nothing that can be found, so its events are dropped.
  private static List<EntityReference> governedEntityDomains(UUID contractId) {
    final DataContract contract =
        Entity.getEntity(Entity.DATA_CONTRACT, contractId, "", Include.ALL);
    final EntityInterface<?> governed =
        Entity.getEntityOrNull(contract.getEntity(), FIELD_DOMAINS, Include.ALL);
    return governed == null ? null : listOrEmpty(governed.getDomains());
  }

  private static List<EntityReference> entityDomains(String entityType, UUID id) {
    final EntityRepository<? extends EntityInterface<?>> repository =
        Entity.getEntityRepository(entityType);
    // a type that never carries a domain is visible to every domain
    return repository.isSupportsDomains()
        ? listOrEmpty(
            Entity.<EntityInterface<?>>getEntity(entityType, id, FIELD_DOMAINS, Include.ALL)
                .getDomains())
        : List.of();
  }
}
