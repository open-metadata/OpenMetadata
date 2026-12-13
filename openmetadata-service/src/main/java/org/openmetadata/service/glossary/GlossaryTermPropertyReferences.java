package org.openmetadata.service.glossary;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.GlossaryTermProperty;
import org.openmetadata.schema.type.GlossaryTermPropertyDatatype;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.glossary.GlossaryTermPropertyResolver.DeclaredProperty;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.CustomPropertyReferences;
import org.openmetadata.service.jdbi3.CustomPropertyReferences.HeldReference;
import org.openmetadata.service.jdbi3.CustomPropertyReferences.Scope;

/**
 * The entities that `entityReference` values of a term point at. The ids live in the term's
 * `propertyValues`; the rows of `custom_property_reference` under the marker column key index them
 * so a hard delete of a target removes its rows, and a reader drops an id that has none.
 */
public final class GlossaryTermPropertyReferences {
  private final CustomPropertyReferences references;

  public GlossaryTermPropertyReferences(final CollectionDAO dao) {
    this.references = new CustomPropertyReferences(dao);
  }

  /** The reference rows of each term: property name to id to target type. */
  public Map<UUID, Map<String, Map<String, String>>> held(final Collection<UUID> termIds) {
    final Map<UUID, Map<String, Map<String, String>>> byTerm = new HashMap<>();
    references
        .readByColumnKey(
            new ArrayList<>(termIds), CustomPropertyReferences.GLOSSARY_TERM_PROPERTY_KEY)
        .forEach(
            (termId, rows) -> {
              final Map<String, Map<String, String>> byProperty = new LinkedHashMap<>();
              for (final HeldReference row : rows) {
                byProperty
                    .computeIfAbsent(row.propertyName(), ignored -> new LinkedHashMap<>())
                    .put(row.targetId(), row.targetType());
              }
              byTerm.put(termId, byProperty);
            });
    return byTerm;
  }

  /** The references of each term, flattened, for a caller that checks which of them it may view. */
  public Map<UUID, List<EntityReference>> heldReferences(final Collection<UUID> termIds) {
    final Map<UUID, List<EntityReference>> byTerm = new HashMap<>();
    held(termIds)
        .forEach(
            (termId, byProperty) ->
                byTerm.put(
                    termId,
                    byProperty.values().stream()
                        .flatMap(ids -> ids.entrySet().stream())
                        .map(
                            row ->
                                new EntityReference()
                                    .withId(UUID.fromString(row.getKey()))
                                    .withType(row.getValue()))
                        .toList()));
    return byTerm;
  }

  /** Loads the entities behind the held rows of many terms, in one batch per target type. */
  public Map<String, EntityReference> resolve(
      final Map<UUID, Map<String, Map<String, String>>> held) {
    final Map<String, List<UUID>> idsByType = new LinkedHashMap<>();
    held.values().stream()
        .flatMap(byProperty -> byProperty.values().stream())
        .forEach(
            ids ->
                ids.forEach(
                    (id, type) ->
                        idsByType
                            .computeIfAbsent(type, ignored -> new ArrayList<>())
                            .add(UUID.fromString(id))));
    final Map<String, EntityReference> resolved = new HashMap<>();
    idsByType.forEach(
        (type, ids) -> {
          if (Entity.hasEntityRepository(type)) {
            Entity.getEntityReferencesByIds(type, ids.stream().distinct().toList(), Include.ALL)
                .forEach(reference -> resolved.put(reference.getId().toString(), reference));
          }
        });
    return resolved;
  }

  /** What a write of one term stores: its reference values with their target types. */
  public record Typed(ObjectNode rows) {}

  /**
   * Checks each `entityReference` value of {@code term} and drops the ids that no longer name an
   * entity. An id that is not held and was not stored is new, so it must name a stored entity of a
   * listed type or the write is refused. A stored id with no row was hard deleted, so it is dropped.
   */
  public Typed validateAndDropDangling(
      final GlossaryTerm term,
      final List<DeclaredProperty> declared,
      final Map<String, List<String>> storedValues,
      final Map<String, Map<String, String>> held) {
    final ObjectNode rows = JsonUtils.getObjectNode();
    for (final DeclaredProperty declaredProperty : declared) {
      final GlossaryTermProperty property = declaredProperty.property();
      final List<String> ids = valuesOf(term, property);
      if (property.getDatatype() == GlossaryTermPropertyDatatype.ENTITY_REFERENCE
          && !ids.isEmpty()) {
        final Map<String, String> heldIds = held.getOrDefault(property.getName(), Map.of());
        final List<String> stored = listOrEmpty(storedValues.get(property.getName()));
        final Map<String, String> typesOfNew = typesOfNew(property, ids, heldIds, stored);
        final List<String> kept =
            ids.stream()
                .filter(id -> heldIds.containsKey(id) || typesOfNew.containsKey(id))
                .distinct()
                .collect(Collectors.toCollection(ArrayList::new));
        storeKept(term, property, kept);
        rows.set(property.getName(), rowsOf(kept, heldIds, typesOfNew));
      }
    }
    return new Typed(rows);
  }

  // A list the drop emptied is no value: stored as [] it would still count as an entry.
  private static void storeKept(
      final GlossaryTerm term, final GlossaryTermProperty property, final List<String> kept) {
    if (kept.isEmpty()) {
      term.getPropertyValues().remove(property.getName());
    } else {
      term.getPropertyValues().put(property.getName(), kept);
    }
  }

  /** Brings the term's rows in line with {@code typed}; returns ids a concurrent delete removed. */
  public Set<String> write(final GlossaryTerm term, final Typed typed) {
    final Set<String> dropped =
        references.write(
            new Scope(
                Entity.GLOSSARY_TERM,
                term.getId(),
                CustomPropertyReferences.GLOSSARY_TERM_PROPERTY_KEY),
            typed.rows());
    final Set<String> droppedIds = new LinkedHashSet<>();
    typed
        .rows()
        .fields()
        .forEachRemaining(
            field ->
                field
                    .getValue()
                    .forEach(
                        ref ->
                            addIfDropped(
                                droppedIds,
                                dropped,
                                ref.get("type").asText(),
                                ref.get("id").asText())));
    return droppedIds;
  }

  private static void addIfDropped(
      final Set<String> droppedIds, final Set<String> dropped, final String type, final String id) {
    if (dropped.contains(CustomPropertyReferences.droppedKey(type, id))) {
      droppedIds.add(id);
    }
  }

  private static Map<String, String> typesOfNew(
      final GlossaryTermProperty property,
      final List<String> ids,
      final Map<String, String> heldIds,
      final List<String> stored) {
    final List<String> unknown =
        ids.stream()
            .filter(id -> !heldIds.containsKey(id) && !stored.contains(id))
            .distinct()
            .toList();
    final Map<String, String> found = new LinkedHashMap<>();
    final List<String> missing = new ArrayList<>(unknown);
    for (final String type :
        listOrEmpty(
            property.getEntityTypes() == null ? null : List.copyOf(property.getEntityTypes()))) {
      if (!missing.isEmpty() && Entity.hasEntityRepository(type)) {
        Entity.getEntityReferencesByIds(
                type, missing.stream().map(UUID::fromString).toList(), Include.ALL)
            .forEach(reference -> found.put(reference.getId().toString(), type));
        missing.removeAll(found.keySet());
      }
    }
    if (!nullOrEmpty(missing)) {
      throw GlossaryTermPropertyRules.badRequest(
          "Property '%s' references %s, which names no stored entity it may point at"
              .formatted(property.getName(), String.join(", ", missing)));
    }
    return found;
  }

  private static ArrayNode rowsOf(
      final List<String> ids,
      final Map<String, String> heldIds,
      final Map<String, String> typesOfNew) {
    final ArrayNode rows = JsonUtils.getObjectMapper().createArrayNode();
    for (final String id : ids) {
      rows.addObject().put("id", id).put("type", heldIds.getOrDefault(id, typesOfNew.get(id)));
    }
    return rows;
  }

  private static List<String> valuesOf(
      final GlossaryTerm term, final GlossaryTermProperty property) {
    return term.getPropertyValues() == null
        ? List.of()
        : listOrEmpty(term.getPropertyValues().get(property.getName()));
  }
}
