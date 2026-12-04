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

package org.openmetadata.service.migration.utils.v212;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.jdbi.v3.core.Handle;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.util.FullyQualifiedName;

/**
 * Repairs the relationship types 2.1.0 converted without the validation every 2.1 write runs, so
 * each can be saved again, the seed types can be created, and every glossary term link names a
 * stored type (ADR:2026-12-04-upgrade-repairs-relationship-types-2-1-rejects).
 */
@Slf4j
public final class RelationshipTypeRepair {
  public static final String STEP_NAME = "relationshipTypeRepair";
  private static final String GLOSSARY_TERM = "glossaryTerm";
  private static final String RELATIONSHIP_TYPE = "relationshipType";
  // The type a glossary term link reads as when it stores none.
  private static final String DEFAULT_RELATION_TYPE = "relatedTo";
  private static final String CREATED_NAME_FALLBACK = "relation";
  private static final String DEFAULT_PREDICATE_BASE = "https://open-metadata.org/ontology/";
  private static final String SYSTEM_USER = "system";
  private static final String ID = "id";
  private static final String TYPE = "type";
  private static final String NAME = "name";
  private static final String FQN = "fullyQualifiedName";
  private static final String DISPLAY_NAME = "displayName";
  private static final String DELETED = "deleted";
  private static final String SYSTEM_DEFINED = "systemDefined";
  private static final String CHARACTERISTICS = "characteristics";
  private static final String CARDINALITY = "cardinality";
  private static final String SOURCE_MAX = "sourceMax";
  private static final String TARGET_MAX = "targetMax";
  private static final String INVERSE = "inverse";
  private static final String RDF_PREDICATE = "rdfPredicate";
  private static final String IRI = "iri";
  private static final String SYMMETRIC = "SYMMETRIC";
  private static final String ASYMMETRIC = "ASYMMETRIC";
  private static final String REFLEXIVE = "REFLEXIVE";
  private static final String IRREFLEXIVE = "IRREFLEXIVE";
  private static final String FUNCTIONAL = "FUNCTIONAL";
  private static final String INVERSE_FUNCTIONAL = "INVERSE_FUNCTIONAL";
  private static final List<List<String>> INCOMPATIBLE =
      List.of(
          List.of(SYMMETRIC, ASYMMETRIC),
          List.of(REFLEXIVE, IRREFLEXIVE),
          List.of(ASYMMETRIC, REFLEXIVE));
  private static final Pattern VALID_NAME = Pattern.compile("^[a-zA-Z][a-zA-Z0-9]*$");
  private static final Pattern WORD_SEPARATOR = Pattern.compile("[^A-Za-z0-9]+");
  // entity_relationship.relationType is VARCHAR(64); this leaves room for a uniqueness suffix.
  private static final int MAX_CREATED_NAME_LENGTH = 60;

  /** The 2.1.2 seed types by predicate: each predicate stays free for its seed to be created. */
  static final Map<String, String> SEED_PREDICATES =
      Map.ofEntries(
          Map.entry("https://open-metadata.org/ontology/relatedTo", "relatedTo"),
          Map.entry("http://www.w3.org/2004/02/skos/core#exactMatch", "synonym"),
          Map.entry("https://open-metadata.org/ontology/antonym", "antonym"),
          Map.entry("http://www.w3.org/2004/02/skos/core#broader", "broader"),
          Map.entry("http://www.w3.org/2004/02/skos/core#narrower", "narrower"),
          Map.entry("https://open-metadata.org/ontology/partOf", "partOf"),
          Map.entry("https://open-metadata.org/ontology/hasPart", "hasPart"),
          Map.entry("https://open-metadata.org/ontology/calculatedFrom", "calculatedFrom"),
          Map.entry("https://open-metadata.org/ontology/usedToCalculate", "usedToCalculate"),
          Map.entry("http://www.w3.org/2000/01/rdf-schema#seeAlso", "seeAlso"),
          Map.entry("http://www.w3.org/2000/01/rdf-schema#subClassOf", "subClassOf"),
          Map.entry("https://open-metadata.org/ontology/superClassOf", "superClassOf"));

  // Who keeps a predicate several types hold: live before deleted, system before custom, the
  // type whose own default it is, then by name.
  private static final Comparator<ObjectNode> KEEPS_PREDICATE_FIRST =
      Comparator.comparing((ObjectNode type) -> type.path(DELETED).asBoolean(false))
          .thenComparing(type -> !type.path(SYSTEM_DEFINED).asBoolean(false))
          .thenComparing(type -> !isOwnDefaultPredicate(type))
          .thenComparing(RelationshipTypeRepair::name);

  /** Term links stored under {@code storedName} move onto the type named {@code resolvedName}. */
  record LinkRename(String storedName, String resolvedName) {}

  record Plan(List<ObjectNode> changed, List<ObjectNode> created, List<LinkRename> renames) {}

  private RelationshipTypeRepair() {}

  public static void repair(final Handle handle, final ConnectionType connectionType) {
    handle.useTransaction(transaction -> repairWithin(transaction, connectionType));
  }

  private static void repairWithin(final Handle handle, final ConnectionType connectionType) {
    final Plan plan =
        plan(
            loadTypes(handle),
            storedLinkTypes(handle, connectionType),
            typesLinkedFromHigherTerm(handle, connectionType));
    plan.changed().forEach(type -> update(handle, connectionType, type));
    plan.created().forEach(type -> insert(handle, connectionType, type));
    plan.renames().forEach(rename -> renameTermLinks(handle, connectionType, rename));
    relinkTermLinks(handle, connectionType);
    LOG.info(
        "Repaired {} relationship types, created {}, moved term links stored under {}",
        plan.changed().size(),
        plan.created().size(),
        plan.renames());
  }

  /**
   * Repairs {@code types} in place and returns what to write. {@code linkedFromHigherTerm} names
   * the types with a link authored from its higher term id, which 2.1 stored under the type itself
   * while it had no inverse.
   */
  static Plan plan(
      final List<ObjectNode> types,
      final Set<String> storedLinkTypes,
      final Set<String> linkedFromHigherTerm) {
    final Map<String, ObjectNode> before = new HashMap<>();
    types.forEach(type -> before.put(id(type), type.deepCopy()));
    types.forEach(RelationshipTypeRepair::repairDefinition);
    pairOneWayInverses(types, linkedFromHigherTerm);
    refreshInverseReferences(types);
    final Set<String> taken = assignPredicates(types);
    final List<ObjectNode> created = new ArrayList<>();
    final List<LinkRename> renames = resolveStoredLinkTypes(types, storedLinkTypes, taken, created);
    final List<ObjectNode> changed =
        types.stream().filter(type -> !before.get(id(type)).equals(type)).toList();
    return new Plan(changed, List.copyOf(created), renames);
  }

  private static void repairDefinition(final ObjectNode type) {
    type.put(FQN, FullyQualifiedName.quoteName(name(type)));
    dropIncompatibleCharacteristics(type);
    limitFunctionalCardinality(type);
    repairSelfInverse(type);
  }

  private static void dropIncompatibleCharacteristics(final ObjectNode type) {
    for (final List<String> pair : INCOMPATIBLE) {
      if (has(type, pair.get(0)) && has(type, pair.get(1))) {
        removeCharacteristics(type, pair);
        LOG.warn("Relationship type '{}' declared {} together; both are cleared", name(type), pair);
      }
    }
  }

  private static void limitFunctionalCardinality(final ObjectNode type) {
    limitToOne(type, FUNCTIONAL, SOURCE_MAX);
    limitToOne(type, INVERSE_FUNCTIONAL, TARGET_MAX);
  }

  private static void limitToOne(
      final ObjectNode type, final String characteristic, final String field) {
    final JsonNode limit = type.path(CARDINALITY).path(field);
    if (has(type, characteristic) && !(limit.isInt() && limit.asInt() == 1)) {
      cardinalityOf(type).put(field, 1);
      LOG.warn("{} relationship type '{}' now sets {} to 1", characteristic, name(type), field);
    }
  }

  private static ObjectNode cardinalityOf(final ObjectNode type) {
    return type.get(CARDINALITY) instanceof ObjectNode cardinality
        ? cardinality
        : type.putObject(CARDINALITY);
  }

  private static void repairSelfInverse(final ObjectNode type) {
    final boolean selfInverse = isSelf(type, type.path(INVERSE));
    if (has(type, SYMMETRIC) && !selfInverse) {
      LOG.warn(
          "Symmetric relationship type '{}' named '{}' as its inverse; it is now its own inverse",
          name(type),
          type.path(INVERSE).path(NAME).asText(null));
      type.set(INVERSE, referenceTo(type));
    }
    if (has(type, ASYMMETRIC) && selfInverse) {
      removeCharacteristics(type, List.of(ASYMMETRIC));
      LOG.warn("Relationship type '{}' is its own inverse; asymmetric is cleared", name(type));
    }
  }

  /**
   * Gives a live type with no inverse the one live type naming it, as a 2.1 restore relinks a
   * partner. Not when it holds a link authored from the higher term: a pair would read that link
   * the other way round (e.g. a link authored as "B controls A" would show B controlledBy A).
   */
  private static void pairOneWayInverses(
      final List<ObjectNode> types, final Set<String> linkedFromHigherTerm) {
    final List<ObjectNode> live =
        types.stream().filter(type -> !type.path(DELETED).asBoolean(false)).toList();
    for (final ObjectNode type : live) {
      final List<ObjectNode> naming = typesNamingAsInverse(live, type);
      final boolean unpaired =
          !type.hasNonNull(INVERSE) && !has(type, SYMMETRIC) && naming.size() == 1;
      final boolean pairable = unpaired && !linkedFromHigherTerm.contains(name(type));
      if (pairable) {
        type.set(INVERSE, referenceTo(naming.get(0)));
        LOG.warn(
            "Relationship type '{}' had no inverse; it now pairs with '{}'",
            name(type),
            name(naming.get(0)));
      }
      if (unpaired && !pairable) {
        LOG.warn(
            "Relationship type '{}' has no inverse while '{}' names it, and holds links authored"
                + " from the higher term; set its inverse once those links are checked",
            name(type),
            name(naming.get(0)));
      }
    }
  }

  private static List<ObjectNode> typesNamingAsInverse(
      final List<ObjectNode> live, final ObjectNode type) {
    return live.stream()
        .filter(other -> other != type && isSelf(type, other.path(INVERSE)))
        .toList();
  }

  /** An inverse reference keeps the name and FQN of the type it points at. */
  private static void refreshInverseReferences(final List<ObjectNode> types) {
    final Map<String, ObjectNode> byId =
        types.stream().collect(Collectors.toMap(RelationshipTypeRepair::id, Function.identity()));
    for (final ObjectNode type : types) {
      final ObjectNode target =
          type.get(INVERSE) instanceof ObjectNode inverse
              ? byId.get(inverse.path(ID).asText())
              : null;
      if (target != null) {
        ((ObjectNode) type.get(INVERSE)).put(NAME, name(target)).put(FQN, fqn(target));
      }
    }
  }

  /**
   * Leaves every type with an absolute predicate of its own: a seed type's predicate goes to that
   * seed, so its seed can be created, and any other predicate to one holder. Returns the
   * predicates now held.
   */
  private static Set<String> assignPredicates(final List<ObjectNode> types) {
    final Set<String> taken = new HashSet<>(SEED_PREDICATES.keySet());
    types.stream().sorted(KEEPS_PREDICATE_FIRST).forEach(type -> keepOrMovePredicate(type, taken));
    return taken;
  }

  private static void keepOrMovePredicate(final ObjectNode type, final Set<String> taken) {
    final String predicate = type.path(RDF_PREDICATE).asText(null);
    final boolean absolute = isAbsolute(predicate);
    final boolean seedHolder = absolute && name(type).equals(SEED_PREDICATES.get(predicate));
    if (absolute && (seedHolder || !taken.contains(predicate))) {
      taken.add(predicate);
    } else {
      final String assigned = assignDefaultPredicate(type, taken);
      LOG.warn(
          "Relationship type '{}' moved from RDF predicate '{}' to '{}': it was not absolute or"
              + " another type governs it",
          name(type),
          predicate,
          assigned);
    }
  }

  private static String assignDefaultPredicate(final ObjectNode type, final Set<String> taken) {
    final String previous = type.path(RDF_PREDICATE).asText(null);
    String predicate = defaultPredicate(name(type));
    for (int suffix = 2; taken.contains(predicate); suffix++) {
      predicate = defaultPredicate(name(type) + suffix);
    }
    type.put(RDF_PREDICATE, predicate);
    if (!type.hasNonNull(IRI) || type.path(IRI).asText().equals(previous)) {
      type.put(IRI, predicate);
    }
    taken.add(predicate);
    return predicate;
  }

  /** The predicate 2.1 gives a type that declares none; the name may hold a space. */
  private static String defaultPredicate(final String name) {
    return DEFAULT_PREDICATE_BASE + URLEncoder.encode(name, UTF_8).replace("+", "%20");
  }

  private static boolean isOwnDefaultPredicate(final ObjectNode type) {
    return defaultPredicate(name(type)).equals(type.path(RDF_PREDICATE).asText(null));
  }

  private static boolean isAbsolute(final String predicate) {
    boolean absolute = false;
    if (predicate != null) {
      try {
        absolute = new URI(predicate).isAbsolute();
      } catch (URISyntaxException invalid) {
        absolute = false;
      }
    }
    return absolute;
  }

  /**
   * Points each stored link type that names no stored type at one: a live type it names in another
   * case, else a type created for it. A blank one reads as relatedTo.
   */
  private static List<LinkRename> resolveStoredLinkTypes(
      final List<ObjectNode> types,
      final Set<String> storedLinkTypes,
      final Set<String> taken,
      final List<ObjectNode> created) {
    final List<ObjectNode> known = new ArrayList<>(types);
    final Set<String> names =
        types.stream().map(RelationshipTypeRepair::name).collect(Collectors.toSet());
    return storedLinkTypes.stream()
        .filter(stored -> !names.contains(stored))
        .sorted()
        .map(stored -> resolveStoredLinkType(known, stored, taken, created))
        .toList();
  }

  private static LinkRename resolveStoredLinkType(
      final List<ObjectNode> known,
      final String stored,
      final Set<String> taken,
      final List<ObjectNode> created) {
    final String text = stored.isBlank() ? DEFAULT_RELATION_TYPE : stored.strip();
    final ObjectNode target =
        findLive(known, text)
            .or(() -> createdFor(created, text))
            .orElseGet(() -> createFor(known, text, taken, created));
    return new LinkRename(stored, name(target));
  }

  // Match by name only, as 2.0 resolved link types: a display name is a label, not a type's key.
  private static Optional<ObjectNode> findLive(final List<ObjectNode> known, final String text) {
    return known.stream()
        .filter(type -> !type.path(DELETED).asBoolean(false))
        .filter(type -> name(type).equalsIgnoreCase(text))
        .findFirst();
  }

  // Texts differing only in case share the type this run created for the first of them.
  private static Optional<ObjectNode> createdFor(
      final List<ObjectNode> created, final String text) {
    return created.stream()
        .filter(type -> text.equalsIgnoreCase(type.path(DISPLAY_NAME).asText(null)))
        .findFirst();
  }

  private static ObjectNode createFor(
      final List<ObjectNode> known,
      final String text,
      final Set<String> taken,
      final List<ObjectNode> created) {
    final String name =
        uniqueName(
            text,
            candidate -> known.stream().anyMatch(type -> name(type).equalsIgnoreCase(candidate)));
    final ObjectNode type = newAssociativeType(name, text);
    assignDefaultPredicate(type, taken);
    known.add(type);
    created.add(type);
    LOG.warn(
        "Created relationship type '{}' for glossary term links stored as '{}', which named no type",
        name,
        text);
    return type;
  }

  /** A custom associative type, stored as 2.1.0 stored one converted from 2.0. */
  private static ObjectNode newAssociativeType(final String name, final String text) {
    final ObjectNode type = JsonNodeFactory.instance.objectNode();
    type.put(ID, stableId(name).toString());
    type.put(NAME, name);
    type.put(FQN, FullyQualifiedName.quoteName(name));
    type.put(DISPLAY_NAME, text);
    type.put(
        "description",
        "Created on upgrade for glossary term relations stored as '"
            + text
            + "', which named no relation type");
    type.put("category", "CUSTOM");
    type.putArray("domain");
    type.putArray("range");
    type.putArray(CHARACTERISTICS);
    type.put("crossGlossaryAllowed", true);
    type.put("paletteKey", "BLUE");
    type.put(SYSTEM_DEFINED, false);
    type.put("entityStatus", "Approved");
    type.put("version", 0.1);
    type.put("updatedAt", System.currentTimeMillis());
    type.put("updatedBy", SYSTEM_USER);
    type.put(DELETED, false);
    type.put("provider", "user");
    return type;
  }

  // The id 2.1 derives from a type's name, so a lookup that falls back to it finds this row.
  private static UUID stableId(final String name) {
    return UUID.nameUUIDFromBytes((RELATIONSHIP_TYPE + ':' + name).getBytes(UTF_8));
  }

  /** A type name made from {@code text}, else {@code relation}, suffixed until it is free. */
  private static String uniqueName(final String text, final Predicate<String> taken) {
    final String camelCase = camelCase(text);
    final String candidate =
        VALID_NAME.matcher(camelCase).matches() ? camelCase : CREATED_NAME_FALLBACK;
    final String stem =
        candidate.substring(0, Math.min(candidate.length(), MAX_CREATED_NAME_LENGTH));
    String name = stem;
    for (int suffix = 2; taken.test(name); suffix++) {
      name = stem + suffix;
    }
    return name;
  }

  private static String camelCase(final String text) {
    final StringBuilder name = new StringBuilder();
    for (final String word : WORD_SEPARATOR.split(text.strip())) {
      if (!word.isEmpty()) {
        final String first = word.substring(0, 1);
        name.append(
                name.isEmpty() ? first.toLowerCase(Locale.ROOT) : first.toUpperCase(Locale.ROOT))
            .append(word.substring(1));
      }
    }
    return name.toString();
  }

  private static ObjectNode referenceTo(final ObjectNode type) {
    final ObjectNode reference = JsonNodeFactory.instance.objectNode();
    reference.put(ID, id(type));
    reference.put(TYPE, RELATIONSHIP_TYPE);
    reference.put(NAME, name(type));
    reference.put(FQN, fqn(type));
    return reference;
  }

  private static boolean isSelf(final ObjectNode type, final JsonNode reference) {
    return reference.isObject()
        && (id(type).equals(reference.path(ID).asText())
            || name(type).equals(reference.path(NAME).asText()));
  }

  private static boolean has(final ObjectNode type, final String characteristic) {
    boolean has = false;
    for (final JsonNode value : type.path(CHARACTERISTICS)) {
      has |= characteristic.equals(value.asText());
    }
    return has;
  }

  private static void removeCharacteristics(
      final ObjectNode type, final Collection<String> removed) {
    final ArrayNode kept = JsonNodeFactory.instance.arrayNode();
    type.path(CHARACTERISTICS)
        .forEach(
            value -> {
              if (!removed.contains(value.asText())) {
                kept.add(value);
              }
            });
    type.set(CHARACTERISTICS, kept);
  }

  private static String id(final ObjectNode type) {
    return type.path(ID).asText();
  }

  private static String name(final ObjectNode type) {
    return type.path(NAME).asText();
  }

  private static String fqn(final ObjectNode type) {
    return type.path(FQN).asText();
  }

  private static List<ObjectNode> loadTypes(final Handle handle) {
    return handle
        .createQuery("SELECT json FROM relationship_type_entity")
        .mapTo(String.class)
        .map(json -> (ObjectNode) JsonUtils.readTree(json))
        .list();
  }

  /** Read byte for byte, so a case-insensitive collation cannot fold two stored names into one. */
  private static Set<String> storedLinkTypes(
      final Handle handle, final ConnectionType connectionType) {
    return handle
        .createQuery(
            "SELECT DISTINCT "
                + exactRelationType(connectionType, "link")
                + " AS relationType FROM entity_relationship link WHERE link.fromEntity = :entity"
                + " AND link.toEntity = :entity AND link.relation = :relation")
        .bind("entity", GLOSSARY_TERM)
        .bind("relation", Relationship.RELATED_TO.ordinal())
        .mapTo(String.class)
        .collect(Collectors.toSet());
  }

  /** 2.1.0 set an older link's source to its fromId, so a source equal to toId came from 2.1. */
  private static Set<String> typesLinkedFromHigherTerm(
      final Handle handle, final ConnectionType connectionType) {
    return handle
        .createQuery(
            "SELECT DISTINCT "
                + exactRelationType(connectionType, "link")
                + " AS relationType FROM entity_relationship link WHERE link.fromEntity = :entity"
                + " AND link.toEntity = :entity AND link.relation = :relation AND "
                + authoredFromHigherTerm(connectionType))
        .bind("entity", GLOSSARY_TERM)
        .bind("relation", Relationship.RELATED_TO.ordinal())
        .mapTo(String.class)
        .collect(Collectors.toSet());
  }

  // Both sides in one collation, so the column's character set cannot fail the compare.
  private static String authoredFromHigherTerm(final ConnectionType connectionType) {
    return switch (connectionType) {
      case MYSQL -> "JSON_UNQUOTE(JSON_EXTRACT(link.json, '$.sourceTermId')) COLLATE utf8mb4_bin"
          + " = CONVERT(link.toId USING utf8mb4) COLLATE utf8mb4_bin";
      case POSTGRES -> "link.json->>'sourceTermId' = link.toId";
    };
  }

  private static void update(
      final Handle handle, final ConnectionType connectionType, final ObjectNode type) {
    handle
        .createUpdate(
            "UPDATE relationship_type_entity SET json = "
                + jsonValue(connectionType)
                + ", fqnHash = :fqnHash WHERE id = :id")
        .bind("json", type.toString())
        .bind("fqnHash", FullyQualifiedName.buildHash(fqn(type)))
        .bind("id", id(type))
        .execute();
  }

  private static void insert(
      final Handle handle, final ConnectionType connectionType, final ObjectNode type) {
    handle
        .createUpdate(
            "INSERT INTO relationship_type_entity (fqnHash, json) VALUES (:fqnHash, "
                + jsonValue(connectionType)
                + ")")
        .bind("fqnHash", FullyQualifiedName.buildHash(fqn(type)))
        .bind("json", type.toString())
        .execute();
  }

  private static String jsonValue(final ConnectionType connectionType) {
    return switch (connectionType) {
      case MYSQL -> ":json";
      case POSTGRES -> "CAST(:json AS jsonb)";
    };
  }

  /**
   * Moves the term links stored under one name onto another. A link the pair already holds under
   * the new name is kept, and the stored one deleted.
   */
  private static void renameTermLinks(
      final Handle handle, final ConnectionType connectionType, final LinkRename rename) {
    executeOnTermLinks(handle, deleteDuplicateLinksSql(connectionType), rename);
    executeOnTermLinks(handle, renameLinksSql(connectionType), rename);
  }

  private static String deleteDuplicateLinksSql(final ConnectionType connectionType) {
    return switch (connectionType) {
      case MYSQL -> "DELETE stale FROM entity_relationship stale JOIN entity_relationship kept ON"
          + sameLinkUnderResolvedType(connectionType)
          + " WHERE"
          + staleTermLinks(connectionType);
      case POSTGRES -> "DELETE FROM entity_relationship stale USING entity_relationship kept WHERE"
          + sameLinkUnderResolvedType(connectionType)
          + " AND"
          + staleTermLinks(connectionType);
    };
  }

  private static String renameLinksSql(final ConnectionType connectionType) {
    return switch (connectionType) {
      case MYSQL -> "UPDATE entity_relationship stale SET stale.relationType = :resolved,"
          + " stale.json = JSON_SET(COALESCE(stale.json, JSON_OBJECT()), '$.relationType',"
          + " :resolved) WHERE"
          + staleTermLinks(connectionType);
      case POSTGRES -> "UPDATE entity_relationship stale SET relationType = :resolved,"
          + " json = jsonb_set(COALESCE(stale.json, '{}'::jsonb), '{relationType}',"
          + " to_jsonb(CAST(:resolved AS text))) WHERE"
          + staleTermLinks(connectionType);
    };
  }

  private static String staleTermLinks(final ConnectionType connectionType) {
    return " stale.fromEntity = :entity AND stale.toEntity = :entity AND stale.relation = :relation"
        + " AND "
        + exactRelationType(connectionType, "stale")
        + " = :stored";
  }

  // The inequality stops a case-insensitive collation from matching a stale row against itself.
  private static String sameLinkUnderResolvedType(final ConnectionType connectionType) {
    return " kept.fromId = stale.fromId AND kept.toId = stale.toId AND kept.relation = stale.relation"
        + " AND "
        + exactRelationType(connectionType, "kept")
        + " = :resolved AND kept.relationType <> stale.relationType";
  }

  // MySQL compares byte for byte, so one stored name never matches another in a different case.
  private static String exactRelationType(final ConnectionType connectionType, final String alias) {
    return switch (connectionType) {
      case MYSQL -> "CONVERT(" + alias + ".relationType USING utf8mb4) COLLATE utf8mb4_bin";
      case POSTGRES -> alias + ".relationType";
    };
  }

  private static void executeOnTermLinks(
      final Handle handle, final String sql, final LinkRename rename) {
    handle
        .createUpdate(sql)
        .bind("entity", GLOSSARY_TERM)
        .bind("relation", Relationship.RELATED_TO.ordinal())
        .bind("stored", rename.storedName())
        .bind("resolved", rename.resolvedName())
        .execute();
  }

  /**
   * Points every glossary term link at the stored type its column names, as 2.1.0 did for the links
   * it could resolve: the type id and the json 2.1 reads the type from follow the column.
   */
  private static void relinkTermLinks(final Handle handle, final ConnectionType connectionType) {
    handle
        .createUpdate(
            switch (connectionType) {
              case MYSQL -> MYSQL_RELINK;
              case POSTGRES -> POSTGRES_RELINK;
            })
        .bind("entity", GLOSSARY_TERM)
        .bind("relation", Relationship.RELATED_TO.ordinal())
        .execute();
  }

  // relationType takes the database character set, so it is converted before a binary compare.
  private static final String MYSQL_RELINK =
      """
      UPDATE entity_relationship relationship
      JOIN relationship_type_entity relationship_type
        ON relationship_type.name COLLATE utf8mb4_bin
          = CONVERT(relationship.relationType USING utf8mb4) COLLATE utf8mb4_bin
      SET relationship.relationshipTypeId = relationship_type.id,
          relationship.json = JSON_SET(
            COALESCE(relationship.json, JSON_OBJECT()),
            '$.id', relationship.relationshipId,
            '$.relationshipTypeId', relationship_type.id,
            '$.sourceTermId', COALESCE(
              JSON_UNQUOTE(JSON_EXTRACT(relationship.json, '$.sourceTermId')), relationship.fromId),
            '$.relationType', relationship.relationType,
            '$.provenance', COALESCE(
              JSON_UNQUOTE(JSON_EXTRACT(relationship.json, '$.provenance')), 'Manual'),
            '$.status', COALESCE(
              JSON_UNQUOTE(JSON_EXTRACT(relationship.json, '$.status')), 'Approved'),
            '$.createdBy', COALESCE(
              JSON_UNQUOTE(JSON_EXTRACT(relationship.json, '$.createdBy')), 'system'),
            '$.createdAt', COALESCE(
              CAST(JSON_UNQUOTE(JSON_EXTRACT(relationship.json, '$.createdAt')) AS UNSIGNED),
              UNIX_TIMESTAMP() * 1000))
      WHERE relationship.fromEntity = :entity
        AND relationship.toEntity = :entity
        AND relationship.relation = :relation
        AND (relationship.relationshipTypeId IS NULL
          OR relationship.relationshipTypeId <> relationship_type.id
          OR NOT (CONVERT(JSON_UNQUOTE(JSON_EXTRACT(relationship.json, '$.relationType'))
                USING utf8mb4) COLLATE utf8mb4_bin
            <=> CONVERT(relationship.relationType USING utf8mb4) COLLATE utf8mb4_bin))
      """;

  private static final String POSTGRES_RELINK =
      """
      UPDATE entity_relationship relationship
      SET relationshipTypeId = relationship_type.id,
          json = COALESCE(relationship.json, '{}'::jsonb) || jsonb_build_object(
            'id', relationship.relationshipId,
            'relationshipTypeId', relationship_type.id,
            'sourceTermId', COALESCE(relationship.json->>'sourceTermId', relationship.fromId),
            'relationType', relationship.relationType,
            'provenance', COALESCE(relationship.json->>'provenance', 'Manual'),
            'status', COALESCE(relationship.json->>'status', 'Approved'),
            'createdBy', COALESCE(relationship.json->>'createdBy', 'system'),
            'createdAt', COALESCE(
              (relationship.json->>'createdAt')::bigint,
              (extract(epoch from now()) * 1000)::bigint))
      FROM relationship_type_entity relationship_type
      WHERE relationship_type.name = relationship.relationType
        AND relationship.fromEntity = :entity
        AND relationship.toEntity = :entity
        AND relationship.relation = :relation
        AND (relationship.relationshipTypeId IS DISTINCT FROM relationship_type.id
          OR relationship.json->>'relationType' IS DISTINCT FROM relationship.relationType)
      """;
}
