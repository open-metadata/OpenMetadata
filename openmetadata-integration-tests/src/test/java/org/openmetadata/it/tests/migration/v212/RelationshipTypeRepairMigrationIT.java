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

package org.openmetadata.it.tests.migration.v212;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.Jdbi;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.tests.migration.ScratchDatabasePerTest;
import org.openmetadata.it.util.ScratchDatabase;
import org.openmetadata.schema.configuration.GlossaryTermRelationSettings;
import org.openmetadata.schema.configuration.GlossaryTermRelationType;
import org.openmetadata.schema.configuration.RelationCategory;
import org.openmetadata.schema.entity.data.RelationshipType;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.migration.utils.v212.RelationshipTypeRepair;
import org.openmetadata.service.ontology.LegacyRelationshipTypeMapper;
import org.openmetadata.service.ontology.RelationshipTypeValidator;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.FullyQualifiedName;

/**
 * Runs the 2.1.2 relationship type repair against real MySQL and PostgreSQL over the rows the
 * released 2.1.0 conversion stored: types a 2.1 save rejects, a dotted name under a hash no lookup
 * computes, and term links whose stored type names no type.
 */
@ExtendWith(ScratchDatabasePerTest.class)
class RelationshipTypeRepairMigrationIT implements ScratchDatabasePerTest.Target {
  private static final String GLOSSARY_TERM = "glossaryTerm";
  private static final String TABLE = "table";
  private static final int RELATED_TO = Relationship.RELATED_TO.ordinal();
  private static final String ORPHAN = "Holder Of";
  private static final String DOTTED = "part.of";

  private final String t1 = UUID.randomUUID().toString();
  private final String t2 = UUID.randomUUID().toString();
  private final String t3 = UUID.randomUUID().toString();
  private final String t4 = UUID.randomUUID().toString();

  @Override
  public void useScratchDatabase(final Jdbi jdbi) {
    final boolean mysql = ScratchDatabase.dialect() == ConnectionType.MYSQL;
    jdbi.useHandle(handle -> (mysql ? MYSQL_TABLES : POSTGRES_TABLES).forEach(handle::execute));
  }

  @Test
  void everyTypeCanBeSavedAndEveryTermLinkNamesAStoredType() {
    ScratchDatabasePerTest.jdbi()
        .useHandle(
            handle -> {
              storeAs210(handle);
              link(handle, t1, t2, GLOSSARY_TERM, "controls", typeId(handle, "controls"));
              link(handle, t2, t3, GLOSSARY_TERM, ORPHAN, null);
              link(handle, t3, t4, GLOSSARY_TERM, DOTTED, typeId(handle, DOTTED));
              link(handle, t1, t4, GLOSSARY_TERM, "", null);
              link(handle, t1, t4, GLOSSARY_TERM, "relatedTo", typeId(handle, "relatedTo"));
              link(handle, t4, t1, TABLE, ORPHAN, null);

              repair(handle);

              types(handle).forEach(RelationshipTypeValidator::validate);
              final List<URI> predicates =
                  types(handle).stream().map(RelationshipType::getRdfPredicate).toList();
              assertEquals(predicates.size(), Set.copyOf(predicates).size());
              assertEquals(
                  FullyQualifiedName.buildHash(FullyQualifiedName.quoteName(DOTTED)),
                  fqnHash(handle, DOTTED));
              assertEquals(
                  Map.of(
                      t1 + ">" + t2 + ":" + GLOSSARY_TERM, "controls",
                      t2 + ">" + t3 + ":" + GLOSSARY_TERM, "holderOf",
                      t3 + ">" + t4 + ":" + GLOSSARY_TERM, DOTTED,
                      t1 + ">" + t4 + ":" + GLOSSARY_TERM, "relatedTo",
                      t4 + ">" + t1 + ":" + TABLE, ORPHAN),
                  links(handle),
                  "a blank link already stored as relatedTo is kept once; other entities are"
                      + " never touched");
              assertEquals(ORPHAN, typeNamed(handle, "holderOf").getDisplayName());
              assertTrue(termLinksNameTheirType(handle));
            });
  }

  @Test
  void aTypeWithNoInverseIsPairedUnlessALinkWasAuthoredFromItsHigherTerm() {
    ScratchDatabasePerTest.jdbi()
        .useHandle(
            handle -> {
              store(
                  handle,
                  List.of(
                      relationType("governs"),
                      relationType("governedBy").withInverseRelation("governs"),
                      relationType("feeds"),
                      relationType("fedBy").withInverseRelation("feeds")));
              link(
                  handle, t1, t2, "governs", Map.of("relationType", "governs", "sourceTermId", t1));
              link(handle, t3, t4, "feeds", Map.of("relationType", "feeds", "sourceTermId", t4));

              repair(handle);

              assertEquals("governedBy", typeNamed(handle, "governs").getInverse().getName());
              assertNull(typeNamed(handle, "feeds").getInverse());
            });
  }

  @Test
  void aSecondRunChangesNothing() {
    ScratchDatabasePerTest.jdbi()
        .useHandle(
            handle -> {
              storeAs210(handle);
              link(handle, t2, t3, GLOSSARY_TERM, ORPHAN, null);
              repair(handle);
              final Map<String, String> typesAfterFirstRun = typeJson(handle);
              final Map<String, String> linksAfterFirstRun = linkJson(handle);

              repair(handle);

              assertEquals(typesAfterFirstRun, typeJson(handle));
              assertEquals(linksAfterFirstRun, linkJson(handle));
            });
  }

  private static void repair(final Handle handle) {
    RelationshipTypeRepair.repair(handle, ScratchDatabase.dialect());
  }

  /** The rows the released 2.1.0 conversion stored for shapes 2.0 accepted. */
  private static void storeAs210(final Handle handle) {
    store(
        handle,
        List.of(
            relationType("relatedTo").withIsSymmetric(true).withIsSystemDefined(true),
            relationType("controls").withInverseRelation("controlledBy"),
            relationType("controlledBy").withInverseRelation("controls"),
            relationType("peerOf").withIsSymmetric(true).withInverseRelation("relatedTo"),
            relationType("dependsOnRel").withRdfPredicate(URI.create("dependsOn")),
            relationType("feedsA").withRdfPredicate(URI.create("https://example.org/f")),
            relationType("feedsB").withRdfPredicate(URI.create("https://example.org/f")),
            relationType("isA")
                .withRdfPredicate(URI.create("http://www.w3.org/2000/01/rdf-schema#subClassOf")),
            relationType("oddFlags").withIsSymmetric(true).withIsAsymmetric(true),
            relationType(DOTTED)));
  }

  private static void store(final Handle handle, final List<GlossaryTermRelationType> settings) {
    final List<RelationshipType> types =
        new LegacyRelationshipTypeMapper(Clock.systemUTC())
            .map(new GlossaryTermRelationSettings().withRelationTypes(settings), "system");
    for (final RelationshipType type : types) {
      // 2.1.0 stored the bare name as the FQN and hashed it whole.
      type.setFullyQualifiedName(type.getName());
      handle
          .createUpdate(
              "INSERT INTO relationship_type_entity (fqnHash, json) VALUES (:fqnHash, "
                  + jsonValue()
                  + ")")
          .bind("fqnHash", EntityUtil.hash(type.getName()))
          .bind("json", JsonUtils.pojoToJson(type))
          .execute();
    }
  }

  private static GlossaryTermRelationType relationType(final String name) {
    return new GlossaryTermRelationType()
        .withName(name)
        .withDisplayName(name)
        .withDescription(name)
        .withCategory(RelationCategory.ASSOCIATIVE)
        .withIsCrossGlossaryAllowed(true)
        .withIsSystemDefined(false);
  }

  /** A term link as 2.1 stores it: {@code json} names the term it was authored from. */
  private static void link(
      final Handle handle,
      final String from,
      final String to,
      final String relationType,
      final Map<String, String> json) {
    insertLink(handle, from, to, GLOSSARY_TERM, relationType, null, json);
  }

  private static void link(
      final Handle handle,
      final String from,
      final String to,
      final String entity,
      final String relationType,
      final String relationshipTypeId) {
    insertLink(
        handle,
        from,
        to,
        entity,
        relationType,
        relationshipTypeId,
        Map.of("relationType", relationType));
  }

  private static void insertLink(
      final Handle handle,
      final String from,
      final String to,
      final String entity,
      final String relationType,
      final String relationshipTypeId,
      final Map<String, String> json) {
    handle
        .createUpdate(
            "INSERT INTO entity_relationship (fromId, toId, fromEntity, toEntity, relation,"
                + " relationType, json, relationshipId, relationshipTypeId) VALUES (:fromId, :toId,"
                + " :entity, :entity, :relation, :relationType, "
                + jsonValue()
                + ", :relationshipId, :relationshipTypeId)")
        .bind("fromId", from)
        .bind("toId", to)
        .bind("entity", entity)
        .bind("relation", RELATED_TO)
        .bind("relationType", relationType)
        .bind("json", JsonUtils.pojoToJson(json))
        .bind("relationshipId", UUID.randomUUID().toString())
        .bind("relationshipTypeId", relationshipTypeId)
        .execute();
  }

  private static boolean termLinksNameTheirType(final Handle handle) {
    final Map<String, String> idByName =
        types(handle).stream()
            .collect(Collectors.toMap(RelationshipType::getName, type -> type.getId().toString()));
    return handle
        .createQuery(
            "SELECT relationType, relationshipTypeId, json FROM entity_relationship"
                + " WHERE fromEntity = :entity")
        .bind("entity", GLOSSARY_TERM)
        .map(
            (row, context) ->
                idByName
                        .get(row.getString("relationType"))
                        .equals(row.getString("relationshipTypeId"))
                    && row.getString("relationType")
                        .equals(
                            JsonUtils.readTree(row.getString("json"))
                                .path("relationType")
                                .asText()))
        .list()
        .stream()
        .allMatch(Boolean::booleanValue);
  }

  private static List<RelationshipType> types(final Handle handle) {
    return handle
        .createQuery("SELECT json FROM relationship_type_entity")
        .mapTo(String.class)
        .map(json -> JsonUtils.readValue(json, RelationshipType.class))
        .list();
  }

  private static RelationshipType typeNamed(final Handle handle, final String name) {
    return types(handle).stream()
        .filter(type -> name.equals(type.getName()))
        .findFirst()
        .orElseThrow();
  }

  private static String typeId(final Handle handle, final String name) {
    return typeNamed(handle, name).getId().toString();
  }

  private static String fqnHash(final Handle handle, final String name) {
    return handle
        .createQuery("SELECT fqnHash FROM relationship_type_entity WHERE name = :name")
        .bind("name", name)
        .mapTo(String.class)
        .one();
  }

  private static Map<String, String> typeJson(final Handle handle) {
    final Map<String, String> rows = new TreeMap<>();
    handle
        .createQuery("SELECT name, fqnHash, json FROM relationship_type_entity")
        .map(
            (row, context) ->
                Map.entry(
                    row.getString("name"),
                    row.getString("fqnHash") + JsonUtils.readTree(row.getString("json"))))
        .forEach(row -> rows.put(row.getKey(), row.getValue()));
    return rows;
  }

  private static Map<String, String> linkJson(final Handle handle) {
    final Map<String, String> rows = new TreeMap<>();
    handle
        .createQuery(
            "SELECT fromId, toId, relationType, relationshipTypeId, json FROM entity_relationship")
        .map(
            (row, context) ->
                Map.entry(
                    row.getString("fromId") + ">" + row.getString("toId"),
                    row.getString("relationType")
                        + row.getString("relationshipTypeId")
                        + JsonUtils.readTree(row.getString("json"))))
        .forEach(row -> rows.merge(row.getKey(), row.getValue(), (x, y) -> x + "," + y));
    return rows;
  }

  private static Map<String, String> links(final Handle handle) {
    final Map<String, String> links = new TreeMap<>();
    handle
        .createQuery("SELECT fromId, toId, fromEntity, relationType FROM entity_relationship")
        .map(
            (row, context) ->
                Map.entry(
                    row.getString("fromId")
                        + ">"
                        + row.getString("toId")
                        + ":"
                        + row.getString("fromEntity"),
                    row.getString("relationType")))
        .forEach(link -> links.merge(link.getKey(), link.getValue(), (x, y) -> x + "," + y));
    return links;
  }

  private static String jsonValue() {
    return ScratchDatabase.dialect() == ConnectionType.MYSQL ? ":json" : "CAST(:json AS jsonb)";
  }

  /** Column types as v001/v004, 1.13.0 (relationType + primary key) and 2.1.0 create them. */
  private static final List<String> MYSQL_TABLES =
      List.of(
          """
          CREATE TABLE entity_relationship (
            fromId VARCHAR(36) NOT NULL,
            toId VARCHAR(36) NOT NULL,
            fromEntity VARCHAR(256) NOT NULL,
            toEntity VARCHAR(256) NOT NULL,
            relation TINYINT NOT NULL,
            relationType VARCHAR(64) NOT NULL DEFAULT '',
            json JSON,
            deleted BOOLEAN NOT NULL DEFAULT FALSE,
            relationshipId VARCHAR(36) DEFAULT NULL,
            relationshipTypeId VARCHAR(36) DEFAULT NULL,
            PRIMARY KEY (fromId, toId, relation, relationType),
            UNIQUE KEY relationship_id_unique (relationshipId))
          """,
          """
          CREATE TABLE relationship_type_entity (
            id VARCHAR(36) GENERATED ALWAYS AS (json_unquote(json_extract(json, '$.id'))) STORED
              NOT NULL,
            name VARCHAR(256) GENERATED ALWAYS AS (json_unquote(json_extract(json, '$.name')))
              STORED NOT NULL,
            fqnHash VARCHAR(768) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
            json JSON NOT NULL,
            deleted TINYINT(1) GENERATED ALWAYS AS (json_extract(json, '$.deleted')) STORED,
            PRIMARY KEY (id),
            UNIQUE KEY relationship_type_fqn_hash_unique (fqnHash))
            DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
          """);

  private static final List<String> POSTGRES_TABLES =
      List.of(
          """
          CREATE TABLE entity_relationship (
            fromId VARCHAR(36) NOT NULL,
            toId VARCHAR(36) NOT NULL,
            fromEntity VARCHAR(256) NOT NULL,
            toEntity VARCHAR(256) NOT NULL,
            relation SMALLINT NOT NULL,
            relationType VARCHAR(64) NOT NULL DEFAULT '',
            json JSONB,
            deleted BOOLEAN NOT NULL DEFAULT FALSE,
            relationshipId VARCHAR(36),
            relationshipTypeId VARCHAR(36),
            PRIMARY KEY (fromId, toId, relation, relationType),
            UNIQUE (relationshipId))
          """,
          """
          CREATE TABLE relationship_type_entity (
            id VARCHAR(36) GENERATED ALWAYS AS (json ->> 'id') STORED NOT NULL,
            name VARCHAR(256) GENERATED ALWAYS AS (json ->> 'name') STORED NOT NULL,
            fqnHash VARCHAR(768) NOT NULL,
            json JSONB NOT NULL,
            deleted BOOLEAN GENERATED ALWAYS AS ((json ->> 'deleted')::boolean) STORED,
            PRIMARY KEY (id),
            CONSTRAINT relationship_type_fqn_hash_unique UNIQUE (fqnHash))
          """);
}
