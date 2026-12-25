package org.openmetadata.service.lineage.sql;

import static org.openmetadata.service.jdbi3.locator.ConnectionType.MYSQL;
import static org.openmetadata.service.jdbi3.locator.ConnectionType.POSTGRES;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import org.jdbi.v3.core.mapper.RowMapper;
import org.jdbi.v3.core.statement.StatementContext;
import org.jdbi.v3.sqlobject.CreateSqlObject;
import org.jdbi.v3.sqlobject.config.RegisterConstructorMapper;
import org.jdbi.v3.sqlobject.config.RegisterRowMapper;
import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.customizer.BindList;
import org.jdbi.v3.sqlobject.customizer.BindMethods;
import org.jdbi.v3.sqlobject.customizer.BindMethodsList;
import org.jdbi.v3.sqlobject.statement.SqlQuery;
import org.jdbi.v3.sqlobject.statement.SqlUpdate;
import org.jdbi.v3.sqlobject.transaction.Transaction;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.service.jdbi3.locator.ConnectionAwareSqlQuery;
import org.openmetadata.service.jdbi3.locator.ConnectionAwareSqlUpdate;
import org.openmetadata.service.lineage.model.LineageColumn;
import org.openmetadata.service.lineage.model.LineageEdge;
import org.openmetadata.service.lineage.model.LineageNode;

/**
 * The SQL of the lineage tables. Each query names the index it uses.
 *
 * <p>Assets, columns and texts are shared by many edges, so two transactions can add the same one.
 * The insert leaves a row another added first as it is, and {@code findAdded} then reads the committed row: on
 * MySQL a plain read could still see the database as it was before the other transaction.
 */
public interface LineageTableDAOs {
  @CreateSqlObject
  NodeDAO lineageNodeDAO();

  @CreateSqlObject
  TextDAO lineageTextDAO();

  @CreateSqlObject
  ColumnDAO lineageColumnDAO();

  @CreateSqlObject
  EdgeDAO lineageEdgeDAO();

  @CreateSqlObject
  ChangeDAO lineageChangeDAO();

  @CreateSqlObject
  HistoryDAO lineageHistoryDAO();

  @CreateSqlObject
  SavedAnalysisDAO lineageSavedAnalysisDAO();

  /** A shared row's key, and the natural key it was looked up by. */
  record KeyRow(int rowKey, String naturalKey) {}

  /** An asset as it is now: its name repeats what the asset says, so a walk need not read it. */
  record NewNode(
      String entityId,
      String entityType,
      String fqn,
      String fqnHash,
      String sortName,
      boolean deleted) {
    static NewNode of(final EntityReference asset) {
      final LineageNode node = LineageNode.of(0, asset);
      return new NewNode(
          node.entityId().toString(),
          node.entityType(),
          node.fqn(),
          node.fqnHash(),
          node.sortName(),
          node.deleted());
    }
  }

  record NewText(String textHash, String body) {}

  record NewColumn(int nodeKey, String name, boolean wholeName, String nameHash, String sortName) {}

  record ColumnRow(int columnKey, int nodeKey, String nameHash) {}

  record GroupedNode(int nodeKey, UUID groupId) {}

  record GroupedContainer(UUID containerId, String containerType, UUID groupId) {}

  record NeighbourCount(int nodeKey, int neighbours) {}

  /** {@code explained} is 1 when every edge into the node says how it comes about, and 0 if not. */
  record NodeExplained(int nodeKey, int explained) {}

  /** Two assets that an edge joins, with the pipeline it runs through or 0. */
  record JoinedPair(int fromKey, int toKey, int viaKey) {
    public static final JoinedPair FIRST = new JoinedPair(0, 0, 0);

    public boolean joinsTheSameAs(final JoinedPair other) {
      return fromKey == other.fromKey && toKey == other.toKey;
    }
  }

  final class JoinedPairMapper implements RowMapper<JoinedPair> {
    @Override
    public JoinedPair map(final ResultSet row, final StatementContext context) throws SQLException {
      return new JoinedPair(row.getInt(1), row.getInt(2), row.getInt(3));
    }
  }

  /** Read by position: a walk reads up to 250,000 of these, and matching names costs more. */
  final class LineageEdgeMapper implements RowMapper<LineageEdge> {
    @Override
    public LineageEdge map(final ResultSet row, final StatementContext context)
        throws SQLException {
      return new LineageEdge(
          row.getLong(1),
          row.getInt(2),
          row.getInt(3),
          row.getInt(4),
          row.getInt(5),
          row.getLong(6),
          row.getLong(7));
    }
  }

  final class LineageNodeMapper implements RowMapper<LineageNode> {
    @Override
    public LineageNode map(final ResultSet row, final StatementContext context)
        throws SQLException {
      return new LineageNode(
          row.getInt(1),
          UUID.fromString(row.getString(2)),
          row.getString(3),
          row.getString(4),
          row.getString(5),
          row.getString(6),
          row.getBoolean(7));
    }
  }

  record EdgeRow(
      long edgeKey,
      int fromKey,
      int toKey,
      String pipelineId,
      int source,
      long createdAt,
      long lastSeenAt,
      String sqlText,
      String description,
      String tempTables,
      String createdBy,
      String updatedBy) {}

  record EdgeKeys(long edgeKey, int fromKey, int toKey, int viaKey, int source) {}

  record ReportedEdge(
      long edgeKey, int fromKey, int toKey, UUID fromId, UUID toId, UUID pipelineId) {}

  record NewEdge(int fromKey, int toKey, int viaKey, int source, long createdAt, long lastSeenAt) {}

  record DetailRow(
      long edgeKey,
      Integer sqlKey,
      Integer descriptionKey,
      String tempTables,
      String createdBy,
      String updatedBy) {}

  record MappingRow(
      int mappingNo,
      String toName,
      boolean toWhole,
      String fromName,
      boolean fromWhole,
      String functionText) {}

  record EdgePayload(
      long edgeKey,
      String sqlText,
      String description,
      String tempTables,
      String createdBy,
      String updatedBy) {}

  record ColumnFunction(long edgeKey, int toColumnKey, String functionText) {}

  record EdgeMapping(
      long edgeKey,
      int mappingNo,
      String toName,
      boolean toWhole,
      String fromName,
      boolean fromWhole,
      String functionText) {}

  record NewMapping(
      long edgeKey, int toColumnKey, int mappingNo, int fromColumnKey, Integer functionKey) {}

  @RegisterConstructorMapper(KeyRow.class)
  interface NodeDAO {
    // The primary key
    @SqlQuery(
        "SELECT node_key, entity_id, entity_type, fqn, fqn_hash, sort_name, deleted"
            + " FROM lineage_node WHERE node_key IN (<keys>)")
    @RegisterRowMapper(LineageNodeMapper.class)
    List<LineageNode> read(@BindList("keys") List<Integer> keys);

    // lineage_node_entity
    @SqlQuery(
        "SELECT node_key, entity_id, entity_type, fqn, fqn_hash, sort_name, deleted"
            + " FROM lineage_node WHERE entity_id IN (<ids>)")
    @RegisterRowMapper(LineageNodeMapper.class)
    List<LineageNode> readAssets(@BindList("ids") List<String> ids);

    // The primary key
    @SqlQuery(
        "SELECT node_key, entity_id, entity_type, fqn, fqn_hash, sort_name, deleted"
            + " FROM lineage_node WHERE node_key > :last ORDER BY node_key LIMIT :limit")
    @RegisterRowMapper(LineageNodeMapper.class)
    List<LineageNode> after(@Bind("last") int nodeKey, @Bind("limit") int limit);

    /** The assets that have lineage and belong to a domain or data product of their own. */
    // idx_er_relation_fromEntity_toId, then lineage_node_entity
    @SqlQuery(
        "SELECT n.node_key, r.fromId AS group_id FROM entity_relationship r"
            + " JOIN lineage_node n ON n.entity_id = r.toId"
            + " WHERE r.relation = :relation AND r.fromEntity = :groupType")
    @RegisterConstructorMapper(GroupedNode.class)
    List<GroupedNode> groupedBy(
        @Bind("groupType") String groupType, @Bind("relation") int relation);

    /** The schemas, databases, services and the like that belong to a domain of their own. */
    // idx_er_relation_fromEntity_toId
    @SqlQuery(
        "SELECT toId AS container_id, toEntity AS container_type, fromId AS group_id"
            + " FROM entity_relationship WHERE relation = :relation AND fromEntity = :groupType"
            + " AND toEntity IN (<types>)")
    @RegisterConstructorMapper(GroupedContainer.class)
    List<GroupedContainer> containersIn(
        @Bind("groupType") String groupType,
        @Bind("relation") int relation,
        @BindList("types") List<String> types);

    /** The assets that have lineage and one of these tags. */
    // The tag index of tag_usage, then lineage_node_fqn
    @SqlQuery(
        "SELECT DISTINCT n.node_key FROM tag_usage t JOIN lineage_node n ON n.fqn_hash = t.targetFQNHash"
            + " WHERE t.tagFQNHash IN (<tags>)")
    List<Integer> tagged(@BindList("tags") List<String> tagHashes);

    /** The assets inside a schema, database or service, or inside another asset. */
    // lineage_node_fqn
    @SqlQuery(
        "SELECT node_key FROM lineage_node WHERE fqn_hash LIKE CONCAT(:hash, '.%')"
            + " ORDER BY fqn_hash LIMIT :limit")
    List<Integer> inside(@Bind("hash") String fqnHash, @Bind("limit") int limit);

    // lineage_node_entity
    @SqlQuery(
        "SELECT node_key AS row_key, entity_id AS natural_key FROM lineage_node"
            + " WHERE entity_id IN (<ids>)")
    List<KeyRow> find(@BindList("ids") List<String> ids);

    @ConnectionAwareSqlQuery(
        value =
            "SELECT node_key AS row_key, entity_id AS natural_key FROM lineage_node"
                + " WHERE entity_id IN (<ids>) FOR SHARE",
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value =
            "SELECT node_key AS row_key, entity_id AS natural_key FROM lineage_node"
                + " WHERE entity_id IN (<ids>)",
        connectionType = POSTGRES)
    List<KeyRow> findAdded(@BindList("ids") List<String> ids);

    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO lineage_node (entity_id, entity_type, fqn, fqn_hash, sort_name, deleted)"
                + " VALUES <nodes> ON DUPLICATE KEY UPDATE node_key = node_key",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO lineage_node (entity_id, entity_type, fqn, fqn_hash, sort_name, deleted)"
                + " VALUES <nodes> ON CONFLICT DO NOTHING",
        connectionType = POSTGRES)
    void add(
        @BindMethodsList(
                value = "nodes",
                methodNames = {"entityId", "entityType", "fqn", "fqnHash", "sortName", "deleted"})
            List<NewNode> nodes);

    /** Nothing is written for an asset that has no lineage, or that is stored this way already. */
    // lineage_node_entity
    @SqlUpdate(
        "UPDATE lineage_node SET fqn = :fqn, fqn_hash = :fqnHash, sort_name = :sortName,"
            + " deleted = :deleted WHERE entity_id = :entityId"
            + " AND (fqn_hash <> :fqnHash OR fqn <> :fqn OR deleted <> :deleted)")
    int rename(@BindMethods NewNode node);

    /** Assets inside one that got a new name keep their own last name. */
    // lineage_node_fqn
    @SqlUpdate(
        "UPDATE lineage_node SET fqn = CONCAT(:newFqn, SUBSTRING(fqn, CHAR_LENGTH(:oldFqn) + 1)),"
            + " fqn_hash = CONCAT(:newHash, SUBSTRING(fqn_hash, CHAR_LENGTH(:oldHash) + 1))"
            + " WHERE fqn_hash LIKE CONCAT(:oldHash, '.%') AND entity_type IN (<types>)")
    void renameInside(
        @Bind("oldFqn") String oldFqn,
        @Bind("newFqn") String newFqn,
        @Bind("oldHash") String oldHash,
        @Bind("newHash") String newHash,
        @BindList("types") List<String> types);

    @SqlUpdate("DELETE FROM lineage_node WHERE node_key IN (<keys>)")
    void delete(@BindList("keys") List<Integer> keys);
  }

  @RegisterConstructorMapper(KeyRow.class)
  interface TextDAO {
    // lineage_text_hash
    @SqlQuery(
        "SELECT text_key AS row_key, text_hash AS natural_key FROM lineage_text"
            + " WHERE text_hash IN (<hashes>)")
    List<KeyRow> find(@BindList("hashes") List<String> hashes);

    @ConnectionAwareSqlQuery(
        value =
            "SELECT text_key AS row_key, text_hash AS natural_key FROM lineage_text"
                + " WHERE text_hash IN (<hashes>) FOR SHARE",
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value =
            "SELECT text_key AS row_key, text_hash AS natural_key FROM lineage_text"
                + " WHERE text_hash IN (<hashes>)",
        connectionType = POSTGRES)
    List<KeyRow> findAdded(@BindList("hashes") List<String> hashes);

    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO lineage_text (text_hash, body) VALUES <texts>"
                + " ON DUPLICATE KEY UPDATE text_key = text_key",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value = "INSERT INTO lineage_text (text_hash, body) VALUES <texts> ON CONFLICT DO NOTHING",
        connectionType = POSTGRES)
    void add(
        @BindMethodsList(
                value = "texts",
                methodNames = {"textHash", "body"})
            List<NewText> texts);
  }

  @RegisterConstructorMapper(ColumnRow.class)
  interface ColumnDAO {
    // lineage_column_name
    @SqlQuery(
        "SELECT column_key, node_key, name_hash FROM lineage_column"
            + " WHERE node_key IN (<nodes>) AND name_hash IN (<hashes>)")
    List<ColumnRow> find(
        @BindList("nodes") List<Integer> nodes, @BindList("hashes") List<String> hashes);

    @ConnectionAwareSqlQuery(
        value =
            "SELECT column_key, node_key, name_hash FROM lineage_column"
                + " WHERE node_key IN (<nodes>) AND name_hash IN (<hashes>) FOR SHARE",
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value =
            "SELECT column_key, node_key, name_hash FROM lineage_column"
                + " WHERE node_key IN (<nodes>) AND name_hash IN (<hashes>)",
        connectionType = POSTGRES)
    List<ColumnRow> findAdded(
        @BindList("nodes") List<Integer> nodes, @BindList("hashes") List<String> hashes);

    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO lineage_column (node_key, name, whole_name, name_hash, sort_name)"
                + " VALUES <columns>"
                + " ON DUPLICATE KEY UPDATE column_key = column_key",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO lineage_column (node_key, name, whole_name, name_hash, sort_name)"
                + " VALUES <columns> ON CONFLICT DO NOTHING",
        connectionType = POSTGRES)
    void add(
        @BindMethodsList(
                value = "columns",
                methodNames = {"nodeKey", "name", "wholeName", "nameHash", "sortName"})
            List<NewColumn> columns);

    // The primary key
    @SqlQuery(
        "SELECT column_key, node_key, name, whole_name FROM lineage_column"
            + " WHERE column_key IN (<keys>)")
    @RegisterConstructorMapper(LineageColumn.class)
    List<LineageColumn> read(@BindList("keys") List<Integer> keys);

    @SqlUpdate(
        "UPDATE lineage_column SET name = :name, whole_name = :wholeName, name_hash = :nameHash,"
            + " sort_name = :sortName WHERE column_key = :columnKey")
    void rename(@Bind("columnKey") int columnKey, @BindMethods NewColumn column);

    @SqlUpdate("DELETE FROM lineage_column WHERE column_key IN (<keys>)")
    void delete(@BindList("keys") List<Integer> keys);

    // lineage_column_name, by its first column
    @SqlUpdate("DELETE FROM lineage_column WHERE node_key IN (<nodes>)")
    void deleteOf(@BindList("nodes") List<Integer> nodes);
  }

  interface EdgeDAO {
    /**
     * For MySQL: start at the columns asked for. A column that 10,000 others are made from makes
     * it expect that much of every column, and it would read all mappings instead.
     */
    String FROM_THE_COLUMNS_ON = "/*+ JOIN_FIXED_ORDER() NO_BNL() */";

    String PAIRS_AFTER =
        " AND (from_key > :last.fromKey OR to_key > :last.toKey"
            + " OR (to_key = :last.toKey AND via_key > :last.viaKey))"
            + " GROUP BY from_key, to_key, via_key ORDER BY from_key, to_key, via_key LIMIT :limit";

    // lineage_edge_fact, by (from_key, to_key); the rest by primary key
    @SqlQuery(
        """
        SELECT e.edge_key, e.from_key, e.to_key, v.entity_id AS pipeline_id, e.source,
               e.created_at, e.last_seen_at, q.body AS sql_text, n.body AS description,
               d.temp_tables, d.created_by, d.updated_by
        FROM lineage_edge e
        LEFT JOIN lineage_node v ON v.node_key = e.via_key
        LEFT JOIN lineage_edge_detail d ON d.edge_key = e.edge_key
        LEFT JOIN lineage_text q ON q.text_key = d.sql_key
        LEFT JOIN lineage_text n ON n.text_key = d.description_key
        WHERE e.from_key = :fromKey AND e.to_key = :toKey
        FOR UPDATE OF e
        """)
    @RegisterConstructorMapper(EdgeRow.class)
    List<EdgeRow> lockBetween(@Bind("fromKey") int fromKey, @Bind("toKey") int toKey);

    // lineage_edge_fact
    @SqlQuery(
        "SELECT edge_key FROM lineage_edge WHERE from_key = :fromKey AND to_key = :toKey"
            + " AND via_key = :viaKey AND source = :source FOR UPDATE")
    long lock(@BindMethods NewEdge edge);

    // lineage_edge_fact for edges out, lineage_edge_upstream for edges in, lineage_edge_via
    @SqlQuery(
        "SELECT edge_key, from_key, to_key, via_key, source FROM lineage_edge"
            + " WHERE from_key IN (<nodes>)"
            + " UNION SELECT edge_key, from_key, to_key, via_key, source FROM lineage_edge"
            + " WHERE to_key IN (<nodes>)")
    @RegisterConstructorMapper(EdgeKeys.class)
    List<EdgeKeys> endingAt(@BindList("nodes") List<Integer> nodes);

    // lineage_edge_via
    @SqlQuery(
        "SELECT edge_key, from_key, to_key, via_key, source FROM lineage_edge"
            + " WHERE via_key = :viaKey")
    @RegisterConstructorMapper(EdgeKeys.class)
    List<EdgeKeys> runBy(@Bind("viaKey") int viaKey);

    // lineage_edge_fact, by from_key
    @SqlQuery(
        "SELECT edge_key, from_key, to_key, via_key, source, created_at, last_seen_at"
            + " FROM lineage_edge WHERE from_key IN (<nodes>) LIMIT :limit")
    @RegisterRowMapper(LineageEdgeMapper.class)
    List<LineageEdge> leaving(@BindList("nodes") List<Integer> nodes, @Bind("limit") int limit);

    // lineage_edge_upstream
    @SqlQuery(
        "SELECT edge_key, from_key, to_key, via_key, source, created_at, last_seen_at"
            + " FROM lineage_edge WHERE to_key IN (<nodes>) LIMIT :limit")
    @RegisterRowMapper(LineageEdgeMapper.class)
    List<LineageEdge> entering(@BindList("nodes") List<Integer> nodes, @Bind("limit") int limit);

    // lineage_edge_via
    @SqlQuery(
        "SELECT edge_key, from_key, to_key, via_key, source, created_at, last_seen_at"
            + " FROM lineage_edge WHERE via_key IN (<pipelines>) LIMIT :limit")
    @RegisterRowMapper(LineageEdgeMapper.class)
    List<LineageEdge> running(
        @BindList("pipelines") List<Integer> pipelines, @Bind("limit") int limit);

    // The primary key of lineage_column, lineage_column_edge_down, the primary key of lineage_edge
    @SqlQuery(
        "SELECT "
            + FROM_THE_COLUMNS_ON
            + " m.edge_key, m.from_column_key, m.to_column_key, e.via_key, e.source, e.created_at,"
            + " e.last_seen_at FROM lineage_column c"
            + " JOIN lineage_column_edge m ON m.from_column_key = c.column_key"
            + " JOIN lineage_edge e ON e.edge_key = m.edge_key"
            + " WHERE c.column_key IN (<columns>) LIMIT :limit")
    @RegisterRowMapper(LineageEdgeMapper.class)
    List<LineageEdge> leavingColumns(
        @BindList("columns") List<Integer> columns, @Bind("limit") int limit);

    // The primary key of lineage_column, lineage_column_edge_up, the primary key of lineage_edge
    @SqlQuery(
        "SELECT "
            + FROM_THE_COLUMNS_ON
            + " m.edge_key, m.from_column_key, m.to_column_key, e.via_key, e.source, e.created_at,"
            + " e.last_seen_at FROM lineage_column c"
            + " JOIN lineage_column_edge m ON m.to_column_key = c.column_key"
            + " JOIN lineage_edge e ON e.edge_key = m.edge_key"
            + " WHERE c.column_key IN (<columns>) LIMIT :limit")
    @RegisterRowMapper(LineageEdgeMapper.class)
    List<LineageEdge> enteringColumns(
        @BindList("columns") List<Integer> columns, @Bind("limit") int limit);

    /** Those of these edges that record at least one column mapping. */
    // The primary key of lineage_edge, then that of lineage_column_edge, by edge_key
    @SqlQuery(
        "SELECT e.edge_key FROM lineage_edge e WHERE e.edge_key IN (<edges>)"
            + " AND (SELECT m.to_column_key FROM lineage_column_edge m"
            + " WHERE m.edge_key = e.edge_key LIMIT 1) IS NOT NULL")
    List<Long> withColumns(@BindList("edges") List<Long> edges);

    // The primary key of lineage_column_edge, by edge_key
    @SqlQuery("SELECT COUNT(*) FROM lineage_column_edge WHERE edge_key IN (<edges>)")
    long countMappings(@BindList("edges") List<Long> edges);

    /** The functions these edges make a column with. */
    // The primary key of lineage_column_edge, by (edge_key, to_column_key), then lineage_text
    @SqlQuery(
        "SELECT m.edge_key, m.to_column_key, x.body AS function_text FROM lineage_column_edge m"
            + " JOIN lineage_text x ON x.text_key = m.function_key"
            + " WHERE m.edge_key IN (<edges>) AND m.to_column_key IN (<columns>)")
    @RegisterConstructorMapper(ColumnFunction.class)
    List<ColumnFunction> functions(
        @BindList("edges") List<Long> edges, @BindList("columns") List<Integer> columns);

    /** The pairs of assets an edge joins and through which pipeline, in the order of their keys. */
    // lineage_edge_fact, which holds all it reads
    @SqlQuery(
        "SELECT from_key, to_key, via_key FROM lineage_edge WHERE from_key >= :last.fromKey"
            + PAIRS_AFTER)
    @RegisterRowMapper(JoinedPairMapper.class)
    List<JoinedPair> pairsAfter(@BindMethods("last") JoinedPair last, @Bind("limit") int limit);

    /** As {@link #pairsAfter}, of the edges that were there between two times. */
    // lineage_edge_fact for the order, and each row for its times
    @SqlQuery(
        "SELECT from_key, to_key, via_key FROM lineage_edge WHERE from_key >= :last.fromKey"
            + " AND created_at <= :to AND last_seen_at >= :from"
            + PAIRS_AFTER)
    @RegisterRowMapper(JoinedPairMapper.class)
    List<JoinedPair> pairsSeenAfter(
        @BindMethods("last") JoinedPair last,
        @Bind("from") long from,
        @Bind("to") long to,
        @Bind("limit") int limit);

    /** How many assets that are not deleted each of these leads to. */
    // lineage_edge_fact, by from_key, then the primary key of lineage_node
    @SqlQuery(
        "SELECT e.from_key AS node_key, COUNT(DISTINCT e.to_key) AS neighbours FROM lineage_edge e"
            + " JOIN lineage_node n ON n.node_key = e.to_key"
            + " WHERE e.from_key IN (<nodes>) AND n.deleted = FALSE GROUP BY e.from_key")
    @RegisterConstructorMapper(NeighbourCount.class)
    List<NeighbourCount> countLeaving(@BindList("nodes") List<Integer> nodes);

    /** How many assets that are not deleted lead to each of these. */
    // lineage_edge_upstream, then the primary key of lineage_node
    @SqlQuery(
        "SELECT e.to_key AS node_key, COUNT(DISTINCT e.from_key) AS neighbours FROM lineage_edge e"
            + " JOIN lineage_node n ON n.node_key = e.from_key"
            + " WHERE e.to_key IN (<nodes>) AND n.deleted = FALSE GROUP BY e.to_key")
    @RegisterConstructorMapper(NeighbourCount.class)
    List<NeighbourCount> countEntering(@BindList("nodes") List<Integer> nodes);

    /**
     * Whether every asset that leads to one of these does so by an edge with SQL, a pipeline, a
     * description or column mappings. A node no asset leads to has no row.
     */
    // lineage_edge_upstream, then the primary keys of the other tables
    @SqlQuery(
        "SELECT node_key, MIN(explained) AS explained FROM (SELECT e.to_key AS node_key,"
            + " MAX(CASE WHEN e.via_key <> 0 OR d.sql_key IS NOT NULL OR d.description_key IS NOT NULL"
            + " OR EXISTS (SELECT 1 FROM lineage_column_edge m WHERE m.edge_key = e.edge_key)"
            + " THEN 1 ELSE 0 END) AS explained FROM lineage_edge e"
            + " JOIN lineage_node n ON n.node_key = e.from_key"
            + " LEFT JOIN lineage_edge_detail d ON d.edge_key = e.edge_key"
            + " WHERE e.to_key IN (<nodes>) AND n.deleted = FALSE GROUP BY e.to_key, e.from_key) pairs"
            + " GROUP BY node_key")
    @RegisterConstructorMapper(NodeExplained.class)
    List<NodeExplained> explained(@BindList("nodes") List<Integer> nodes);

    /** The edges run by this pipeline that the same source also reported without one. */
    // lineage_edge_via, then lineage_edge_fact
    @SqlQuery(
        "SELECT e.edge_key, e.from_key, e.to_key, e.via_key, e.source FROM lineage_edge e"
            + " JOIN lineage_edge o ON o.from_key = e.from_key AND o.to_key = e.to_key"
            + " AND o.via_key = 0 AND o.source = e.source WHERE e.via_key = :viaKey")
    @RegisterConstructorMapper(EdgeKeys.class)
    List<EdgeKeys> runByAndWithout(@Bind("viaKey") int viaKey);

    // lineage_edge_upstream and lineage_edge_via, then the primary key of lineage_node
    @SqlQuery(
        "SELECT e.edge_key, e.from_key, e.to_key, f.entity_id AS from_id, t.entity_id AS to_id,"
            + " v.entity_id AS pipeline_id FROM lineage_edge e JOIN lineage_node f ON f.node_key = e.from_key"
            + " JOIN lineage_node t ON t.node_key = e.to_key"
            + " LEFT JOIN lineage_node v ON v.node_key = e.via_key"
            + " WHERE e.source = :source AND (e.to_key = :node OR e.via_key = :node)"
            + " ORDER BY e.edge_key FOR UPDATE OF e")
    @RegisterConstructorMapper(ReportedEdge.class)
    List<ReportedEdge> lockReported(@Bind("node") int node, @Bind("source") int source);

    /** Held before any part of an edge is removed, so nobody adds to a part already gone. */
    // The primary key
    @SqlQuery(
        "SELECT edge_key FROM lineage_edge WHERE edge_key IN (<edges>)"
            + " ORDER BY edge_key FOR UPDATE")
    List<Long> lockAll(@BindList("edges") List<Long> edges);

    // lineage_column_edge_up and lineage_column_edge_down
    @SqlQuery(
        "SELECT edge_key, from_key, to_key, via_key, source FROM lineage_edge WHERE edge_key IN ("
            + "SELECT edge_key FROM lineage_column_edge WHERE to_column_key IN (<columns>)"
            + " UNION SELECT edge_key FROM lineage_column_edge WHERE from_column_key IN (<columns>))")
    @RegisterConstructorMapper(EdgeKeys.class)
    List<EdgeKeys> mapping(@BindList("columns") List<Integer> columns);

    @SqlQuery(
        """
        SELECT m.mapping_no, t.name AS to_name, t.whole_name AS to_whole, f.name AS from_name,
               f.whole_name AS from_whole, x.body AS function_text
        FROM lineage_column_edge m
        JOIN lineage_column t ON t.column_key = m.to_column_key
        JOIN lineage_column f ON f.column_key = m.from_column_key
        LEFT JOIN lineage_text x ON x.text_key = m.function_key
        WHERE m.edge_key = :edgeKey
        """)
    @RegisterConstructorMapper(MappingRow.class)
    List<MappingRow> mappings(@Bind("edgeKey") long edgeKey);

    // The primary keys of lineage_edge_detail and lineage_text
    @SqlQuery(
        """
        SELECT d.edge_key, q.body AS sql_text, n.body AS description, d.temp_tables, d.created_by,
               d.updated_by
        FROM lineage_edge_detail d
        LEFT JOIN lineage_text q ON q.text_key = d.sql_key
        LEFT JOIN lineage_text n ON n.text_key = d.description_key
        WHERE d.edge_key IN (<edges>)
        """)
    @RegisterConstructorMapper(EdgePayload.class)
    List<EdgePayload> payloads(@BindList("edges") List<Long> edges);

    // The primary key of lineage_column_edge, by edge_key, then those of the names
    @SqlQuery(
        """
        SELECT m.edge_key, m.mapping_no, t.name AS to_name, t.whole_name AS to_whole,
               f.name AS from_name, f.whole_name AS from_whole, x.body AS function_text
        FROM lineage_column_edge m
        JOIN lineage_column t ON t.column_key = m.to_column_key
        JOIN lineage_column f ON f.column_key = m.from_column_key
        LEFT JOIN lineage_text x ON x.text_key = m.function_key
        WHERE m.edge_key IN (<edges>)
        ORDER BY m.edge_key, m.to_column_key, m.mapping_no, m.from_column_key
        """)
    @RegisterConstructorMapper(EdgeMapping.class)
    List<EdgeMapping> mappingsOf(@BindList("edges") List<Long> edges);

    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO lineage_edge (from_key, to_key, via_key, source, created_at,"
                + " last_seen_at)"
                + " VALUES (:fromKey, :toKey, :viaKey, :source, :createdAt, :lastSeenAt)"
                + " ON DUPLICATE KEY UPDATE edge_key = edge_key",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO lineage_edge (from_key, to_key, via_key, source, created_at, last_seen_at)"
                + " VALUES (:fromKey, :toKey, :viaKey, :source, :createdAt, :lastSeenAt)"
                + " ON CONFLICT DO NOTHING",
        connectionType = POSTGRES)
    void add(@BindMethods NewEdge edge);

    @SqlUpdate(
        "UPDATE lineage_edge SET created_at = :createdAt, last_seen_at = :lastSeenAt"
            + " WHERE edge_key = :edgeKey")
    void see(
        @Bind("edgeKey") long edgeKey,
        @Bind("createdAt") long createdAt,
        @Bind("lastSeenAt") long lastSeenAt);

    @SqlUpdate("UPDATE lineage_edge SET last_seen_at = :now WHERE edge_key IN (<edges>)")
    void seeAll(@BindList("edges") List<Long> edges, @Bind("now") long now);

    // lineage_edge_via
    @SqlUpdate("UPDATE lineage_edge SET via_key = 0 WHERE via_key = :viaKey")
    void leavePipeline(@Bind("viaKey") int viaKey);

    @SqlUpdate(
        "INSERT INTO lineage_edge_detail (edge_key, sql_key, description_key, temp_tables,"
            + " created_by, updated_by) VALUES (:edgeKey, :sqlKey, :descriptionKey, :tempTables,"
            + " :createdBy, :updatedBy)")
    void addDetail(@BindMethods DetailRow detail);

    @SqlUpdate(
        "INSERT INTO lineage_column_edge (edge_key, to_column_key, mapping_no, from_column_key,"
            + " function_key) VALUES <mappings>")
    void addMappings(
        @BindMethodsList(
                value = "mappings",
                methodNames = {
                  "edgeKey",
                  "toColumnKey",
                  "mappingNo",
                  "fromColumnKey",
                  "functionKey"
                })
            List<NewMapping> mappings);

    @SqlUpdate("DELETE FROM lineage_edge WHERE edge_key IN (<edges>)")
    void delete(@BindList("edges") List<Long> edges);

    @SqlUpdate("DELETE FROM lineage_edge_detail WHERE edge_key IN (<edges>)")
    void deleteDetails(@BindList("edges") List<Long> edges);

    // The primary key, by edge_key
    @SqlUpdate("DELETE FROM lineage_column_edge WHERE edge_key IN (<edges>)")
    void deleteMappings(@BindList("edges") List<Long> edges);

    // lineage_column_edge_up
    @SqlUpdate("DELETE FROM lineage_column_edge WHERE to_column_key IN (<columns>)")
    void deleteMappingsInto(@BindList("columns") List<Integer> columns);

    // lineage_column_edge_down
    @SqlUpdate("DELETE FROM lineage_column_edge WHERE from_column_key IN (<columns>)")
    void deleteMappingsFrom(@BindList("columns") List<Integer> columns);
  }

  /** When reasons for an edge appeared and went. */
  interface HistoryDAO {
    record EdgeChange(
        long historyId, int fromKey, int toKey, int viaKey, int source, boolean added) {}

    /** What was gone since {@code since} and is reported again now. */
    // lineage_edge_history_down
    @SqlQuery(
        "SELECT history_id FROM lineage_edge_history WHERE from_key = :fromKey AND to_key = :toKey"
            + " AND via_key = :viaKey AND source = :source AND added = FALSE"
            + " AND changed_at >= :since")
    List<Long> goneSince(@BindMethods NewEdge edge, @Bind("since") long since);

    @SqlUpdate("DELETE FROM lineage_edge_history WHERE history_id IN (<ids>)")
    void forget(@BindList("ids") List<Long> ids);

    @SqlUpdate(
        "INSERT INTO lineage_edge_history (from_key, to_key, via_key, source, added, changed_at)"
            + " VALUES (:fromKey, :toKey, :viaKey, :source, TRUE, :now)")
    void appeared(@BindMethods NewEdge edge, @Bind("now") long now);

    // The primary key of lineage_edge
    @SqlUpdate(
        "INSERT INTO lineage_edge_history (from_key, to_key, via_key, source, added, changed_at)"
            + " SELECT from_key, to_key, via_key, source, FALSE, :now FROM lineage_edge"
            + " WHERE edge_key IN (<edges>)")
    void gone(@BindList("edges") List<Long> edges, @Bind("now") long now);

    // lineage_edge_history_down
    @SqlQuery(
        "SELECT history_id, from_key, to_key, via_key, source, added FROM lineage_edge_history"
            + " WHERE from_key IN (<nodes>) AND changed_at > :since ORDER BY history_id")
    @RegisterConstructorMapper(EdgeChange.class)
    List<EdgeChange> leavingSince(
        @BindList("nodes") List<Integer> nodes, @Bind("since") long since);

    // lineage_edge_history_up
    @SqlQuery(
        "SELECT history_id, from_key, to_key, via_key, source, added FROM lineage_edge_history"
            + " WHERE to_key IN (<nodes>) AND changed_at > :since ORDER BY history_id")
    @RegisterConstructorMapper(EdgeChange.class)
    List<EdgeChange> enteringSince(
        @BindList("nodes") List<Integer> nodes, @Bind("since") long since);

    // lineage_edge_history_time
    @ConnectionAwareSqlUpdate(
        value =
            "DELETE FROM lineage_edge_history WHERE changed_at < :before ORDER BY changed_at"
                + " LIMIT :limit",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "DELETE FROM lineage_edge_history WHERE history_id IN (SELECT history_id"
                + " FROM lineage_edge_history WHERE changed_at < :before ORDER BY changed_at"
                + " LIMIT :limit)",
        connectionType = POSTGRES)
    void deleteBefore(@Bind("before") long before, @Bind("limit") int limit);
  }

  /** The impact analyses people saved. Each query here is by (owner_id, name) or its first part. */
  interface SavedAnalysisDAO {
    record SavedRow(
        String id, String ownerId, String name, String query, long savedAt, long seenAt) {}

    @SqlQuery(
        "SELECT id, owner_id, name, query, saved_at, seen_at FROM lineage_saved_analysis"
            + " WHERE owner_id = :ownerId ORDER BY name LIMIT :limit")
    @RegisterConstructorMapper(SavedRow.class)
    List<SavedRow> of(@Bind("ownerId") String ownerId, @Bind("limit") int limit);

    @SqlQuery("SELECT COUNT(*) FROM lineage_saved_analysis WHERE owner_id = :ownerId")
    int count(@Bind("ownerId") String ownerId);

    @SqlUpdate("DELETE FROM lineage_saved_analysis WHERE owner_id = :ownerId AND name = :name")
    int deleteNamed(@Bind("ownerId") String ownerId, @Bind("name") String name);

    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO lineage_saved_analysis (id, owner_id, name, query, saved_at, seen_at)"
                + " VALUES (:id, :ownerId, :name, :query, :savedAt, :seenAt)",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO lineage_saved_analysis (id, owner_id, name, query, saved_at, seen_at)"
                + " VALUES (:id, :ownerId, :name, :query :: jsonb, :savedAt, :seenAt)",
        connectionType = POSTGRES)
    void add(@BindMethods SavedRow row);

    @SqlUpdate(
        "UPDATE lineage_saved_analysis SET seen_at = :now WHERE owner_id = :ownerId AND id = :id")
    int see(@Bind("ownerId") String ownerId, @Bind("id") String id, @Bind("now") long now);

    @SqlUpdate("DELETE FROM lineage_saved_analysis WHERE owner_id = :ownerId AND id = :id")
    int delete(@Bind("ownerId") String ownerId, @Bind("id") String id);

    /** Replaces the owner's analysis of this name, if there is one. */
    @Transaction
    default void save(final SavedRow row) {
      deleteNamed(row.ownerId(), row.name());
      add(row);
    }
  }

  interface ChangeDAO {
    record NewChange(int nodeKey, long changedAt) {}

    record Change(long changeId, int nodeKey) {}

    @SqlQuery("SELECT COALESCE(MAX(change_id), 0) FROM lineage_change")
    long last();

    // The primary key
    @SqlQuery(
        "SELECT change_id, node_key FROM lineage_change WHERE change_id > :last"
            + " ORDER BY change_id LIMIT :limit")
    @RegisterConstructorMapper(Change.class)
    List<Change> after(@Bind("last") long last, @Bind("limit") int limit);

    // The primary key
    @SqlQuery("SELECT change_id, node_key FROM lineage_change WHERE change_id IN (<ids>)")
    @RegisterConstructorMapper(Change.class)
    List<Change> find(@BindList("ids") List<Long> ids);

    @SqlUpdate("INSERT INTO lineage_change (node_key, changed_at) VALUES <changes>")
    void add(
        @BindMethodsList(
                value = "changes",
                methodNames = {"nodeKey", "changedAt"})
            List<NewChange> changes);

    // lineage_change_time
    @ConnectionAwareSqlUpdate(
        value =
            "DELETE FROM lineage_change WHERE changed_at < :before ORDER BY changed_at LIMIT :limit",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "DELETE FROM lineage_change WHERE change_id IN (SELECT change_id FROM lineage_change"
                + " WHERE changed_at < :before ORDER BY changed_at LIMIT :limit)",
        connectionType = POSTGRES)
    void deleteBefore(@Bind("before") long before, @Bind("limit") int limit);
  }
}
