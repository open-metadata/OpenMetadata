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

package org.openmetadata.service.jdbi3;

import static org.openmetadata.service.jdbi3.locator.ConnectionType.MYSQL;
import static org.openmetadata.service.jdbi3.locator.ConnectionType.POSTGRES;

import java.net.URI;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import org.jdbi.v3.core.mapper.RowMapper;
import org.jdbi.v3.core.statement.StatementContext;
import org.jdbi.v3.sqlobject.config.RegisterRowMapper;
import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.customizer.BindList;
import org.jdbi.v3.sqlobject.customizer.BindMethods;
import org.jdbi.v3.sqlobject.statement.SqlQuery;
import org.jdbi.v3.sqlobject.statement.SqlUpdate;
import org.openmetadata.schema.type.OntologyChangeOperationType;
import org.openmetadata.schema.type.OntologyDeclinedDefinition;
import org.openmetadata.service.jdbi3.locator.ConnectionAwareSqlUpdate;

/** Definitions declined for an ontology, one row per operation type, IRI and content digest. */
public interface OntologyDeclinedDefinitionDAO {
  String COLUMNS =
      "ontologyId, operationType, iri, iriHash, payloadDigest, declinedBy, declinedAt, reason, "
          + "changeSetId, operationId";

  /** A row as the values its columns take. */
  record StoredDeclinedDefinition(
      String ontologyId,
      String operationType,
      String iri,
      String iriHash,
      String payloadDigest,
      String declinedBy,
      long declinedAt,
      String reason,
      String changeSetId,
      String operationId) {}

  /** Keeps the first decision of a definition: declining it again changes nothing. */
  @ConnectionAwareSqlUpdate(
      value =
          "INSERT INTO ontology_declined_definition("
              + COLUMNS
              + ") VALUES (:ontologyId, :operationType, :iri, :iriHash, :payloadDigest, "
              + ":declinedBy, :declinedAt, :reason, :changeSetId, :operationId) "
              + "ON DUPLICATE KEY UPDATE ontologyId = ontologyId",
      connectionType = MYSQL)
  @ConnectionAwareSqlUpdate(
      value =
          "INSERT INTO ontology_declined_definition("
              + COLUMNS
              + ") VALUES (:ontologyId, :operationType, :iri, :iriHash, :payloadDigest, "
              + ":declinedBy, :declinedAt, :reason, :changeSetId, :operationId) "
              + "ON CONFLICT DO NOTHING",
      connectionType = POSTGRES)
  void insertIfAbsent(@BindMethods StoredDeclinedDefinition row);

  /** Every record of the ontology whose IRI hashes to one of these, whatever its type or digest. */
  @SqlQuery(
      "SELECT "
          + COLUMNS
          + " FROM ontology_declined_definition WHERE ontologyId = :ontologyId "
          + "AND iriHash IN (<iriHashes>)")
  @RegisterRowMapper(DeclinedDefinitionMapper.class)
  List<OntologyDeclinedDefinition> findByIriHashes(
      @Bind("ontologyId") String ontologyId, @BindList("iriHashes") List<String> iriHashes);

  /** Records in the order they were declined, starting after the row the cursor names. */
  @SqlQuery(
      "SELECT "
          + COLUMNS
          + " FROM ontology_declined_definition WHERE ontologyId = :ontologyId "
          + "AND (:hasAfter = FALSE OR declinedAt > :afterAt "
          + "OR (declinedAt = :afterAt AND (operationType > :afterType "
          + "OR (operationType = :afterType AND (iriHash > :afterIriHash "
          + "OR (iriHash = :afterIriHash AND payloadDigest > :afterDigest)))))) "
          + "ORDER BY declinedAt ASC, operationType ASC, iriHash ASC, payloadDigest ASC "
          + "LIMIT :limit")
  @RegisterRowMapper(DeclinedDefinitionMapper.class)
  List<OntologyDeclinedDefinition> listAfter(
      @Bind("ontologyId") String ontologyId,
      @Bind("hasAfter") boolean hasAfter,
      @Bind("afterAt") long afterAt,
      @Bind("afterType") String afterType,
      @Bind("afterIriHash") String afterIriHash,
      @Bind("afterDigest") String afterDigest,
      @Bind("limit") int limit);

  /** Removes every record of an ontology, as its permanent deletion does. */
  @SqlUpdate("DELETE FROM ontology_declined_definition WHERE ontologyId = :ontologyId")
  void deleteByOntology(@Bind("ontologyId") String ontologyId);

  class DeclinedDefinitionMapper implements RowMapper<OntologyDeclinedDefinition> {
    @Override
    public OntologyDeclinedDefinition map(final ResultSet rows, final StatementContext context)
        throws SQLException {
      return new OntologyDeclinedDefinition()
          .withOntologyId(UUID.fromString(rows.getString("ontologyId")))
          .withOperationType(OntologyChangeOperationType.fromValue(rows.getString("operationType")))
          .withIri(URI.create(rows.getString("iri")))
          .withPayloadDigest(rows.getString("payloadDigest"))
          .withDeclinedBy(rows.getString("declinedBy"))
          .withDeclinedAt(rows.getLong("declinedAt"))
          .withReason(rows.getString("reason"))
          .withChangeSetId(UUID.fromString(rows.getString("changeSetId")))
          .withOperationId(UUID.fromString(rows.getString("operationId")));
    }
  }
}
