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

package org.openmetadata.it.tests.migration.v210;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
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
import org.openmetadata.service.migration.utils.v210.OntologyMigration;
import org.openmetadata.service.util.FullyQualifiedName;

/**
 * Runs the 2.1.0 relationship type migration against real MySQL and PostgreSQL for a 2.0 setting
 * whose inverse is free text that names no relation type. 2.0 stored a link saved from the
 * inverse end under that text, so the migration must create the inverse type and move those links
 * onto it, or 2.1 cannot read them.
 */
@ExtendWith(ScratchDatabasePerTest.class)
class OntologyInverseRepairMigrationIT implements ScratchDatabasePerTest.Target {
  private static final String SETTING = "glossaryTermRelationSettings";
  private static final String GLOSSARY_TERM = "glossaryTerm";
  private static final String TABLE = "table";
  private static final int RELATED_TO = Relationship.RELATED_TO.ordinal();
  private static final String BASE = "dependsOn";
  private static final String FREE_TEXT_INVERSE = "Dependency Of";
  private static final String CREATED_INVERSE = "dependencyOf";

  private final UUID a = UUID.randomUUID();
  private final UUID b = UUID.randomUUID();
  private final UUID c = UUID.randomUUID();

  @Override
  public void useScratchDatabase(final Jdbi jdbi) {
    final boolean mysql = ScratchDatabase.dialect() == ConnectionType.MYSQL;
    jdbi.useHandle(handle -> (mysql ? MYSQL_TABLES : POSTGRES_TABLES).forEach(handle::execute));
  }

  @Test
  void linksStoredUnderAFreeTextInverseMoveOntoTheCreatedType() {
    ScratchDatabasePerTest.jdbi()
        .useHandle(
            handle -> {
              seedSettings(handle);
              insertLink(handle, a, b, GLOSSARY_TERM, BASE);
              insertLink(handle, b, c, GLOSSARY_TERM, FREE_TEXT_INVERSE);
              insertLink(handle, a, c, GLOSSARY_TERM, FREE_TEXT_INVERSE);
              insertLink(handle, a, c, GLOSSARY_TERM, CREATED_INVERSE);
              insertLink(handle, a, b, TABLE, FREE_TEXT_INVERSE);

              migrate(handle);

              assertEquals(
                  Map.of(
                      a + ">" + b + ":" + GLOSSARY_TERM, BASE,
                      b + ">" + c + ":" + GLOSSARY_TERM, CREATED_INVERSE,
                      a + ">" + c + ":" + GLOSSARY_TERM, CREATED_INVERSE,
                      a + ">" + b + ":" + TABLE, FREE_TEXT_INVERSE),
                  links(handle),
                  "a link already stored under the created type is kept once; other entities"
                      + " are never touched");
              assertEquals(
                  CREATED_INVERSE,
                  jsonRelationType(handle, b, c),
                  "the json discriminator moves with the column");
              assertEquals(
                  CREATED_INVERSE, typeNamed(storedSettings(handle), BASE).getInverseRelation());
              assertEquals(BASE, relationshipType(handle, CREATED_INVERSE).getInverse().getName());
              assertEquals(CREATED_INVERSE, relationshipType(handle, BASE).getInverse().getName());
            });
  }

  @Test
  void aSecondRunKeepsWhat21ChangedSinceTheFirst() {
    ScratchDatabasePerTest.jdbi()
        .useHandle(
            handle -> {
              seedSettings(handle);
              insertLink(handle, b, c, GLOSSARY_TERM, FREE_TEXT_INVERSE);
              migrate(handle);
              final Map<String, String> linksAfterFirstRun = links(handle);
              final String settingsAfterFirstRun = settingsJson(handle);
              saveType(handle, relationshipType(handle, BASE).withDescription("Edited in 2.1"));
              saveType(handle, relationshipType(handle, "narrower").withDeleted(true));
              handle.execute("DELETE FROM relationship_type_entity WHERE name = 'broader'");

              migrate(handle);

              assertEquals("Edited in 2.1", relationshipType(handle, BASE).getDescription());
              assertTrue(relationshipType(handle, "narrower").getDeleted(), "stays deleted");
              assertEquals(0, relationshipTypeCount(handle, "broader"), "is not inserted again");
              assertEquals(linksAfterFirstRun, links(handle));
              assertEquals(settingsAfterFirstRun, settingsJson(handle));
            });
  }

  @Test
  void aNameDefinedTwiceConvertsToOneType() {
    ScratchDatabasePerTest.jdbi()
        .useHandle(
            handle -> {
              seedSettings(
                  handle,
                  List.of(
                      relationType("owns", "Owns", null),
                      relationType("owns", "Owns Again", null)));

              migrate(handle);

              assertEquals(1, relationshipTypeCount(handle, "owns"));
            });
  }

  @Test
  void namesWithASpaceOrADotConvertUnderTheHashTheirLookupComputes() {
    ScratchDatabasePerTest.jdbi()
        .useHandle(
            handle -> {
              seedSettings(
                  handle,
                  List.of(
                      relationType("held by", "Held By", null),
                      relationType("part.of", "Part Of", null)));

              migrate(handle);

              for (final String name : List.of("held by", "part.of")) {
                assertEquals(
                    FullyQualifiedName.buildHash(FullyQualifiedName.quoteName(name)),
                    fqnHash(handle, name),
                    name);
              }
            });
  }

  private static void migrate(final Handle handle) {
    OntologyMigration.migrateRelationshipTypes(handle, ScratchDatabase.dialect());
  }

  private static void seedSettings(final Handle handle) {
    seedSettings(
        handle,
        List.of(
            relationType(BASE, "Depends On", FREE_TEXT_INVERSE),
            relationType("broader", "Broader", "narrower"),
            relationType("narrower", "Narrower", "broader")));
  }

  private static void seedSettings(
      final Handle handle, final List<GlossaryTermRelationType> relationTypes) {
    final GlossaryTermRelationSettings settings =
        new GlossaryTermRelationSettings().withRelationTypes(relationTypes);
    handle
        .createUpdate(
            "INSERT INTO openmetadata_settings (configType, json) VALUES (:configType, "
                + jsonValue()
                + ")")
        .bind("configType", SETTING)
        .bind("json", JsonUtils.pojoToJson(settings))
        .execute();
  }

  private static GlossaryTermRelationType relationType(
      final String name, final String displayName, final String inverse) {
    return new GlossaryTermRelationType()
        .withName(name)
        .withDisplayName(displayName)
        .withDescription(displayName)
        .withInverseRelation(inverse)
        .withCategory(RelationCategory.ASSOCIATIVE)
        .withIsCrossGlossaryAllowed(true)
        .withIsSystemDefined(false);
  }

  private static void insertLink(
      final Handle handle,
      final UUID from,
      final UUID to,
      final String entity,
      final String relationType) {
    handle
        .createUpdate(
            "INSERT INTO entity_relationship"
                + " (fromId, toId, fromEntity, toEntity, relation, relationType, json)"
                + " VALUES (:fromId, :toId, :entity, :entity, :relation, :relationType, "
                + jsonValue()
                + ")")
        .bind("fromId", from.toString())
        .bind("toId", to.toString())
        .bind("entity", entity)
        .bind("relation", RELATED_TO)
        .bind("relationType", relationType)
        .bind("json", JsonUtils.pojoToJson(Map.of("relationType", relationType)))
        .execute();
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

  private static String jsonRelationType(final Handle handle, final UUID from, final UUID to) {
    return handle
        .createQuery("SELECT json FROM entity_relationship WHERE fromId = :fromId AND toId = :toId")
        .bind("fromId", from.toString())
        .bind("toId", to.toString())
        .mapTo(String.class)
        .map(json -> JsonUtils.readTree(json).path("relationType").asText())
        .one();
  }

  private static String settingsJson(final Handle handle) {
    return handle
        .createQuery("SELECT json FROM openmetadata_settings WHERE configType = :configType")
        .bind("configType", SETTING)
        .mapTo(String.class)
        .one();
  }

  private static GlossaryTermRelationSettings storedSettings(final Handle handle) {
    return JsonUtils.readValue(settingsJson(handle), GlossaryTermRelationSettings.class);
  }

  private static GlossaryTermRelationType typeNamed(
      final GlossaryTermRelationSettings settings, final String name) {
    return settings.getRelationTypes().stream()
        .filter(type -> name.equals(type.getName()))
        .findFirst()
        .orElseThrow();
  }

  private static RelationshipType relationshipType(final Handle handle, final String name) {
    return handle
        .createQuery("SELECT json FROM relationship_type_entity WHERE name = :name")
        .bind("name", name)
        .mapTo(String.class)
        .map(json -> JsonUtils.readValue(json, RelationshipType.class))
        .one();
  }

  private static int relationshipTypeCount(final Handle handle, final String name) {
    return handle
        .createQuery("SELECT COUNT(*) FROM relationship_type_entity WHERE name = :name")
        .bind("name", name)
        .mapTo(Integer.class)
        .one();
  }

  private static String fqnHash(final Handle handle, final String name) {
    return handle
        .createQuery("SELECT fqnHash FROM relationship_type_entity WHERE name = :name")
        .bind("name", name)
        .mapTo(String.class)
        .one();
  }

  /** Stands for a 2.1 write of the type, which keeps its row and replaces its json. */
  private static void saveType(final Handle handle, final RelationshipType type) {
    handle
        .createUpdate(
            "UPDATE relationship_type_entity SET json = " + jsonValue() + " WHERE id = :id")
        .bind("json", JsonUtils.pojoToJson(type))
        .bind("id", type.getId().toString())
        .execute();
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
            PRIMARY KEY (fromId, toId, relation, relationType))
          """,
          """
          CREATE TABLE openmetadata_settings (
            id MEDIUMINT NOT NULL AUTO_INCREMENT,
            configType VARCHAR(36) NOT NULL,
            json JSON NOT NULL,
            PRIMARY KEY (id, configType),
            UNIQUE (configType))
          """,
          """
          CREATE TABLE relationship_type_entity (
            id VARCHAR(36) GENERATED ALWAYS AS (json_unquote(json_extract(json, '$.id'))) STORED
              NOT NULL,
            name VARCHAR(256) GENERATED ALWAYS AS (json_unquote(json_extract(json, '$.name')))
              STORED NOT NULL,
            fqnHash VARCHAR(768) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
            json JSON NOT NULL,
            PRIMARY KEY (id),
            UNIQUE KEY relationship_type_fqn_hash_unique (fqnHash))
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
            PRIMARY KEY (fromId, toId, relation, relationType))
          """,
          """
          CREATE TABLE openmetadata_settings (
            id SERIAL NOT NULL,
            configType VARCHAR(36) NOT NULL,
            json JSONB NOT NULL,
            PRIMARY KEY (id, configType),
            UNIQUE (configType))
          """,
          """
          CREATE TABLE relationship_type_entity (
            id VARCHAR(36) GENERATED ALWAYS AS (json ->> 'id') STORED NOT NULL,
            name VARCHAR(256) GENERATED ALWAYS AS (json ->> 'name') STORED NOT NULL,
            fqnHash VARCHAR(768) NOT NULL,
            json JSONB NOT NULL,
            PRIMARY KEY (id),
            CONSTRAINT relationship_type_fqn_hash_unique UNIQUE (fqnHash))
          """);
}
