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

package org.openmetadata.service.projection;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.LongSupplier;
import lombok.extern.slf4j.Slf4j;
import org.jdbi.v3.core.Jdbi;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.service.Entity;
import org.openmetadata.service.projection.EntityPrefixMembers.Member;
import org.openmetadata.service.projection.ExtensionSnapshotStore.Owner;
import org.openmetadata.service.projection.ProjectionJournal.Claim;
import org.openmetadata.service.projection.ProjectionOwnerLookup.Source;
import org.openmetadata.service.projection.ProjectionWorkStore.Key;

/**
 * Turns each journal fact into the entities whose projection it can change, and marks them dirty
 * for one target. A fact that reaches many entities is expanded in pages: each page's keys commit
 * with the fact's cursor, so a crash resumes after the last committed page.
 */
@Slf4j
public final class ProjectionExpander {
  /** One physical generation per target until rebuilds deliver into a second one. */
  public static final String LIVE_GENERATION = "live";

  // Two endpoints per relationship keep a page within ProjectionWorkStore's 1000 keys.
  private static final int RELATIONSHIP_PAGE = 400;
  private static final int MEMBER_PAGE = 500;
  // A tag usage is looked up in every taggable table, so its pages stay small.
  private static final int TAG_USAGE_PAGE = 100;
  private static final int FIELD_RELATIONSHIP_PAGE = 200;
  private static final int EXTENSION_PAGE = 500;
  // ProjectionWorkStore takes at most this many keys per statement.
  private static final int MAX_KEYS = 1000;
  private static final int REFERENCE_PAGE = 500;

  /**
   * Entities whose name and display name other entities' documents carry, and the relationship
   * from them to those entities. A user's row changes with every sign-in and activity, so only its
   * rename reaches what it owns.
   */
  private static final Map<String, Reference> REFERENCED =
      Map.of(
          Entity.DOMAIN, new Reference(Relationship.HAS.ordinal(), true),
          Entity.DATA_PRODUCT, new Reference(Relationship.HAS.ordinal(), true),
          Entity.TEAM, new Reference(Relationship.OWNS.ordinal(), true),
          Entity.USER, new Reference(Relationship.OWNS.ordinal(), false));

  private final Jdbi jdbi;
  private final ProjectionJournal journal;
  private final ProjectionWorkStore work;
  private final ProjectionSources sources;
  private final EntityPrefixMembers prefixMembers;
  private final ProjectionOwnerLookup owners;
  private final RelationshipSnapshotStore relationships;
  private final TagUsageSnapshotStore tagUsage;
  private final FieldRelationshipSnapshotStore fieldRelationships;
  private final ExtensionSnapshotStore extensions;

  ProjectionExpander(
      final Jdbi jdbi,
      final ProjectionJournal journal,
      final ProjectionWorkStore work,
      final ProjectionSources sources,
      final EntityPrefixMembers prefixMembers,
      final ProjectionOwnerLookup owners,
      final RelationshipSnapshotStore relationships,
      final TagUsageSnapshotStore tagUsage,
      final FieldRelationshipSnapshotStore fieldRelationships,
      final ExtensionSnapshotStore extensions) {
    this.jdbi = Objects.requireNonNull(jdbi);
    this.journal = Objects.requireNonNull(journal);
    this.work = Objects.requireNonNull(work);
    this.sources = Objects.requireNonNull(sources);
    this.prefixMembers = Objects.requireNonNull(prefixMembers);
    this.owners = Objects.requireNonNull(owners);
    this.relationships = Objects.requireNonNull(relationships);
    this.tagUsage = Objects.requireNonNull(tagUsage);
    this.fieldRelationships = Objects.requireNonNull(fieldRelationships);
    this.extensions = Objects.requireNonNull(extensions);
  }

  /** Expands up to {@code limit} facts for {@code target}; returns how many it claimed. */
  public int expand(final ProjectionTarget target, final int limit, final Duration lease) {
    final List<Claim> claims = journal.claim(target, limit, lease);
    for (final Claim claim : claims) {
      try {
        final Page page = page(target, claim);
        final List<Key> keys = List.copyOf(page.keys());
        journal.advance(
            claim,
            page.cursor(),
            page.complete(),
            handle -> {
              for (int start = 0; start < keys.size(); start += MAX_KEYS) {
                work.invalidate(
                    handle, keys.subList(start, Math.min(keys.size(), start + MAX_KEYS)));
              }
            });
      } catch (RuntimeException failure) {
        LOG.warn("Expanding projection fact {} for {} failed", claim.id(), target, failure);
        journal.retry(claim, String.valueOf(failure), ProjectionBackoff.delay(claim.attempts()));
      }
    }
    return claims.size();
  }

  private Page page(final ProjectionTarget target, final Claim claim) {
    return switch (claim.mutation()) {
      case EntityMutation entity -> entityPage(target, entity, claim.cursor());
      case EntityPrefixMutation prefix -> prefixPage(target, prefix, claim.cursor());
      case RelationshipMutation ignored -> relationshipPage(target, claim);
      case TagUsageMutation ignored -> tagUsagePage(target, claim);
      case FieldRelationshipMutation ignored -> fieldRelationshipPage(target, claim);
      case ExtensionMutation extension -> extensionPage(target, claim, extension);
    };
  }

  /**
   * The entity itself, and for a changed domain, data product, team or renamed user, every entity
   * whose document names it, read from the relationship rows in pages.
   */
  private Page entityPage(
      final ProjectionTarget target, final EntityMutation entity, final String cursor) {
    final Map<UUID, String> entities = new LinkedHashMap<>();
    if (cursor == null) {
      entities.put(entity.entityId(), entity.entityType());
    }
    final Reference reference = REFERENCED.get(entity.entityType());
    if (reference == null || !reference.reaches(entity)) {
      return Page.done(keys(target, entities));
    }
    final List<Map.Entry<UUID, String>> referencing =
        jdbi.withHandle(
            handle ->
                handle
                    .createQuery(
                        "SELECT toId, toEntity FROM entity_relationship WHERE fromId = :id"
                            + " AND relation = :relation AND toId > :after ORDER BY toId"
                            + " LIMIT :limit")
                    .bind("id", entity.entityId().toString())
                    .bind("relation", reference.relation())
                    .bind("after", cursor == null ? "" : cursor)
                    .bind("limit", REFERENCE_PAGE)
                    .map(
                        (row, context) ->
                            Map.entry(
                                UUID.fromString(row.getString("toId")), row.getString("toEntity")))
                    .list());
    referencing.forEach(row -> entities.put(row.getKey(), row.getValue()));
    return referencing.size() < REFERENCE_PAGE
        ? Page.done(keys(target, entities))
        : new Page(keys(target, entities), referencing.getLast().getKey().toString(), false);
  }

  private Page prefixPage(
      final ProjectionTarget target, final EntityPrefixMutation prefix, final String cursor) {
    final Optional<Source> source = sources.of(prefix.entityType());
    if (source.isEmpty()) {
      return Page.done(Set.of());
    }
    final List<Member> members = prefixMembers.page(source.get(), prefix, cursor, MEMBER_PAGE);
    final Map<UUID, String> entities = new LinkedHashMap<>();
    members.forEach(member -> entities.put(member.id(), prefix.entityType()));
    return members.size() < MEMBER_PAGE
        ? Page.done(keys(target, entities))
        : new Page(keys(target, entities), members.getLast().hash(), false);
  }

  private Page relationshipPage(final ProjectionTarget target, final Claim claim) {
    final List<RelationshipSnapshot> rows =
        relationships.page(claim.id(), after(claim.cursor()), RELATIONSHIP_PAGE);
    final Map<UUID, String> entities = new LinkedHashMap<>();
    for (final RelationshipSnapshot row : rows) {
      entities.put(row.from().id(), row.from().type());
      entities.put(row.to().id(), row.to().type());
    }
    return continued(target, entities, rows.size(), RELATIONSHIP_PAGE, () -> rows.getLast().id());
  }

  /**
   * A tag usage names its target only by FQN hash, without its type, so every taggable table is
   * asked; the hashes include the target's former locators, which rename history resolves.
   */
  private Page tagUsagePage(final ProjectionTarget target, final Claim claim) {
    final List<TagUsageSnapshot> rows =
        tagUsage.page(claim.id(), after(claim.cursor()), TAG_USAGE_PAGE);
    final Set<String> hashes = new LinkedHashSet<>();
    rows.forEach(row -> hashes.add(row.targetFqnHash()));
    final Map<UUID, String> entities = new LinkedHashMap<>();
    for (final Source source : sources.taggable()) {
      owners.ownersOf(source, hashes).forEach(id -> entities.put(id, source.entityType()));
    }
    return continued(target, entities, rows.size(), TAG_USAGE_PAGE, () -> rows.getLast().id());
  }

  private Page fieldRelationshipPage(final ProjectionTarget target, final Claim claim) {
    final List<FieldRelationshipSnapshot> rows =
        fieldRelationships.page(claim.id(), after(claim.cursor()), FIELD_RELATIONSHIP_PAGE);
    final Map<String, Set<String>> hashesByType = new LinkedHashMap<>();
    for (final FieldRelationshipSnapshot row : rows) {
      hashesByType
          .computeIfAbsent(row.from().type(), type -> new LinkedHashSet<>())
          .add(row.from().fqnHash());
      hashesByType
          .computeIfAbsent(row.to().type(), type -> new LinkedHashSet<>())
          .add(row.to().fqnHash());
    }
    final Map<UUID, String> entities = new LinkedHashMap<>();
    hashesByType.forEach(
        (type, hashes) ->
            sources
                .of(type)
                .ifPresent(
                    source ->
                        owners.ownersOf(source, hashes).forEach(id -> entities.put(id, type))));
    return continued(
        target, entities, rows.size(), FIELD_RELATIONSHIP_PAGE, () -> rows.getLast().id());
  }

  /**
   * An extension row records its owner's id but not its type. The owner's other extension rows,
   * whose names start with the type, supply it; an owner without any has been deleted, and its
   * deletion is a fact of its own.
   */
  private Page extensionPage(
      final ProjectionTarget target, final Claim claim, final ExtensionMutation extension) {
    if (extension.entityId() != null) {
      return Page.done(keys(target, typed(List.of(extension.entityId()))));
    }
    final List<Owner> rows = extensions.page(claim.id(), after(claim.cursor()), EXTENSION_PAGE);
    final Map<UUID, String> entities =
        typed(rows.stream().map(Owner::entityId).distinct().toList());
    return continued(target, entities, rows.size(), EXTENSION_PAGE, () -> rows.getLast().id());
  }

  private Map<UUID, String> typed(final List<UUID> ids) {
    final Map<UUID, String> entities = new LinkedHashMap<>();
    if (ids.isEmpty()) {
      return entities;
    }
    jdbi.useHandle(
        handle ->
            handle
                .createQuery(
                    "SELECT id, MIN(extension) AS extension FROM entity_extension"
                        + " WHERE id IN (<ids>) GROUP BY id")
                .bindList("ids", ids.stream().map(UUID::toString).toList())
                .map((row, context) -> Map.entry(row.getString("id"), row.getString("extension")))
                .forEach(
                    row -> {
                      final String type = typeOf(row.getValue());
                      if (type != null) {
                        entities.put(UUID.fromString(row.getKey()), type);
                      }
                    }));
    return entities;
  }

  private String typeOf(final String extension) {
    final int end = extension == null ? -1 : extension.indexOf(Entity.SEPARATOR);
    final String type = end < 1 ? null : extension.substring(0, end);
    return sources.isEntityType(type) ? type : null;
  }

  private static Page continued(
      final ProjectionTarget target,
      final Map<UUID, String> entities,
      final int rows,
      final int pageSize,
      final LongSupplier lastId) {
    return rows < pageSize
        ? Page.done(keys(target, entities))
        : new Page(keys(target, entities), Long.toString(lastId.getAsLong()), false);
  }

  private static Set<Key> keys(final ProjectionTarget target, final Map<UUID, String> entities) {
    final Set<Key> keys = new LinkedHashSet<>();
    entities.forEach((id, type) -> keys.add(new Key(target, LIVE_GENERATION, type, id)));
    return keys;
  }

  private static long after(final String cursor) {
    return cursor == null ? 0 : Long.parseLong(cursor);
  }

  private record Reference(int relation, boolean onEveryUpdate) {
    /** An update of the row itself: a touch without a locator changes nothing it names. */
    boolean reaches(final EntityMutation entity) {
      return entity.operation() == EntityMutation.Operation.UPSERT
          && entity.beforeFqn() != null
          && (onEveryUpdate || !entity.beforeFqn().equals(entity.afterFqn()));
    }
  }

  private record Page(Set<Key> keys, String cursor, boolean complete) {
    static Page done(final Set<Key> keys) {
      return new Page(keys, null, true);
    }

    Page {
      keys = Set.copyOf(keys);
    }
  }
}
