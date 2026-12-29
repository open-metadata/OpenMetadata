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

package org.openmetadata.service.jdbi3;

import static org.openmetadata.service.exception.CatalogExceptionMessage.entityNotFound;
import static org.openmetadata.service.jdbi3.locator.ConnectionType.MYSQL;
import static org.openmetadata.service.jdbi3.locator.ConnectionType.POSTGRES;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import lombok.SneakyThrows;
import org.apache.commons.collections4.CollectionUtils;
import org.jdbi.v3.core.mapper.RowMapper;
import org.jdbi.v3.core.statement.StatementContext;
import org.jdbi.v3.sqlobject.config.RegisterRowMapper;
import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.customizer.BindList;
import org.jdbi.v3.sqlobject.customizer.BindMap;
import org.jdbi.v3.sqlobject.customizer.BindMethods;
import org.jdbi.v3.sqlobject.customizer.Define;
import org.jdbi.v3.sqlobject.statement.BatchChunkSize;
import org.jdbi.v3.sqlobject.statement.SqlQuery;
import org.jdbi.v3.sqlobject.statement.SqlUpdate;
import org.jdbi.v3.sqlobject.transaction.Transaction;
import org.openmetadata.common.utils.CommonUtil;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.CatalogExceptionMessage;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.locator.ConnectionAwareSqlBatch;
import org.openmetadata.service.jdbi3.locator.ConnectionAwareSqlQuery;
import org.openmetadata.service.jdbi3.locator.ConnectionAwareSqlUpdate;
import org.openmetadata.service.util.FullyQualifiedName;
import org.openmetadata.service.util.jdbi.BindFQN;
import org.openmetadata.service.util.jdbi.BindJson;
import org.openmetadata.service.util.jdbi.BindUUID;
import org.openmetadata.service.workflows.searchIndex.ReindexingUtil;

public interface EntityDAO<T extends EntityInterface<?>> {
  org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(EntityDAO.class);

  /**
   * Maximum number of values expanded into a single SQL IN-list. JDBI's {@code @BindList}
   * produces one bind parameter per element. OpenMetadata supports MySQL and PostgreSQL —
   * PostgreSQL's protocol caps each statement at 65535 bind parameters
   * (the {@code int2}-size {@code numParams} field), and MySQL's {@code max_allowed_packet}
   * caps total statement size. 30k UUID/hash strings stays comfortably under both: each
   * UUID is ~36 chars, so an IN-list of this size is ~1MB on the wire (well below the 64MB
   * MySQL default) and still leaves headroom for Postgres's parameter ceiling. Callers that
   * may exceed this size must chunk their input lists; helpers in this interface
   * ({@link #findEntitiesByIds}, {@link #findEntityByNames}, {@link #findReferencesByIds},
   * {@link #findReferencesByFqns}, {@link #deleteByIds}) already do. (SQL Server isn't a
   * supported connection type here — its ~2100 sp_executesql cap would require a separate, much
   * smaller constant if it ever is.)
   */
  int MAX_IN_LIST_CHUNK_SIZE = 30_000;

  /**
   * Run a SQL IN-list query in {@link #MAX_IN_LIST_CHUNK_SIZE}-sized chunks and concatenate the
   * results, keeping each statement under the database parameter ceiling. For inputs at or below
   * the chunk size the list is passed straight through, preserving the single-query behavior (and
   * the caller's empty-list handling) exactly. When chunking is required the ids are de-duplicated
   * first (encounter order preserved) so a value split across two chunks is not queried twice and
   * cannot duplicate result rows — matching the semantics of a single {@code IN (...)}, which
   * ignores duplicate values.
   */
  static <I, R> List<R> queryInChunks(List<I> ids, Function<List<I>, List<R>> query) {
    List<R> result;
    if (ids != null && ids.size() > MAX_IN_LIST_CHUNK_SIZE) {
      List<I> distinctIds = ids.stream().distinct().toList();
      result = new ArrayList<>(distinctIds.size());
      for (int i = 0; i < distinctIds.size(); i += MAX_IN_LIST_CHUNK_SIZE) {
        int end = Math.min(i + MAX_IN_LIST_CHUNK_SIZE, distinctIds.size());
        result.addAll(query.apply(distinctIds.subList(i, end)));
      }
    } else {
      result = query.apply(ids);
    }
    return result;
  }

  /**
   * Void counterpart of {@link #queryInChunks} for chunked IN-list updates/deletes. De-duplicates
   * before chunking for the same reason: a value split across chunks would otherwise issue a
   * redundant statement, whereas a single {@code WHERE id IN (...)} affects each row once.
   */
  static <I> void updateInChunks(List<I> ids, Consumer<List<I>> update) {
    if (ids != null && ids.size() > MAX_IN_LIST_CHUNK_SIZE) {
      List<I> distinctIds = ids.stream().distinct().toList();
      for (int i = 0; i < distinctIds.size(); i += MAX_IN_LIST_CHUNK_SIZE) {
        int end = Math.min(i + MAX_IN_LIST_CHUNK_SIZE, distinctIds.size());
        update.accept(distinctIds.subList(i, end));
      }
    } else {
      update.accept(ids);
    }
  }

  /** Methods that need to be overridden by interfaces extending this */
  String getTableName();

  Class<T> getEntityClass();

  default String getNameHashColumn() {
    return "nameHash";
  }

  default boolean supportsSoftDelete() {
    return true;
  }

  /** Common queries for all entities implemented here. Do not override. */
  @ConnectionAwareSqlUpdate(
      value = "INSERT INTO <table> (<nameHashColumn>, json) VALUES (:nameHashColumnValue, :json)",
      connectionType = MYSQL)
  @ConnectionAwareSqlUpdate(
      value =
          "INSERT INTO <table> (<nameHashColumn>, json) VALUES (:nameHashColumnValue, :json :: jsonb)",
      connectionType = POSTGRES)
  void insert(
      @Define("table") String table,
      @Define("nameHashColumn") String nameHashColumn,
      @BindFQN("nameHashColumnValue") String nameHashColumnValue,
      @BindJson("json") String json);

  /** Common queries for all entities implemented here. Do not override. */
  @Transaction
  @ConnectionAwareSqlBatch(
      value = "INSERT INTO <table> (<nameHashColumn>, json) VALUES (:nameHashColumnValue, :json)",
      connectionType = MYSQL)
  @ConnectionAwareSqlBatch(
      value =
          "INSERT INTO <table> (<nameHashColumn>, json) VALUES (:nameHashColumnValue, :json :: jsonb)",
      connectionType = POSTGRES)
  @BatchChunkSize(100)
  void insertMany(
      @Define("table") String table,
      @Define("nameHashColumn") String nameHashColumn,
      @BindFQN("nameHashColumnValue") List<String> nameHashColumnValue,
      @BindJson("json") List<String> json);

  @ConnectionAwareSqlUpdate(
      value =
          "UPDATE <table> SET  json = :json, <nameHashColumn> = :nameHashColumnValue WHERE id = :id",
      connectionType = MYSQL)
  @ConnectionAwareSqlUpdate(
      value =
          "UPDATE <table> SET  json = (:json :: jsonb), <nameHashColumn> = :nameHashColumnValue WHERE id = :id",
      connectionType = POSTGRES)
  void update(
      @Define("table") String table,
      @Define("nameHashColumn") String nameHashColumn,
      @BindFQN("nameHashColumnValue") String nameHashColumnValue,
      @Bind("id") String id,
      @BindJson("json") String json);

  @Transaction
  @ConnectionAwareSqlBatch(
      value =
          "UPDATE <table> SET json = :json, <nameHashColumn> = :nameHashColumnValue WHERE id = :id",
      connectionType = MYSQL)
  @ConnectionAwareSqlBatch(
      value =
          "UPDATE <table> SET json = (:json :: jsonb), <nameHashColumn> = :nameHashColumnValue WHERE id = :id",
      connectionType = POSTGRES)
  @BatchChunkSize(100)
  void updateMany(
      @Define("table") String table,
      @Define("nameHashColumn") String nameHashColumn,
      @BindFQN("nameHashColumnValue") List<String> nameHashColumnValue,
      @BindUUID("id") List<UUID> ids,
      @BindJson("json") List<String> json);

  /**
   * Update entity with optimistic locking using version check.
   * Returns the number of rows updated (0 if version mismatch, 1 if successful)
   */
  @ConnectionAwareSqlUpdate(
      value =
          "UPDATE <table> SET json = :json, <nameHashColumn> = :nameHashColumnValue "
              + "WHERE id = :id AND JSON_UNQUOTE(JSON_EXTRACT(json, '$.version')) = :version",
      connectionType = MYSQL)
  @ConnectionAwareSqlUpdate(
      value =
          "UPDATE <table> SET json = (:json :: jsonb), <nameHashColumn> = :nameHashColumnValue "
              + "WHERE id = :id AND (json->>'version')::text = :version",
      connectionType = POSTGRES)
  int updateWithVersion(
      @Define("table") String table,
      @Define("nameHashColumn") String nameHashColumn,
      @BindFQN("nameHashColumnValue") String nameHashColumnValue,
      @Bind("id") String id,
      @BindJson("json") String json,
      @Bind("version") String version);

  /**
   * Optimistic content-based compare-and-swap. Rewrites the row only when its stored json still
   * equals {@code expectedJson} (the snapshot last read). Returns the number of rows updated (0
   * when another writer changed the row in the meantime, 1 on success). Lets background rewrites
   * detect lost-update races without bumping the entity version or writing version history.
   */
  @ConnectionAwareSqlUpdate(
      value =
          "UPDATE <table> SET json = :json, <nameHashColumn> = :nameHashColumnValue "
              + "WHERE id = :id AND json = CAST(:expectedJson AS JSON)",
      connectionType = MYSQL)
  @ConnectionAwareSqlUpdate(
      value =
          "UPDATE <table> SET json = (:json :: jsonb), <nameHashColumn> = :nameHashColumnValue "
              + "WHERE id = :id AND json = (:expectedJson :: jsonb)",
      connectionType = POSTGRES)
  int updateIfMatches(
      @Define("table") String table,
      @Define("nameHashColumn") String nameHashColumn,
      @BindFQN("nameHashColumnValue") String nameHashColumnValue,
      @Bind("id") String id,
      @BindJson("json") String json,
      @BindJson("expectedJson") String expectedJson);

  /**
   * List (id, fullyQualifiedName) pairs for all rows whose FQN hash begins with {@code
   * oldPrefixHash}. Used by rename cascade flows to enumerate which children need cache
   * invalidation before an {@link #updateFqn} bulk rewrite.
   */
  @ConnectionAwareSqlQuery(
      value =
          "SELECT id, JSON_UNQUOTE(JSON_EXTRACT(json, '$.fullyQualifiedName')) AS fqn FROM <table> "
              + "WHERE <nameHashColumn> LIKE :prefix",
      connectionType = MYSQL)
  @ConnectionAwareSqlQuery(
      value =
          "SELECT id, json->>'fullyQualifiedName' AS fqn FROM <table> "
              + "WHERE <nameHashColumn> LIKE :prefix",
      connectionType = POSTGRES)
  @RegisterRowMapper(EntityIdFqnPairMapper.class)
  List<EntityIdFqnPair> listIdFqnByPrefixHash(
      @Define("table") String table,
      @Define("nameHashColumn") String nameHashColumn,
      @Bind("prefix") String prefix);

  default List<EntityIdFqnPair> listDescendantIdFqnByPrefix(String oldPrefix) {
    if (!getNameHashColumn().equals("fqnHash")) {
      return List.of();
    }
    String prefixPattern = FullyQualifiedName.buildHash(oldPrefix) + ".%";
    return listIdFqnByPrefixHash(getTableName(), getNameHashColumn(), prefixPattern);
  }

  @SqlQuery(
      "SELECT e.id FROM <table> e WHERE e.<nameHashColumn> LIKE :prefix AND ("
          + "EXISTS (SELECT 1 FROM entity_relationship r "
          + "WHERE r.fromId = e.id AND r.relation = :relation) "
          + "OR EXISTS (SELECT 1 FROM entity_relationship r "
          + "WHERE r.toId = e.id AND r.relation = :relation)) "
          + "LIMIT :limit")
  List<String> listIdsInRelationByPrefixHash(
      @Define("table") String table,
      @Define("nameHashColumn") String nameHashColumn,
      @Bind("prefix") String prefix,
      @Bind("relation") int relation,
      @Bind("limit") int limit);

  /**
   * Ids of up to {@code limit} descendants of {@code fqn} that are an end of a lineage edge, deleted
   * ones included as lineage keeps them. Empty for a type whose name-hash column is not {@code
   * fqnHash}: such a type has no FQN parent.
   */
  default List<UUID> listDescendantIdsWithLineage(String fqn, int limit) {
    if (!getNameHashColumn().equals("fqnHash")) {
      return List.of();
    }
    return listIdsInRelationByPrefixHash(
            getTableName(),
            getNameHashColumn(),
            FullyQualifiedName.buildHash(fqn) + ".%",
            Relationship.UPSTREAM.ordinal(),
            limit)
        .stream()
        .map(UUID::fromString)
        .toList();
  }

  /**
   * Like {@link #listIdFqnByPrefixHash} but excludes soft-deleted rows. Used by the bulk
   * stale-deletion path which only considers currently-live entities when deciding what the
   * connector no longer reports.
   */
  @ConnectionAwareSqlQuery(
      value =
          "SELECT id, JSON_UNQUOTE(JSON_EXTRACT(json, '$.fullyQualifiedName')) AS fqn FROM <table> "
              + "WHERE <nameHashColumn> LIKE :prefix "
              + "AND (JSON_EXTRACT(json, '$.deleted') IS NULL "
              + "OR JSON_UNQUOTE(JSON_EXTRACT(json, '$.deleted')) = 'false')",
      connectionType = MYSQL)
  @ConnectionAwareSqlQuery(
      value =
          "SELECT id, json->>'fullyQualifiedName' AS fqn FROM <table> "
              + "WHERE <nameHashColumn> LIKE :prefix "
              + "AND (json->>'deleted' IS NULL OR json->>'deleted' = 'false')",
      connectionType = POSTGRES)
  @RegisterRowMapper(EntityIdFqnPairMapper.class)
  List<EntityIdFqnPair> listIdFqnByPrefixHashNonDeleted(
      @Define("table") String table,
      @Define("nameHashColumn") String nameHashColumn,
      @Bind("prefix") String prefix);

  /**
   * List (id, fullyQualifiedName) pairs for all non-deleted descendants of {@code scopeFqn}.
   * Returns an empty list for entity types whose name-hash column is not {@code fqnHash} - those
   * types do not participate in scope-based stale deletion.
   */
  default List<EntityIdFqnPair> listDescendantIdFqnByPrefixNonDeleted(String scopeFqn) {
    if (!getNameHashColumn().equals("fqnHash")) {
      return List.of();
    }
    String prefixPattern = FullyQualifiedName.buildHash(scopeFqn) + ".%";
    return listIdFqnByPrefixHashNonDeleted(getTableName(), getNameHashColumn(), prefixPattern);
  }

  /**
   * One page, in name-hash order after {@code afterHash}, of the non-deleted entities under {@code
   * scopeFqn}; empty for entity types whose name-hash column is not {@code fqnHash}. Paging by the
   * hash follows its index, so a page reads only its own rows however many sit under the scope.
   * Each row carries its stored hash, the cursor of the next page.
   */
  default List<EntityIdFqnPair> listDescendantsAfter(String scopeFqn, String afterHash, int limit) {
    return listDescendantsAfter(scopeFqn, afterHash, limit, false);
  }

  /** As above, with soft-deleted entities as well when {@code includeDeleted}. */
  default List<EntityIdFqnPair> listDescendantsAfter(
      final String scopeFqn,
      final String afterHash,
      final int limit,
      final boolean includeDeleted) {
    List<EntityIdFqnPair> page = List.of();
    if (getNameHashColumn().equals("fqnHash")) {
      page =
          listIdFqnByPrefixHashAfter(
              getTableName(),
              getNameHashColumn(),
              new HashPage(
                  FullyQualifiedName.buildHash(scopeFqn) + ".%",
                  afterHash == null ? "" : afterHash,
                  limit,
                  includeDeleted));
    }
    return page;
  }

  @ConnectionAwareSqlQuery(
      value =
          "SELECT id, JSON_UNQUOTE(JSON_EXTRACT(json, '$.fullyQualifiedName')) AS fqn, "
              + "<nameHashColumn> AS nameHash FROM <table> "
              + "WHERE <nameHashColumn> LIKE :prefix AND <nameHashColumn> > :afterHash "
              + "AND (:includeDeleted OR JSON_EXTRACT(json, '$.deleted') IS NULL "
              + "OR JSON_UNQUOTE(JSON_EXTRACT(json, '$.deleted')) = 'false') "
              + "ORDER BY <nameHashColumn> LIMIT :limit",
      connectionType = MYSQL)
  @ConnectionAwareSqlQuery(
      value =
          "SELECT id, json->>'fullyQualifiedName' AS fqn, <nameHashColumn> AS nameHash "
              + "FROM <table> "
              + "WHERE <nameHashColumn> LIKE :prefix AND <nameHashColumn> > :afterHash "
              + "AND (:includeDeleted OR json->>'deleted' IS NULL OR json->>'deleted' = 'false') "
              + "ORDER BY <nameHashColumn> LIMIT :limit",
      connectionType = POSTGRES)
  @RegisterRowMapper(EntityIdFqnHashMapper.class)
  List<EntityIdFqnPair> listIdFqnByPrefixHashAfter(
      @Define("table") String table,
      @Define("nameHashColumn") String nameHashColumn,
      @BindMethods HashPage page);

  /** The options of one page of {@link #listIdFqnByPrefixHashAfter}, bound by name. */
  record HashPage(String prefix, String afterHash, int limit, boolean includeDeleted) {}

  /** The version and last update time of each entity in {@code ids}. */
  default List<VersionStamp> listVersionStamps(List<String> ids) {
    return queryInChunks(ids, chunk -> listVersionStampsInternal(getTableName(), chunk));
  }

  @ConnectionAwareSqlQuery(
      value =
          "SELECT id, JSON_UNQUOTE(JSON_EXTRACT(json, '$.version')) AS version, "
              + "JSON_UNQUOTE(JSON_EXTRACT(json, '$.updatedAt')) AS updatedAt "
              + "FROM <table> WHERE id IN (<ids>)",
      connectionType = MYSQL)
  @ConnectionAwareSqlQuery(
      value =
          "SELECT id, json->>'version' AS version, json->>'updatedAt' AS updatedAt "
              + "FROM <table> WHERE id IN (<ids>)",
      connectionType = POSTGRES)
  @RegisterRowMapper(VersionStampMapper.class)
  List<VersionStamp> listVersionStampsInternal(
      @Define("table") String table, @BindList("ids") List<String> ids);

  /** An entity's version and the time of the change that produced it; either may be null. */
  record VersionStamp(UUID id, Double version, Long updatedAt) {}

  class VersionStampMapper implements RowMapper<VersionStamp> {
    @Override
    public VersionStamp map(ResultSet rs, StatementContext ctx) throws SQLException {
      String version = rs.getString("version");
      String updatedAt = rs.getString("updatedAt");
      return new VersionStamp(
          UUID.fromString(rs.getString("id")),
          version == null ? null : Double.valueOf(version),
          updatedAt == null ? null : Long.valueOf(updatedAt));
    }
  }

  final class EntityIdFqnPair {
    public final UUID id;
    public final String fqn;
    // The stored name hash, set only by the queries that page on it; null otherwise.
    public final String nameHash;

    public EntityIdFqnPair(UUID id, String fqn) {
      this(id, fqn, null);
    }

    public EntityIdFqnPair(final UUID id, final String fqn, final String nameHash) {
      this.id = id;
      this.fqn = fqn;
      this.nameHash = nameHash;
    }
  }

  class EntityIdFqnHashMapper implements RowMapper<EntityIdFqnPair> {
    @Override
    public EntityIdFqnPair map(final ResultSet rs, final StatementContext ctx) throws SQLException {
      return new EntityIdFqnPair(
          UUID.fromString(rs.getString("id")), rs.getString("fqn"), rs.getString("nameHash"));
    }
  }

  class EntityIdFqnPairMapper implements RowMapper<EntityIdFqnPair> {
    @Override
    public EntityIdFqnPair map(ResultSet rs, StatementContext ctx) throws SQLException {
      return new EntityIdFqnPair(UUID.fromString(rs.getString("id")), rs.getString("fqn"));
    }
  }

  /**
   * Lightweight projection of just the fields {@link EntityReference} needs (id, name,
   * displayName, fullyQualifiedName, deleted). Used by paths that only need to render a
   * reference — e.g. breadcrumbs — and want to avoid deserializing the full entity JSON for
   * every row.
   */
  @ConnectionAwareSqlQuery(
      value =
          "SELECT id, "
              + "JSON_UNQUOTE(JSON_EXTRACT(json, '$.name')) AS name, "
              + "JSON_UNQUOTE(JSON_EXTRACT(json, '$.displayName')) AS displayName, "
              + "JSON_UNQUOTE(JSON_EXTRACT(json, '$.fullyQualifiedName')) AS fqn, "
              + "JSON_UNQUOTE(JSON_EXTRACT(json, '$.description')) AS description, "
              + "deleted "
              + "FROM <table> WHERE <nameHashColumn> IN (<names>) <cond>",
      connectionType = MYSQL)
  @ConnectionAwareSqlQuery(
      value =
          "SELECT id, "
              + "json->>'name' AS name, "
              + "json->>'displayName' AS displayName, "
              + "json->>'fullyQualifiedName' AS fqn, "
              + "json->>'description' AS description, "
              + "deleted "
              + "FROM <table> WHERE <nameHashColumn> IN (<names>) <cond>",
      connectionType = POSTGRES)
  @RegisterRowMapper(EntityReferenceRowMapper.class)
  List<EntityReferenceRow> findReferencesByNameHashes(
      @Define("table") String table,
      @Define("nameHashColumn") String nameHashColumn,
      @BindList("names") List<String> nameHashes,
      @Define("cond") String cond);

  /**
   * Variant of {@link #findReferencesByNameHashes} for tables that don't carry a
   * {@code deleted} column (entities that override {@link #supportsSoftDelete()} to return
   * {@code false}). Selecting {@code deleted} on those tables would throw
   * {@code SQLSyntaxErrorException}; the row mapper substitutes {@code FALSE} for the absent
   * column so the call site can treat both cases uniformly.
   */
  @ConnectionAwareSqlQuery(
      value =
          "SELECT id, "
              + "JSON_UNQUOTE(JSON_EXTRACT(json, '$.name')) AS name, "
              + "JSON_UNQUOTE(JSON_EXTRACT(json, '$.displayName')) AS displayName, "
              + "JSON_UNQUOTE(JSON_EXTRACT(json, '$.fullyQualifiedName')) AS fqn, "
              + "JSON_UNQUOTE(JSON_EXTRACT(json, '$.description')) AS description, "
              + "FALSE AS deleted "
              + "FROM <table> WHERE <nameHashColumn> IN (<names>)",
      connectionType = MYSQL)
  @ConnectionAwareSqlQuery(
      value =
          "SELECT id, "
              + "json->>'name' AS name, "
              + "json->>'displayName' AS displayName, "
              + "json->>'fullyQualifiedName' AS fqn, "
              + "json->>'description' AS description, "
              + "FALSE AS deleted "
              + "FROM <table> WHERE <nameHashColumn> IN (<names>)",
      connectionType = POSTGRES)
  @RegisterRowMapper(EntityReferenceRowMapper.class)
  List<EntityReferenceRow> findReferencesByNameHashesNoDeleted(
      @Define("table") String table,
      @Define("nameHashColumn") String nameHashColumn,
      @BindList("names") List<String> nameHashes);

  @ConnectionAwareSqlQuery(
      value =
          "SELECT id, "
              + "JSON_UNQUOTE(JSON_EXTRACT(json, '$.name')) AS name, "
              + "JSON_UNQUOTE(JSON_EXTRACT(json, '$.displayName')) AS displayName, "
              + "JSON_UNQUOTE(JSON_EXTRACT(json, '$.fullyQualifiedName')) AS fqn, "
              + "JSON_UNQUOTE(JSON_EXTRACT(json, '$.description')) AS description, "
              + "deleted "
              + "FROM <table> WHERE id IN (<ids>) <cond>",
      connectionType = MYSQL)
  @ConnectionAwareSqlQuery(
      value =
          "SELECT id, "
              + "json->>'name' AS name, "
              + "json->>'displayName' AS displayName, "
              + "json->>'fullyQualifiedName' AS fqn, "
              + "json->>'description' AS description, "
              + "deleted "
              + "FROM <table> WHERE id IN (<ids>) <cond>",
      connectionType = POSTGRES)
  @RegisterRowMapper(EntityReferenceRowMapper.class)
  List<EntityReferenceRow> findReferencesByIds(
      @Define("table") String table,
      @BindList("ids") List<String> ids,
      @Define("cond") String cond);

  @ConnectionAwareSqlQuery(
      value =
          "SELECT id, "
              + "JSON_UNQUOTE(JSON_EXTRACT(json, '$.name')) AS name, "
              + "JSON_UNQUOTE(JSON_EXTRACT(json, '$.displayName')) AS displayName, "
              + "JSON_UNQUOTE(JSON_EXTRACT(json, '$.fullyQualifiedName')) AS fqn, "
              + "JSON_UNQUOTE(JSON_EXTRACT(json, '$.description')) AS description, "
              + "FALSE AS deleted "
              + "FROM <table> WHERE id IN (<ids>)",
      connectionType = MYSQL)
  @ConnectionAwareSqlQuery(
      value =
          "SELECT id, "
              + "json->>'name' AS name, "
              + "json->>'displayName' AS displayName, "
              + "json->>'fullyQualifiedName' AS fqn, "
              + "json->>'description' AS description, "
              + "FALSE AS deleted "
              + "FROM <table> WHERE id IN (<ids>)",
      connectionType = POSTGRES)
  @RegisterRowMapper(EntityReferenceRowMapper.class)
  List<EntityReferenceRow> findReferencesByIdsNoDeleted(
      @Define("table") String table, @BindList("ids") List<String> ids);

  default List<EntityReference> findReferencesByIds(List<UUID> entityIds, Include include) {
    if (CollectionUtils.isEmpty(entityIds)) {
      return List.of();
    }
    List<String> ids = entityIds.stream().distinct().map(UUID::toString).toList();
    int maxChunkSize = MAX_IN_LIST_CHUNK_SIZE;
    if (ids.size() <= maxChunkSize) {
      return findReferenceRowsByIds(ids, include).stream()
          .map(row -> row.toEntityReference(Entity.getEntityTypeFromClass(getEntityClass())))
          .toList();
    }
    List<EntityReference> all = new ArrayList<>(ids.size());
    for (int i = 0; i < ids.size(); i += maxChunkSize) {
      List<String> chunk = ids.subList(i, Math.min(i + maxChunkSize, ids.size()));
      findReferenceRowsByIds(chunk, include).stream()
          .map(row -> row.toEntityReference(Entity.getEntityTypeFromClass(getEntityClass())))
          .forEach(all::add);
    }
    return all;
  }

  /**
   * Resolve a list of FQNs to {@link EntityReference}s in a single batched query without
   * deserializing the full entity JSON. Returns refs in arbitrary order — callers that need
   * ordering should reorder by FQN.
   */
  default List<EntityReference> findReferencesByFqns(List<String> entityFQNs, Include include) {
    if (CollectionUtils.isEmpty(entityFQNs)) {
      return List.of();
    }
    return findReferencesByNameHashes(
        entityFQNs.stream().distinct().map(FullyQualifiedName::buildHash).toList(), include);
  }

  /** {@link #findReferencesByFqns} for callers that hold name hashes rather than FQNs. */
  default List<EntityReference> findReferencesByNameHashes(
      List<String> nameHashes, Include include) {
    if (CollectionUtils.isEmpty(nameHashes)) {
      return List.of();
    }
    int maxChunkSize = MAX_IN_LIST_CHUNK_SIZE;
    if (nameHashes.size() <= maxChunkSize) {
      return findReferenceRows(nameHashes, include).stream()
          .map(row -> row.toEntityReference(Entity.getEntityTypeFromClass(getEntityClass())))
          .toList();
    }
    List<EntityReference> all = new ArrayList<>(nameHashes.size());
    for (int i = 0; i < nameHashes.size(); i += maxChunkSize) {
      List<String> chunk = nameHashes.subList(i, Math.min(i + maxChunkSize, nameHashes.size()));
      findReferenceRows(chunk, include).stream()
          .map(row -> row.toEntityReference(Entity.getEntityTypeFromClass(getEntityClass())))
          .forEach(all::add);
    }
    return all;
  }

  private List<EntityReferenceRow> findReferenceRows(List<String> nameHashes, Include include) {
    if (!supportsSoftDelete()) {
      return findReferencesByNameHashesNoDeleted(getTableName(), getNameHashColumn(), nameHashes);
    }
    return findReferencesByNameHashes(
        getTableName(), getNameHashColumn(), nameHashes, getCondition(include));
  }

  private List<EntityReferenceRow> findReferenceRowsByIds(List<String> ids, Include include) {
    if (!supportsSoftDelete()) {
      return findReferencesByIdsNoDeleted(getTableName(), ids);
    }
    return findReferencesByIds(getTableName(), ids, getCondition(include));
  }

  record EntityReferenceRow(
      UUID id, String name, String displayName, String fqn, String description, boolean deleted) {
    public EntityReference toEntityReference(String entityType) {
      return new EntityReference()
          .withId(id)
          .withType(entityType)
          .withName(name)
          .withDisplayName(displayName == null || displayName.isEmpty() ? name : displayName)
          .withFullyQualifiedName(fqn)
          .withDescription(description)
          .withDeleted(deleted);
    }
  }

  class EntityReferenceRowMapper implements RowMapper<EntityReferenceRow> {
    @Override
    public EntityReferenceRow map(ResultSet rs, StatementContext ctx) throws SQLException {
      return new EntityReferenceRow(
          UUID.fromString(rs.getString("id")),
          rs.getString("name"),
          rs.getString("displayName"),
          rs.getString("fqn"),
          rs.getString("description"),
          rs.getBoolean("deleted"));
    }
  }

  default void updateFqn(String oldPrefix, String newPrefix) {
    LOG.info("Updating FQN for {} from {} to {}", getTableName(), oldPrefix, newPrefix);
    if (!getNameHashColumn().equals("fqnHash")) {
      return;
    }
    // Names are bound, never formatted into the statement: JDBI re-lexes rendered text with its
    // own string-literal rules, so escaping a value before rendering is not reliable
    // (ADR:2026-11-03-dao-statements-bind-every-value).
    String oldHash = FullyQualifiedName.buildHash(oldPrefix);
    String newHash = FullyQualifiedName.buildHash(newPrefix);
    updateFqnInternal(
        getTableName(),
        oldPrefix,
        newPrefix,
        jsonFqnPrefix(oldPrefix),
        jsonFqnPrefix(newPrefix),
        oldPrefix + Entity.SEPARATOR,
        oldHash + Entity.SEPARATOR,
        newHash + Entity.SEPARATOR,
        oldHash + Entity.SEPARATOR + "%");
  }

  /**
   * {@code "fullyQualifiedName": "<prefix>.} as the database writes it when it serializes a JSON
   * document, for a bound {@code REPLACE} over that text.
   */
  static String jsonFqnPrefix(String prefix) {
    return "\"fullyQualifiedName\": \""
        + ReindexingUtil.escapeDoubleQuotes(prefix.replace("\\", "\\\\"))
        + Entity.SEPARATOR;
  }

  // Only the leading prefix changes: a REPLACE over the hash also rewrote a later segment that
  // repeats the renamed name (#41931). A row whose name does not start with the old prefix keeps
  // both its name and its hash, so the two never disagree.
  @ConnectionAwareSqlUpdate(
      value =
          "UPDATE <table> SET json = "
              + "JSON_REPLACE(json, '$.fullyQualifiedName', CONCAT(:newPrefix, SUBSTRING("
              + "JSON_UNQUOTE(JSON_EXTRACT(json, '$.fullyQualifiedName')), "
              + "CHAR_LENGTH(:oldPrefix) + 1))) "
              + ", fqnHash = CONCAT(:newHashPrefix, SUBSTRING(fqnHash, CHAR_LENGTH(:oldHashPrefix) + 1)) "
              + "WHERE fqnHash LIKE :oldHashLike AND LEFT(JSON_UNQUOTE(JSON_EXTRACT(json, "
              + "'$.fullyQualifiedName')), CHAR_LENGTH(:oldFqnPrefix)) = :oldFqnPrefix",
      connectionType = MYSQL)
  @ConnectionAwareSqlUpdate(
      value =
          "UPDATE <table> SET json = "
              + "REPLACE(json::text, :oldJsonPrefix, :newJsonPrefix)::jsonb "
              + ", fqnHash = :newHashPrefix::text || "
              + "substring(fqnHash from char_length(:oldHashPrefix::text) + 1) "
              + "WHERE fqnHash LIKE :oldHashLike AND left(json->>'fullyQualifiedName', "
              + "char_length(:oldFqnPrefix::text)) = :oldFqnPrefix::text",
      connectionType = POSTGRES)
  void updateFqnInternal(
      @Define("table") String table,
      @Bind("oldPrefix") String oldPrefix,
      @Bind("newPrefix") String newPrefix,
      @Bind("oldJsonPrefix") String oldJsonPrefix,
      @Bind("newJsonPrefix") String newJsonPrefix,
      @Bind("oldFqnPrefix") String oldFqnPrefix,
      @Bind("oldHashPrefix") String oldHashPrefix,
      @Bind("newHashPrefix") String newHashPrefix,
      @Bind("oldHashLike") String oldHashLike);

  @SqlQuery("SELECT json FROM <table> WHERE id = :id <cond>")
  String findById(
      @Define("table") String table, @BindUUID("id") UUID id, @Define("cond") String cond);

  /**
   * Locks a row its caller is about to rewrite. On PostgreSQL the lock is {@code FOR NO KEY
   * UPDATE}: it still serializes writers of the row and conflicts with a delete's {@code FOR
   * UPDATE}, but not with the key-share lock a relationship writer takes on the row as an endpoint
   * ({@link #lockEndpointIds}). Two edits of entities that link to each other then cannot
   * deadlock. MySQL has no such mode and keeps {@code FOR UPDATE}
   * (ADR:2026-12-23-entity-writes-lock-their-own-row-then-share-lock-relationship-endpoints).
   */
  @ConnectionAwareSqlQuery(
      value = "SELECT json FROM <table> WHERE id = :id <cond> FOR UPDATE",
      connectionType = MYSQL)
  @ConnectionAwareSqlQuery(
      value = "SELECT json FROM <table> WHERE id = :id <cond> FOR NO KEY UPDATE",
      connectionType = POSTGRES)
  String findByIdForUpdate(
      @Define("table") String table, @BindUUID("id") UUID id, @Define("cond") String cond);

  /** A version check before a rewrite; locks like {@link #findByIdForUpdate}. */
  @ConnectionAwareSqlQuery(
      value =
          "SELECT JSON_UNQUOTE(JSON_EXTRACT(json, '$.version')) FROM <table> WHERE id = :id FOR UPDATE",
      connectionType = MYSQL)
  @ConnectionAwareSqlQuery(
      value = "SELECT (json->>'version')::text FROM <table> WHERE id = :id FOR NO KEY UPDATE",
      connectionType = POSTGRES)
  String findVersionByIdForUpdate(@Define("table") String table, @BindUUID("id") UUID id);

  @SqlQuery("SELECT id, json FROM <table> WHERE id IN (<ids>) <cond>")
  @RegisterRowMapper(EntityIdJsonPairMapper.class)
  List<EntityIdJsonPair> findByIds(
      @Define("table") String table,
      @BindList("ids") List<String> ids,
      @Define("cond") String cond);

  // Lightweight bulk existence check: returns only the ids (of the given set) that exist in the
  // table, without hydrating the json column. Used by relationship cleanup to validate large
  // batches of endpoints with one query per entity type instead of a read per relationship.
  @SqlQuery("SELECT id FROM <table> WHERE id IN (<ids>)")
  List<String> findExistingIds(@Define("table") String table, @BindList("ids") List<String> ids);

  /**
   * Existence proof a writer takes inside its own transaction: the shared lock makes a concurrent
   * hard delete of these rows wait for the writer's commit, so a reference the writer stores can
   * never point at a row that is already gone.
   */
  @SqlQuery(
      "SELECT <primaryKeyHint> id FROM <table> WHERE id IN (<ids>) AND json IS NOT NULL "
          + "ORDER BY id FOR SHARE")
  List<String> lockExistingIds(
      @Define("table") String table,
      @Define("primaryKeyHint") String primaryKeyHint,
      @BindList("ids") List<String> ids);

  /** One page of row ids after {@code afterId}, in id order, read from the primary key. */
  @SqlQuery("SELECT id FROM <table> WHERE id > :afterId ORDER BY id LIMIT :limit")
  List<String> listIdsAfter(
      @Define("table") String table, @Bind("afterId") String afterId, @Bind("limit") int limit);

  /** A row and when it last changed, for the scheduled search repair. */
  record ChangedRow(String id, long updatedAt) {}

  /**
   * One page of rows changed after the cursor ({@code afterUpdatedAt}, {@code afterId}) and no
   * later than {@code until}, oldest first. It never reads the JSON. Tables given an {@code
   * (updatedAt, id)} index in 1.12.0 serve it from that index; on other tables it is a scan.
   */
  @SqlQuery(
      "SELECT id, updatedAt FROM <table> WHERE updatedAt <= :until "
          + "AND (updatedAt > :afterUpdatedAt OR (updatedAt = :afterUpdatedAt AND id > :afterId)) "
          + "ORDER BY updatedAt, id LIMIT :limit")
  @RegisterRowMapper(ChangedRowMapper.class)
  List<ChangedRow> listChangedAfter(
      @Define("table") String table,
      @Bind("until") long until,
      @Bind("afterUpdatedAt") long afterUpdatedAt,
      @Bind("afterId") String afterId,
      @Bind("limit") int limit);

  class ChangedRowMapper implements RowMapper<ChangedRow> {
    @Override
    public ChangedRow map(ResultSet rs, StatementContext ctx) throws SQLException {
      return new ChangedRow(rs.getString("id"), rs.getLong("updatedAt"));
    }
  }

  default List<String> lockExistingIds(String table, List<String> ids) {
    return lockExistingIds(table, primaryKeyHint(table), ids);
  }

  /** The single-row form of {@link #lockEndpointIds}, returning the row. */
  @ConnectionAwareSqlQuery(
      value = "SELECT json FROM <table> WHERE id = :id <cond> FOR SHARE",
      connectionType = MYSQL)
  @ConnectionAwareSqlQuery(
      value = "SELECT json FROM <table> WHERE id = :id <cond> FOR KEY SHARE",
      connectionType = POSTGRES)
  String findByIdForShare(
      @Define("table") String table, @BindUUID("id") UUID id, @Define("cond") String cond);

  /** Locks an active entity as a relationship endpoint and returns it. */
  default T lockActiveEntity(UUID id) {
    return jsonToEntity(
        findByIdForShare(getTableName(), id, getCondition(Include.NON_DELETED)), id);
  }

  /**
   * Locks relationship endpoints a writer is about to link, so a hard delete of one waits for the
   * writer's commit or makes the writer find it gone. On PostgreSQL this is {@code FOR KEY SHARE},
   * which conflicts with a delete but not with {@link #findByIdForUpdate} or {@link
   * #lockIdsForRewrite}.
   */
  @ConnectionAwareSqlQuery(
      value =
          "SELECT <primaryKeyHint> id FROM <table> WHERE id IN (<ids>) AND json IS NOT NULL "
              + "ORDER BY id FOR SHARE",
      connectionType = MYSQL)
  @ConnectionAwareSqlQuery(
      value =
          "SELECT <primaryKeyHint> id FROM <table> WHERE id IN (<ids>) AND json IS NOT NULL "
              + "ORDER BY id FOR KEY SHARE",
      connectionType = POSTGRES)
  List<String> lockEndpointIds(
      @Define("table") String table,
      @Define("primaryKeyHint") String primaryKeyHint,
      @BindList("ids") List<String> ids);

  default List<String> lockEndpointIds(String table, List<String> ids) {
    return lockEndpointIds(table, primaryKeyHint(table), ids);
  }

  /** The other side of {@link #lockExistingIds}: an exclusive lock on rows about to change or go. */
  @SqlQuery(
      "SELECT <primaryKeyHint> id FROM <table> WHERE id IN (<ids>) AND json IS NOT NULL "
          + "ORDER BY id FOR UPDATE")
  List<String> lockIdsForUpdate(
      @Define("table") String table,
      @Define("primaryKeyHint") String primaryKeyHint,
      @BindList("ids") List<String> ids);

  default List<String> lockIdsForUpdate(String table, List<String> ids) {
    return lockIdsForUpdate(table, primaryKeyHint(table), ids);
  }

  /** Locks rows their caller is about to rewrite, not delete; locks like {@link #findByIdForUpdate}. */
  @ConnectionAwareSqlQuery(
      value =
          "SELECT <primaryKeyHint> id FROM <table> WHERE id IN (<ids>) AND json IS NOT NULL "
              + "ORDER BY id FOR UPDATE",
      connectionType = MYSQL)
  @ConnectionAwareSqlQuery(
      value =
          "SELECT <primaryKeyHint> id FROM <table> WHERE id IN (<ids>) AND json IS NOT NULL "
              + "ORDER BY id FOR NO KEY UPDATE",
      connectionType = POSTGRES)
  List<String> lockIdsForRewrite(
      @Define("table") String table,
      @Define("primaryKeyHint") String primaryKeyHint,
      @BindList("ids") List<String> ids);

  default List<String> lockIdsForRewrite(String table, List<String> ids) {
    return lockIdsForRewrite(table, primaryKeyHint(table), ids);
  }

  @SqlQuery("SELECT json FROM <table> WHERE <nameColumnHash> = :name <cond>")
  String findByName(
      @Define("table") String table,
      @Define("nameColumnHash") String nameColumn,
      @BindFQN("name") String name,
      @Define("cond") String cond);

  /** Locks like {@link #findByIdForUpdate}. */
  @ConnectionAwareSqlQuery(
      value = "SELECT json FROM <table> WHERE <nameColumnHash> = :name <cond> FOR UPDATE",
      connectionType = MYSQL)
  @ConnectionAwareSqlQuery(
      value = "SELECT json FROM <table> WHERE <nameColumnHash> = :name <cond> FOR NO KEY UPDATE",
      connectionType = POSTGRES)
  String findByNameForUpdate(
      @Define("table") String table,
      @Define("nameColumnHash") String nameColumn,
      @BindFQN("name") String name,
      @Define("cond") String cond);

  @SqlQuery("SELECT <nameColumnHash>, json FROM <table> WHERE <nameColumnHash> IN (<names>) <cond>")
  @RegisterRowMapper(EntityNameColumnHashJsonPairMapper.class)
  List<EntityNameColumnHashJsonPair> findByNames(
      @Define("table") String table,
      @Define("nameColumnHash") String nameColumn,
      @BindList("names") List<String> names,
      @Define("cond") String cond);

  @SqlQuery("SELECT count(*) FROM <table> <cond>")
  int listCount(
      @Define("table") String table,
      @Define("nameHashColumn") String nameHashColumn,
      @BindMap Map<String, ?> params,
      @Define("cond") String cond);

  @ConnectionAwareSqlQuery(
      value = "SELECT count(*) FROM <table> <mysqlCond>",
      connectionType = MYSQL)
  @ConnectionAwareSqlQuery(
      value = "SELECT count(*) FROM <table> <postgresCond>",
      connectionType = POSTGRES)
  int listCount(
      @Define("table") String table,
      @Define("nameHashColumn") String nameHashColumn,
      @BindMap Map<String, ?> params,
      @Define("mysqlCond") String mysqlCond,
      @Define("postgresCond") String postgresCond);

  // Deferred join: the cursor page is resolved index-only on (name, id) inside the derived table,
  // then <table>.json is fetched by primary key for only the :limit paged rows. Selecting json in
  // the ORDER BY ... LIMIT scan makes MySQL pack the LONGTEXT blob into the filesort as an addon
  // field, which exhausts sort_buffer_size and throws ER_OUT_OF_SORTMEMORY ("Out of sort memory")
  // on wide entities (e.g. table_entity with many columns) once a single sort row exceeds the
  // buffer. See idx_<table>_name_id and #28888.
  // PostgreSQL takes the cursor as a row value, which becomes an index bound on (name, id), so a
  // page starts at the cursor instead of walking the index from the first row. MySQL keeps the OR
  // form, which it range-scans; behind another predicate a row value only uses the index prefix
  // (MySQL manual, "Row Constructor Expression Optimization").
  // Recorded in ADR:2026-11-03-entity-list-cursors-are-row-values-on-postgres-only.
  @ConnectionAwareSqlQuery(
      value =
          "SELECT <table>.json FROM <table> "
              + "INNER JOIN ("
              + "SELECT <table>.id FROM <table> <mysqlCond> AND "
              + "(<table>.name < :beforeName OR (<table>.name = :beforeName AND <table>.id < :beforeId)) "
              + "ORDER BY <table>.name DESC,<table>.id DESC "
              + "LIMIT :limit"
              + ") last_rows_subquery ON <table>.id = last_rows_subquery.id "
              + "ORDER BY <table>.name,<table>.id",
      connectionType = MYSQL)
  @ConnectionAwareSqlQuery(
      value =
          "SELECT <table>.json FROM <table> "
              + "INNER JOIN ("
              + "SELECT <table>.id FROM <table> <postgresCond> AND "
              + "(<table>.name, <table>.id) < (:beforeName, :beforeId) "
              + "ORDER BY <table>.name DESC,<table>.id DESC "
              + "LIMIT :limit"
              + ") last_rows_subquery ON <table>.id = last_rows_subquery.id "
              + "ORDER BY <table>.name,<table>.id",
      connectionType = POSTGRES)
  List<String> listBefore(
      @Define("table") String table,
      @BindMap Map<String, ?> params,
      @Define("mysqlCond") String mysqlCond,
      @Define("postgresCond") String postgresCond,
      @Bind("limit") int limit,
      @Bind("beforeName") String beforeName,
      @Bind("beforeId") String beforeId);

  @ConnectionAwareSqlQuery(
      value =
          "SELECT <table>.json FROM <table> "
              + "INNER JOIN ("
              + "SELECT <table>.id FROM <table> <mysqlCond> AND "
              + "(<table>.name > :afterName OR (<table>.name = :afterName AND <table>.id > :afterId)) "
              + "ORDER BY <table>.name,<table>.id "
              + "LIMIT :limit"
              + ") next_rows_subquery ON <table>.id = next_rows_subquery.id "
              + "ORDER BY <table>.name,<table>.id",
      connectionType = MYSQL)
  @ConnectionAwareSqlQuery(
      value =
          "SELECT <table>.json FROM <table> "
              + "INNER JOIN ("
              + "SELECT <table>.id FROM <table> <postgresCond> AND "
              + "(<table>.name, <table>.id) > (:afterName, :afterId) "
              + "ORDER BY <table>.name,<table>.id "
              + "LIMIT :limit"
              + ") next_rows_subquery ON <table>.id = next_rows_subquery.id "
              + "ORDER BY <table>.name,<table>.id",
      connectionType = POSTGRES)
  List<String> listAfter(
      @Define("table") String table,
      @BindMap Map<String, ?> params,
      @Define("mysqlCond") String mysqlCond,
      @Define("postgresCond") String postgresCond,
      @Bind("limit") int limit,
      @Bind("afterName") String afterName,
      @Bind("afterId") String afterId);

  /** SQL tokens for one keyset scan direction, so the paged queries never assemble them ad hoc. */
  record KeysetDirection(String order, String reverseOrder, String forward, String backward) {
    private static final KeysetDirection ASCENDING = new KeysetDirection("ASC", "DESC", ">", "<");
    private static final KeysetDirection DESCENDING = new KeysetDirection("DESC", "ASC", "<", ">");

    static KeysetDirection of(boolean ascending) {
      return ascending ? ASCENDING : DESCENDING;
    }
  }

  // The label a list shows - the display name, or the name when it is blank - lower-cased and cut
  // to 256 characters so it fits an index. TRIM makes a display name of only spaces blank on both
  // engines: MySQL's PAD SPACE collation already equates it with '', PostgreSQL would not. MySQL
  // keeps it in the generated column displayNameSort;
  // PostgreSQL indexes this same expression, which a query must repeat verbatim to use the index.
  // A cursor carries the raw label and the database applies the same LOWER(LEFT(...)) to it, so
  // Java never has to reproduce the database's case folding.
  // ADR:2026-12-10-name-sorted-entity-lists-page-on-a-database-sort-key
  String MYSQL_DISPLAY_NAME_SORT_KEY = "<table>.displayNameSort";
  String POSTGRES_DISPLAY_NAME_SORT_KEY =
      "LOWER(LEFT(COALESCE(NULLIF(TRIM(<table>.json ->> 'displayName'), ''), <table>.json ->> 'name'), 256))";
  String DISPLAY_NAME_CURSOR_KEY = "LOWER(LEFT(:cursorKey, 256))";

  @ConnectionAwareSqlQuery(
      value =
          "SELECT <table>.json FROM <table> INNER JOIN ("
              + "SELECT <table>.id FROM <table> <join> <cond> "
              + "ORDER BY "
              + MYSQL_DISPLAY_NAME_SORT_KEY
              + " <order>, <table>.id <order> LIMIT :limit"
              + ") sorted_page ON <table>.id = sorted_page.id "
              + "ORDER BY "
              + MYSQL_DISPLAY_NAME_SORT_KEY
              + " <order>, <table>.id <order>",
      connectionType = MYSQL)
  @ConnectionAwareSqlQuery(
      value =
          "SELECT <table>.json FROM <table> INNER JOIN ("
              + "SELECT <table>.id FROM <table> <join> <cond> "
              + "ORDER BY "
              + POSTGRES_DISPLAY_NAME_SORT_KEY
              + " <order>, <table>.id <order> LIMIT :limit"
              + ") sorted_page ON <table>.id = sorted_page.id "
              + "ORDER BY "
              + POSTGRES_DISPLAY_NAME_SORT_KEY
              + " <order>, <table>.id <order>",
      connectionType = POSTGRES)
  List<String> listFirstPageByDisplayName(
      @Define("table") String table,
      @Define("join") String join,
      @BindMap Map<String, ?> params,
      @Define("cond") String cond,
      @Define("order") String order,
      @Bind("limit") int limit);

  // Deferred join as in listAfter: the page is resolved on (sort key, id) in the derived table and
  // json is fetched by primary key for the paged rows only. A backward page scans in <scanOrder>,
  // the reverse of <order>, and the outer ORDER BY puts it back in the requested order. MySQL keeps
  // the OR cursor and PostgreSQL the row value, as the name-ordered listing does
  // (ADR:2026-11-03-entity-list-cursors-are-row-values-on-postgres-only).
  @ConnectionAwareSqlQuery(
      value =
          "SELECT <table>.json FROM <table> INNER JOIN ("
              + "SELECT <table>.id FROM <table> <join> <cond> AND ("
              + MYSQL_DISPLAY_NAME_SORT_KEY
              + " <op> "
              + DISPLAY_NAME_CURSOR_KEY
              + " OR ("
              + MYSQL_DISPLAY_NAME_SORT_KEY
              + " = "
              + DISPLAY_NAME_CURSOR_KEY
              + " AND <table>.id <op> :cursorId)) "
              + "ORDER BY "
              + MYSQL_DISPLAY_NAME_SORT_KEY
              + " <scanOrder>, <table>.id <scanOrder> LIMIT :limit"
              + ") sorted_page ON <table>.id = sorted_page.id "
              + "ORDER BY "
              + MYSQL_DISPLAY_NAME_SORT_KEY
              + " <order>, <table>.id <order>",
      connectionType = MYSQL)
  @ConnectionAwareSqlQuery(
      value =
          "SELECT <table>.json FROM <table> INNER JOIN ("
              + "SELECT <table>.id FROM <table> <join> <cond> AND ("
              + POSTGRES_DISPLAY_NAME_SORT_KEY
              + ", <table>.id) <op> ("
              + DISPLAY_NAME_CURSOR_KEY
              + ", :cursorId) "
              + "ORDER BY "
              + POSTGRES_DISPLAY_NAME_SORT_KEY
              + " <scanOrder>, <table>.id <scanOrder> LIMIT :limit"
              + ") sorted_page ON <table>.id = sorted_page.id "
              + "ORDER BY "
              + POSTGRES_DISPLAY_NAME_SORT_KEY
              + " <order>, <table>.id <order>",
      connectionType = POSTGRES)
  List<String> listPageByDisplayName(
      @Define("table") String table,
      @Define("join") String join,
      @BindMap Map<String, ?> params,
      @Define("cond") String cond,
      @BindMap Map<String, String> cursor,
      @Define("order") String order,
      @Define("scanOrder") String scanOrder,
      @Define("op") String op,
      @Bind("limit") int limit);

  @ConnectionAwareSqlQuery(value = "SELECT count(*) FROM <table>", connectionType = MYSQL)
  @ConnectionAwareSqlQuery(value = "SELECT count(*) FROM <table>", connectionType = POSTGRES)
  int listTotalCount(
      @Define("table") String table, @Define("nameHashColumn") String nameHashColumn);

  @ConnectionAwareSqlQuery(
      value = "SELECT count(distinct(<distinctColumn>)) FROM <table> <mysqlCond>",
      connectionType = MYSQL)
  @ConnectionAwareSqlQuery(
      value = "SELECT count(distinct(<distinctColumn>)) FROM <table> <postgresCond>",
      connectionType = POSTGRES)
  int listCountDistinct(
      @Define("table") String table,
      @Define("mysqlCond") String mysqlCond,
      @Define("postgresCond") String postgresCond,
      @Define("distinctColumn") String distinctColumn);

  // Deferred join (see listBefore/listAfter above): resolve the cursor page index-only on (name,
  // id) in the derived table (groupBy collapses any JOIN fan-out to one id per row), then fetch
  // json by primary key for only the paged rows so the json blob never enters the filesort. Callers
  // must group on the (name, id) key, not on <table>.json. PostgreSQL keeps the OR cursor here: the
  // GROUP BY reduces to the primary key, so the page is hashed and sorted rather than read in
  // (name, id) index order, and a row-value cursor gains little.
  @ConnectionAwareSqlQuery(
      value =
          "SELECT <table>.json FROM <table> "
              + "INNER JOIN ("
              + "SELECT <table>.id FROM <table> <mysqlCond> AND "
              + "(<table>.name < :beforeName OR (<table>.name = :beforeName AND <table>.id < :beforeId)) "
              + "<groupBy> "
              + "ORDER BY <table>.name DESC,<table>.id DESC "
              + "LIMIT :limit"
              + ") last_rows_subquery ON <table>.id = last_rows_subquery.id "
              + "ORDER BY <table>.name,<table>.id",
      connectionType = MYSQL)
  @ConnectionAwareSqlQuery(
      value =
          "SELECT <table>.json FROM <table> "
              + "INNER JOIN ("
              + "SELECT <table>.id FROM <table> <postgresCond> AND "
              + "(<table>.name < :beforeName OR (<table>.name = :beforeName AND <table>.id < :beforeId)) "
              + "<groupBy> "
              + "ORDER BY <table>.name DESC,<table>.id DESC "
              + "LIMIT :limit"
              + ") last_rows_subquery ON <table>.id = last_rows_subquery.id "
              + "ORDER BY <table>.name,<table>.id",
      connectionType = POSTGRES)
  List<String> listBefore(
      @Define("table") String table,
      @Define("mysqlCond") String mysqlCond,
      @Define("postgresCond") String postgresCond,
      @Bind("limit") int limit,
      @Bind("beforeName") String beforeName,
      @Bind("beforeId") String beforeId,
      @Define("groupBy") String groupBy);

  @ConnectionAwareSqlQuery(
      value =
          "SELECT <table>.json FROM <table> "
              + "INNER JOIN ("
              + "SELECT <table>.id FROM <table> <mysqlCond> AND "
              + "(<table>.name > :afterName OR (<table>.name = :afterName AND <table>.id > :afterId)) "
              + "<groupBy> "
              + "ORDER BY <table>.name,<table>.id "
              + "LIMIT :limit"
              + ") next_rows_subquery ON <table>.id = next_rows_subquery.id "
              + "ORDER BY <table>.name,<table>.id",
      connectionType = MYSQL)
  @ConnectionAwareSqlQuery(
      value =
          "SELECT <table>.json FROM <table> "
              + "INNER JOIN ("
              + "SELECT <table>.id FROM <table> <postgresCond> AND "
              + "(<table>.name > :afterName OR (<table>.name = :afterName AND <table>.id > :afterId)) "
              + "<groupBy> "
              + "ORDER BY <table>.name,<table>.id "
              + "LIMIT :limit"
              + ") next_rows_subquery ON <table>.id = next_rows_subquery.id "
              + "ORDER BY <table>.name,<table>.id",
      connectionType = POSTGRES)
  List<String> listAfter(
      @Define("table") String table,
      @Define("mysqlCond") String mysqlCond,
      @Define("postgresCond") String postgresCond,
      @Bind("limit") int limit,
      @Bind("afterName") String afterName,
      @Bind("afterId") String afterId,
      @Define("groupBy") String groupBy);

  // Deferred join (see the ConnectionAware listBefore/listAfter above): resolve the cursor page
  // index-only on (name, id), then fetch json by primary key for only the :limit paged rows so the
  // ORDER BY ... LIMIT filesort never materializes the json blob and cannot exhaust sort memory.
  @ConnectionAwareSqlQuery(
      value =
          "SELECT <table>.json FROM <table> "
              + "INNER JOIN ("
              + "SELECT <table>.id FROM <table> <cond> AND "
              + "(<table>.name < :beforeName OR (<table>.name = :beforeName AND <table>.id < :beforeId)) "
              + "ORDER BY <table>.name DESC, <table>.id DESC "
              + "LIMIT :limit"
              + ") last_rows_subquery ON <table>.id = last_rows_subquery.id "
              + "ORDER BY <table>.name,<table>.id",
      connectionType = MYSQL)
  @ConnectionAwareSqlQuery(
      value =
          "SELECT <table>.json FROM <table> "
              + "INNER JOIN ("
              + "SELECT <table>.id FROM <table> <cond> AND "
              + "(<table>.name, <table>.id) < (:beforeName, :beforeId) "
              + "ORDER BY <table>.name DESC, <table>.id DESC "
              + "LIMIT :limit"
              + ") last_rows_subquery ON <table>.id = last_rows_subquery.id "
              + "ORDER BY <table>.name,<table>.id",
      connectionType = POSTGRES)
  List<String> listBefore(
      @Define("table") String table,
      @BindMap Map<String, ?> params,
      @Define("cond") String cond,
      @Bind("limit") int limit,
      @Bind("beforeName") String beforeName,
      @Bind("beforeId") String beforeId);

  @ConnectionAwareSqlQuery(
      value =
          "SELECT <table>.json FROM <table> "
              + "INNER JOIN ("
              + "SELECT <table>.id FROM <table> <cond> AND "
              + "(<table>.name > :afterName OR (<table>.name = :afterName AND <table>.id > :afterId)) "
              + "ORDER BY <table>.name,<table>.id "
              + "LIMIT :limit"
              + ") next_rows_subquery ON <table>.id = next_rows_subquery.id "
              + "ORDER BY <table>.name,<table>.id",
      connectionType = MYSQL)
  @ConnectionAwareSqlQuery(
      value =
          "SELECT <table>.json FROM <table> "
              + "INNER JOIN ("
              + "SELECT <table>.id FROM <table> <cond> AND "
              + "(<table>.name, <table>.id) > (:afterName, :afterId) "
              + "ORDER BY <table>.name,<table>.id "
              + "LIMIT :limit"
              + ") next_rows_subquery ON <table>.id = next_rows_subquery.id "
              + "ORDER BY <table>.name,<table>.id",
      connectionType = POSTGRES)
  List<String> listAfter(
      @Define("table") String table,
      @BindMap Map<String, ?> params,
      @Define("cond") String cond,
      @Bind("limit") int limit,
      @Bind("afterName") String afterName,
      @Bind("afterId") String after);

  @SqlQuery("SELECT json FROM <table> where <nameHashColumn> BETWEEN :startHash AND :endHash ")
  List<String> listAll(
      @Define("table") String table,
      @Define("nameHashColumn") String nameHashColumn,
      @Bind("startHash") String startHash,
      @Bind("endHash") String endHash);

  @SqlQuery("SELECT json FROM <table> <cond> AND <nameHashColumn> BETWEEN :startHash AND :endHash ")
  List<String> listAll(
      @Define("table") String table,
      @Define("cond") String cond,
      @Define("nameHashColumn") String nameHashColumn,
      @Bind("startHash") String startHash,
      @Bind("endHash") String endHash);

  @SqlQuery("SELECT json FROM <table> ORDER BY id LIMIT :limit OFFSET :offset")
  List<String> listAfterWithOffset(
      @Define("table") String table, @Bind("limit") int limit, @Bind("offset") int offset);

  @SqlQuery(
      "SELECT json FROM <table> WHERE <nameHashColumn> = '' or <nameHashColumn> is null LIMIT :limit")
  List<String> migrationListAfterWithOffset(
      @Define("table") String table,
      @Define("nameHashColumn") String nameHashColumnName,
      @Bind("limit") int limit);

  // Deferred join (see listAfter/listBefore above): sort the offset window index-only on (name, id)
  // and fetch json by primary key for only the returned rows, so the json blob never enters the
  // filesort and cannot exhaust sort memory on large tables.
  @SqlQuery(
      "SELECT <table>.json FROM <table> "
          + "INNER JOIN ("
          + "SELECT <table>.id FROM <table> <cond> "
          + "ORDER BY <table>.name, <table>.id "
          + "LIMIT :limit OFFSET :offset"
          + ") offset_subquery ON <table>.id = offset_subquery.id "
          + "ORDER BY <table>.name, <table>.id")
  List<String> listAfter(
      @Define("table") String table,
      @BindMap Map<String, ?> params,
      @Define("cond") String cond,
      @Bind("limit") int limit,
      @Bind("offset") int offset);

  record CursorRow(String name, String id) {}

  record PermissionKey(String name, String id, boolean inPageRange) {}

  record PermissionScan(String pivotName, String pivotId, boolean backwards, int batchSize) {}

  class PermissionKeyMapper implements RowMapper<PermissionKey> {
    @Override
    public PermissionKey map(ResultSet rs, StatementContext ctx) throws SQLException {
      return new PermissionKey(
          rs.getString("name"), rs.getString("id"), rs.getBoolean("inPageRange"));
    }
  }

  /** The database compares the original page cursor using the same collation as the keyset scan. */
  @SqlQuery(
      "SELECT name, id, CASE WHEN :scan.backwards THEN (name, id) < (:scan.pivotName, :scan.pivotId) "
          + "ELSE (name, id) > (:scan.pivotName, :scan.pivotId) END AS inPageRange "
          + "FROM <table> <cond> AND (name > :last.name OR (name = :last.name AND id > :last.id)) "
          + "ORDER BY name, id LIMIT :scan.batchSize")
  @RegisterRowMapper(PermissionKeyMapper.class)
  List<PermissionKey> listPermissionKeys(
      @Define("table") String table,
      @Define("cond") String condition,
      @BindMap Map<String, ?> params,
      @BindMethods("scan") PermissionScan scan,
      @BindMethods("last") PermissionKey last);

  class CursorRowMapper implements RowMapper<CursorRow> {
    @Override
    public CursorRow map(ResultSet rs, StatementContext ctx) throws SQLException {
      return new CursorRow(rs.getString("name"), rs.getString("id"));
    }
  }

  /**
   * Lightweight cursor lookup at an absolute offset. Selects ONLY {@code name}, {@code id} so the
   * per-entity {@code (name)} index covers the query and {@code ORDER BY name, id} is served
   * index-only ({@code EXPLAIN} shows "Using index") with no filesort. Selecting {@code json} is
   * not covered by that index, so a cost-based optimizer may instead choose a filesort on the
   * {@code ORDER BY name, id} key — the json-derived {@code name} generated column, whose sort
   * rows can exhaust sort memory and throw {@code ER_OUT_OF_SORTMEMORY ("Out of sort memory,
   * consider increasing server sort buffer size")} on large catalogs (the work scales with the
   * OFFSET). Serving the cursor lookup index-only avoids that sort entirely and never materializes
   * the {@code json} blob for the skipped rows. The {@code name}/{@code id} columns are generated
   * from {@code json.$.name}/{@code json.$.id}, so the returned values are identical to
   * {@code entity.getName()}/{@code entity.getId()}.
   */
  @SqlQuery("SELECT name, id FROM <table> <cond> ORDER BY name, id LIMIT 1 OFFSET :offset")
  @RegisterRowMapper(CursorRowMapper.class)
  CursorRow getCursorAtOffset(
      @Define("table") String table,
      @BindMap Map<String, ?> params,
      @Define("cond") String cond,
      @Bind("offset") int offset);

  /**
   * The key {@code offset} rows past the {@code (afterName, afterId)} key, in {@code listAfter}
   * order: the keyset form of {@link #getCursorAtOffset}, so a caller can step from one known key
   * to the next without re-scanning from the first row. Reads only the key columns for the same
   * index-only reason. Empty-string keys start from the first row. A DAO that overrides {@code
   * getCursorAtOffset} to change the order or the rows has to override this the same way.
   */
  @ConnectionAwareSqlQuery(
      value =
          "SELECT name, id FROM <table> <cond> AND "
              + "(<table>.name > :afterName OR (<table>.name = :afterName AND <table>.id > :afterId)) "
              + "ORDER BY name, id LIMIT 1 OFFSET :offset",
      connectionType = MYSQL)
  @ConnectionAwareSqlQuery(
      value =
          "SELECT name, id FROM <table> <cond> AND "
              + "(<table>.name, <table>.id) > (:afterName, :afterId) "
              + "ORDER BY name, id LIMIT 1 OFFSET :offset",
      connectionType = POSTGRES)
  @RegisterRowMapper(CursorRowMapper.class)
  CursorRow getCursorAfter(
      @Define("table") String table,
      @BindMap Map<String, ?> params,
      @Define("cond") String cond,
      @Bind("afterName") String afterName,
      @Bind("afterId") String afterId,
      @Bind("offset") int offset);

  /**
   * Ordered {@code (name, id)} keys, for callers that merge several entity types into one globally
   * sorted page. Selects only the key columns for the same index-only reason documented on {@link
   * #getCursorAtOffset} — the caller fetches {@code json} for the merged page alone, so the number
   * of rows deserialized is bounded by the page size rather than by the number of candidates.
   */
  @SqlQuery("SELECT name, id FROM <table> <cond> ORDER BY name, id LIMIT :limit")
  @RegisterRowMapper(CursorRowMapper.class)
  List<CursorRow> listKeys(
      @Define("table") String table,
      @BindMap Map<String, ?> params,
      @Define("cond") String cond,
      @Bind("limit") int limit);

  @SqlQuery("SELECT name, id FROM <table> <cond> ORDER BY name DESC, id DESC LIMIT :limit")
  @RegisterRowMapper(CursorRowMapper.class)
  List<CursorRow> listKeysDesc(
      @Define("table") String table,
      @BindMap Map<String, ?> params,
      @Define("cond") String cond,
      @Bind("limit") int limit);

  default List<CursorRow> listKeys(ListFilter filter, int limit, boolean ascending) {
    return ascending
        ? listKeys(
            getTableName(),
            filter.getQueryParams(),
            filter.getConditionForEntity(getTableName()),
            limit)
        : listKeysDesc(
            getTableName(),
            filter.getQueryParams(),
            filter.getConditionForEntity(getTableName()),
            limit);
  }

  record ServiceTypeCount(String serviceType, int count) {}

  class ServiceTypeCountRowMapper implements RowMapper<ServiceTypeCount> {
    @Override
    public ServiceTypeCount map(ResultSet rs, StatementContext ctx) throws SQLException {
      return new ServiceTypeCount(rs.getString("serviceType"), rs.getInt("cnt"));
    }
  }

  /**
   * Counts grouped by the {@code serviceType} generated column. Callers that need both a total and a
   * per-connector breakdown get both from this single scan — the total is the sum of the groups — so
   * it replaces rather than supplements {@link #listCount(ListFilter)}. Only meaningful for service
   * tables, which are the ones exposing a {@code serviceType} column.
   */
  @SqlQuery(
      "SELECT serviceType AS serviceType, count(*) AS cnt FROM <table> <cond> GROUP BY serviceType")
  @RegisterRowMapper(ServiceTypeCountRowMapper.class)
  List<ServiceTypeCount> listCountByServiceType(
      @Define("table") String table, @BindMap Map<String, ?> params, @Define("cond") String cond);

  default List<ServiceTypeCount> listCountByServiceType(ListFilter filter) {
    return listCountByServiceType(
        getTableName(), filter.getQueryParams(), filter.getConditionForEntity(getTableName()));
  }

  @SqlQuery("SELECT EXISTS (SELECT * FROM <table> WHERE id = :id)")
  boolean exists(@Define("table") String table, @BindUUID("id") UUID id);

  @SqlQuery("SELECT EXISTS (SELECT * FROM <table> WHERE <nameColumnHash> = :fqnHash)")
  boolean existsByName(
      @Define("table") String table,
      @Define("nameColumnHash") String nameColumnHash,
      @BindFQN("fqnHash") String fqnHash);

  @SqlUpdate("DELETE FROM <table> WHERE id = :id")
  int delete(@Define("table") String table, @BindUUID("id") UUID id);

  // MySQL plans a full scan when its statistics are stale, as right after a bulk load, and under
  // REPEATABLE READ that scan next-key locks the rows of a concurrent bulk delete, which holds them
  // from its own earlier statements while this one holds theirs. The hint pins the primary-key
  // range so only the rows being deleted are locked. PostgreSQL reads the hint as a comment, and
  // JDBI does not expand <table> inside a comment, so the hint is defined whole.
  @SqlUpdate("DELETE <primaryKeyHint> FROM <table> WHERE id IN (<ids>)")
  int deleteByIds(
      @Define("table") String table,
      @Define("primaryKeyHint") String primaryKeyHint,
      @BindList("ids") List<String> ids);

  private String primaryKeyHint() {
    return primaryKeyHint(getTableName());
  }

  /**
   * Pins an id-list statement to the primary-key range on MySQL. A locking read of many ids is
   * planned as a scan of the whole key when the list covers much of the table or the statistics
   * are stale, and a locking scan waits on and locks every row it passes, so two transactions
   * locking disjoint rows deadlock. The hint alone still allows a covering scan of the key; the
   * locking reads above also test {@code json}, which no key covers, so MySQL reads only the
   * listed rows. PostgreSQL locks only the rows it returns and reads the hint as a comment.
   */
  private static String primaryKeyHint(String table) {
    return "/*+ INDEX(" + table + " PRIMARY) */";
  }

  default int deleteByIds(List<UUID> ids) {
    if (ids == null || ids.isEmpty()) {
      return 0;
    }
    List<String> stringIds = ids.stream().map(UUID::toString).toList();
    int maxChunkSize = MAX_IN_LIST_CHUNK_SIZE;
    if (stringIds.size() <= maxChunkSize) {
      return deleteByIds(getTableName(), primaryKeyHint(), stringIds);
    }
    int deleted = 0;
    for (int i = 0; i < stringIds.size(); i += maxChunkSize) {
      List<String> chunk = stringIds.subList(i, Math.min(i + maxChunkSize, stringIds.size()));
      deleted += deleteByIds(getTableName(), primaryKeyHint(), chunk);
    }
    return deleted;
  }

  @ConnectionAwareSqlUpdate(value = "ANALYZE TABLE <table>", connectionType = MYSQL)
  @ConnectionAwareSqlUpdate(value = "ANALYZE <table>", connectionType = POSTGRES)
  void analyze(@Define("table") String table);

  default void analyzeTable() {
    analyze(getTableName());
  }

  /** Default methods that interfaces with implementation. Don't override */
  default void insert(EntityInterface<?> entity, String fqn) {
    insert(getTableName(), getNameHashColumn(), fqn, JsonUtils.pojoToJson(entity));
  }

  /** Default methods that interfaces with implementation. Don't override */
  default void insertMany(List<EntityInterface<?>> entities) {
    List<String> fqns = entities.stream().map(EntityInterface<?>::getFullyQualifiedName).toList();
    insertMany(
        getTableName(),
        getNameHashColumn(),
        fqns,
        entities.stream().map(JsonUtils::pojoToJson).toList());
  }

  /** Batch update entities. Don't override */
  default void updateMany(List<EntityInterface<?>> entities) {
    List<String> fqns = entities.stream().map(EntityInterface<?>::getFullyQualifiedName).toList();
    List<UUID> ids = entities.stream().map(EntityInterface<?>::getId).toList();
    updateMany(
        getTableName(),
        getNameHashColumn(),
        fqns,
        ids,
        entities.stream().map(JsonUtils::pojoToJson).toList());
  }

  default void insert(String nameHash, EntityInterface<?> entity, String fqn) {
    insert(getTableName(), nameHash, fqn, JsonUtils.pojoToJson(entity));
  }

  default void update(UUID id, String fqn, String json) {
    update(getTableName(), getNameHashColumn(), fqn, id.toString(), json);
  }

  default void update(EntityInterface<?> entity) {
    update(
        getTableName(),
        getNameHashColumn(),
        entity.getFullyQualifiedName(),
        entity.getId().toString(),
        JsonUtils.pojoToJson(entity));
  }

  default void update(String nameHashColumn, EntityInterface<?> entity) {
    update(
        getTableName(),
        nameHashColumn,
        entity.getFullyQualifiedName(),
        entity.getId().toString(),
        JsonUtils.pojoToJson(entity));
  }

  default int updateIfMatches(EntityInterface<?> entity, String expectedJson) {
    return updateIfMatches(
        getTableName(),
        getNameHashColumn(),
        entity.getFullyQualifiedName(),
        entity.getId().toString(),
        JsonUtils.pojoToJson(entity),
        expectedJson);
  }

  default String getCondition(Include include) {
    if (!supportsSoftDelete()) {
      return "";
    }

    if (include == null || include == Include.NON_DELETED) {
      return "AND deleted = FALSE";
    }
    return include == Include.DELETED ? " AND deleted = TRUE" : "";
  }

  /**
   * Fetch the raw json for a row while taking a {@code FOR UPDATE} row lock. Background rewrites use
   * this so that, inside an enclosing transaction, the re-read sees the latest committed row (a
   * plain consistent read would return the transaction's stale snapshot under MySQL REPEATABLE
   * READ) and concurrent writers on the same row are serialized.
   */
  default String findJsonByIdForUpdate(UUID id, Include include) {
    return findByIdForUpdate(getTableName(), id, getCondition(include));
  }

  default T findEntityById(UUID id, Include include) {
    return jsonToEntity(findById(getTableName(), id, getCondition(include)), id);
  }

  default T findEntityById(UUID id) {
    return findEntityById(id, Include.NON_DELETED);
  }

  default List<T> findEntitiesByIds(List<UUID> ids, Include include) {
    if (CollectionUtils.isEmpty(ids)) {
      return List.of();
    }

    List<String> distinctIds = ids.stream().map(UUID::toString).distinct().toList();
    int maxChunkSize = MAX_IN_LIST_CHUNK_SIZE;

    if (distinctIds.size() <= maxChunkSize) {
      return findByIds(getTableName(), distinctIds, getCondition(include)).stream()
          .map(pair -> jsonToEntity(pair.json, pair.id))
          .toList();
    }

    List<T> allEntities = new ArrayList<>();
    for (int i = 0; i < distinctIds.size(); i += maxChunkSize) {
      int end = Math.min(i + maxChunkSize, distinctIds.size());
      List<String> chunk = distinctIds.subList(i, end);
      List<T> chunkEntities =
          findByIds(getTableName(), chunk, getCondition(include)).stream()
              .map(pair -> jsonToEntity(pair.json, pair.id))
              .toList();
      allEntities.addAll(chunkEntities);
    }

    return allEntities;
  }

  default T findEntityByName(String fqn) {
    return findEntityByName(fqn, Include.NON_DELETED);
  }

  @SneakyThrows
  default T findEntityByName(String fqn, Include include) {
    return jsonToEntity(
        findByName(getTableName(), getNameHashColumn(), fqn, getCondition(include)), fqn);
  }

  @SneakyThrows
  default T findEntityByName(String fqn, String nameHashColumn, Include include) {
    return jsonToEntity(
        findByName(getTableName(), nameHashColumn, fqn, getCondition(include)), fqn);
  }

  @SneakyThrows
  default List<T> findEntityByNames(List<String> entityFQNs, Include include) {
    if (CollectionUtils.isEmpty(entityFQNs)) {
      return List.of();
    }

    List<String> names = entityFQNs.stream().distinct().map(FullyQualifiedName::buildHash).toList();
    int maxChunkSize = MAX_IN_LIST_CHUNK_SIZE;

    if (names.size() <= maxChunkSize) {
      return findByNames(getTableName(), getNameHashColumn(), names, getCondition(include)).stream()
          .map(pair -> jsonToEntity(pair.json, pair.nameColumnHash))
          .toList();
    }

    List<T> allEntities = new ArrayList<>();
    for (int i = 0; i < names.size(); i += maxChunkSize) {
      int end = Math.min(i + maxChunkSize, names.size());
      List<String> chunk = names.subList(i, end);
      List<T> chunkEntities =
          findByNames(getTableName(), getNameHashColumn(), chunk, getCondition(include)).stream()
              .map(pair -> jsonToEntity(pair.json, pair.nameColumnHash))
              .toList();
      allEntities.addAll(chunkEntities);
    }

    return allEntities;
  }

  default T jsonToEntity(String json, Object identity) {
    Class<T> clz = getEntityClass();
    T entity;
    if (json != null) {
      org.openmetadata.service.monitoring.RequestLatencyContext.trackJsonDeserialize(json.length());
    }
    try (var ignored =
        org.openmetadata.service.monitoring.RequestLatencyContext.phase("jsonDeserialize")) {
      entity = json != null ? JsonUtils.readValue(json, clz) : null;
    }
    if (entity == null) {
      String entityType = Entity.getEntityTypeFromClass(clz);
      throw EntityNotFoundException.byMessage(
          CatalogExceptionMessage.entityNotFound(entityType, identity.toString()));
    }
    return entity;
  }

  default int listCount(ListFilter filter) {
    return listCount(
        getTableName(),
        getNameHashColumn(),
        filter.getQueryParams(),
        filter.getConditionForEntity(getTableName()));
  }

  default int listTotalCount() {
    return listTotalCount(getTableName(), getNameHashColumn());
  }

  default List<String> listBefore(
      ListFilter filter, int limit, String beforeName, String beforeId) {
    // Quoted name is stored in fullyQualifiedName column and not in the name column
    return filter.isDisplayNameSort()
        ? listByDisplayName(filter, limit, beforeName, beforeId, false)
        : listBefore(
            getTableName(),
            filter.getQueryParams(),
            filter.getConditionForEntity(getTableName()),
            limit,
            beforeName,
            beforeId);
  }

  default List<String> listAfter(ListFilter filter, int limit, String afterName, String afterId) {
    // Quoted name is stored in fullyQualifiedName column and not in the name column
    return filter.isDisplayNameSort()
        ? listByDisplayName(filter, limit, afterName, afterId, true)
        : listAfter(
            getTableName(),
            filter.getQueryParams(),
            filter.getConditionForEntity(getTableName()),
            limit,
            afterName,
            afterId);
  }

  /**
   * A page of a listing ordered by the label shown (display name, falling back to name), in the
   * filter's sort order. Only tables that carry the display-name sort key may be listed this way;
   * the resources that accept {@code sortBy=displayName} are exactly those.
   */
  default List<String> listByDisplayName(
      ListFilter filter, int limit, String cursorKey, String cursorId, boolean forward) {
    KeysetDirection direction = KeysetDirection.of(!filter.isDescending());
    ListScope scope = displayNameSortScope(filter);
    return CommonUtil.nullOrEmpty(cursorId)
        ? listFirstPageByDisplayName(
            getTableName(),
            scope.join(),
            scope.params(),
            scope.condition(),
            direction.order(),
            limit)
        : listPageByDisplayName(
            getTableName(),
            scope.join(),
            scope.params(),
            scope.condition(),
            Map.of("cursorKey", cursorKey == null ? "" : cursorKey, "cursorId", cursorId),
            direction.order(),
            forward ? direction.order() : direction.reverseOrder(),
            forward ? direction.forward() : direction.backward(),
            limit);
  }

  /** The rows a listing pages over: an optional join, the WHERE condition and its binds. */
  record ListScope(String join, String condition, Map<String, ?> params) {}

  /**
   * The rows a display-name sorted page reads. A DAO whose listing narrows the rows with a join or
   * an extra condition (a root-only listing, say) overrides this, so the sorted page keeps exactly
   * the rows the name-ordered listing returns.
   */
  default ListScope displayNameSortScope(ListFilter filter) {
    String condition = filter.getConditionForEntity(getTableName());
    return new ListScope("", condition, filter.getQueryParams());
  }

  default List<String> listAll(String startHash, String endHash) {
    // Quoted name is stored in fullyQualifiedName column and not in the name column
    return listAll(getTableName(), getNameHashColumn(), startHash, endHash);
  }

  default List<String> listAll(String startHash, String endHash, ListFilter filter) {
    // Quoted name is stored in fullyQualifiedName column and not in the name column
    return listAll(
        getTableName(),
        filter.getConditionForEntity(getTableName()),
        getNameHashColumn(),
        startHash,
        endHash);
  }

  default List<String> listAfterWithOffset(int limit, int offset) {
    // No ordering
    return listAfterWithOffset(getTableName(), limit, offset);
  }

  default List<String> migrationListAfterWithOffset(int limit, String nameHashColumn) {
    // No ordering
    return migrationListAfterWithOffset(getTableName(), nameHashColumn, limit);
  }

  default List<String> listAfter(ListFilter filter, int limit, int offset) {
    return listAfter(
        getTableName(),
        filter.getQueryParams(),
        filter.getConditionForEntity(getTableName()),
        limit,
        offset);
  }

  default CursorRow getCursorAtOffset(ListFilter filter, int offset) {
    return getCursorAtOffset(
        getTableName(),
        filter.getQueryParams(),
        filter.getConditionForEntity(getTableName()),
        offset);
  }

  default CursorRow getCursorAfter(
      ListFilter filter, String afterName, String afterId, int offset) {
    return getCursorAfter(
        getTableName(),
        filter.getQueryParams(),
        filter.getConditionForEntity(getTableName()),
        afterName,
        afterId,
        offset);
  }

  default void exists(UUID id) {
    if (!exists(getTableName(), id)) {
      String entityType = Entity.getEntityTypeFromClass(getEntityClass());
      throw EntityNotFoundException.byMessage(
          CatalogExceptionMessage.entityNotFound(entityType, id));
    }
  }

  default void existsByName(String fqn) {
    if (!existsByName(getTableName(), getNameHashColumn(), fqn)) {
      String entityType = Entity.getEntityTypeFromClass(getEntityClass());
      throw EntityNotFoundException.byMessage(
          CatalogExceptionMessage.entityNotFound(entityType, fqn));
    }
  }

  default void delete(UUID id) {
    int rowsDeleted = delete(getTableName(), id);
    if (rowsDeleted <= 0) {
      String entityType = Entity.getEntityTypeFromClass(getEntityClass());
      throw EntityNotFoundException.byMessage(entityNotFound(entityType, id));
    }
  }

  record EntityNameColumnHashJsonPair(String nameColumnHash, String json) {}

  class EntityNameColumnHashJsonPairMapper implements RowMapper<EntityNameColumnHashJsonPair> {
    @Override
    public EntityNameColumnHashJsonPair map(ResultSet r, StatementContext ctx) throws SQLException {
      return new EntityNameColumnHashJsonPair(r.getString(1), r.getString(2));
    }
  }

  record EntityIdJsonPair(UUID id, String json) {}

  class EntityIdJsonPairMapper implements RowMapper<EntityIdJsonPair> {
    @Override
    public EntityIdJsonPair map(ResultSet r, StatementContext ctx) throws SQLException {
      return new EntityIdJsonPair(UUID.fromString(r.getString(1)), r.getString(2));
    }
  }
}
