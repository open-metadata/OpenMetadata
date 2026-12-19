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

package org.openmetadata.service.jdbi3;

import static org.openmetadata.service.jdbi3.locator.ConnectionType.MYSQL;
import static org.openmetadata.service.jdbi3.locator.ConnectionType.POSTGRES;

import com.fasterxml.jackson.core.type.TypeReference;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jdbi.v3.core.mapper.RowMapper;
import org.jdbi.v3.core.statement.StatementContext;
import org.jdbi.v3.sqlobject.config.RegisterConstructorMapper;
import org.jdbi.v3.sqlobject.config.RegisterRowMapper;
import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.customizer.BindList;
import org.jdbi.v3.sqlobject.customizer.BindMethods;
import org.jdbi.v3.sqlobject.customizer.Define;
import org.jdbi.v3.sqlobject.statement.SqlQuery;
import org.jdbi.v3.sqlobject.statement.SqlUpdate;
import org.openmetadata.schema.type.OntologyBindingAssetType;
import org.openmetadata.schema.type.OntologyBindingRole;
import org.openmetadata.schema.type.OntologyColumnBinding;
import org.openmetadata.schema.type.OntologyRowFilter;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.jdbi3.locator.ConnectionAwareSqlQuery;
import org.openmetadata.service.jdbi3.locator.ConnectionAwareSqlUpdate;
import org.openmetadata.service.util.jdbi.BindUUID;

/** One row per native concept and bound catalog asset, ordered by asset id within a concept. */
public interface OntologyConceptBindingDAO {
  String COLUMNS =
      "conceptId, assetId, assetType, assetFqnHash, columnBindings, bindingRole, subjectKey, "
          + "rowFilter";
  String BINDING_COLUMNS =
      "binding.conceptId, binding.assetId, binding.assetType, binding.assetFqnHash, "
          + "binding.columnBindings, binding.bindingRole, binding.subjectKey, binding.rowFilter";
  String IDENTITY_ROLE = "identity";
  String CONTRIBUTING_ROLE = "contributing";
  String BOUND_CONCEPTS =
      "FROM ontology_concept_binding binding "
          + "JOIN ontology_concept_entity concept ON concept.id = binding.conceptId "
          + "WHERE concept.ontologyId = :ontologyId AND concept.deleted = FALSE";

  /**
   * {@code role}, {@code subjectKey} and {@code rowFilter} are null on every asset that is not a
   * table and on table rows nobody has assigned, which includes every row written before they
   * existed.
   */
  record BindingRow(
      UUID conceptId,
      UUID assetId,
      OntologyBindingAssetType assetType,
      String assetFqnHash,
      List<OntologyColumnBinding> columns,
      OntologyBindingRole role,
      List<List<String>> subjectKey,
      OntologyRowFilter rowFilter) {
    public BindingRow(
        final UUID conceptId,
        final UUID assetId,
        final OntologyBindingAssetType assetType,
        final String assetFqnHash,
        final List<OntologyColumnBinding> columns) {
      this(conceptId, assetId, assetType, assetFqnHash, columns, null, null, null);
    }

    public static Map<OntologyBindingAssetType, List<UUID>> assetIdsByType(
        final List<BindingRow> rows) {
      final Map<OntologyBindingAssetType, List<UUID>> ids =
          new EnumMap<>(OntologyBindingAssetType.class);
      for (final BindingRow row : rows) {
        ids.computeIfAbsent(row.assetType(), type -> new ArrayList<>()).add(row.assetId());
      }
      return ids;
    }
  }

  /** One row as the values its columns take, with each JSON column already serialized. */
  record StoredBinding(
      String conceptId,
      String assetId,
      String assetType,
      String assetFqnHash,
      String columnBindings,
      String bindingRole,
      String subjectKey,
      String rowFilter) {}

  record ConceptAssetCount(UUID conceptId, long assetCount) {}

  record BindingPosition(UUID conceptId, UUID assetId) {}

  record LiveAsset(UUID id, String serviceType) {}

  record BoundAsset(String assetType, String assetId) {}

  @ConnectionAwareSqlUpdate(
      value =
          "INSERT INTO ontology_concept_binding("
              + COLUMNS
              + ") VALUES (:conceptId, :assetId, :assetType, :assetFqnHash, :columnBindings, "
              + ":bindingRole, :subjectKey, :rowFilter) "
              + "ON DUPLICATE KEY UPDATE assetType = VALUES(assetType), "
              + "assetFqnHash = VALUES(assetFqnHash), columnBindings = VALUES(columnBindings), "
              + "bindingRole = VALUES(bindingRole), subjectKey = VALUES(subjectKey), "
              + "rowFilter = VALUES(rowFilter)",
      connectionType = MYSQL)
  @ConnectionAwareSqlUpdate(
      value =
          "INSERT INTO ontology_concept_binding("
              + COLUMNS
              + ") VALUES (:conceptId, :assetId, :assetType, :assetFqnHash, "
              + "(:columnBindings :: jsonb), :bindingRole, (:subjectKey :: jsonb), "
              + "(:rowFilter :: jsonb)) "
              + "ON CONFLICT (conceptId, assetId) DO UPDATE SET assetType = EXCLUDED.assetType, "
              + "assetFqnHash = EXCLUDED.assetFqnHash, columnBindings = EXCLUDED.columnBindings, "
              + "bindingRole = EXCLUDED.bindingRole, subjectKey = EXCLUDED.subjectKey, "
              + "rowFilter = EXCLUDED.rowFilter",
      connectionType = POSTGRES)
  void upsert(@BindMethods StoredBinding binding);

  @SqlUpdate(
      "DELETE FROM ontology_concept_binding WHERE conceptId = :conceptId AND assetId = :assetId")
  int delete(@BindUUID("conceptId") UUID conceptId, @BindUUID("assetId") UUID assetId);

  @SqlUpdate(
      "DELETE FROM ontology_concept_binding WHERE conceptId = :conceptId "
          + "AND assetId IN (<assetIds>)")
  void deleteAssets(
      @BindUUID("conceptId") UUID conceptId, @BindList("assetIds") List<String> assetIds);

  @SqlUpdate("DELETE FROM ontology_concept_binding WHERE conceptId = :conceptId")
  void deleteConcept(@BindUUID("conceptId") UUID conceptId);

  @SqlQuery(
      "SELECT "
          + COLUMNS
          + " FROM ontology_concept_binding WHERE conceptId = :conceptId AND assetId = :assetId "
          + "LIMIT 1")
  @RegisterRowMapper(BindingRowMapper.class)
  BindingRow find(@BindUUID("conceptId") UUID conceptId, @BindUUID("assetId") UUID assetId);

  @SqlQuery(
      "SELECT "
          + COLUMNS
          + " FROM ontology_concept_binding WHERE assetId = :assetId AND conceptId > :after "
          + "ORDER BY conceptId ASC LIMIT :limit")
  @RegisterRowMapper(BindingRowMapper.class)
  List<BindingRow> listForAssetAfter(
      @BindUUID("assetId") UUID assetId, @Bind("after") String after, @Bind("limit") int limit);

  /** The first {@code perAsset} rows of each asset in concept id order, in one statement. */
  @SqlQuery(
      "SELECT "
          + COLUMNS
          + " FROM (SELECT "
          + COLUMNS
          + ", ROW_NUMBER() OVER (PARTITION BY assetId ORDER BY conceptId ASC) AS bindingOrder "
          + "FROM ontology_concept_binding WHERE assetId IN (<assetIds>)) ranked "
          + "WHERE bindingOrder <= :perAsset ORDER BY assetId ASC, conceptId ASC")
  @RegisterRowMapper(BindingRowMapper.class)
  List<BindingRow> listFirstForAssets(
      @BindList("assetIds") List<String> assetIds, @Bind("perAsset") int perAsset);

  @SqlQuery(
      "SELECT "
          + COLUMNS
          + " FROM ontology_concept_binding WHERE assetId IN (<assetIds>) "
          + "ORDER BY assetId ASC, conceptId ASC")
  @RegisterRowMapper(BindingRowMapper.class)
  List<BindingRow> listForAssets(@BindList("assetIds") List<String> assetIds);

  /**
   * The assets bound to any concept of one ontology, deleted concepts included, each once and in
   * asset id order: what a change of the ontology's active release can re-project.
   */
  @SqlQuery(
      "SELECT DISTINCT binding.assetType, binding.assetId FROM ontology_concept_binding binding "
          + "JOIN ontology_concept_entity concept ON concept.id = binding.conceptId "
          + "WHERE concept.ontologyId = :ontologyId AND binding.assetId > :after "
          + "ORDER BY binding.assetId ASC LIMIT :limit")
  @RegisterConstructorMapper(BoundAsset.class)
  List<BoundAsset> listBoundAssets(
      @Bind("ontologyId") String ontologyId, @Bind("after") String after, @Bind("limit") int limit);

  @SqlQuery(
      "SELECT "
          + COLUMNS
          + " FROM ontology_concept_binding WHERE conceptId = :conceptId AND assetId > :after "
          + "ORDER BY assetId ASC LIMIT :limit")
  @RegisterRowMapper(BindingRowMapper.class)
  List<BindingRow> listAfter(
      @BindUUID("conceptId") UUID conceptId, @Bind("after") String after, @Bind("limit") int limit);

  @SqlQuery(
      "SELECT "
          + COLUMNS
          + " FROM ontology_concept_binding WHERE conceptId IN (<conceptIds>) "
          + "AND (:hasAfter = FALSE OR conceptId > :afterConceptId "
          + "OR (conceptId = :afterConceptId AND assetId > :afterAssetId)) "
          + "ORDER BY conceptId ASC, assetId ASC LIMIT :limit")
  @RegisterRowMapper(BindingRowMapper.class)
  List<BindingRow> listForConceptsAfter(
      @BindList("conceptIds") List<String> conceptIds,
      @Bind("hasAfter") boolean hasAfter,
      @Bind("afterConceptId") String afterConceptId,
      @Bind("afterAssetId") String afterAssetId,
      @Bind("limit") int limit);

  /** The first {@code perConcept} table rows of each concept in asset id order, in one statement. */
  @SqlQuery(
      "SELECT "
          + COLUMNS
          + " FROM (SELECT "
          + COLUMNS
          + ", ROW_NUMBER() OVER (PARTITION BY conceptId ORDER BY assetId ASC) AS bindingOrder "
          + "FROM ontology_concept_binding WHERE conceptId IN (<conceptIds>) "
          + "AND assetType = 'table') ranked "
          + "WHERE bindingOrder <= :perConcept ORDER BY conceptId ASC, assetId ASC")
  @RegisterRowMapper(BindingRowMapper.class)
  List<BindingRow> listFirstTablesForConcepts(
      @BindList("conceptIds") List<String> conceptIds, @Bind("perConcept") int perConcept);

  String IDENTITY_FIRST_RANKED =
      " FROM (SELECT "
          + COLUMNS
          + ", ROW_NUMBER() OVER (PARTITION BY conceptId ORDER BY "
          + "CASE WHEN bindingRole = '"
          + IDENTITY_ROLE
          + "' THEN 0 ELSE 1 END ASC, assetId ASC) AS bindingOrder "
          + "FROM ontology_concept_binding WHERE conceptId IN (<conceptIds>) "
          + "AND assetType = 'table'";
  String RANKED_PAGE =
      ") ranked WHERE bindingOrder <= :perConcept "
          + "ORDER BY conceptId ASC, assetId ASC LIMIT :limit";

  /**
   * For each concept, its identity table row first and then its other table rows in asset id
   * order, up to {@code perConcept} rows, in one statement. The statement carries a limit of {@code
   * perConcept} rows for each concept asked about, which it can never reach.
   */
  @SqlQuery("SELECT " + COLUMNS + IDENTITY_FIRST_RANKED + RANKED_PAGE)
  @RegisterRowMapper(BindingRowMapper.class)
  List<BindingRow> listIdentityFirstTablesForConcepts(
      @BindList("conceptIds") List<String> conceptIds,
      @Bind("perConcept") int perConcept,
      @Bind("limit") int limit);

  /**
   * For each concept, its identity table row first and then its contributing table rows in asset
   * id order, up to {@code perConcept} rows, in one statement: the rows that can hold a join.
   * Unassigned rows are left out, so they never take a place from a contributing row.
   */
  @SqlQuery(
      "SELECT "
          + COLUMNS
          + IDENTITY_FIRST_RANKED
          + " AND bindingRole IN ('"
          + IDENTITY_ROLE
          + "', '"
          + CONTRIBUTING_ROLE
          + "')"
          + RANKED_PAGE)
  @RegisterRowMapper(BindingRowMapper.class)
  List<BindingRow> listJoinHoldersForConcepts(
      @BindList("conceptIds") List<String> conceptIds,
      @Bind("perConcept") int perConcept,
      @Bind("limit") int limit);

  /** The identity table rows of these concepts. A concept holds at most one live identity table. */
  @SqlQuery(
      "SELECT "
          + COLUMNS
          + " FROM ontology_concept_binding WHERE conceptId IN (<conceptIds>) "
          + "AND bindingRole = '"
          + IDENTITY_ROLE
          + "' ORDER BY conceptId ASC, assetId ASC")
  @RegisterRowMapper(BindingRowMapper.class)
  List<BindingRow> listIdentityRows(@BindList("conceptIds") List<String> conceptIds);

  /** The first contributing table rows of one concept, in asset id order. */
  @SqlQuery(
      "SELECT "
          + COLUMNS
          + " FROM ontology_concept_binding WHERE conceptId = :conceptId "
          + "AND bindingRole = '"
          + CONTRIBUTING_ROLE
          + "' ORDER BY assetId ASC LIMIT :limit")
  @RegisterRowMapper(BindingRowMapper.class)
  List<BindingRow> listContributingRows(
      @BindUUID("conceptId") UUID conceptId, @Bind("limit") int limit);

  /** One page of the table rows of an ontology's live concepts, in concept then asset id order. */
  @SqlQuery(
      "SELECT "
          + BINDING_COLUMNS
          + " "
          + BOUND_CONCEPTS
          + " AND binding.assetType = 'table' "
          + "AND (:hasAfter = FALSE OR binding.conceptId > :afterConceptId "
          + "OR (binding.conceptId = :afterConceptId AND binding.assetId > :afterAssetId)) "
          + "ORDER BY binding.conceptId ASC, binding.assetId ASC LIMIT :limit")
  @RegisterRowMapper(BindingRowMapper.class)
  List<BindingRow> listTablesForOntologyAfter(
      @BindUUID("ontologyId") UUID ontologyId,
      @Bind("hasAfter") boolean hasAfter,
      @Bind("afterConceptId") String afterConceptId,
      @Bind("afterAssetId") String afterAssetId,
      @Bind("limit") int limit);

  @SqlQuery(
      "SELECT binding.conceptId, COUNT(*) AS assetCount "
          + BOUND_CONCEPTS
          + " GROUP BY binding.conceptId, concept.name "
          + "ORDER BY assetCount DESC, concept.name ASC, binding.conceptId ASC "
          + "LIMIT :limit OFFSET :offset")
  @RegisterRowMapper(ConceptAssetCountMapper.class)
  List<ConceptAssetCount> listBoundConcepts(
      @BindUUID("ontologyId") UUID ontologyId,
      @Bind("limit") int limit,
      @Bind("offset") int offset);

  @SqlQuery("SELECT COUNT(DISTINCT binding.conceptId) " + BOUND_CONCEPTS)
  int countBoundConcepts(@BindUUID("ontologyId") UUID ontologyId);

  @ConnectionAwareSqlQuery(
      value =
          "SELECT id, JSON_UNQUOTE(JSON_EXTRACT(json, '$.serviceType')) AS serviceType "
              + "FROM <table> WHERE id IN (<ids>) AND deleted = FALSE",
      connectionType = MYSQL)
  @ConnectionAwareSqlQuery(
      value =
          "SELECT id, json ->> 'serviceType' AS serviceType "
              + "FROM <table> WHERE id IN (<ids>) AND deleted = FALSE",
      connectionType = POSTGRES)
  @RegisterRowMapper(LiveAssetMapper.class)
  List<LiveAsset> findLiveAssets(@Define("table") String table, @BindList("ids") List<String> ids);

  class BindingRowMapper implements RowMapper<BindingRow> {
    private static final TypeReference<List<List<String>>> SUBJECT_KEY = new TypeReference<>() {};

    @Override
    public BindingRow map(final ResultSet rs, final StatementContext ctx) throws SQLException {
      return new BindingRow(
          UUID.fromString(rs.getString("conceptId")),
          UUID.fromString(rs.getString("assetId")),
          OntologyBindingAssetType.fromValue(rs.getString("assetType")),
          rs.getString("assetFqnHash"),
          JsonUtils.readObjects(rs.getString("columnBindings"), OntologyColumnBinding.class),
          role(rs.getString("bindingRole")),
          subjectKey(rs.getString("subjectKey")),
          rowFilter(rs.getString("rowFilter")));
    }

    private static OntologyBindingRole role(final String stored) {
      return stored == null ? null : OntologyBindingRole.fromValue(stored);
    }

    private static List<List<String>> subjectKey(final String stored) {
      return stored == null ? null : JsonUtils.readValue(stored, SUBJECT_KEY);
    }

    private static OntologyRowFilter rowFilter(final String stored) {
      return stored == null ? null : JsonUtils.readValue(stored, OntologyRowFilter.class);
    }
  }

  class ConceptAssetCountMapper implements RowMapper<ConceptAssetCount> {
    @Override
    public ConceptAssetCount map(final ResultSet rs, final StatementContext ctx)
        throws SQLException {
      return new ConceptAssetCount(
          UUID.fromString(rs.getString("conceptId")), rs.getLong("assetCount"));
    }
  }

  class LiveAssetMapper implements RowMapper<LiveAsset> {
    @Override
    public LiveAsset map(final ResultSet rs, final StatementContext ctx) throws SQLException {
      return new LiveAsset(UUID.fromString(rs.getString("id")), rs.getString("serviceType"));
    }
  }
}
