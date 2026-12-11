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

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.schema.type.Relationship.CONTAINS;
import static org.openmetadata.schema.type.Relationship.OWNS;
import static org.openmetadata.service.jdbi3.locator.ConnectionType.MYSQL;
import static org.openmetadata.service.jdbi3.locator.ConnectionType.POSTGRES;

import com.fasterxml.jackson.core.type.TypeReference;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.Getter;
import org.jdbi.v3.core.mapper.RowMapper;
import org.jdbi.v3.core.statement.StatementContext;
import org.jdbi.v3.sqlobject.CreateSqlObject;
import org.jdbi.v3.sqlobject.config.RegisterRowMapper;
import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.customizer.BindList;
import org.jdbi.v3.sqlobject.customizer.BindMap;
import org.jdbi.v3.sqlobject.customizer.BindMethods;
import org.jdbi.v3.sqlobject.customizer.Define;
import org.jdbi.v3.sqlobject.statement.SqlQuery;
import org.jdbi.v3.sqlobject.statement.SqlUpdate;
import org.jdbi.v3.sqlobject.statement.UseRowMapper;
import org.jdbi.v3.sqlobject.transaction.Transaction;
import org.openmetadata.schema.analytics.WebAnalyticEvent;
import org.openmetadata.schema.dataInsight.DataInsightChart;
import org.openmetadata.schema.dataInsight.custom.DataInsightCustomChart;
import org.openmetadata.schema.entity.data.PipelineStatus;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.tests.DataQualityDimension;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.tests.TestDefinition;
import org.openmetadata.schema.tests.TestSuite;
import org.openmetadata.schema.tests.type.IncidentGroupBy;
import org.openmetadata.schema.tests.type.TestCaseResolutionStatusTypes;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.CatalogExceptionMessage;
import org.openmetadata.service.jdbi3.locator.ConnectionAwareSqlQuery;
import org.openmetadata.service.jdbi3.locator.ConnectionAwareSqlUpdate;
import org.openmetadata.service.resources.databases.DatasourceConfig;
import org.openmetadata.service.util.FullyQualifiedName;
import org.openmetadata.service.util.jdbi.BindFQN;
import org.openmetadata.service.util.jdbi.BindJson;
import org.openmetadata.service.util.jdbi.BindJsonContains;
import org.openmetadata.service.util.jdbi.BindListFQN;

public interface TimeSeriesDAOs {
  @CreateSqlObject
  TestDefinitionDAO testDefinitionDAO();

  @CreateSqlObject
  DataQualityDimensionDAO dataQualityDimensionDAO();

  @CreateSqlObject
  TestSuiteDAO testSuiteDAO();

  @CreateSqlObject
  TestCaseDAO testCaseDAO();

  @CreateSqlObject
  WebAnalyticEventDAO webAnalyticEventDAO();

  @CreateSqlObject
  DataInsightCustomChartDAO dataInsightCustomChartDAO();

  @CreateSqlObject
  DataInsightChartDAO dataInsightChartDAO();

  @CreateSqlObject
  EntityExtensionTimeSeriesDAO entityExtensionTimeSeriesDao();

  @CreateSqlObject
  AppsDataStore appStoreDAO();

  @CreateSqlObject
  AppExtensionTimeSeries appExtensionTimeSeriesDao();

  @CreateSqlObject
  ReportDataTimeSeriesDAO reportDataTimeSeriesDao();

  @CreateSqlObject
  ProfilerDataTimeSeriesDAO profilerDataTimeSeriesDao();

  @CreateSqlObject
  DataQualityDataTimeSeriesDAO dataQualityDataTimeSeriesDao();

  @CreateSqlObject
  QueryCostTimeSeriesDAO queryCostRecordTimeSeriesDAO();

  @CreateSqlObject
  TestCaseResolutionStatusTimeSeriesDAO testCaseResolutionStatusTimeSeriesDao();

  @CreateSqlObject
  TestCaseResultTimeSeriesDAO testCaseResultTimeSeriesDao();

  @CreateSqlObject
  TestCaseDimensionResultTimeSeriesDAO testCaseDimensionResultTimeSeriesDao();

  interface DataQualityDimensionDAO extends EntityDAO<DataQualityDimension> {
    @Override
    default String getTableName() {
      return "data_quality_dimension";
    }

    @Override
    default Class<DataQualityDimension> getEntityClass() {
      return DataQualityDimension.class;
    }

    @Override
    default String getNameHashColumn() {
      return "fqnHash";
    }
  }

  /**
   * An absent or empty {@code supportedDataTypes} or {@code supportedServices} list means the test
   * definition declares no restriction, so it is generic and applies everywhere. The matching
   * listing filters must let those definitions through instead of requiring a positive match —
   * otherwise a generic test definition never appears when picking a test for a column, which is
   * issue #27718.
   */
  interface TestDefinitionDAO extends EntityDAO<TestDefinition> {
    /**
     * Listing order for test definitions: the display name, falling back to the name when a
     * definition has none. The Test Library lists rules by the label it renders, so paging has to
     * walk that order instead of the internal {@code columnValuesToBeBetween}-style name (issue
     * #27257). {@link TestDefinitionRepository#getCursorValue} builds the page cursors from the
     * same key, so the keyset comparisons below stay aligned with it.
     *
     * <p>Both halves are read out of {@code json} rather than falling back to the {@code name}
     * column: on MySQL a {@code COALESCE} across the JSON string and the column raises "Illegal
     * mix of collations". {@code LOWER} makes the order case-insensitive on both engines and is
     * mirrored by the Java-side cursor. The expression is not indexable, so this costs a sort —
     * acceptable because the test definition catalog is a bounded list of rules, not a catalog
     * table.
     */
    String MYSQL_LIST_SORT_KEY =
        "LOWER(COALESCE(NULLIF(JSON_UNQUOTE(JSON_EXTRACT(json, '$.displayName')), ''), "
            + "JSON_UNQUOTE(JSON_EXTRACT(json, '$.name'))))";

    String POSTGRES_LIST_SORT_KEY =
        "LOWER(COALESCE(NULLIF(json->>'displayName', ''), json->>'name'))";

    String MYSQL_ENTITY_TYPE_SORT_KEY = "LOWER(entityType)";

    String POSTGRES_ENTITY_TYPE_SORT_KEY = "LOWER(entityType)";

    /**
     * A definition can declare several platforms, so the order follows the first one it lists —
     * the same value the Test Library renders first in the column. Ordering on the serialized
     * array instead would sort on its leading {@code ["} and read as arbitrary. Missing and empty
     * arrays collapse to the empty string so they group together at the ascending end rather than
     * scattering on NULL ordering, which MySQL and Postgres disagree about.
     */
    String MYSQL_TEST_PLATFORM_SORT_KEY =
        "LOWER(COALESCE(JSON_UNQUOTE(JSON_EXTRACT(json, '$.testPlatforms[0]')), ''))";

    String POSTGRES_TEST_PLATFORM_SORT_KEY = "LOWER(COALESCE(json->'testPlatforms'->>0, ''))";

    /**
     * The columns the Test Library lets a reviewer sort by, each paired with the SQL that orders
     * it. Closed on purpose: the chosen expression is interpolated into the query template by
     * {@code @Define}, which is raw substitution and not a bind, so only values that originate
     * here may ever reach it. {@link #fromParam} is the single door in, and it rejects anything
     * unrecognised rather than falling back to a default — a typo'd {@code sortField} that
     * silently returned display-name order would read as the sort being broken.
     */
    enum SortField {
      DISPLAY_NAME("displayName", MYSQL_LIST_SORT_KEY, POSTGRES_LIST_SORT_KEY),
      ENTITY_TYPE("entityType", MYSQL_ENTITY_TYPE_SORT_KEY, POSTGRES_ENTITY_TYPE_SORT_KEY),
      TEST_PLATFORMS(
          "testPlatforms", MYSQL_TEST_PLATFORM_SORT_KEY, POSTGRES_TEST_PLATFORM_SORT_KEY);

      private final String param;
      private final String mysqlKey;
      private final String postgresKey;

      SortField(String param, String mysqlKey, String postgresKey) {
        this.param = param;
        this.mysqlKey = mysqlKey;
        this.postgresKey = postgresKey;
      }

      public String param() {
        return param;
      }

      public String mysqlKey() {
        return mysqlKey;
      }

      public String postgresKey() {
        return postgresKey;
      }

      public static SortField fromParam(String value) {
        if (nullOrEmpty(value)) {
          return DISPLAY_NAME;
        }
        for (SortField field : values()) {
          if (field.param.equalsIgnoreCase(value)) {
            return field;
          }
        }
        throw new IllegalArgumentException(
            CatalogExceptionMessage.invalidTestDefinitionSortField(value, sortFieldParams()));
      }

      public static List<String> sortFieldParams() {
        return Arrays.stream(values()).map(SortField::param).toList();
      }
    }

    /**
     * Sort direction. Ascending is the default so an unset {@code sortOrder} keeps the listing in
     * the display-name order issue #27257 asked for.
     */
    enum SortOrder {
      ASC("asc"),
      DESC("desc");

      private final String param;

      SortOrder(String param) {
        this.param = param;
      }

      public String param() {
        return param;
      }

      public static SortOrder fromParam(String value) {
        if (nullOrEmpty(value)) {
          return ASC;
        }
        for (SortOrder order : values()) {
          if (order.param.equalsIgnoreCase(value)) {
            return order;
          }
        }
        throw new IllegalArgumentException(
            CatalogExceptionMessage.invalidTestDefinitionSortOrder(value, sortOrderParams()));
      }

      public static List<String> sortOrderParams() {
        return Arrays.stream(values()).map(SortOrder::param).toList();
      }
    }

    /**
     * The SQL fragments one (field, order) choice expands to. The id tiebreaker always runs
     * ascending, in both directions and at both ends: it exists only to make the key total, and
     * flipping it with the sort key would make a descending page disagree with the cursor that
     * {@link TestDefinitionRepository} built from the previous one.
     *
     * @param sortKey the ordering expression for the active dialect
     * @param afterCmp comparison that walks forward past an after-cursor
     * @param beforeCmp comparison that walks backward past a before-cursor
     * @param pageOrder direction the page is returned in
     * @param scanOrder direction {@code listBefore} scans in before re-reversing
     */
    record SortSql(
        String sortKey, String afterCmp, String beforeCmp, String pageOrder, String scanOrder) {}

    default SortSql resolveSortSql(ListFilter filter) {
      SortField field = SortField.fromParam(filter.getSortField());
      SortOrder order = SortOrder.fromParam(filter.getSortOrder());
      String sortKey =
          Boolean.TRUE.equals(DatasourceConfig.getInstance().isMySQL())
              ? field.mysqlKey()
              : field.postgresKey();

      return order == SortOrder.ASC
          ? new SortSql(sortKey, ">", "<", "ASC", "DESC")
          : new SortSql(sortKey, "<", ">", "DESC", "ASC");
    }

    /**
     * Free-text search over everything the Test Library puts on screen: the name and display name
     * it labels a rule with, the description column, the entity type and the test platforms. A
     * reviewer searching "column" or "dbt" is naming what they see in the table, so restricting the
     * match to the name would make the search box read as broken for those terms.
     *
     * <p>Every branch is lower-cased against a pre-lowered bind value rather than wrapped in
     * {@code LOWER(:param)}: the parameter is a plain string, so lowering it in Java keeps the
     * comparison off the driver. {@code testPlatforms} is matched against the raw JSON array text
     * (e.g. {@code ["OpenMetadata"]}), which is how the platform filter above already matches it.
     */
    String MYSQL_SEARCH_CONDITION =
        "AND (LOWER(name) LIKE :testDefinitionSearchLike "
            + "OR LOWER(COALESCE(JSON_UNQUOTE(JSON_EXTRACT(json, '$.displayName')), '')) "
            + "LIKE :testDefinitionSearchLike "
            + "OR LOWER(COALESCE(JSON_UNQUOTE(JSON_EXTRACT(json, '$.description')), '')) "
            + "LIKE :testDefinitionSearchLike "
            + "OR LOWER(entityType) LIKE :testDefinitionSearchLike "
            + "OR LOWER(CAST(JSON_EXTRACT(json, '$.testPlatforms') AS CHAR)) "
            + "LIKE :testDefinitionSearchLike) ";

    String POSTGRES_SEARCH_CONDITION =
        "AND (LOWER(name) LIKE :testDefinitionSearchLike "
            + "OR LOWER(COALESCE(json->>'displayName', '')) LIKE :testDefinitionSearchLike "
            + "OR LOWER(COALESCE(json->>'description', '')) LIKE :testDefinitionSearchLike "
            + "OR LOWER(entityType) LIKE :testDefinitionSearchLike "
            + "OR LOWER(COALESCE(json->>'testPlatforms', '')) LIKE :testDefinitionSearchLike) ";

    @Override
    default String getTableName() {
      return "test_definition";
    }

    /**
     * Test definitions classified under a given data quality dimension. Filtered in SQL rather
     * than by scanning every definition in the JVM: the dimension is a plain string inside the
     * json document, so the alternative is materialising every test definition to inspect one
     * field. Bounded by the number of matches, which is normally a handful.
     */
    @ConnectionAwareSqlQuery(
        value =
            "SELECT json FROM test_definition "
                + "WHERE JSON_UNQUOTE(JSON_EXTRACT(json, '$.dataQualityDimension')) = :dimensionName "
                + "LIMIT :limit",
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value =
            "SELECT json FROM test_definition WHERE json ->> 'dataQualityDimension' = :dimensionName "
                + "LIMIT :limit",
        connectionType = POSTGRES)
    List<String> listByDataQualityDimension(
        @Bind("dimensionName") String dimensionName, @Bind("limit") int limit);

    /**
     * Number of test definitions per dimension name, as a single grouped query. The settings page
     * calls this on load, so it must not scale with the number of test definitions.
     */
    @ConnectionAwareSqlQuery(
        value =
            "SELECT JSON_UNQUOTE(JSON_EXTRACT(json, '$.dataQualityDimension')) AS dimensionName, "
                + "COUNT(*) AS testDefinitionCount FROM test_definition "
                + "WHERE JSON_UNQUOTE(JSON_EXTRACT(json, '$.dataQualityDimension')) IS NOT NULL "
                + "GROUP BY 1",
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value =
            "SELECT json ->> 'dataQualityDimension' AS dimensionName, "
                + "COUNT(*) AS testDefinitionCount FROM test_definition "
                + "WHERE json ->> 'dataQualityDimension' IS NOT NULL GROUP BY 1",
        connectionType = POSTGRES)
    @RegisterRowMapper(DimensionCountMapper.class)
    List<DimensionCount> countByDataQualityDimension();

    record DimensionCount(String dimensionName, int testDefinitionCount) {}

    class DimensionCountMapper implements RowMapper<DimensionCount> {
      @Override
      public DimensionCount map(ResultSet rs, StatementContext ctx) throws SQLException {
        return new DimensionCount(rs.getString("dimensionName"), rs.getInt("testDefinitionCount"));
      }
    }

    @Override
    default Class<TestDefinition> getEntityClass() {
      return TestDefinition.class;
    }

    /**
     * The listing filters and the free-text search, as a MySQL/Postgres condition pair. Built in one
     * place because {@link #listBefore}, {@link #listAfter} and {@link #listCount} have to agree
     * exactly: a page whose rows are selected by one set of predicates and counted by another
     * reports a total the pager cannot walk to.
     */
    record ListConditions(String mysql, String psql) {}

    default ListConditions buildListConditions(ListFilter filter) {
      String entityType = filter.getQueryParam("entityType");
      String testPlatform = filter.getQueryParam("testPlatform");
      String supportedDataType = filter.getQueryParam("supportedDataType");
      String supportedService = filter.getQueryParam("supportedService");
      String enabled = filter.getQueryParam("enabled");
      String searchQuery = filter.getQueryParam("testDefinitionSearch");
      String condition = filter.getCondition();

      StringBuilder mysqlCondition = new StringBuilder();
      StringBuilder psqlCondition = new StringBuilder();

      mysqlCondition.append(String.format("%s ", condition));
      psqlCondition.append(String.format("%s ", condition));

      if (testPlatform != null) {
        filter.queryParams.put("testPlatformLike", String.format("%%%s%%", testPlatform));
        mysqlCondition.append("AND json_extract(json, '$.testPlatforms') LIKE :testPlatformLike ");
        psqlCondition.append("AND json->>'testPlatforms' LIKE :testPlatformLike ");
      }

      if (entityType != null) {
        mysqlCondition.append("AND entityType = :entityType ");
        psqlCondition.append("AND entityType = :entityType ");
      }

      if (supportedDataType != null) {
        filter.queryParams.put("supportedDataTypeExact", supportedDataType);
        mysqlCondition.append(
            "AND (json_extract(json, '$.supportedDataTypes') IS NULL "
                + "OR json_extract(json, '$.supportedDataTypes') = JSON_ARRAY() "
                + "OR JSON_CONTAINS(json, JSON_QUOTE(:supportedDataTypeExact), '$.supportedDataTypes')) ");
        psqlCondition.append(
            "AND (json->>'supportedDataTypes' IS NULL "
                + "OR json->>'supportedDataTypes' = '[]' "
                + "OR json->'supportedDataTypes' @> to_jsonb(CAST(:supportedDataTypeExact AS TEXT))) ");
      }

      if (supportedService != null) {
        filter.queryParams.put("supportedServiceLike", String.format("%%%s%%", supportedService));
        mysqlCondition.append(
            "AND (json_extract(json, '$.supportedServices') = JSON_ARRAY() "
                + "OR json_extract(json, '$.supportedServices') IS NULL "
                + "OR json_extract(json, '$.supportedServices') LIKE :supportedServiceLike) ");
        psqlCondition.append(
            "AND (json->>'supportedServices' = '[]' "
                + "OR json->>'supportedServices' IS NULL "
                + "OR json->>'supportedServices' LIKE :supportedServiceLike) ");
      }

      if (enabled != null) {
        String enabledValue = Boolean.parseBoolean(enabled) ? "TRUE" : "FALSE";
        mysqlCondition.append("AND enabled=").append(enabledValue).append(" ");
        psqlCondition.append("AND enabled=").append(enabledValue).append(" ");
      }

      if (!nullOrEmpty(searchQuery)) {
        // Lower-cased here to pair with the LOWER(...) columns in the condition instead of asking
        // the engine to lower the pattern per row.
        String pattern =
            ListFilter.escapeLikeBindValue(searchQuery.trim().toLowerCase(Locale.ROOT));
        filter.queryParams.put("testDefinitionSearchLike", String.format("%%%s%%", pattern));
        mysqlCondition.append(MYSQL_SEARCH_CONDITION);
        psqlCondition.append(POSTGRES_SEARCH_CONDITION);
      }

      return new ListConditions(mysqlCondition.toString(), psqlCondition.toString());
    }

    /**
     * The keyset predicate that walks past a cursor, or nothing at all when there is no cursor to
     * walk past.
     *
     * <p>An unanchored page cannot express itself as a comparison. {@code EntityRepository} seeds
     * the first page with an empty cursor name, which only behaves as "before everything" while
     * the order is ascending: {@code key > ''} admits every row, but the descending mirror
     * {@code key < ''} admits none, so every descending listing came back empty. It also silently
     * dropped ascending rows whose sort key really is the empty string — a definition declaring no
     * test platforms — because those are not {@code > ''} either.
     *
     * <p>Built here rather than as a template hole because {@code @Define} substitution is not
     * recursive: a fragment containing {@code <table>} would reach the database unexpanded.
     *
     * @param cursor the cursor's bind-parameter names, its id value and the id comparison that
     *     breaks a sort-key tie in this direction
     */
    private String keysetCondition(String sortKey, String comparison, Cursor cursor) {
      if (nullOrEmpty(cursor.id())) {
        return "";
      }

      return String.format(
          "AND (%s %s :%s OR (%s = :%s AND %s.id %s :%s)) ",
          sortKey,
          comparison,
          cursor.nameParam(),
          sortKey,
          cursor.nameParam(),
          getTableName(),
          cursor.idComparison(),
          cursor.idParam());
    }

    /**
     * One end of the keyset walk. The id comparison is fixed per end rather than per sort
     * direction: {@code listAfter} always takes the rows after the boundary id and
     * {@code listBefore} the ones before it, whichever way the sort key runs.
     */
    record Cursor(String nameParam, String idParam, String id, String idComparison) {
      static Cursor after(String id) {
        return new Cursor("afterName", "afterId", id, ">");
      }

      static Cursor before(String id) {
        return new Cursor("beforeName", "beforeId", id, "<");
      }
    }

    @Override
    default List<String> listBefore(
        ListFilter filter, int limit, String beforeName, String beforeId) {
      ListConditions conditions = buildListConditions(filter);
      SortSql sort = resolveSortSql(filter);

      return listBefore(
          getTableName(),
          filter.getQueryParams(),
          conditions.mysql(),
          conditions.psql(),
          sort.sortKey(),
          keysetCondition(sort.sortKey(), sort.beforeCmp(), Cursor.before(beforeId)),
          sort.pageOrder(),
          sort.scanOrder(),
          limit,
          beforeName,
          beforeId);
    }

    @Override
    default List<String> listAfter(ListFilter filter, int limit, String afterName, String afterId) {
      ListConditions conditions = buildListConditions(filter);
      SortSql sort = resolveSortSql(filter);

      return listAfter(
          getTableName(),
          filter.getQueryParams(),
          conditions.mysql(),
          conditions.psql(),
          sort.sortKey(),
          keysetCondition(sort.sortKey(), sort.afterCmp(), Cursor.after(afterId)),
          sort.pageOrder(),
          limit,
          afterName,
          afterId);
    }

    @Override
    default int listCount(ListFilter filter) {
      ListConditions conditions = buildListConditions(filter);

      return listCount(
          getTableName(),
          filter.getQueryParams(),
          getNameHashColumn(),
          conditions.mysql(),
          conditions.psql());
    }

    /**
     * Reverse keyset scan: take the {@code limit} rows nearest the before-cursor by scanning away
     * from it, then re-reverse the subquery into page order. The id tiebreaker is {@code DESC}
     * inside — that is what "nearest" means when several rows share a sort key — and ascending
     * outside, matching {@link #listAfter} and the cursor {@link TestDefinitionRepository} builds.
     */
    @ConnectionAwareSqlQuery(
        value =
            "SELECT json FROM ("
                + "SELECT <sortKey> AS sort_key, id, json FROM <table> <mysqlCond> "
                + "<keysetCond> "
                + "ORDER BY sort_key <scanOrder>,id DESC  "
                + "LIMIT :limit"
                + ") last_rows_subquery ORDER BY sort_key <pageOrder>,id",
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value =
            "SELECT json FROM ("
                + "SELECT <sortKey> AS sort_key, id, json FROM <table> <psqlCond> "
                + "<keysetCond> "
                + "ORDER BY sort_key <scanOrder>,id DESC "
                + "LIMIT :limit"
                + ") last_rows_subquery ORDER BY sort_key <pageOrder>,id",
        connectionType = POSTGRES)
    List<String> listBefore(
        @Define("table") String table,
        @BindMap Map<String, ?> params,
        @Define("mysqlCond") String mysqlCond,
        @Define("psqlCond") String psqlCond,
        @Define("sortKey") String sortKey,
        @Define("keysetCond") String keysetCond,
        @Define("pageOrder") String pageOrder,
        @Define("scanOrder") String scanOrder,
        @Bind("limit") int limit,
        @Bind("beforeName") String beforeName,
        @Bind("beforeId") String beforeId);

    @ConnectionAwareSqlQuery(
        value =
            "SELECT json FROM <table> <mysqlCond> <keysetCond> "
                + "ORDER BY <sortKey> <pageOrder>,id LIMIT :limit",
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value =
            "SELECT json FROM <table> <psqlCond> <keysetCond> "
                + "ORDER BY <sortKey> <pageOrder>,id LIMIT :limit",
        connectionType = POSTGRES)
    List<String> listAfter(
        @Define("table") String table,
        @BindMap Map<String, ?> params,
        @Define("mysqlCond") String mysqlCond,
        @Define("psqlCond") String psqlCond,
        @Define("sortKey") String sortKey,
        @Define("keysetCond") String keysetCond,
        @Define("pageOrder") String pageOrder,
        @Bind("limit") int limit,
        @Bind("afterName") String afterName,
        @Bind("afterId") String afterId);

    /**
     * Keyset partitioning (the distributed indexers) seeds itself with the cursor at an absolute
     * offset and then pages forward through {@link #listAfter}. The inherited lookup walks {@code
     * ORDER BY name, id}, so it has to be re-pointed at whichever sort key is active — otherwise
     * the seed cursor names a row from a different position in the sequence and the partition
     * silently skips or repeats definitions.
     */
    @Override
    default CursorRow getCursorAtOffset(ListFilter filter, int offset) {
      SortSql sort = resolveSortSql(filter);

      return getCursorAtOffsetBySortKey(
          getTableName(),
          filter.getQueryParams(),
          filter.getCondition(),
          sort.sortKey(),
          sort.pageOrder(),
          offset);
    }

    @ConnectionAwareSqlQuery(
        value =
            "SELECT <sortKey> AS name, id FROM <table> <cond> "
                + "ORDER BY 1 <pageOrder>,2 LIMIT 1 OFFSET :offset",
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value =
            "SELECT <sortKey> AS name, id FROM <table> <cond> "
                + "ORDER BY 1 <pageOrder>,2 LIMIT 1 OFFSET :offset",
        connectionType = POSTGRES)
    @RegisterRowMapper(EntityDAO.CursorRowMapper.class)
    CursorRow getCursorAtOffsetBySortKey(
        @Define("table") String table,
        @BindMap Map<String, ?> params,
        @Define("cond") String cond,
        @Define("sortKey") String sortKey,
        @Define("pageOrder") String pageOrder,
        @Bind("offset") int offset);

    /** Re-pointed at the active sort key for the same reason as {@link #getCursorAtOffset}. */
    @Override
    default CursorRow getCursorAfter(
        ListFilter filter, String afterName, String afterId, int offset) {
      SortSql sort = resolveSortSql(filter);

      return getCursorAfterBySortKey(
          getTableName(),
          filter.getQueryParams(),
          filter.getCondition(),
          sort.sortKey(),
          keysetCondition(sort.sortKey(), sort.afterCmp(), Cursor.after(afterId)),
          sort.pageOrder(),
          afterName,
          afterId,
          offset);
    }

    @ConnectionAwareSqlQuery(
        value =
            "SELECT <sortKey> AS name, id FROM <table> <cond> <keysetCond> "
                + "ORDER BY 1 <pageOrder>,2 LIMIT 1 OFFSET :offset",
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value =
            "SELECT <sortKey> AS name, id FROM <table> <cond> <keysetCond> "
                + "ORDER BY 1 <pageOrder>,2 LIMIT 1 OFFSET :offset",
        connectionType = POSTGRES)
    @RegisterRowMapper(EntityDAO.CursorRowMapper.class)
    CursorRow getCursorAfterBySortKey(
        @Define("table") String table,
        @BindMap Map<String, ?> params,
        @Define("cond") String cond,
        @Define("sortKey") String sortKey,
        @Define("keysetCond") String keysetCond,
        @Define("pageOrder") String pageOrder,
        @Bind("afterName") String afterName,
        @Bind("afterId") String afterId,
        @Bind("offset") int offset);

    @ConnectionAwareSqlQuery(
        value = "SELECT count(<nameHashColumn>) FROM <table> <mysqlCond>",
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value = "SELECT count(*) FROM <table> <psqlCond>",
        connectionType = POSTGRES)
    int listCount(
        @Define("table") String table,
        @BindMap Map<String, ?> params,
        @Define("nameHashColumn") String nameHashColumn,
        @Define("mysqlCond") String mysqlCond,
        @Define("psqlCond") String psqlCond);
  }

  interface TestSuiteDAO extends EntityDAO<TestSuite> {
    @Override
    default String getTableName() {
      return "test_suite";
    }

    @Override
    default Class<TestSuite> getEntityClass() {
      return TestSuite.class;
    }

    @Override
    default String getNameHashColumn() {
      return "fqnHash";
    }

    @Override
    default int listCount(ListFilter filter) {
      String mySqlCondition = filter.getCondition(getTableName());
      String postgresCondition = filter.getCondition(getTableName());
      boolean includeEmptyTestSuite =
          Boolean.parseBoolean(filter.getQueryParam("includeEmptyTestSuites"));
      if (!includeEmptyTestSuite) {
        String condition =
            String.format(
                "INNER JOIN entity_relationship er ON %s.id=er.fromId AND er.relation=%s AND er.toEntity='%s'",
                getTableName(), CONTAINS.ordinal(), Entity.TEST_CASE);
        mySqlCondition = condition;
        postgresCondition = condition;

        mySqlCondition =
            String.format("%s %s", mySqlCondition, filter.getCondition(getTableName()));
        postgresCondition =
            String.format("%s %s", postgresCondition, filter.getCondition(getTableName()));
      }
      return listCountDistinct(
          getTableName(),
          mySqlCondition,
          postgresCondition,
          String.format("%s.%s", getTableName(), getNameHashColumn()));
    }

    @Override
    default List<String> listBefore(
        ListFilter filter, int limit, String beforeName, String beforeId) {
      String mySqlCondition = filter.getCondition(getTableName());
      String postgresCondition = filter.getCondition(getTableName());
      String groupBy = "";
      boolean includeEmptyTestSuite =
          Boolean.parseBoolean(filter.getQueryParam("includeEmptyTestSuites"));
      if (!includeEmptyTestSuite) {
        groupBy = String.format("GROUP BY %s.name, %s.id", getTableName(), getTableName());
        String condition =
            String.format(
                "INNER JOIN entity_relationship er ON %s.id=er.fromId AND er.relation=%s AND er.toEntity='%s'",
                getTableName(), CONTAINS.ordinal(), Entity.TEST_CASE);
        mySqlCondition = condition;
        postgresCondition = condition;
        mySqlCondition =
            String.format("%s %s", mySqlCondition, filter.getCondition(getTableName()));
        postgresCondition =
            String.format("%s %s", postgresCondition, filter.getCondition(getTableName()));
      }
      return listBefore(
          getTableName(), mySqlCondition, postgresCondition, limit, beforeName, beforeId, groupBy);
    }

    @Override
    default List<String> listAfter(ListFilter filter, int limit, String afterName, String afterId) {
      String mySqlCondition = filter.getCondition(getTableName());
      String postgresCondition = filter.getCondition(getTableName());
      String groupBy = "";
      boolean includeEmptyTestSuite =
          Boolean.parseBoolean(filter.getQueryParam("includeEmptyTestSuites"));
      if (!includeEmptyTestSuite) {
        groupBy = String.format("GROUP BY %s.name, %s.id", getTableName(), getTableName());
        String condition =
            String.format(
                "INNER JOIN entity_relationship er ON %s.id=er.fromId AND er.relation=%s AND er.toEntity='%s'",
                getTableName(), CONTAINS.ordinal(), Entity.TEST_CASE);
        mySqlCondition = condition;
        postgresCondition = condition;

        mySqlCondition =
            String.format("%s %s", mySqlCondition, filter.getCondition(getTableName()));
        postgresCondition =
            String.format("%s %s", postgresCondition, filter.getCondition(getTableName()));
      }
      return listAfter(
          getTableName(), mySqlCondition, postgresCondition, limit, afterName, afterId, groupBy);
    }

    @SqlQuery(
        "SELECT json FROM <table> tn\n"
            + "INNER JOIN (SELECT DISTINCT fromId FROM entity_relationship er\n"
            + "<cond> AND toEntity = 'testSuite' and fromEntity = :entityType) er ON fromId = tn.id\n"
            + "LIMIT :limit OFFSET :offset;")
    List<String> listEntitiesWithTestSuite(
        @Define("table") String table,
        @BindMap Map<String, ?> params,
        @Define("cond") String cond,
        @Bind("entityType") String entityType,
        @Bind("limit") int limit,
        @Bind("offset") int offset);

    default List<String> listEntitiesWithTestsuite(
        ListFilter filter, String table, String entityType, int limit, int offset) {
      return listEntitiesWithTestSuite(
          table, filter.getQueryParams(), filter.getCondition(), entityType, limit, offset);
    }

    @SqlQuery(
        "SELECT COUNT(DISTINCT fromId) FROM entity_relationship er\n"
            + "<cond> AND toEntity = 'testSuite' and fromEntity = :entityType;")
    Integer countEntitiesWithTestSuite(
        @BindMap Map<String, ?> params,
        @Define("cond") String cond,
        @Bind("entityType") String entityType);

    default Integer countEntitiesWithTestsuite(ListFilter filter, String entityType) {
      return countEntitiesWithTestSuite(filter.getQueryParams(), filter.getCondition(), entityType);
    }
  }

  interface TestCaseDAO extends EntityDAO<TestCase> {
    @Override
    default String getTableName() {
      return "test_case";
    }

    @Override
    default Class<TestCase> getEntityClass() {
      return TestCase.class;
    }

    @Override
    default String getNameHashColumn() {
      return "fqnHash";
    }

    default int countOfTestCases(List<UUID> testCaseIds) {
      return countOfTestCases(getTableName(), testCaseIds.stream().map(Object::toString).toList());
    }

    @SqlQuery("SELECT count(*) FROM <table> WHERE id IN (<testCaseIds>)")
    int countOfTestCases(
        @Define("table") String table, @BindList("testCaseIds") List<String> testCaseIds);

    /**
     * Returns ids of test cases whose entityFQN equals {@code entityFQN} (table-level tests) or
     * starts with {@code entityFQNPrefix} (column-level tests). The prefix must already have LIKE
     * metacharacters escaped — callers should route through
     * {@link org.openmetadata.service.util.LikeEscape#escape(String)} and append {@code ".%"}.
     * Uses {@code ESCAPE '!'} to match the convention used elsewhere in this DAO; backslash is
     * unsafe (MySQL treats it as a string-literal escape and JDBI's ColonPrefixSqlParser
     * mishandles literal {@code '\'} inside single-quoted SQL strings).
     */
    @SqlQuery(
        "SELECT id FROM test_case WHERE entityFQN = :entityFQN "
            + "OR entityFQN LIKE :entityFQNPrefix ESCAPE '!'")
    List<String> findIdsByEntityFQN(
        @Bind("entityFQN") String entityFQN, @Bind("entityFQNPrefix") String entityFQNPrefix);

    /**
     * The ids of the test cases that a shape generated, deleted ones included. Reads the index on
     * {@code generatedByClassId}, the class that generated the test, which no other test case has.
     */
    @SqlQuery("SELECT id FROM test_case WHERE generatedByClassId IS NOT NULL")
    List<String> findGeneratedIds();

    /** The ids of the test cases that a shape generated for one class, deleted ones included. */
    @SqlQuery("SELECT id FROM test_case WHERE generatedByClassId = :classId")
    List<String> findGeneratedIdsOfClass(@Bind("classId") String classId);

    class TestCaseRecord {
      @Getter String json;
      @Getter Integer rank;

      public TestCaseRecord(String json, Integer rank) {
        this.json = json;
        this.rank = rank;
      }
    }

    class TestCaseRecordMapper implements RowMapper<TestCaseRecord> {
      @Override
      public TestCaseRecord map(ResultSet rs, StatementContext ctx) throws SQLException {
        return new TestCaseRecord(rs.getString("json"), rs.getInt("ranked"));
      }
    }
  }

  interface WebAnalyticEventDAO extends EntityDAO<WebAnalyticEvent> {
    @Override
    default String getTableName() {
      return "web_analytic_event";
    }

    @Override
    default Class<WebAnalyticEvent> getEntityClass() {
      return WebAnalyticEvent.class;
    }

    @Override
    default String getNameHashColumn() {
      return "fqnHash";
    }
  }

  interface DataInsightCustomChartDAO extends EntityDAO<DataInsightCustomChart> {
    @Override
    default String getTableName() {
      return "di_chart_entity";
    }

    @Override
    default Class<DataInsightCustomChart> getEntityClass() {
      return DataInsightCustomChart.class;
    }

    @Override
    default String getNameHashColumn() {
      return "fqnHash";
    }
  }

  interface DataInsightChartDAO extends EntityDAO<DataInsightChart> {
    @Override
    default String getTableName() {
      return "data_insight_chart";
    }

    @Override
    default Class<DataInsightChart> getEntityClass() {
      return DataInsightChart.class;
    }

    @Override
    default String getNameHashColumn() {
      return "fqnHash";
    }
  }

  interface EntityExtensionTimeSeriesDAO extends EntityTimeSeriesDAO {
    record PipelineStatusFilter(
        Long startTs,
        Long endTs,
        String statusesJson,
        String taskNamePattern,
        String taskStatusesJson,
        Long minDuration,
        Long maxDuration,
        Long beforeTs,
        Long afterTs) {
      static PipelineStatusFilter fromRequest(
          Long startTs,
          Long endTs,
          String statuses,
          String search,
          String taskStatuses,
          Long minDuration,
          Long maxDuration,
          Long beforeTs,
          Long afterTs) {
        return new PipelineStatusFilter(
            startTs,
            endTs,
            buildStatusesJson(statuses),
            buildTaskNamePattern(search),
            buildStatusesJson(taskStatuses),
            minDuration,
            maxDuration,
            beforeTs,
            afterTs);
      }

      /** A {@code before} page is scanned oldest first, so it holds the rows nearest the cursor. */
      boolean pagesBackward() {
        return beforeTs != null;
      }

      String scanOrder() {
        return pagesBackward() ? "ASC" : "DESC";
      }

      PipelineStatusFilter newerThan(long timestamp) {
        return withCursors(timestamp, null);
      }

      PipelineStatusFilter olderThan(long timestamp) {
        return withCursors(null, timestamp);
      }

      private PipelineStatusFilter withCursors(Long before, Long after) {
        return new PipelineStatusFilter(
            startTs,
            endTs,
            statusesJson,
            taskNamePattern,
            taskStatusesJson,
            minDuration,
            maxDuration,
            before,
            after);
      }

      private static String buildStatusesJson(String statuses) {
        return nullOrEmpty(statuses)
            ? null
            : JsonUtils.pojoToJson(Arrays.stream(statuses.split(",")).map(String::trim).toList());
      }

      private static String buildTaskNamePattern(String search) {
        return nullOrEmpty(search)
            ? null
            : "%"
                + search
                    .toLowerCase(Locale.ROOT)
                    .replace("!", "!!")
                    .replace("%", "!%")
                    .replace("_", "!_")
                + "%";
      }
    }

    String NO_TASK_FILTER = " :taskNamePattern IS NULL AND :taskStatusesJson IS NULL ";
    String MYSQL_TASK_MATCH =
        """
        (:taskNamePattern IS NULL
          OR LOWER(task.name) COLLATE utf8mb4_bin LIKE :taskNamePattern ESCAPE '!')
        AND (:taskStatusesJson IS NULL
          OR JSON_CONTAINS(CAST(:taskStatusesJson AS JSON), JSON_QUOTE(task.executionStatus)))
        """;
    String POSTGRES_TASK_MATCH =
        """
        (:taskNamePattern IS NULL
          OR LOWER(task.value->>'name') COLLATE "C" LIKE :taskNamePattern ESCAPE '!')
        AND (:taskStatusesJson IS NULL
          OR CAST(:taskStatusesJson AS jsonb) @> jsonb_build_array(task.value->>'executionStatus'))
        """;
    String PIPELINE_DURATION_FILTER =
        "AND (("
            + NO_TASK_FILTER
            + ") OR task_timings.matched > 0)\n"
            + """
        AND ((:minDuration IS NULL AND :maxDuration IS NULL) OR (
          task_timings.maxEnd >= task_timings.minStart
          AND (:minDuration IS NULL OR task_timings.maxEnd - task_timings.minStart >= :minDuration)
          AND (:maxDuration IS NULL OR task_timings.maxEnd - task_timings.minStart <= :maxDuration)
        ))
        """;
    String MYSQL_FILTERED_PIPELINE_STATUSES =
        """
        FROM entity_extension_time_series history
        LEFT JOIN LATERAL (
          SELECT COUNT(*) matched, MIN(task.startTime) minStart, MAX(task.endTime) maxEnd
          FROM JSON_TABLE(history.json, '$.taskStatus[*]' COLUMNS (
            name TEXT PATH '$.name',
            executionStatus TEXT PATH '$.executionStatus',
            startTime BIGINT PATH '$.startTime',
            endTime BIGINT PATH '$.endTime'
          )) task
          WHERE NOT ("""
            + NO_TASK_FILTER
            + """
            AND :minDuration IS NULL AND :maxDuration IS NULL) AND """
            + MYSQL_TASK_MATCH
            + """
        ) task_timings ON TRUE
        WHERE history.entityFQNHash = :entityFQNHash
          AND history.extension = 'pipeline.pipelineStatus'
          AND history.timestamp >= :startTs AND history.timestamp <= :endTs
          AND (:statusesJson IS NULL
            OR JSON_CONTAINS(CAST(:statusesJson AS JSON), JSON_EXTRACT(history.json, '$.executionStatus')))
        """
            + PIPELINE_DURATION_FILTER;
    String POSTGRES_FILTERED_PIPELINE_STATUSES =
        """
        FROM entity_extension_time_series history
        LEFT JOIN LATERAL (
          SELECT COUNT(*) matched,
            MIN((task.value->>'startTime')::bigint) minStart,
            MAX((task.value->>'endTime')::bigint) maxEnd
          FROM jsonb_array_elements(
            COALESCE(NULLIF(history.json->'taskStatus', 'null'::jsonb), '[]'::jsonb)
          ) task(value)
          WHERE NOT ("""
            + NO_TASK_FILTER
            + """
            AND :minDuration IS NULL AND :maxDuration IS NULL) AND """
            + POSTGRES_TASK_MATCH
            + """
        ) task_timings ON TRUE
        WHERE history.entityFQNHash = :entityFQNHash
          AND history.extension = 'pipeline.pipelineStatus'
          AND history.timestamp >= :startTs AND history.timestamp <= :endTs
          AND (:statusesJson IS NULL
            OR CAST(:statusesJson AS jsonb) @> jsonb_build_array(history.json->>'executionStatus'))
        """
            + PIPELINE_DURATION_FILTER;
    String MYSQL_PIPELINE_STATUS_SELECT =
        "SELECT history.json, CASE WHEN"
            + NO_TASK_FILTER
            + """
            THEN NULL ELSE (
              SELECT JSON_ARRAYAGG(task.taskIndex)
              FROM JSON_TABLE(history.json, '$.taskStatus[*]' COLUMNS (
                taskIndex FOR ORDINALITY,
                name TEXT PATH '$.name',
                executionStatus TEXT PATH '$.executionStatus'
              )) task
              WHERE """
            + MYSQL_TASK_MATCH
            + ") END taskIndexes\n";
    String POSTGRES_PIPELINE_STATUS_SELECT =
        "SELECT history.json, CASE WHEN"
            + NO_TASK_FILTER
            + """
            THEN NULL ELSE (
              SELECT jsonb_agg(task.taskIndex)
              FROM jsonb_array_elements(
                COALESCE(NULLIF(history.json->'taskStatus', 'null'::jsonb), '[]'::jsonb)
              ) WITH ORDINALITY task(value, taskIndex)
              WHERE """
            + POSTGRES_TASK_MATCH
            + ") END taskIndexes\n";
    String PIPELINE_STATUS_CURSORS =
        """
        AND (:beforeTs IS NULL OR history.timestamp > :beforeTs)
        AND (:afterTs IS NULL OR history.timestamp < :afterTs)
        """;
    String PIPELINE_STATUS_PAGE =
        PIPELINE_STATUS_CURSORS + "ORDER BY history.timestamp <scanOrder> LIMIT :limit\n";

    /**
     * The runtime of the run in row {@code eets}, null unless positive. The observability average and
     * the runtime trend both select it, so the two agree
     * (ADR:2026-11-06-pipeline-run-runtime-has-one-sql-definition).
     */
    String MYSQL_RUN_RUNTIME =
        """
        NULLIF(GREATEST(COALESCE(
          (SELECT MAX(task.endTime) - MIN(task.startTime)
            FROM JSON_TABLE(eets.json, '$.taskStatus[*]' COLUMNS (
              startTime BIGINT PATH '$.startTime',
              endTime BIGINT PATH '$.endTime'
            )) task
            WHERE task.startTime IS NOT NULL AND task.endTime IS NOT NULL),
          JSON_EXTRACT(eets.json, '$.endTime') - eets.timestamp), 0), 0)
        """;

    String POSTGRES_RUN_RUNTIME =
        """
        NULLIF(GREATEST(COALESCE(
          (SELECT MAX((task.value->>'endTime')::bigint) - MIN((task.value->>'startTime')::bigint)
            FROM jsonb_array_elements(
              COALESCE(NULLIF(eets.json->'taskStatus', 'null'::jsonb), '[]'::jsonb)
            ) task(value)
            WHERE task.value->>'startTime' IS NOT NULL AND task.value->>'endTime' IS NOT NULL),
          (eets.json->>'endTime')::bigint - eets.timestamp), 0), 0)
        """;
    String PIPELINE_RUNS_BETWEEN =
        """
        FROM entity_extension_time_series eets
        WHERE eets.entityFQNHash = :entityFQNHash
          AND eets.extension = 'pipeline.pipelineStatus'
          AND eets.timestamp >= :startTs AND eets.timestamp <= :endTs
        """;

    /** Null when no run in the range has a runtime. */
    @ConnectionAwareSqlQuery(
        value = "SELECT AVG(" + MYSQL_RUN_RUNTIME + ") " + PIPELINE_RUNS_BETWEEN,
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value = "SELECT AVG(" + POSTGRES_RUN_RUNTIME + ") " + PIPELINE_RUNS_BETWEEN,
        connectionType = POSTGRES)
    Double averagePipelineRuntime(
        @BindFQN("entityFQNHash") String fqn,
        @Bind("startTs") long startTs,
        @Bind("endTs") long endTs);

    @ConnectionAwareSqlQuery(
        value = "SELECT COUNT(*) " + MYSQL_FILTERED_PIPELINE_STATUSES,
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value = "SELECT COUNT(*) " + POSTGRES_FILTERED_PIPELINE_STATUSES,
        connectionType = POSTGRES)
    int countPipelineStatuses(
        @BindFQN("entityFQNHash") String fqn, @BindMethods PipelineStatusFilter filter);

    @ConnectionAwareSqlQuery(
        value =
            "SELECT EXISTS (SELECT 1 "
                + MYSQL_FILTERED_PIPELINE_STATUSES
                + PIPELINE_STATUS_CURSORS
                + ")",
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value =
            "SELECT EXISTS (SELECT 1 "
                + POSTGRES_FILTERED_PIPELINE_STATUSES
                + PIPELINE_STATUS_CURSORS
                + ")",
        connectionType = POSTGRES)
    boolean hasPipelineStatuses(
        @BindFQN("entityFQNHash") String fqn, @BindMethods PipelineStatusFilter filter);

    @ConnectionAwareSqlQuery(
        value =
            MYSQL_PIPELINE_STATUS_SELECT + MYSQL_FILTERED_PIPELINE_STATUSES + PIPELINE_STATUS_PAGE,
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value =
            POSTGRES_PIPELINE_STATUS_SELECT
                + POSTGRES_FILTERED_PIPELINE_STATUSES
                + PIPELINE_STATUS_PAGE,
        connectionType = POSTGRES)
    @RegisterRowMapper(PipelineStatusPageMapper.class)
    List<PipelineStatus> listPipelineStatuses(
        @BindFQN("entityFQNHash") String fqn,
        @BindMethods PipelineStatusFilter filter,
        @Bind("limit") int limit,
        @Define("scanOrder") String scanOrder);

    class PipelineStatusPageMapper implements RowMapper<PipelineStatus> {
      @Override
      public PipelineStatus map(ResultSet rs, StatementContext ctx) throws SQLException {
        PipelineStatus status = JsonUtils.readValue(rs.getString("json"), PipelineStatus.class);
        String indexesJson = rs.getString("taskIndexes");
        if (indexesJson != null) {
          List<Integer> indexes = JsonUtils.readValue(indexesJson, new TypeReference<>() {});
          // SQL ordinality preserves task order without relying on JSON aggregate ordering.
          status.setTaskStatus(
              indexes.stream().sorted().map(i -> status.getTaskStatus().get(i - 1)).toList());
        }
        return status;
      }
    }

    @Override
    default String getTimeSeriesTableName() {
      return "entity_extension_time_series";
    }

    @ConnectionAwareSqlQuery(
        value =
            "SELECT "
                + "  DATE(FROM_UNIXTIME(eets.timestamp / 1000)) as date_key, "
                + "  JSON_UNQUOTE(JSON_EXTRACT(eets.json, '$.executionStatus')) as status, "
                + "  COUNT(*) as count "
                + "FROM entity_extension_time_series eets "
                + "INNER JOIN pipeline_entity pe ON eets.entityFQNHash = pe.fqnHash "
                + "WHERE eets.extension = 'pipeline.pipelineStatus' "
                + "  AND pe.deleted = 0 "
                + "  AND eets.timestamp >= :startTs "
                + "  AND eets.timestamp <= :endTs "
                + "  <pipelineFqnFilter> "
                + "  <mysqlServiceTypeFilter> "
                + "  <serviceFilter> "
                + "  <mysqlStatusFilter> "
                + "  <domainFilter> "
                + "  <ownerFilter> "
                + "  <tierFilter> "
                + "GROUP BY date_key, status "
                + "ORDER BY date_key ASC",
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value =
            "SELECT "
                + "  DATE(TO_TIMESTAMP(eets.timestamp / 1000)) as date_key, "
                + "  eets.json->>'executionStatus' as status, "
                + "  COUNT(*) as count "
                + "FROM entity_extension_time_series eets "
                + "INNER JOIN pipeline_entity pe ON eets.entityFQNHash = pe.fqnHash "
                + "WHERE eets.extension = 'pipeline.pipelineStatus' "
                + "  AND pe.deleted = false "
                + "  AND eets.timestamp >= :startTs "
                + "  AND eets.timestamp <= :endTs "
                + "  <pipelineFqnFilter> "
                + "  <postgresServiceTypeFilter> "
                + "  <serviceFilter> "
                + "  <postgresStatusFilter> "
                + "  <domainFilter> "
                + "  <ownerFilter> "
                + "  <tierFilter> "
                + "GROUP BY date_key, status "
                + "ORDER BY date_key ASC",
        connectionType = POSTGRES)
    @RegisterRowMapper(SharedRowMappers.ExecutionTrendRowMapper.class)
    List<SharedRowMappers.ExecutionTrendRow> getExecutionTrendData(
        @Bind("startTs") Long startTs,
        @Bind("endTs") Long endTs,
        @Define("pipelineFqnFilter") String pipelineFqnFilter,
        @Define("mysqlServiceTypeFilter") String mysqlServiceTypeFilter,
        @Define("postgresServiceTypeFilter") String postgresServiceTypeFilter,
        @Define("serviceFilter") String serviceFilter,
        @Define("mysqlStatusFilter") String mysqlStatusFilter,
        @Define("postgresStatusFilter") String postgresStatusFilter,
        @Define("domainFilter") String domainFilter,
        @Define("ownerFilter") String ownerFilter,
        @Define("tierFilter") String tierFilter,
        @Bind("psService") String psService,
        @Bind("psServiceType") String psServiceType,
        @Bind("psStatus") String psStatus,
        @Bind("psTier") String psTier);

    @ConnectionAwareSqlQuery(
        value =
            "WITH runtime_calc AS ( "
                + "  SELECT "
                + "    eets.*, "
                + "    pe.fqnHash, "
                + MYSQL_RUN_RUNTIME
                + "    AS runtime "
                + "  FROM entity_extension_time_series eets "
                + "  INNER JOIN pipeline_entity pe ON eets.entityFQNHash = pe.fqnHash "
                + "  WHERE eets.extension = 'pipeline.pipelineStatus' "
                + "    AND pe.deleted = 0 "
                + "    AND eets.timestamp >= :startTs "
                + "    AND eets.timestamp <= :endTs "
                + "    <pipelineFqnFilter> "
                + "    <mysqlServiceTypeFilter> "
                + "    <serviceFilter> "
                + "    <mysqlStatusFilter> "
                + "    <domainFilter> "
                + "    <ownerFilter> "
                + "    <tierFilter> "
                + ") "
                + "SELECT "
                + "  DATE(FROM_UNIXTIME(timestamp / 1000)) as date_key, "
                + "  MIN(timestamp) as first_timestamp, "
                + "  MAX(runtime) as max_runtime, "
                + "  MIN(runtime) as min_runtime, "
                + "  AVG(runtime) as avg_runtime, "
                + "  COUNT(DISTINCT fqnHash) as total_pipelines "
                + "FROM runtime_calc "
                + "WHERE runtime IS NOT NULL "
                + "GROUP BY date_key "
                + "ORDER BY date_key ASC",
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value =
            "WITH runtime_calc AS ( "
                + "  SELECT "
                + "    eets.timestamp, "
                + "    eets.json, "
                + "    pe.fqnHash, "
                + POSTGRES_RUN_RUNTIME
                + "    AS runtime "
                + "  FROM entity_extension_time_series eets "
                + "  INNER JOIN pipeline_entity pe ON eets.entityFQNHash = pe.fqnHash "
                + "  WHERE eets.extension = 'pipeline.pipelineStatus' "
                + "    AND pe.deleted = false "
                + "    AND eets.timestamp >= :startTs "
                + "    AND eets.timestamp <= :endTs "
                + "    <pipelineFqnFilter> "
                + "    <postgresServiceTypeFilter> "
                + "    <serviceFilter> "
                + "    <postgresStatusFilter> "
                + "    <domainFilter> "
                + "    <ownerFilter> "
                + "    <tierFilter> "
                + ") "
                + "SELECT "
                + "  DATE(TO_TIMESTAMP(timestamp / 1000)) as date_key, "
                + "  MIN(timestamp) as first_timestamp, "
                + "  MAX(runtime) as max_runtime, "
                + "  MIN(runtime) as min_runtime, "
                + "  AVG(runtime) as avg_runtime, "
                + "  COUNT(DISTINCT fqnHash) as total_pipelines "
                + "FROM runtime_calc "
                + "WHERE runtime IS NOT NULL "
                + "GROUP BY date_key "
                + "ORDER BY date_key ASC",
        connectionType = POSTGRES)
    @RegisterRowMapper(SharedRowMappers.RuntimeTrendRowMapper.class)
    List<SharedRowMappers.RuntimeTrendRow> getRuntimeTrendData(
        @Bind("startTs") Long startTs,
        @Bind("endTs") Long endTs,
        @Define("pipelineFqnFilter") String pipelineFqnFilter,
        @Define("mysqlServiceTypeFilter") String mysqlServiceTypeFilter,
        @Define("postgresServiceTypeFilter") String postgresServiceTypeFilter,
        @Define("serviceFilter") String serviceFilter,
        @Define("mysqlStatusFilter") String mysqlStatusFilter,
        @Define("postgresStatusFilter") String postgresStatusFilter,
        @Define("domainFilter") String domainFilter,
        @Define("ownerFilter") String ownerFilter,
        @Define("tierFilter") String tierFilter,
        @Bind("psService") String psService,
        @Bind("psServiceType") String psServiceType,
        @Bind("psStatus") String psStatus,
        @Bind("psTier") String psTier);

    @ConnectionAwareSqlQuery(
        value =
            "SELECT "
                + "  JSON_UNQUOTE(JSON_EXTRACT(pe.json, '$.serviceType')) as service_type, "
                + "  COUNT(*) as pipeline_count "
                + "FROM pipeline_entity pe "
                + "LEFT JOIN entity_extension_time_series eets "
                + "  ON pe.fqnHash = eets.entityFQNHash "
                + "  AND eets.extension = 'pipeline.pipelineStatus' "
                + "WHERE pe.deleted = 0 "
                + "  <mysqlServiceTypeFilter> "
                + "  <serviceFilter> "
                + "  <mysqlStatusFilter> "
                + "  <domainFilter> "
                + "  <ownerFilter> "
                + "  <tierFilter> "
                + "  <startTsFilter> "
                + "  <endTsFilter> "
                + "GROUP BY service_type",
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value =
            "SELECT "
                + "  pe.json->>'serviceType' as service_type, "
                + "  COUNT(*) as pipeline_count "
                + "FROM pipeline_entity pe "
                + "LEFT JOIN entity_extension_time_series eets "
                + "  ON pe.fqnHash = eets.entityFQNHash "
                + "  AND eets.extension = 'pipeline.pipelineStatus' "
                + "WHERE pe.deleted = false "
                + "  <postgresServiceTypeFilter> "
                + "  <serviceFilter> "
                + "  <postgresStatusFilter> "
                + "  <domainFilter> "
                + "  <ownerFilter> "
                + "  <tierFilter> "
                + "  <startTsFilter> "
                + "  <endTsFilter> "
                + "GROUP BY service_type",
        connectionType = POSTGRES)
    @RegisterRowMapper(SharedRowMappers.ServiceBreakdownRowMapper.class)
    List<SharedRowMappers.ServiceBreakdownRow> getServiceBreakdown(
        @Define("mysqlServiceTypeFilter") String mysqlServiceTypeFilter,
        @Define("postgresServiceTypeFilter") String postgresServiceTypeFilter,
        @Define("serviceFilter") String serviceFilter,
        @Define("mysqlStatusFilter") String mysqlStatusFilter,
        @Define("postgresStatusFilter") String postgresStatusFilter,
        @Define("domainFilter") String domainFilter,
        @Define("ownerFilter") String ownerFilter,
        @Define("tierFilter") String tierFilter,
        @Define("startTsFilter") String startTsFilter,
        @Define("endTsFilter") String endTsFilter,
        @Bind("psService") String psService,
        @Bind("psServiceType") String psServiceType,
        @Bind("psStatus") String psStatus,
        @Bind("psTier") String psTier);

    @ConnectionAwareSqlQuery(
        value =
            "SELECT "
                + "  COUNT(DISTINCT pe.fqnHash) as total_pipelines, "
                + "  COUNT(DISTINCT CASE WHEN eets.entityFQNHash IS NOT NULL THEN pe.fqnHash END) as active_pipelines, "
                + "  COUNT(DISTINCT CASE WHEN JSON_UNQUOTE(JSON_EXTRACT(eets.json, '$.executionStatus')) = 'Successful' THEN pe.fqnHash END) as successful_pipelines, "
                + "  COUNT(DISTINCT CASE WHEN JSON_UNQUOTE(JSON_EXTRACT(eets.json, '$.executionStatus')) = 'Failed' THEN pe.fqnHash END) as failed_pipelines "
                + "FROM pipeline_entity pe "
                + "LEFT JOIN entity_extension_time_series eets "
                + "  ON pe.fqnHash = eets.entityFQNHash "
                + "  AND eets.extension = 'pipeline.pipelineStatus' "
                + "WHERE pe.deleted = 0 "
                + "  <mysqlServiceTypeFilter> "
                + "  <serviceFilter> "
                + "  <mysqlStatusFilter> "
                + "  <domainFilter> "
                + "  <ownerFilter> "
                + "  <tierFilter> "
                + "  <startTsFilter> "
                + "  <endTsFilter>",
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value =
            "SELECT "
                + "  COUNT(DISTINCT pe.fqnHash) as total_pipelines, "
                + "  COUNT(DISTINCT CASE WHEN eets.entityFQNHash IS NOT NULL THEN pe.fqnHash END) as active_pipelines, "
                + "  COUNT(DISTINCT CASE WHEN eets.json->>'executionStatus' = 'Successful' THEN pe.fqnHash END) as successful_pipelines, "
                + "  COUNT(DISTINCT CASE WHEN eets.json->>'executionStatus' = 'Failed' THEN pe.fqnHash END) as failed_pipelines "
                + "FROM pipeline_entity pe "
                + "LEFT JOIN entity_extension_time_series eets "
                + "  ON pe.fqnHash = eets.entityFQNHash "
                + "  AND eets.extension = 'pipeline.pipelineStatus' "
                + "WHERE pe.deleted = false "
                + "  <postgresServiceTypeFilter> "
                + "  <serviceFilter> "
                + "  <postgresStatusFilter> "
                + "  <domainFilter> "
                + "  <ownerFilter> "
                + "  <tierFilter> "
                + "  <startTsFilter> "
                + "  <endTsFilter>",
        connectionType = POSTGRES)
    @RegisterRowMapper(SharedRowMappers.PipelineMetricsRowMapper.class)
    SharedRowMappers.PipelineMetricsRow getPipelineMetricsData(
        @Define("mysqlServiceTypeFilter") String mysqlServiceTypeFilter,
        @Define("postgresServiceTypeFilter") String postgresServiceTypeFilter,
        @Define("serviceFilter") String serviceFilter,
        @Define("mysqlStatusFilter") String mysqlStatusFilter,
        @Define("postgresStatusFilter") String postgresStatusFilter,
        @Define("domainFilter") String domainFilter,
        @Define("ownerFilter") String ownerFilter,
        @Define("tierFilter") String tierFilter,
        @Define("startTsFilter") String startTsFilter,
        @Define("endTsFilter") String endTsFilter,
        @Bind("psService") String psService,
        @Bind("psServiceType") String psServiceType,
        @Bind("psStatus") String psStatus,
        @Bind("psTier") String psTier);

    @ConnectionAwareSqlQuery(
        value =
            "SELECT pe.id, pe.json, "
                + "(SELECT eets_inner.json FROM entity_extension_time_series eets_inner "
                + " WHERE eets_inner.entityFQNHash = pe.fqnHash "
                + " AND eets_inner.extension = 'pipeline.pipelineStatus' "
                + " ORDER BY eets_inner.timestamp DESC LIMIT 1) as latest_status "
                + "FROM pipeline_entity pe "
                + "WHERE pe.deleted = 0 "
                + "  <serviceFilter> "
                + "  AND (:serviceType IS NULL OR JSON_UNQUOTE(JSON_EXTRACT(pe.json, '$.serviceType')) = :serviceType) "
                + "  <domainFilter> "
                + "  <ownerFilter> "
                + "  <tierFilter> "
                + "  AND (:search IS NULL OR pe.name LIKE CONCAT('%', :search, '%') OR JSON_UNQUOTE(JSON_EXTRACT(pe.json, '$.fullyQualifiedName')) LIKE CONCAT('%', :search, '%')) "
                + "  <mysqlStatusFilter> "
                + "ORDER BY pe.name "
                + "LIMIT :limit OFFSET :offset",
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value =
            "SELECT pe.id, pe.json, "
                + "(SELECT eets_inner.json FROM entity_extension_time_series eets_inner "
                + " WHERE eets_inner.entityFQNHash = pe.fqnHash "
                + " AND eets_inner.extension = 'pipeline.pipelineStatus' "
                + " ORDER BY eets_inner.timestamp DESC LIMIT 1) as latest_status "
                + "FROM pipeline_entity pe "
                + "WHERE pe.deleted = false "
                + "  <serviceFilter> "
                + "  AND (:serviceType IS NULL OR pe.json->>'serviceType' = :serviceType) "
                + "  <domainFilter> "
                + "  <ownerFilter> "
                + "  <tierFilter> "
                + "  AND (:search IS NULL OR pe.name LIKE '%' || :search || '%' OR pe.json->>'fullyQualifiedName' LIKE '%' || :search || '%') "
                + "  <postgresStatusFilter> "
                + "ORDER BY pe.name "
                + "LIMIT :limit OFFSET :offset",
        connectionType = POSTGRES)
    @RegisterRowMapper(SharedRowMappers.PipelineSummaryRowMapper.class)
    List<SharedRowMappers.PipelineSummaryRow> listPipelineSummariesFiltered(
        @Define("serviceFilter") String serviceFilter,
        @Bind("serviceType") String serviceType,
        @Define("domainFilter") String domainFilter,
        @Define("ownerFilter") String ownerFilter,
        @Define("tierFilter") String tierFilter,
        @Define("mysqlStatusFilter") String mysqlStatusFilter,
        @Define("postgresStatusFilter") String postgresStatusFilter,
        @Bind("search") String search,
        @Bind("limit") int limit,
        @Bind("offset") int offset,
        @Bind("psService") String psService,
        @Bind("psStatus") String psStatus,
        @Bind("psTier") String psTier);

    @ConnectionAwareSqlQuery(
        value =
            "SELECT COUNT(DISTINCT pe.id) "
                + "FROM pipeline_entity pe "
                + "WHERE pe.deleted = 0 "
                + "  <serviceFilter> "
                + "  AND (:serviceType IS NULL OR JSON_UNQUOTE(JSON_EXTRACT(pe.json, '$.serviceType')) = :serviceType) "
                + "  <domainFilter> "
                + "  <ownerFilter> "
                + "  <tierFilter> "
                + "  AND (:search IS NULL OR pe.name LIKE CONCAT('%', :search, '%') OR JSON_UNQUOTE(JSON_EXTRACT(pe.json, '$.fullyQualifiedName')) LIKE CONCAT('%', :search, '%')) "
                + "  <mysqlStatusFilter>",
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value =
            "SELECT COUNT(DISTINCT pe.id) "
                + "FROM pipeline_entity pe "
                + "WHERE pe.deleted = false "
                + "  <serviceFilter> "
                + "  AND (:serviceType IS NULL OR pe.json->>'serviceType' = :serviceType) "
                + "  <domainFilter> "
                + "  <ownerFilter> "
                + "  <tierFilter> "
                + "  AND (:search IS NULL OR pe.name LIKE '%' || :search || '%' OR pe.json->>'fullyQualifiedName' LIKE '%' || :search || '%') "
                + "  <postgresStatusFilter>",
        connectionType = POSTGRES)
    int countPipelineSummariesFiltered(
        @Define("serviceFilter") String serviceFilter,
        @Bind("serviceType") String serviceType,
        @Define("domainFilter") String domainFilter,
        @Define("ownerFilter") String ownerFilter,
        @Define("tierFilter") String tierFilter,
        @Define("mysqlStatusFilter") String mysqlStatusFilter,
        @Define("postgresStatusFilter") String postgresStatusFilter,
        @Bind("search") String search,
        @Bind("psService") String psService,
        @Bind("psStatus") String psStatus,
        @Bind("psTier") String psTier);
  }

  interface AppsDataStore {
    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO apps_data_store(identifier, type, json) VALUES (:identifier, :type, :json) ON DUPLICATE KEY UPDATE json = VALUES(json)",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO apps_data_store(identifier, type, json) VALUES (:identifier, :type, :json :: jsonb) ON CONFLICT (identifier, type) DO UPDATE SET json = EXCLUDED.json",
        connectionType = POSTGRES)
    void insert(
        @Bind("identifier") String identifier,
        @Bind("type") String type,
        @BindJson("json") String json);

    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE apps_data_store set json = :json where identifier = :identifier AND type=:type",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE apps_data_store set json = (:json :: jsonb) where identifier = :identifier AND type=:type",
        connectionType = POSTGRES)
    void update(
        @Bind("identifier") String identifier,
        @Bind("type") String type,
        @BindJson("json") String json);

    @SqlUpdate("DELETE FROM apps_data_store WHERE identifier = :identifier AND type = :type")
    void delete(@Bind("identifier") String identifier, @Bind("type") String type);

    @SqlQuery(
        "SELECT count(*) FROM apps_data_store where identifier = :identifier AND type = :type")
    int listAppDataCount(@Bind("identifier") String identifier, @Bind("type") String type);

    @SqlQuery(
        "SELECT json FROM apps_data_store where identifier in (<identifier>) AND type = :type")
    List<String> listAppsDataWithIds(
        @BindList("identifier") List<String> identifier, @Bind("type") String type);

    @SqlQuery("SELECT json FROM apps_data_store where type = :type")
    List<String> listAppsDataWithType(@Bind("type") String type);

    @SqlQuery("SELECT json FROM apps_data_store where identifier = :identifier AND type = :type")
    String findAppData(@Bind("identifier") String identifier, @Bind("type") String type);
  }

  interface AppExtensionTimeSeries {
    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO apps_extension_time_series(json, extension) VALUES (:json, :extension)",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO apps_extension_time_series(json, extension) VALUES (:json :: jsonb, :extension)",
        connectionType = POSTGRES)
    void insert(@BindJson("json") String json, @Bind("extension") String extension);

    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE apps_extension_time_series SET json = JSON_SET(json, '$.status', 'stopped') where appId=:appId AND JSON_UNQUOTE(JSON_EXTRACT(json, '$.status')) = 'running' AND extension = 'status'",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE apps_extension_time_series SET json = jsonb_set(json, '{status}', '\"stopped\"') WHERE appId = :appId AND json->>'status' = 'running' AND extension = 'status'",
        connectionType = POSTGRES)
    void markStaleEntriesStopped(@Bind("appId") String appId);

    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE apps_extension_time_series SET json = JSON_SET(json, '$.status', 'stopped') WHERE appName=:appName AND JSON_UNQUOTE(JSON_EXTRACT(json, '$.status')) = 'running' AND extension = 'status'",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE apps_extension_time_series SET json = jsonb_set(json, '{status}', '\"stopped\"') WHERE appName = :appName AND json->>'status' = 'running' AND extension = 'status'",
        connectionType = POSTGRES)
    void markStaleEntriesStoppedByName(@Bind("appName") String appName);

    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE apps_extension_time_series SET json = JSON_SET(json, '$.status', 'stopped') WHERE appName=:appName AND JSON_UNQUOTE(JSON_EXTRACT(json, '$.status')) = 'running' AND extension = 'status' AND timestamp < :beforeTimestamp",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE apps_extension_time_series SET json = jsonb_set(json, '{status}', '\"stopped\"') WHERE appName = :appName AND json->>'status' = 'running' AND extension = 'status' AND timestamp < :beforeTimestamp",
        connectionType = POSTGRES)
    void markStaleEntriesStoppedBefore(
        @Bind("appName") String appName, @Bind("beforeTimestamp") long beforeTimestamp);

    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE apps_extension_time_series SET json = JSON_SET(json, '$.status', 'failed') WHERE JSON_UNQUOTE(JSON_EXTRACT(json, '$.status')) = 'running' AND extension = 'status'",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE apps_extension_time_series SET json = jsonb_set(json, '{status}', '\"failed\"') WHERE json->>'status' = 'running' AND extension = 'status'",
        connectionType = POSTGRES)
    void markAllStaleEntriesFailed();

    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE apps_extension_time_series SET json = JSON_SET(json, '$.status', 'failed') WHERE JSON_UNQUOTE(JSON_EXTRACT(json, '$.status')) = 'running' AND extension = 'status' AND appName != :appName",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE apps_extension_time_series SET json = jsonb_set(json, '{status}', '\"failed\"') WHERE json->>'status' = 'running' AND extension = 'status' AND appName != :appName",
        connectionType = POSTGRES)
    void markAllStaleEntriesFailedExcludingApp(@Bind("appName") String appName);

    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE apps_extension_time_series SET json = JSON_SET(json, '$.status', 'failed') WHERE appName=:appName AND JSON_UNQUOTE(JSON_EXTRACT(json, '$.status')) = 'running' AND extension = 'status'",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE apps_extension_time_series SET json = jsonb_set(json, '{status}', '\"failed\"') WHERE appName = :appName AND json->>'status' = 'running' AND extension = 'status'",
        connectionType = POSTGRES)
    void markRunningEntriesFailedByName(@Bind("appName") String appName);

    @ConnectionAwareSqlQuery(
        value =
            "SELECT DISTINCT appName FROM apps_extension_time_series WHERE extension = 'status' AND JSON_UNQUOTE(JSON_EXTRACT(json, '$.status')) = 'running'",
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value =
            "SELECT DISTINCT appName FROM apps_extension_time_series WHERE extension = 'status' AND json->>'status' = 'running'",
        connectionType = POSTGRES)
    List<String> listAppNamesWithRunningStatus();

    /**
     * Ends the named apps' runs that started before {@code startedBefore} and are still running as
     * failed with an end time and the given {@code failure}, so a run whose server stopped says why
     * instead of staying failed without a reason. Runs that started later belong to a server that
     * is up and are left alone. Other failure-context entries are kept; an earlier {@code failure}
     * is replaced whole.
     */
    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE apps_extension_time_series SET json = JSON_SET(json, '$.status', 'failed', '$.endTime', :endTime, '$.failureContext', JSON_SET(IF(JSON_TYPE(JSON_EXTRACT(json, '$.failureContext')) = 'OBJECT', JSON_EXTRACT(json, '$.failureContext'), JSON_OBJECT()), '$.failure', CAST(:failure AS JSON))) WHERE extension = 'status' AND appName IN (<appNames>) AND timestamp < :startedBefore AND JSON_UNQUOTE(JSON_EXTRACT(json, '$.status')) = 'running'",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE apps_extension_time_series SET json = jsonb_set(jsonb_set(jsonb_set(json, '{status}', '\"failed\"'), '{endTime}', to_jsonb(CAST(:endTime AS bigint))), '{failureContext}', jsonb_set(CASE WHEN jsonb_typeof(json->'failureContext') = 'object' THEN json->'failureContext' ELSE '{}'::jsonb END, '{failure}', CAST(:failure AS jsonb))) WHERE extension = 'status' AND appName IN (<appNames>) AND timestamp < :startedBefore AND json->>'status' = 'running'",
        connectionType = POSTGRES)
    int markRunningEntriesInterrupted(
        @BindList("appNames") List<String> appNames,
        @Bind("failure") String failure,
        @Bind("endTime") long endTime,
        @Bind("startedBefore") long startedBefore);

    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE apps_extension_time_series SET json = JSON_SET(json, '$.status', 'running') WHERE appId = :appId AND extension = 'status' AND timestamp = :timestamp",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE apps_extension_time_series SET json = jsonb_set(json, '{status}', '\"running\"') WHERE appId = :appId AND extension = 'status' AND timestamp = :timestamp",
        connectionType = POSTGRES)
    void markEntryRunning(@Bind("appId") String appId, @Bind("timestamp") long timestamp);

    @SqlQuery(
        "SELECT json FROM apps_extension_time_series WHERE appId = :appId AND extension = :extension AND timestamp = :timestamp")
    String getByAppIdAndTimestamp(
        @Bind("appId") String appId,
        @Bind("timestamp") long timestamp,
        @Bind("extension") String extension);

    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE apps_extension_time_series set json = :json where appId=:appId and timestamp=:timestamp and extension=:extension",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE apps_extension_time_series set json = (:json :: jsonb) where appId=:appId and timestamp=:timestamp and extension=:extension",
        connectionType = POSTGRES)
    void update(
        @Bind("appId") String appId,
        @BindJson("json") String json,
        @Bind("timestamp") Long timestamp,
        @Bind("extension") String extension);

    @SqlUpdate(
        "DELETE FROM apps_extension_time_series WHERE appId = :appId AND extension = :extension")
    void delete(@Bind("appId") String appId, @Bind("extension") String extension);

    @SqlUpdate("DELETE FROM apps_extension_time_series WHERE appId = :appId")
    void deleteAllByAppId(@Bind("appId") String appId);

    @SqlQuery(
        "SELECT count(*) FROM apps_extension_time_series where appId = :appId and extension = :extension AND <service_filter>")
    int listAppExtensionCount(
        @Bind("appId") String appId,
        @Bind("extension") String extension,
        @BindJsonContains(value = "service_filter", path = "$.services", property = "id")
            UUID service);

    @SqlQuery(
        "SELECT count(*) FROM apps_extension_time_series where appId = :appId and extension = :extension AND timestamp > :startTime AND <service_filter>")
    int listAppExtensionCountAfterTime(
        @Bind("appId") String appId,
        @Bind("startTime") long startTime,
        @Bind("extension") String extension,
        @BindJsonContains(
                value = "service_filter",
                path = "$.services",
                property = "id",
                ifNull = "TRUE")
            UUID service);

    @SqlQuery(
        "SELECT json FROM apps_extension_time_series where appId = :appId AND extension = :extension AND <service_filter> ORDER BY timestamp DESC LIMIT :limit OFFSET :offset")
    List<String> listAppExtension(
        @Bind("appId") String appId,
        @Bind("limit") int limit,
        @Bind("offset") int offset,
        @Bind("extension") String extension,
        @BindJsonContains(
                value = "service_filter",
                path = "$.services",
                property = "id",
                ifNull = "TRUE")
            UUID service);

    @SqlQuery(
        "SELECT json FROM apps_extension_time_series where appId = :appId AND extension = :extension AND timestamp > :startTime AND <service_filter> ORDER BY timestamp DESC LIMIT :limit OFFSET :offset")
    List<String> listAppExtensionAfterTime(
        @Bind("appId") String appId,
        @Bind("limit") int limit,
        @Bind("offset") int offset,
        @Bind("startTime") long startTime,
        @Bind("extension") String extension,
        @BindJsonContains(
                value = "service_filter",
                path = "$.services",
                property = "id",
                ifNull = "TRUE")
            UUID service);

    // Prepare methods to get extension by name instead of ID
    // For example, for limits we need to fetch by app name to ensure if we reinstall the app,
    // they'll still be taken into account
    @SqlQuery(
        "SELECT count(*) FROM apps_extension_time_series where appName = :appName and extension = :extension")
    int listAppExtensionCountByName(
        @Bind("appName") String appName, @Bind("extension") String extension);

    @SqlQuery(
        "SELECT count(*) FROM apps_extension_time_series where appName = :appName and extension = :extension AND timestamp > :startTime")
    int listAppExtensionCountAfterTimeByName(
        @Bind("appName") String appName,
        @Bind("startTime") long startTime,
        @Bind("extension") String extension);

    @SqlQuery(
        "SELECT json FROM apps_extension_time_series where appName = :appName AND extension = :extension ORDER BY timestamp DESC LIMIT :limit OFFSET :offset")
    List<String> listAppExtensionByName(
        @Bind("appName") String appName,
        @Bind("limit") int limit,
        @Bind("offset") int offset,
        @Bind("extension") String extension);

    @SqlQuery(
        "SELECT json FROM apps_extension_time_series where appName = :appName AND extension = :extension AND timestamp > :startTime ORDER BY timestamp DESC LIMIT :limit OFFSET :offset")
    List<String> listAppExtensionAfterTimeByName(
        @Bind("appName") String appName,
        @Bind("limit") int limit,
        @Bind("offset") int offset,
        @Bind("startTime") long startTime,
        @Bind("extension") String extension);

    @SqlQuery(
        "SELECT json FROM apps_extension_time_series where appName = :appName AND extension = :extension AND timestamp >= :startTime AND timestamp < :endTime ORDER BY timestamp ASC LIMIT :limit OFFSET :offset")
    List<String> listAppExtensionInWindowByName(
        @Bind("appName") String appName,
        @Bind("limit") int limit,
        @Bind("offset") int offset,
        @Bind("startTime") long startTime,
        @Bind("endTime") long endTime,
        @Bind("extension") String extension);

    default List<String> listAppExtensionAfterTime(
        String appId, int limit, int offset, long startTime, String extension) {
      return listAppExtensionAfterTime(appId, limit, offset, startTime, extension, null);
    }

    default int listAppExtensionCountAfterTime(String appName, long startTime, String extension) {
      return listAppExtensionCountAfterTime(appName, startTime, extension, null);
    }

    default List<String> listAppExtension(String appName, int limit, int offset, String extension) {
      return listAppExtension(appName, limit, offset, extension, null);
    }
  }

  interface ReportDataTimeSeriesDAO extends EntityTimeSeriesDAO {
    @Override
    default String getTimeSeriesTableName() {
      return "report_data_time_series";
    }

    // Half-open UTC millis range [startTs, endTs) over the indexed `timestamp` column. The previous
    // Postgres form recomputed DATE(TO_TIMESTAMP(json->>'timestamp'/1000)) per row (non-sargable,
    // full
    // scan); this seeks idx_report_data_ts_keyset on both engines. Callers derive the bounds from
    // the
    // yyyy-MM-dd date in UTC (TimestampUtils), matching how the date string + the ES cleanup are
    // built.
    @SqlUpdate(
        "DELETE FROM report_data_time_series "
            + "WHERE entityFQNHash = :reportDataType AND timestamp >= :startTs AND timestamp < :endTs")
    void deleteReportDataTypeAtDate(
        @BindFQN("reportDataType") String reportDataType,
        @Bind("startTs") long startTs,
        @Bind("endTs") long endTs);

    @SqlUpdate("DELETE FROM report_data_time_series WHERE entityFQNHash = :reportDataType")
    void deletePreviousReportData(@BindFQN("reportDataType") String reportDataType);
  }

  interface ProfilerDataTimeSeriesDAO extends EntityTimeSeriesDAO {
    String TABLE_PROFILE_EXTENSION = "table.tableProfile";
    String SYSTEM_PROFILE_EXTENSION = "table.systemProfile";
    String TABLE_COLUMN_PROFILE_EXTENSION = "table.columnProfile";

    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE <table> set json = :json where entityFQNHash=:entityFQNHash and extension=:extension and timestamp=:timestamp and json ->> '$.profileData.operation' = :operation",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE <table> set json = (:json :: jsonb) where entityFQNHash=:entityFQNHash and extension=:extension and timestamp=:timestamp and json #>>'{profileData,operation}' = :operation",
        connectionType = POSTGRES)
    void updateSystemProfile(
        @Define("table") String table,
        @BindFQN("entityFQNHash") String entityFQNHash,
        @Bind("extension") String extension,
        @BindJson("json") String json,
        @Bind("timestamp") Long timestamp,
        @Bind("operation") String operation);

    default void updateSystemProfile(
        String entityFQNHash, String extension, String json, Long timestamp, String operation) {
      updateSystemProfile(
          getTimeSeriesTableName(), entityFQNHash, extension, json, timestamp, operation);
    }

    // System-profile operation is stored under profileData, and the unique key is built from that
    // same path via the generated operation column, so the lookup must read the identical path.
    @ConnectionAwareSqlQuery(
        value =
            "SELECT json FROM <table> WHERE entityFQNHash = :entityFQNHash AND extension = :extension AND timestamp = :timestamp AND json ->> '$.profileData.operation' = :operation",
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value =
            "SELECT json FROM <table> WHERE entityFQNHash = :entityFQNHash AND extension = :extension AND timestamp = :timestamp AND json #>>'{profileData,operation}' = :operation",
        connectionType = POSTGRES)
    String getSystemProfileAtTimestamp(
        @Define("table") String table,
        @BindFQN("entityFQNHash") String entityFQNHash,
        @Bind("extension") String extension,
        @Bind("timestamp") long timestamp,
        @Bind("operation") String operation);

    default String getSystemProfileAtTimestamp(
        String entityFQNHash, String extension, long timestamp, String operation) {
      return getSystemProfileAtTimestamp(
          getTimeSeriesTableName(), entityFQNHash, extension, timestamp, operation);
    }

    default void storeSystemProfile(
        String fqn,
        String extension,
        String jsonSchema,
        String entityJson,
        Long timestamp,
        String operation,
        boolean update) {
      if (update) {
        updateSystemProfile(fqn, extension, entityJson, timestamp, operation);
      } else {
        insert(fqn, extension, jsonSchema, entityJson);
      }
    }

    @SqlQuery(
        "SELECT json FROM profiler_data_time_series "
            + "WHERE entityFQNHash = :entityFQNHash AND extension = :extension "
            + "AND timestamp <= :endTs ORDER BY timestamp DESC, operation DESC LIMIT :limit OFFSET :offset")
    List<String> listProfileHistory(
        @BindFQN("entityFQNHash") String entityFQN,
        @Bind("extension") String extension,
        @Bind("endTs") long endTs,
        @Bind("limit") int limit,
        @Bind("offset") int offset);

    /**
     * Purges the profiler history left behind by a hard-deleted table, bounded to profiles recorded
     * at or before {@code deletedAt}.
     *
     * <p>profiler_data_time_series is keyed by FQN hash and carries no table id, so a purge running
     * after the FQN has been reused cannot otherwise tell the dead table's rows from its successor's.
     * Everything the successor records happens after the delete, so the watermark makes this purge
     * safe to run at any later point, and idempotent when it runs more than once.
     */
    default int deleteTableProfilerData(String tableFqn, long deletedAt) {
      String table = getTimeSeriesTableName();
      int deleted = deleteByFqnHash(table, tableFqn, TABLE_PROFILE_EXTENSION, deletedAt);
      deleted += deleteByFqnHash(table, tableFqn, SYSTEM_PROFILE_EXTENSION, deletedAt);
      deleted += deleteColumnProfiles(table, tableFqn, deletedAt);
      return deleted;
    }

    @SqlUpdate(
        "DELETE FROM <table> WHERE entityFQNHash = :entityFQNHash AND extension = :extension "
            + "AND timestamp <= :deletedAt")
    int deleteByFqnHash(
        @Define("table") String table,
        @BindFQN("entityFQNHash") String entityFQN,
        @Bind("extension") String extension,
        @Bind("deletedAt") long deletedAt);

    @SqlUpdate(
        "DELETE FROM <table> WHERE entityFQNHash LIKE :hashPrefix AND extension = :extension "
            + "AND timestamp <= :deletedAt")
    int deleteByFqnHashPrefix(
        @Define("table") String table,
        @Bind("hashPrefix") String hashPrefix,
        @Bind("extension") String extension,
        @Bind("deletedAt") long deletedAt);

    /**
     * Column profiles are keyed by the (possibly nested) column FQN, so they sit under the table's
     * hash rather than on it. The prefix is built from MD5 segments, which cannot contain a LIKE
     * wildcard, so it needs no escaping.
     */
    private int deleteColumnProfiles(String table, String tableFqn, long deletedAt) {
      String hashPrefix = FullyQualifiedName.buildHash(tableFqn) + Entity.SEPARATOR + "%";
      return deleteByFqnHashPrefix(table, hashPrefix, TABLE_COLUMN_PROFILE_EXTENSION, deletedAt);
    }

    @Override
    default String getTimeSeriesTableName() {
      return "profiler_data_time_series";
    }

    @SqlQuery(
        "SELECT p.entityFQNHash, p.json "
            + "FROM <table> p "
            + "JOIN ("
            + "  SELECT entityFQNHash, MAX(timestamp) AS latestTs "
            + "  FROM <table> "
            + "  WHERE entityFQNHash IN (<entityFQNHashes>) AND extension = :extension "
            + "  GROUP BY entityFQNHash"
            + ") latest "
            + "ON p.entityFQNHash = latest.entityFQNHash AND p.timestamp = latest.latestTs "
            + "WHERE p.extension = :extension "
            + "AND p.entityFQNHash IN (<entityFQNHashes>)")
    @RegisterRowMapper(LatestExtensionRecordMapper.class)
    List<LatestExtensionRecord> getLatestExtensionsBatch(
        @Define("table") String table,
        @BindListFQN("entityFQNHashes") List<String> entityFQNHashes,
        @Bind("extension") String extension);

    default List<LatestExtensionRecord> getLatestExtensionsBatch(
        List<String> entityFQNHashes, String extension) {
      if (entityFQNHashes == null || entityFQNHashes.isEmpty()) {
        return Collections.emptyList();
      }
      return getLatestExtensionsBatch(getTimeSeriesTableName(), entityFQNHashes, extension);
    }

    @SqlQuery(
        "SELECT json FROM <table> <cond> "
            + "AND timestamp >= :startTs and timestamp <= :endTs ORDER BY timestamp DESC")
    List<String> listEntityProfileAtTimestamp(
        @Define("table") String table,
        @BindMap Map<String, ?> params,
        @Define("cond") String cond,
        @Bind("startTs") Long startTs,
        @Bind("endTs") Long endTs);

    default List<String> listEntityProfileData(ListFilter filter, Long startTs, Long endTs) {
      return listEntityProfileAtTimestamp(
          getTimeSeriesTableName(), filter.getQueryParams(), filter.getCondition(), startTs, endTs);
    }

    @SqlUpdate("DELETE FROM <table> <cond> AND timestamp = :timestamp")
    void deleteEntityProfileData(
        @Define("table") String table,
        @BindMap Map<String, ?> params,
        @Define("cond") String cond,
        @Bind("timestamp") Long timestamp);

    default void deleteEntityProfileData(ListFilter filter, Long timestamp) {
      deleteEntityProfileData(
          getTimeSeriesTableName(), filter.getQueryParams(), filter.getCondition(), timestamp);
    }

    // A table FQN is always service.database.schema.table, so table_entity.fqnHash is always four
    // '.'-joined MD5 segments -- exactly 131 characters. A column profile is keyed by the column
    // FQN, whose hash extends that with at least one more segment (more for nested columns), so
    // truncating to 131 yields its parent table's hash, and is a no-op for table-level rows that
    // are already that length. Comparing the raw hash never matched, which silently purged every
    // column profile of every live table on each run (issue #27041).
    //
    // Resolving the parent from the outer row keeps a single equality, so both planners serve this
    // as a hash anti-join. Correlating the other way (entityFQNHash LIKE te.fqnHash || '.%') builds
    // the pattern from the inner row, leaving no equijoin key, and degrades to a nested loop over
    // table_entity per profiler row: 32s vs 106ms on Postgres 15, 76s vs 247ms on MySQL 8 over 5k
    // tables / 105k rows. 1.9.9/postgres/postDataMigrationSQLScript.sql resolves the same parent
    // for the same reason, noting it is "much faster than LIKE".
    String PARENT_TABLE_HASH = "LEFT(pdts.entityFQNHash, 131)";

    // profiler_data_time_series has no id column (unique key is
    // entityFQNHash + extension + operation + timestamp), so we limit by
    // row count using single-table DELETE+LIMIT on MySQL and ctid IN (...) on Postgres.
    // This bounds the rows deleted per batch, matching the other orphan-cleanup queries.
    @ConnectionAwareSqlUpdate(
        value =
            "DELETE FROM profiler_data_time_series AS pdts "
                + "WHERE NOT EXISTS ("
                + "  SELECT 1 FROM table_entity te WHERE te.fqnHash = "
                + PARENT_TABLE_HASH
                + ") "
                + "LIMIT :limit",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "DELETE FROM profiler_data_time_series "
                + "WHERE ctid IN ("
                + "  SELECT pdts.ctid FROM profiler_data_time_series pdts "
                + "  WHERE NOT EXISTS ("
                + "    SELECT 1 FROM table_entity te WHERE te.fqnHash = "
                + PARENT_TABLE_HASH
                + "  ) "
                + "  LIMIT :limit"
                + ")",
        connectionType = POSTGRES)
    int deleteOrphanedRecords(@Bind("limit") int limit);

    record LatestExtensionRecord(String entityFQNHash, String json) {}

    class LatestExtensionRecordMapper implements RowMapper<LatestExtensionRecord> {
      @Override
      public LatestExtensionRecord map(ResultSet rs, StatementContext ctx) throws SQLException {
        return new LatestExtensionRecord(rs.getString("entityFQNHash"), rs.getString("json"));
      }
    }
  }

  interface DataQualityDataTimeSeriesDAO extends EntityTimeSeriesDAO {
    @Override
    default String getTimeSeriesTableName() {
      return "data_quality_data_time_series";
    }

    @RegisterRowMapper(LatestRecordWithFQNHashMapper.class)
    @SqlQuery(
        "SELECT t1.entityFQNHash, t1.json FROM data_quality_data_time_series t1 "
            + "INNER JOIN (SELECT entityFQNHash, MAX(timestamp) as maxTs "
            + "FROM data_quality_data_time_series WHERE entityFQNHash IN (<entityFQNHashes>) "
            + "GROUP BY entityFQNHash) t2 "
            + "ON t1.entityFQNHash = t2.entityFQNHash AND t1.timestamp = t2.maxTs")
    List<LatestRecordWithFQNHash> getLatestRecordBatchInternal(
        @BindListFQN("entityFQNHashes") List<String> entityFQNs);

    default List<LatestRecordWithFQNHash> getLatestRecordBatch(List<String> entityFQNs) {
      return EntityDAO.queryInChunks(entityFQNs, this::getLatestRecordBatchInternal);
    }

    @SqlUpdate(
        "DELETE FROM data_quality_data_time_series WHERE entityFQNHash = :testCaseFQNHash AND extension = 'testCase.testCaseResult'")
    void deleteAll(@BindFQN("testCaseFQNHash") String entityFQNHash);

    @SqlUpdate(
        "DELETE FROM data_quality_data_time_series WHERE entityFQNHash IN (<testCaseFQNHashes>) AND extension = 'testCase.testCaseResult'")
    void deleteAllBatchInternal(@BindListFQN("testCaseFQNHashes") List<String> entityFQNHashes);

    default void deleteAllBatch(List<String> entityFQNs) {
      EntityDAO.updateInChunks(entityFQNs, this::deleteAllBatchInternal);
    }

    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO data_quality_data_time_series(entityFQNHash, extension, jsonSchema, json, incidentId) "
                + "VALUES (:testCaseFQNHash, :extension, :jsonSchema, :json, :incidentStateId)",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO data_quality_data_time_series(entityFQNHash, extension, jsonSchema, json, incidentId) "
                + "VALUES (:testCaseFQNHash, :extension, :jsonSchema, (:json :: jsonb), :incidentStateId)",
        connectionType = POSTGRES)
    void insert(
        @Define("table") String table,
        @BindFQN("testCaseFQNHash") String testCaseFQNHash,
        @Bind("extension") String extension,
        @Bind("jsonSchema") String jsonSchema,
        @BindJson("json") String json,
        @Bind("incidentStateId") String incidentStateId);

    default void insert(
        String entityFQNHash,
        String extension,
        String jsonSchema,
        String json,
        String incidentStateId) {
      insert(getTimeSeriesTableName(), entityFQNHash, extension, jsonSchema, json, incidentStateId);
    }
  }

  class LatestRecordWithFQNHash {
    private final String entityFQNHash;
    private final String json;

    public LatestRecordWithFQNHash(String entityFQNHash, String json) {
      this.entityFQNHash = entityFQNHash;
      this.json = json;
    }

    public String getEntityFQNHash() {
      return entityFQNHash;
    }

    public String getJson() {
      return json;
    }
  }

  class LatestRecordWithFQNHashMapper implements RowMapper<LatestRecordWithFQNHash> {
    @Override
    public LatestRecordWithFQNHash map(ResultSet r, StatementContext ctx) throws SQLException {
      return new LatestRecordWithFQNHash(r.getString("entityFQNHash"), r.getString("json"));
    }
  }

  interface QueryCostTimeSeriesDAO extends EntityTimeSeriesDAO {
    @Override
    default String getTimeSeriesTableName() {
      return "query_cost_time_series";
    }

    // TODO: Do not change id on override... updating json changed the id as well
    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO <table>(entityFQNHash, jsonSchema, json) "
                + "VALUES (:entityFQNHash, :jsonSchema, :json) ON DUPLICATE KEY UPDATE"
                + "    json = VALUES(json);",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO <table>(entityFQNHash, jsonSchema, json) "
                + "VALUES (:entityFQNHash, :jsonSchema, (:json :: jsonb)) "
                + "ON CONFLICT (entityFQNHash, timestamp) "
                + "DO UPDATE SET "
                + "json = EXCLUDED.json",
        connectionType = POSTGRES)
    void insertWithoutExtension(
        @Define("table") String table,
        @BindFQN("entityFQNHash") String entityFQNHash,
        @Bind("jsonSchema") String jsonSchema,
        @BindJson("json") String json);

    @SqlUpdate("DELETE FROM query_cost_time_series WHERE entityFQNHash = :entityFQNHash ")
    void deleteWithEntityFqnHash(@BindFQN("entityFQNHash") String entityFQNHash);

    @ConnectionAwareSqlUpdate(
        value =
            "DELETE FROM query_cost_time_series "
                + "WHERE id IN ("
                + "  SELECT id FROM ("
                + "    SELECT qcts.id FROM query_cost_time_series qcts "
                + "    LEFT JOIN query_entity qe ON qcts.entityFQNHash = qe.fqnHash "
                + "    WHERE qe.fqnHash IS NULL "
                + "    LIMIT :limit"
                + "  ) sub"
                + ")",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "DELETE FROM query_cost_time_series "
                + "WHERE id IN ("
                + "  SELECT qcts.id FROM query_cost_time_series qcts "
                + "  LEFT JOIN query_entity qe ON qcts.entityFQNHash = qe.fqnHash "
                + "  WHERE qe.fqnHash IS NULL "
                + "  LIMIT :limit"
                + ")",
        connectionType = POSTGRES)
    int deleteOrphanedRecords(@Bind("limit") int limit);
  }

  interface TestCaseResolutionStatusTimeSeriesDAO
      extends EntityTimeSeriesDAO, IncidentOpenIntervalDAO {
    @Override
    default String getTimeSeriesTableName() {
      return "test_case_resolution_status_time_series";
    }

    @SqlQuery(
        value =
            "SELECT json FROM test_case_resolution_status_time_series "
                + "WHERE stateId = :stateId ORDER BY timestamp DESC, id DESC")
    List<String> listTestCaseResolutionStatusesForStateId(@Bind("stateId") String stateId);

    @SqlQuery(
        "SELECT json FROM test_case_resolution_status_time_series "
            + "WHERE stateId = :stateId "
            + "AND (:afterTs IS NULL OR timestamp < :afterTs "
            + "OR (timestamp = :afterTs AND id < :afterId)) "
            + "ORDER BY timestamp DESC, id DESC LIMIT :limit")
    List<String> listTestCaseResolutionStatusesForStateId(
        @Bind("stateId") String stateId,
        @Bind("afterTs") Long afterTs,
        @Bind("afterId") String afterId,
        @Bind("limit") int limit);

    @SqlQuery(
        "SELECT COUNT(*) FROM test_case_resolution_status_time_series WHERE stateId = :stateId")
    int countTestCaseResolutionStatusesForStateId(@Bind("stateId") String stateId);

    @RegisterRowMapper(LatestRecordWithFQNHashMapper.class)
    @SqlQuery(
        "SELECT ranked.entityFQNHash, ranked.json FROM ("
            + "SELECT entityFQNHash, json, ROW_NUMBER() OVER ("
            + "PARTITION BY entityFQNHash ORDER BY timestamp DESC, id DESC) AS rowNumber "
            + "FROM test_case_resolution_status_time_series "
            + "WHERE entityFQNHash IN (<entityFQNHashes>)) ranked "
            + "WHERE ranked.rowNumber = 1")
    List<LatestRecordWithFQNHash> getLatestRecordBatchInternal(
        @BindListFQN("entityFQNHashes") List<String> entityFQNs);

    default List<LatestRecordWithFQNHash> getLatestRecordBatch(List<String> entityFQNs) {
      return EntityDAO.queryInChunks(entityFQNs, this::getLatestRecordBatchInternal);
    }

    @SqlQuery(
        value =
            "SELECT json FROM test_case_resolution_status_time_series "
                + "WHERE entityFQNHash = :entityFQNHash ORDER BY timestamp DESC")
    List<String> listTestCaseResolutionForEntityFQNHash(
        @BindFQN("entityFQNHash") String entityFqnHas);

    @SqlQuery(
        value =
            "SELECT json FROM test_case_resolution_status_time_series "
                + "WHERE assignee = :userFqn ORDER BY timestamp DESC")
    List<String> listTestCaseResolutionForAssignee(@Bind("userFqn") String userFqn);

    @SqlQuery(
        value =
            "SELECT json FROM test_case_resolution_status_time_series "
                + "WHERE stateId = :stateId ORDER BY timestamp ASC LIMIT 1")
    String listFirstTestCaseResolutionStatusesForStateId(@Bind("stateId") String stateId);

    @SqlUpdate(
        "DELETE FROM test_case_resolution_status_time_series WHERE entityFQNHash = :entityFQNHash")
    void deleteRecords(@BindFQN("entityFQNHash") String entityFQNHash);

    @SqlUpdate("DELETE FROM test_case_incident WHERE entityFQNHash = :entityFQNHash")
    void deleteIncidents(@BindFQN("entityFQNHash") String entityFQNHash);

    @Transaction
    default void delete(String entityFQNHash) {
      deleteRecords(entityFQNHash);
      deleteIncidents(entityFQNHash);
    }

    // FQNs can be reused after a test moves. A surviving parent relationship takes precedence.
    String INCIDENT_OWNED_BY_MOVED_TEST =
        """
        SELECT 1 FROM test_case_resolution_status_time_series owned
        INNER JOIN entity_relationship parent ON parent.toId = owned.id
          AND parent.relation = 9 AND parent.fromEntity = 'testCase'
          AND parent.toEntity = 'testCaseResolutionStatus'
        INNER JOIN test_case owner ON owner.id = parent.fromId
        WHERE owned.stateId = candidate.stateId AND owner.fqnHash != candidate.entityFQNHash
        UNION ALL
        SELECT 1 FROM test_case_incident owned
        INNER JOIN entity_relationship parent ON parent.toId = owned.latestRecordId
          AND parent.relation = 9 AND parent.fromEntity = 'testCase'
          AND parent.toEntity = 'testCaseResolutionStatus'
        INNER JOIN test_case owner ON owner.id = parent.fromId
        WHERE owned.stateId = candidate.stateId AND owner.fqnHash != candidate.entityFQNHash
        """;

    @SqlQuery(
        "SELECT id FROM test_case_resolution_status_time_series candidate "
            + "WHERE entityFQNHash IN (<fqns>) AND NOT EXISTS ("
            + INCIDENT_OWNED_BY_MOVED_TEST
            + ")")
    List<UUID> listStatusIdsForTestCases(@BindListFQN("fqns") List<String> fqns);

    @SqlQuery(
        "SELECT stateId FROM test_case_incident candidate "
            + "WHERE entityFQNHash IN (<fqns>) AND NOT EXISTS ("
            + INCIDENT_OWNED_BY_MOVED_TEST
            + ")")
    List<String> listIncidentIdsForTestCases(@BindListFQN("fqns") List<String> fqns);

    @SqlQuery(
        """
        SELECT DISTINCT incident.stateId FROM test_case_incident incident
        INNER JOIN entity_relationship parent ON parent.toId = incident.latestRecordId
          AND parent.relation = 9 AND parent.fromEntity = 'testCase'
          AND parent.toEntity = 'testCaseResolutionStatus'
        WHERE parent.fromId IN (<ids>)
        """)
    List<String> listIncidentIdsForTestCaseIds(@BindList("ids") List<String> ids);

    @SqlQuery(
        "SELECT DISTINCT stateId FROM test_case_resolution_status_time_series WHERE id IN (<ids>) AND stateId IS NOT NULL")
    List<String> listIncidentIdsForStatusRecords(@BindList("ids") List<String> ids);

    @SqlQuery(
        "SELECT id FROM test_case_resolution_status_time_series WHERE stateId IN (<stateIds>)")
    List<UUID> listStatusIdsForIncidents(@BindList("stateIds") List<String> stateIds);

    @SqlUpdate(
        "DELETE FROM test_case_resolution_status_time_series WHERE id IN (<ids>) AND stateId IS NULL")
    void deleteStatusRecordsWithoutIncident(@BindList("ids") List<String> ids);

    @SqlUpdate("DELETE FROM test_case_incident WHERE stateId IN (<stateIds>)")
    void deleteIncidentSummariesByStateIds(@BindList("stateIds") List<String> stateIds);

    @SqlUpdate("DELETE FROM test_case_resolution_status_time_series WHERE stateId IN (<stateIds>)")
    void deleteIncidentHistoryByStateIds(@BindList("stateIds") List<String> stateIds);

    @Transaction
    default void deleteIncidentsByStateIds(List<String> stateIds) {
      deleteIncidentHistoryByStateIds(stateIds);
      deleteIncidentSummariesByStateIds(stateIds);
    }

    @ConnectionAwareSqlUpdate(
        value =
            """
          UPDATE test_case_incident i
          INNER JOIN (
            SELECT id, timestamp, testCaseResolutionStatusType, assignee, json
            FROM test_case_resolution_status_time_series WHERE stateId = :stateId
            ORDER BY timestamp DESC, id DESC LIMIT 1
          ) latest ON TRUE
          SET i.testCaseResolutionStatusType = latest.testCaseResolutionStatusType,
              i.assignee = latest.assignee, i.severity = JSON_UNQUOTE(JSON_EXTRACT(latest.json, '$.severity')),
              i.updatedAt = latest.timestamp, i.latestRecordId = latest.id,
              i.createdAt = (SELECT MIN(timestamp) FROM test_case_resolution_status_time_series WHERE stateId = :stateId)
          WHERE i.stateId = :stateId
          """,
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            """
          UPDATE test_case_incident i
          SET testCaseResolutionStatusType = latest.testCaseResolutionStatusType,
              assignee = latest.assignee, severity = latest.json ->> 'severity',
              updatedAt = latest.timestamp, latestRecordId = latest.id,
              createdAt = (SELECT MIN(timestamp) FROM test_case_resolution_status_time_series WHERE stateId = :stateId)
          FROM (
            SELECT id, timestamp, testCaseResolutionStatusType, assignee, json
            FROM test_case_resolution_status_time_series WHERE stateId = :stateId
            ORDER BY timestamp DESC, id DESC LIMIT 1
          ) latest
          WHERE i.stateId = :stateId
          """,
        connectionType = POSTGRES)
    void refreshIncidentSummary(@Bind("stateId") String stateId);

    @SqlQuery("SELECT stateId FROM test_case_resolution_status_time_series WHERE id = :id")
    String getStateId(@Bind("id") String id);

    @SqlUpdate(
        "DELETE FROM test_case_incident WHERE stateId = :stateId AND NOT EXISTS ("
            + "SELECT 1 FROM test_case_resolution_status_time_series WHERE stateId = :stateId)")
    void deleteIncidentWithoutRecords(@Bind("stateId") String stateId);

    // An incident row summarizes the records of its stateId, so it goes with the last of them.
    @Override
    @Transaction
    default void deleteById(UUID id) {
      String stateId = getStateId(id.toString());
      boolean hasIncident = stateId != null && lockIncident(stateId) != null;
      deleteById(getTimeSeriesTableName(), id.toString());
      if (hasIncident) {
        rebuildOpenIntervals(List.of(stateId));
        refreshIncidentSummary(stateId);
        deleteIncidentWithoutRecords(stateId);
      }
    }

    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO test_case_incident (stateId, entityFQNHash, testCaseResolutionStatusType, "
                + "assignee, severity, createdAt, updatedAt, latestRecordId) "
                + "VALUES (:stateId, :entityFQNHash, :statusType, :assignee, :severity, "
                + ":timestamp, :timestamp, :recordId) "
                + "ON DUPLICATE KEY UPDATE "
                + "testCaseResolutionStatusType = VALUES(testCaseResolutionStatusType), "
                + "assignee = VALUES(assignee), severity = VALUES(severity), "
                + "createdAt = LEAST(createdAt, VALUES(createdAt)), "
                + "updatedAt = VALUES(updatedAt), latestRecordId = VALUES(latestRecordId)",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO test_case_incident (stateId, entityFQNHash, testCaseResolutionStatusType, "
                + "assignee, severity, createdAt, updatedAt, latestRecordId) "
                + "VALUES (:stateId, :entityFQNHash, :statusType, :assignee, :severity, "
                + ":timestamp, :timestamp, :recordId) "
                + "ON CONFLICT (stateId) DO UPDATE SET "
                + "testCaseResolutionStatusType = EXCLUDED.testCaseResolutionStatusType, "
                + "assignee = EXCLUDED.assignee, severity = EXCLUDED.severity, "
                + "createdAt = LEAST(test_case_incident.createdAt, EXCLUDED.createdAt), "
                + "updatedAt = EXCLUDED.updatedAt, latestRecordId = EXCLUDED.latestRecordId",
        connectionType = POSTGRES)
    void upsertIncidentSummary(
        @Bind("stateId") String stateId,
        @BindFQN("entityFQNHash") String entityFQNHash,
        @Bind("statusType") String statusType,
        @Bind("assignee") String assignee,
        @Bind("severity") String severity,
        @Bind("timestamp") long timestamp,
        @Bind("recordId") String recordId);

    @Transaction
    default void upsertIncident(
        String stateId,
        String entityFQNHash,
        String statusType,
        String assignee,
        String severity,
        long timestamp,
        String recordId,
        boolean migrationContext) {
      upsertIncidentSummary(
          stateId, entityFQNHash, statusType, assignee, severity, timestamp, recordId);
      // Forced upgrades replay older task migrations before the interval schema is created.
      // Their history is projected by the later backfill; normal writes must never skip it.
      if (!migrationContext || openIntervalTableExists()) {
        recordOpenInterval(
            stateId,
            timestamp,
            OPEN_STATUSES.contains(TestCaseResolutionStatusTypes.fromValue(statusType)));
      }
    }

    // Keeps the incident row's denormalized severity in step with a severity edited on the
    // record that row points at; an edit on any older record of the chain leaves it alone.
    @SqlUpdate(
        "UPDATE test_case_incident SET severity = :severity "
            + "WHERE stateId = :stateId AND latestRecordId = :recordId")
    void updateIncidentSeverity(
        @Bind("stateId") String stateId,
        @Bind("recordId") String recordId,
        @Bind("severity") String severity);

    @SqlQuery(
        "SELECT json FROM "
            + "(SELECT id, json, testCaseResolutionStatusType, assignee, ROW_NUMBER() OVER(PARTITION BY <partition> ORDER BY timestamp DESC) AS row_num "
            + "FROM <table> <cond> "
            + "AND timestamp BETWEEN :startTs AND :endTs "
            + "ORDER BY timestamp DESC) ranked "
            + "<outerCond> AND ranked.row_num = 1 LIMIT :limit OFFSET :offset")
    List<String> listWithOffset(
        @Define("table") String table,
        @BindMap Map<String, ?> params,
        @Define("cond") String cond,
        @Define("partition") String partition,
        @Bind("limit") int limit,
        @Bind("offset") int offset,
        @Bind("startTs") Long startTs,
        @Bind("endTs") Long endTs,
        @BindMap Map<String, ?> outerParams,
        @Define("outerCond") String outerFilter);

    // The same latest listing without a time range: the base partitioned query cannot rank the
    // incidents' own status fields, and the originEntityFQN predicate reads the
    // testCaseEntityFQN alias the join introduces, so the join travels with every latest shape.
    @SqlQuery(
        "SELECT json FROM "
            + "(SELECT id, json, testCaseResolutionStatusType, assignee, ROW_NUMBER() OVER(PARTITION BY <partition> ORDER BY timestamp DESC) AS row_num "
            + "FROM <table> <cond> "
            + "ORDER BY timestamp DESC) ranked "
            + "<outerCond> AND ranked.row_num = 1 LIMIT :limit OFFSET :offset")
    List<String> listWithOffset(
        @Define("table") String table,
        @BindMap Map<String, ?> params,
        @Define("cond") String cond,
        @Define("partition") String partition,
        @Bind("limit") int limit,
        @Bind("offset") int offset,
        @BindMap Map<String, ?> outerParams,
        @Define("outerCond") String outerFilter);

    @Override
    default List<String> listWithOffset(ListFilter filter, int limit, int offset, boolean latest) {
      if (!latest) {
        return EntityTimeSeriesDAO.super.listWithOffset(filter, limit, offset, false);
      }
      ListFilter outerFilter = latestRecordFilter(filter);
      LATEST_RECORD_PARAMS.forEach(filter::removeQueryParam);
      IncidentCondition shaped = incidentCondition(filter);
      return listWithOffset(
          getTimeSeriesTableName(),
          shaped.params(),
          shaped.condition(),
          getPartitionFieldName(),
          limit,
          offset,
          outerFilter.getQueryParams(),
          outerFilter.getCondition());
    }

    // The latest count without a time range: partition count over the same origin join and
    // outer filter the listing reads, minus the timestamp window.
    @SqlQuery(
        "SELECT count(*) FROM "
            + "(SELECT id, json, testCaseResolutionStatusType, assignee, ROW_NUMBER() OVER(PARTITION BY <partition> ORDER BY timestamp DESC) AS row_num "
            + "FROM <table> <cond>) ranked "
            + "<outerCond> AND ranked.row_num = 1")
    int listCount(
        @Define("table") String table,
        @BindMap Map<String, ?> params,
        @Define("cond") String cond,
        @Define("partition") String partition,
        @BindMap Map<String, ?> outerParams,
        @Define("outerCond") String outerFilter);

    @Override
    default int listCount(ListFilter filter, boolean latest) {
      if (!latest) {
        return EntityTimeSeriesDAO.super.listCount(filter, false);
      }
      // The listing reads the same filter afterwards, so it is copied rather than trimmed.
      ListFilter innerFilter = new ListFilter(filter.getInclude());
      filter.getQueryParams().forEach(innerFilter::addQueryParam);
      LATEST_RECORD_PARAMS.forEach(innerFilter::removeQueryParam);
      ListFilter outerFilter = latestRecordFilter(filter);
      IncidentCondition shaped = incidentCondition(innerFilter);
      return listCount(
          getTimeSeriesTableName(),
          shaped.params(),
          shaped.condition(),
          getPartitionFieldName(),
          outerFilter.getQueryParams(),
          outerFilter.getCondition());
    }

    // The status, the assignee and the severity describe an incident as it stands, so a latest
    // listing applies them to each incident's latest record rather than to the records it is
    // ranked from — or an incident resolved since would still match through an earlier record.
    List<String> LATEST_RECORD_PARAMS =
        List.of("testCaseResolutionStatusType", "incidentAssignee", "incidentListSeverity");

    String TEST_CASE_JOIN =
        "INNER JOIN (SELECT entityFQN AS testCaseEntityFQN,fqnHash AS testCaseHash, deleted"
            + " FROM test_case) tc ON entityFQNHash = testCaseHash ";

    String NON_DELETED_TEST_CASE_EXISTS =
        " AND EXISTS (SELECT 1 FROM test_case tcScope"
            + " WHERE tcScope.fqnHash = entityFQNHash AND tcScope.deleted = FALSE)";

    String DELETED_TEST_CASE_EXISTS =
        " AND EXISTS (SELECT 1 FROM test_case tcScope"
            + " WHERE tcScope.fqnHash = entityFQNHash AND tcScope.deleted = TRUE)";

    static ListFilter latestRecordFilter(ListFilter filter) {
      ListFilter outerFilter = new ListFilter(null);
      LATEST_RECORD_PARAMS.forEach(
          param -> outerFilter.addQueryParam(param, filter.getQueryParam(param)));
      return outerFilter;
    }

    @Override
    default List<String> listWithOffset(
        ListFilter filter, int limit, int offset, Long startTs, Long endTs, boolean latest) {
      if (latest) {
        ListFilter outerFilter = latestRecordFilter(filter);
        LATEST_RECORD_PARAMS.forEach(filter::removeQueryParam);
        IncidentCondition shaped = incidentCondition(filter);

        String outerCondition = outerFilter.getCondition();
        return listWithOffset(
            getTimeSeriesTableName(),
            shaped.params(),
            shaped.condition(),
            getPartitionFieldName(),
            limit,
            offset,
            startTs,
            endTs,
            outerFilter.getQueryParams(),
            outerCondition);
      }
      IncidentCondition shaped = incidentCondition(filter);
      return listWithOffset(
          getTimeSeriesTableName(),
          shaped.params(),
          shaped.condition(),
          limit,
          offset,
          startTs,
          endTs);
    }

    @SqlQuery(
        "SELECT count(*) FROM "
            + "(SELECT id, json, testCaseResolutionStatusType, assignee, ROW_NUMBER() OVER(PARTITION BY <partition> ORDER BY timestamp DESC) AS row_num "
            + "FROM <table> <cond> "
            + "AND timestamp BETWEEN :startTs AND :endTs) ranked "
            + "<outerCond> AND ranked.row_num = 1")
    int listCount(
        @Define("table") String table,
        @BindMap Map<String, ?> params,
        @Define("cond") String cond,
        @Define("partition") String partition,
        @Bind("startTs") Long startTs,
        @Bind("endTs") Long endTs,
        @BindMap Map<String, ?> outerParams,
        @Define("outerCond") String outerFilter);

    @Override
    default int listCount(ListFilter filter, Long startTs, Long endTs, boolean latest) {
      if (!latest) {
        IncidentCondition shaped = incidentCondition(filter);
        return listCount(
            getTimeSeriesTableName(), shaped.params(), shaped.condition(), startTs, endTs);
      }
      // The listing reads the same filter afterwards, so it is copied rather than trimmed.
      ListFilter innerFilter = new ListFilter(filter.getInclude());
      filter.getQueryParams().forEach(innerFilter::addQueryParam);
      LATEST_RECORD_PARAMS.forEach(innerFilter::removeQueryParam);
      ListFilter outerFilter = latestRecordFilter(filter);
      IncidentCondition shaped = incidentCondition(innerFilter);
      return listCount(
          getTimeSeriesTableName(),
          shaped.params(),
          shaped.condition(),
          getPartitionFieldName(),
          startTs,
          endTs,
          outerFilter.getQueryParams(),
          outerFilter.getCondition());
    }

    @Override
    default List<String> listWithOffset(ListFilter filter, int limit, int offset) {
      IncidentCondition shaped = incidentCondition(filter);
      return listWithOffset(
          getTimeSeriesTableName(), shaped.params(), shaped.condition(), limit, offset);
    }

    @Override
    default int listCount(ListFilter filter) {
      IncidentCondition shaped = incidentCondition(filter);
      return listCount(getTimeSeriesTableName(), shaped.params(), shaped.condition());
    }

    // relation = 9 corresponds to Relationship.PARENT_OF (the enum ordinal is stable;
    // see Relationship.java where new values must be appended). The annotation can't
    // reference the enum at compile time, so we inline the ordinal here.
    @ConnectionAwareSqlUpdate(
        value =
            "DELETE FROM test_case_resolution_status_time_series "
                + "WHERE id IN ("
                + "  SELECT id FROM ("
                + "    SELECT ts.id FROM test_case_resolution_status_time_series ts "
                + "    LEFT JOIN entity_relationship er "
                + "      ON er.toId = ts.id AND er.relation = 9 " // 9 = Relationship.PARENT_OF
                + "        AND er.fromEntity = 'testCase' "
                + "        AND er.toEntity = 'testCaseResolutionStatus' "
                + "    WHERE er.toId IS NULL "
                + "    LIMIT :limit"
                + "  ) sub"
                + ")",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "DELETE FROM test_case_resolution_status_time_series "
                + "WHERE id IN ("
                + "  SELECT ts.id FROM test_case_resolution_status_time_series ts "
                + "  LEFT JOIN entity_relationship er "
                + "    ON er.toId = ts.id AND er.relation = 9 " // 9 = Relationship.PARENT_OF
                + "      AND er.fromEntity = 'testCase' "
                + "      AND er.toEntity = 'testCaseResolutionStatus' "
                + "  WHERE er.toId IS NULL "
                + "  LIMIT :limit"
                + ")",
        connectionType = POSTGRES)
    int deleteOrphanedRecords(@Bind("limit") int limit);

    @SqlUpdate(
        "DELETE FROM test_case_incident "
            + "WHERE stateId IN ("
            + "  SELECT stateId FROM ("
            + "    SELECT tci.stateId FROM test_case_incident tci "
            + "    WHERE NOT EXISTS ("
            + "      SELECT 1 FROM test_case_resolution_status_time_series ts "
            + "      WHERE ts.stateId = tci.stateId"
            + "    ) "
            + "    LIMIT :limit"
            + "  ) sub"
            + ")")
    int deleteOrphanedIncidents(@Bind("limit") int limit);

    // Statuses an open incident can currently be in, from the most actionable to the least.
    // Resolved is left out throughout: a resolved incident has left the group, so it neither
    // counts toward the group nor appears in the per-status breakdown of it.
    //
    // This is the one place the triage order is written down: the statusRank expression below,
    // the per-status count columns and the repository's breakdown ordering are all derived from
    // it, so a new status value cannot drift between them.
    List<TestCaseResolutionStatusTypes> OPEN_STATUSES =
        List.of(
            TestCaseResolutionStatusTypes.Assigned,
            TestCaseResolutionStatusTypes.Ack,
            TestCaseResolutionStatusTypes.New);

    // Column a status' incident count is selected under, e.g. statusCountAssigned.
    static String statusCountColumn(TestCaseResolutionStatusTypes status) {
      return "statusCount" + status.value();
    }

    String INCIDENT_GROUPS_FROM =
        """
        FROM test_case_incident i
        INNER JOIN test_case tc ON tc.fqnHash = i.entityFQNHash
        <dimensionJoin>
        <cond> AND i.testCaseResolutionStatusType IN (<openStatuses>) AND tc.deleted = FALSE
        """;

    @SqlQuery(
        "SELECT <groupKey> AS groupKey, <groupType> AS groupType, COUNT(DISTINCT i.stateId) AS incidentCount, "
            + "MIN(i.severity) AS severity, "
            + "<statusRank> AS statusRank, "
            + "<statusCounts>, "
            + "<assigneesExpr> AS assignees, "
            + "COUNT(DISTINCT i.assignee) AS assigneeCount, "
            + "MIN(i.createdAt) AS firstSeen, "
            + "MAX(i.updatedAt) AS lastSeen, "
            + "COUNT(DISTINCT <tableFqn>) AS tableCount, "
            + "COUNT(DISTINCT <testDefinitionId>) AS testDefinitionCount, "
            + "COUNT(*) OVER () AS totalGroups "
            + INCIDENT_GROUPS_FROM
            + "GROUP BY <groupByCols> "
            + "ORDER BY <orderBy>, groupKey "
            + "LIMIT :limit OFFSET :offset")
    @RegisterRowMapper(TestCaseIncidentGroupCountMapper.class)
    List<TestCaseIncidentGroupCount> listIncidentGroups(
        @Define("openStatuses") String openStatuses,
        @Define("statusRank") String statusRank,
        @Define("statusCounts") String statusCounts,
        @Define("assigneesExpr") String assigneesExpr,
        @Define("tableFqn") String tableFqn,
        @Define("testDefinitionId") String testDefinitionId,
        @Define("groupKey") String groupKey,
        @Define("groupType") String groupType,
        @Define("groupByCols") String groupByCols,
        @Define("dimensionJoin") String dimensionJoin,
        @Define("cond") String cond,
        @Define("orderBy") String orderBy,
        @BindMap Map<String, ?> params,
        @Bind("limit") int limit,
        @Bind("offset") int offset);

    // The few related entities each group of a page names inline: those most of its incidents
    // carry, ranked here so the payload is bounded by the page rather than by its incidents.
    @SqlQuery(
        "SELECT groupKey, relatedKey FROM ("
            + "SELECT <groupKey> AS groupKey, <relatedKey> AS relatedKey, "
            + "ROW_NUMBER() OVER (PARTITION BY <groupKey> "
            + "ORDER BY COUNT(DISTINCT i.stateId) DESC, <relatedKey>) AS relatedRank "
            + INCIDENT_GROUPS_FROM
            + "AND <relatedKey> IS NOT NULL AND <groupKey> IN (<groupKeys>) "
            + "GROUP BY <groupByCols>, <relatedKey>) ranked "
            + "WHERE :relatedLimit >= relatedRank "
            + "ORDER BY groupKey, relatedRank")
    @RegisterRowMapper(IncidentGroupRelatedKeyMapper.class)
    List<IncidentGroupRelatedKey> listIncidentGroupRelatedKeys(
        @Define("openStatuses") String openStatuses,
        @Define("groupKey") String groupKey,
        @Define("groupByCols") String groupByCols,
        @Define("dimensionJoin") String dimensionJoin,
        @Define("cond") String cond,
        @Define("relatedKey") String relatedKey,
        @BindList("groupKeys") List<String> groupKeys,
        @BindMap Map<String, ?> params,
        @Bind("relatedLimit") int relatedLimit);

    @SqlQuery(
        """
        WITH scoped_incidents AS (
          SELECT DISTINCT <groupKey> AS groupKey, i.stateId
          FROM test_case_incident i
          INNER JOIN test_case tc ON tc.fqnHash = i.entityFQNHash
          <dimensionJoin>
          <cond> AND tc.deleted = FALSE AND <groupKey> IN (<groupKeys>)
          AND i.createdAt <= :trendEnd
        ), samples AS (<samples>)
        SELECT scoped.groupKey, s.sample, COUNT(*) AS incidentCount
        FROM scoped_incidents scoped
        INNER JOIN test_case_incident_open_interval periods ON periods.stateId = scoped.stateId
        INNER JOIN samples s ON periods.openedAt <= s.sampledAt
          AND (periods.closedAt IS NULL OR periods.closedAt > s.sampledAt)
        WHERE periods.openedAt <= :trendEnd
          AND (periods.closedAt IS NULL OR periods.closedAt > :trendSample0)
        GROUP BY scoped.groupKey, s.sample
        """)
    @RegisterRowMapper(IncidentGroupTrendCountMapper.class)
    List<IncidentGroupTrendCount> listIncidentGroupTrendCounts(
        @Define("groupKey") String groupKey,
        @Define("dimensionJoin") String dimensionJoin,
        @Define("cond") String condition,
        @Define("samples") String samples,
        @BindList("groupKeys") List<String> groupKeys,
        @BindMap Map<String, ?> params);

    default Map<String, List<Integer>> incidentGroupTrends(
        IncidentGroupBy groupBy,
        ListFilter filter,
        List<String> groupKeys,
        IncidentGroupTrend window) {
      if (groupKeys.isEmpty()) {
        return Map.of();
      }
      IncidentGroupDimension dimension = IncidentGroupDimension.from(groupBy);
      ListFilter historyFilter = incidentTrendFilter(filter);
      String condition = historyFilter.getCondition();
      Map<String, Object> params = new HashMap<>(historyFilter.getQueryParams());
      params.putAll(window.bindings());
      List<IncidentGroupTrendCount> rows =
          listIncidentGroupTrendCounts(
              dimension.groupKey(),
              dimension.join(),
              condition,
              IncidentGroupTrend.samplesSql(),
              groupKeys,
              params);
      Map<String, List<IncidentGroupTrendCount>> byGroup =
          rows.stream().collect(Collectors.groupingBy(IncidentGroupTrendCount::groupKey));
      return groupKeys.stream()
          .collect(
              Collectors.toMap(
                  key -> key,
                  key -> IncidentGroupTrend.counts(byGroup.getOrDefault(key, List.of()))));
    }

    // Applying current status or creation-date filters to history would erase resolutions and
    // incidents that were already open at the start of the window. The group key is applied by
    // listIncidentGroups, outside ListFilter, and the trend query receives the page's keys
    // directly.
    Set<String> CURRENT_STATE_FILTER_KEYS =
        Set.of(
            "testCaseResolutionStatusType",
            "incidentDateField",
            "incidentStartTs",
            "incidentEndTs",
            "incidentGroupKey");

    static ListFilter incidentTrendFilter(ListFilter filter) {
      ListFilter history = new ListFilter(null);
      filter.getQueryParams().entrySet().stream()
          .filter(entry -> !CURRENT_STATE_FILTER_KEYS.contains(entry.getKey()))
          .forEach(entry -> history.addQueryParam(entry.getKey(), entry.getValue()));
      return history;
    }

    @SqlQuery("SELECT COUNT(DISTINCT <groupKey>) " + INCIDENT_GROUPS_FROM)
    int countIncidentGroups(
        @Define("openStatuses") String openStatuses,
        @Define("groupKey") String groupKey,
        @Define("dimensionJoin") String dimensionJoin,
        @Define("cond") String cond,
        @BindMap Map<String, ?> params);

    // The incident listings scope deletion on test_case, and the include parameter names that
    // scope (the endpoint's documented default is non-deleted): the time-series table has no
    // deleted column, so getIncludeCondition's unqualified `deleted` clause never rides them.
    // The scope travels qualified instead — with the test_case join when the originEntityFQN
    // predicate needs its testCaseEntityFQN alias (tc.deleted), or an indexed EXISTS when the
    // join is not needed — and the params carry the binds the planted conditions reference
    // (ADR:2026-10-29-incident-listing-test-case-deletion-scoping-is-qualified).
    record IncidentCondition(String condition, Map<String, ?> params) {}

    static IncidentCondition incidentCondition(ListFilter filter) {
      ListFilter conditionSource = new ListFilter(Include.ALL);
      filter.getQueryParams().forEach(conditionSource::addQueryParam);
      boolean joinNeeded = filter.getQueryParam("originEntityFQN") != null;
      String condition = conditionSource.getCondition();
      if (joinNeeded) {
        condition = TEST_CASE_JOIN + condition;
      }
      condition =
          switch (filter.getInclude()) {
            case NON_DELETED -> condition
                + (joinNeeded ? " AND tc.deleted = FALSE" : NON_DELETED_TEST_CASE_EXISTS);
            case DELETED -> condition
                + (joinNeeded ? " AND tc.deleted = TRUE" : DELETED_TEST_CASE_EXISTS);
            case ALL -> condition;
          };
      return new IncidentCondition(condition, conditionSource.getQueryParams());
    }

    default IncidentGroupPage listIncidentGroups(
        IncidentGroupBy groupBy, ListFilter filter, String orderBy, int limit, int offset) {
      IncidentGroupDimension dimension = IncidentGroupDimension.from(groupBy);
      String condition = filter.getCondition();
      // One group on its own, as a link to its drill-down reopens it: matched on the very key
      // it is grouped under, so it counts what it counts in the full listing.
      if (filter.getQueryParam("incidentGroupKey") != null) {
        condition += " AND " + dimension.groupKey() + " = :incidentGroupKey";
      }
      Map<String, Object> params = new HashMap<>(filter.getQueryParams());
      List<String> openStatusBinds = new ArrayList<>();
      List<String> statusCountExprs = new ArrayList<>();
      List<String> statusRankWhens = new ArrayList<>();
      int openStatusIndex = 0;
      for (TestCaseResolutionStatusTypes status : OPEN_STATUSES) {
        String bind = "openStatus" + openStatusIndex++;
        params.put(bind, status.value());
        openStatusBinds.add(":" + bind);
        statusCountExprs.add(
            String.format(
                "COUNT(DISTINCT CASE WHEN i.testCaseResolutionStatusType = :%s THEN i.stateId END) AS %s",
                bind, statusCountColumn(status)));
        // 1-based so the rank reads as a position in OPEN_STATUSES; the repository turns it back
        // into the status at that position. The value is inlined rather than bound: a simple CASE
        // is a rendered expression here, and the strings come from the enum, never from input.
        statusRankWhens.add(String.format("WHEN '%s' THEN %d", status.value(), openStatusIndex));
      }
      String openStatuses = String.join(", ", openStatusBinds);
      // A status outside the open set cannot reach this query — the WHERE clause bars it — but
      // SQL needs an ELSE, and ranking it past the last one keeps MIN() picking a real status.
      String statusRank =
          String.format(
              "MIN(CASE i.testCaseResolutionStatusType %s ELSE %d END)",
              String.join(" ", statusRankWhens), OPEN_STATUSES.size() + 1);
      // A test case has one test definition, so this join does not multiply incident rows; it is
      // what lets a group of any dimension name its definitions.
      boolean definitionGroup = groupBy == IncidentGroupBy.TestDefinition;
      String definitionId = definitionGroup ? dimension.groupKey() : TEST_DEFINITION_ID;
      String joins = dimension.join() + (definitionGroup ? "" : " " + TEST_DEFINITION_JOIN);
      List<TestCaseIncidentGroupCount> counts =
          listIncidentGroups(
              openStatuses,
              statusRank,
              String.join(", ", statusCountExprs),
              assigneesExpr(),
              tableFqnExpr(),
              definitionId,
              dimension.groupKey(),
              dimension.groupType(),
              dimension.groupByCols(),
              joins,
              condition,
              orderBy,
              params,
              limit,
              offset);
      // The page query carries the group total via COUNT(*) OVER (); the standalone count only
      // runs for an empty page past the end of the list, where no row carries the total.
      int total;
      if (!counts.isEmpty()) {
        total = counts.getFirst().totalGroups();
      } else if (offset == 0) {
        total = 0;
      } else {
        total =
            countIncidentGroups(
                openStatuses, dimension.groupKey(), dimension.join(), condition, params);
      }
      IncidentGroupScope scope = new IncidentGroupScope(dimension, openStatuses, condition, params);
      List<String> groupKeys = counts.stream().map(TestCaseIncidentGroupCount::groupKey).toList();
      return new IncidentGroupPage(
          counts,
          total,
          groupBy == IncidentGroupBy.Table
              ? selfRelatedKeys(groupKeys)
              : topRelatedKeys(scope, tableFqnExpr(), dimension.join(), groupKeys),
          definitionGroup
              ? selfRelatedKeys(groupKeys)
              : topRelatedKeys(scope, definitionId, joins, groupKeys));
    }

    private static Map<String, List<String>> selfRelatedKeys(List<String> groupKeys) {
      return groupKeys.stream().collect(Collectors.toMap(key -> key, List::of));
    }

    // Related keys by group key, each group's list ordered from the most incidents down.
    private Map<String, List<String>> topRelatedKeys(
        IncidentGroupScope scope, String relatedKey, String joins, List<String> groupKeys) {
      List<IncidentGroupRelatedKey> rows =
          groupKeys.isEmpty()
              ? List.of()
              : listIncidentGroupRelatedKeys(
                  scope.openStatuses(),
                  scope.dimension().groupKey(),
                  scope.dimension().groupByCols(),
                  joins,
                  scope.condition(),
                  relatedKey,
                  groupKeys,
                  scope.params(),
                  INCIDENT_GROUP_RELATED_LIMIT);
      return rows.stream()
          .collect(
              Collectors.groupingBy(
                  IncidentGroupRelatedKey::groupKey,
                  Collectors.mapping(IncidentGroupRelatedKey::relatedKey, Collectors.toList())));
    }

    // JSON aggregates instead of GROUP_CONCAT/STRING_AGG: the 1024-char group_concat_max_len
    // default would truncate an assignee-dense group mid-name. MySQL's JSON_ARRAYAGG cannot take
    // DISTINCT, so the array may carry nulls and duplicates — the repository dedupes on parse.
    private static String assigneesExpr() {
      return jsonArrayAgg("i.assignee");
    }

    private static String jsonArrayAgg(String expression) {
      return Boolean.TRUE.equals(DatasourceConfig.getInstance().isMySQL())
          ? String.format("JSON_ARRAYAGG(%s)", expression)
          : String.format("JSON_AGG(%s)", expression);
    }

    // This generated key preserves column tests' origin table without parsing JSON on each read.
    private static String tableFqnExpr() {
      return "tc.incidentTableFqn";
    }

    // Outer, so an incident whose test case lost its definition relationship still counts, as it
    // still lists in the flat listing.
    String TEST_DEFINITION_JOIN =
        String.format(
            "LEFT JOIN entity_relationship tdr ON tdr.toId = tc.id AND tdr.relation = %d "
                + "AND tdr.fromEntity = '%s' AND tdr.toEntity = '%s'",
            CONTAINS.ordinal(), Entity.TEST_DEFINITION, Entity.TEST_CASE);

    String TEST_DEFINITION_ID = "tdr.fromId";

    // Related tables and test definitions a group names inline; its counts carry the full number.
    int INCIDENT_GROUP_RELATED_LIMIT = 5;

    /** A page of groups, with the top related table FQNs and test definition ids of each group. */
    record IncidentGroupPage(
        List<TestCaseIncidentGroupCount> counts,
        int total,
        Map<String, List<String>> tables,
        Map<String, List<String>> testDefinitions) {}

    // The FROM and WHERE of a grouping, which the page and its related-entity ranking share.
    record IncidentGroupScope(
        IncidentGroupDimension dimension,
        String openStatuses,
        String condition,
        Map<String, Object> params) {}

    record IncidentGroupDimension(
        String groupKey, String groupType, String groupByCols, String join) {

      static IncidentGroupDimension from(IncidentGroupBy groupBy) {
        return switch (groupBy) {
          case Table -> forTable();
          case TestDefinition -> forTestDefinition();
          case Owner -> forOwner();
        };
      }

      private static IncidentGroupDimension forTable() {
        String tableFqn = tableFqnExpr();
        return new IncidentGroupDimension(
            tableFqn, String.format("'%s'", Entity.TABLE), tableFqn, "");
      }

      private static IncidentGroupDimension forTestDefinition() {
        String definitions = String.format("er.fromEntity = '%s'", Entity.TEST_DEFINITION);
        String join = relationshipJoin("INNER", CONTAINS, definitions);
        return new IncidentGroupDimension(
            "er.fromId", "er.fromEntity", "er.fromId, er.fromEntity", join);
      }

      // A test case always has a test definition, but it need not have an owner — and the
      // incidents of an unowned test case are still incidents. The owner dimension therefore
      // joins outwards and gathers the rows that match no owner under an empty group key, which
      // the repository turns into the "no owner" group. An inner join would drop them from the
      // dimension instead, reading as though those test cases had no incidents at all.
      private static IncidentGroupDimension forOwner() {
        String owners = String.format("er.fromEntity IN ('%s', '%s')", Entity.USER, Entity.TEAM);
        String join = relationshipJoin("LEFT", OWNS, owners);
        String groupByCols = "er.fromId, er.fromEntity";
        return new IncidentGroupDimension(
            "COALESCE(er.fromId, '')", "COALESCE(er.fromEntity, '')", groupByCols, join);
      }

      private static String relationshipJoin(
          String joinType, Relationship relation, String fromEntityCondition) {
        return String.format(
            "%s JOIN entity_relationship er ON er.toId = tc.id AND er.relation = %d "
                + "AND %s AND er.toEntity = '%s'",
            joinType, relation.ordinal(), fromEntityCondition, Entity.TEST_CASE);
      }
    }
  }

  interface TestCaseResultTimeSeriesDAO extends EntityTimeSeriesDAO {
    @Override
    default String getTimeSeriesTableName() {
      return "data_quality_data_time_series";
    }

    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO data_quality_data_time_series(entityFQNHash, extension, jsonSchema, json, incidentId) "
                + "VALUES (:testCaseFQNHash, :extension, :jsonSchema, :json, :incidentStateId)",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO data_quality_data_time_series(entityFQNHash, extension, jsonSchema, json, incidentId) "
                + "VALUES (:testCaseFQNHash, :extension, :jsonSchema, (:json :: jsonb), :incidentStateId)",
        connectionType = POSTGRES)
    void insert(
        @Define("table") String table,
        @BindFQN("testCaseFQNHash") String testCaseFQNHash,
        @Bind("extension") String extension,
        @Bind("jsonSchema") String jsonSchema,
        @BindJson("json") String json,
        @Bind("incidentStateId") String incidentStateId);

    @ConnectionAwareSqlQuery(
        value =
            """
            SELECT dqdts1.json FROM
            data_quality_data_time_series dqdts1
            INNER JOIN (
                SELECT tc.fqnHash
                FROM entity_relationship er
                INNER JOIN test_case tc ON er.toId = tc.id
                WHERE fromEntity = 'testSuite' AND toEntity = 'testCase' AND fromId = :testSuiteId
                AND (tc.deleted = FALSE OR tc.deleted IS NULL)
            ) ts ON dqdts1.entityFQNHash = ts.fqnHash
            LEFT JOIN data_quality_data_time_series dqdts2 FORCE INDEX (idx_entity_timestamp_desc) ON
                (dqdts1.entityFQNHash = dqdts2.entityFQNHash AND dqdts1.timestamp < dqdts2.timestamp)
            WHERE dqdts2.entityFQNHash IS NULL""",
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value =
            """
            SELECT dqdts1.json FROM
            data_quality_data_time_series dqdts1
            INNER JOIN (
                SELECT tc.fqnHash
                FROM entity_relationship er
                INNER JOIN test_case tc ON er.toId = tc.id
                WHERE fromEntity = 'testSuite' AND toEntity = 'testCase' AND fromId = :testSuiteId
                AND (tc.deleted = FALSE OR tc.deleted IS NULL)
            ) ts ON dqdts1.entityFQNHash = ts.fqnHash
            LEFT JOIN data_quality_data_time_series dqdts2 ON
                (dqdts1.entityFQNHash = dqdts2.entityFQNHash AND dqdts1.timestamp < dqdts2.timestamp)
            WHERE dqdts2.entityFQNHash IS NULL""",
        connectionType = POSTGRES)
    List<String> listLastTestCaseResultsForTestSuite(@BindMap Map<String, String> params);

    @SqlQuery(
        """
            SELECT dqdts1.json FROM
            data_quality_data_time_series dqdts1
            LEFT JOIN data_quality_data_time_series dqdts2 ON
                (dqdts1.entityFQNHash = dqdts2.entityFQNHash and dqdts1.timestamp < dqdts2.timestamp)
            WHERE dqdts2.entityFQNHash IS NULL AND dqdts1.entityFQNHash = :testCaseFQN""")
    String listLastTestCaseResult(@BindFQN("testCaseFQN") String testCaseFQN);

    default void insert(
        String testCaseFQN,
        String extension,
        String jsonSchema,
        String json,
        UUID incidentStateId) {

      insert(
          getTimeSeriesTableName(),
          testCaseFQN,
          extension,
          jsonSchema,
          json,
          incidentStateId != null ? incidentStateId.toString() : null);
    }

    default List<String> listLastTestCaseResultsForTestSuite(UUID testSuiteId) {
      return listLastTestCaseResultsForTestSuite(Map.of("testSuiteId", testSuiteId.toString()));
    }

    /** Status of each live test case's latest result at or before {@code asOf}. */
    @ConnectionAwareSqlQuery(
        value =
            """
            WITH suite_test_cases AS (
                SELECT tc.fqnHash
                FROM entity_relationship er
                INNER JOIN test_case tc ON er.toId = tc.id
                WHERE er.fromEntity = 'testSuite' AND er.toEntity = 'testCase'
                AND er.fromId = :testSuiteId AND (tc.deleted = FALSE OR tc.deleted IS NULL)
            ),
            latest_results AS (
                SELECT JSON_UNQUOTE(JSON_EXTRACT(dqdts.json, '$.testCaseStatus')) as testCaseStatus,
                       ROW_NUMBER() OVER (PARTITION BY dqdts.entityFQNHash ORDER BY dqdts.timestamp DESC) as rn
                FROM data_quality_data_time_series dqdts
                WHERE dqdts.entityFQNHash IN (SELECT fqnHash FROM suite_test_cases)
                AND dqdts.timestamp <= :asOf
            )
            SELECT testCaseStatus FROM latest_results WHERE rn = 1
            """,
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value =
            """
            WITH suite_test_cases AS (
                SELECT tc.fqnHash
                FROM entity_relationship er
                INNER JOIN test_case tc ON er.toId = tc.id
                WHERE er.fromEntity = 'testSuite' AND er.toEntity = 'testCase'
                AND er.fromId = :testSuiteId AND (tc.deleted = FALSE OR tc.deleted IS NULL)
            ),
            latest_results AS (
                SELECT dqdts.json->>'testCaseStatus' as testCaseStatus,
                       ROW_NUMBER() OVER (PARTITION BY dqdts.entityFQNHash ORDER BY dqdts.timestamp DESC) as rn
                FROM data_quality_data_time_series dqdts
                WHERE dqdts.entityFQNHash IN (SELECT fqnHash FROM suite_test_cases)
                AND dqdts.timestamp <= :asOf
            )
            SELECT testCaseStatus FROM latest_results WHERE rn = 1
            """,
        connectionType = POSTGRES)
    List<String> listLatestTestCaseStatusesAsOf(
        @Bind("testSuiteId") String testSuiteId, @Bind("asOf") long asOf);

    record ResultSummaryRow(
        String testSuiteId, String testCaseFQN, String testCaseStatus, long timestamp) {}

    class ResultSummaryRowMapper implements RowMapper<ResultSummaryRow> {
      @Override
      public ResultSummaryRow map(ResultSet rs, StatementContext ctx) throws SQLException {
        return new ResultSummaryRow(
            rs.getString("testSuiteId"),
            rs.getString("testCaseFQN"),
            rs.getString("testCaseStatus"),
            rs.getLong("timestamp"));
      }
    }

    @ConnectionAwareSqlQuery(
        value =
            """
            WITH suite_test_cases AS (
                SELECT tc.fqnHash, er.fromId as testSuiteId
                FROM entity_relationship er
                INNER JOIN test_case tc ON er.toId = tc.id
                WHERE er.fromEntity = 'testSuite' AND er.toEntity = 'testCase'
                AND er.fromId IN (<testSuiteIds>) AND (tc.deleted = FALSE OR tc.deleted IS NULL)
            ),
            latest_results AS (
                SELECT dqdts.entityFQNHash,
                       JSON_UNQUOTE(JSON_EXTRACT(dqdts.json, '$.testCaseFQN')) as testCaseFQN,
                       JSON_UNQUOTE(JSON_EXTRACT(dqdts.json, '$.testCaseStatus')) as testCaseStatus,
                       dqdts.timestamp,
                       ROW_NUMBER() OVER (PARTITION BY dqdts.entityFQNHash ORDER BY dqdts.timestamp DESC) as rn
                FROM data_quality_data_time_series dqdts
                WHERE dqdts.entityFQNHash IN (SELECT fqnHash FROM suite_test_cases)
            )
            SELECT stc.testSuiteId, lr.testCaseFQN, lr.testCaseStatus, lr.timestamp
            FROM latest_results lr
            INNER JOIN suite_test_cases stc ON lr.entityFQNHash = stc.fqnHash
            WHERE lr.rn = 1
            """,
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value =
            """
            WITH suite_test_cases AS (
                SELECT tc.fqnHash, er.fromId as testSuiteId
                FROM entity_relationship er
                INNER JOIN test_case tc ON er.toId = tc.id
                WHERE er.fromEntity = 'testSuite' AND er.toEntity = 'testCase'
                AND er.fromId IN (<testSuiteIds>) AND (tc.deleted = FALSE OR tc.deleted IS NULL)
            ),
            latest_results AS (
                SELECT dqdts.entityFQNHash,
                       dqdts.json->>'testCaseFQN' as testCaseFQN,
                       dqdts.json->>'testCaseStatus' as testCaseStatus,
                       dqdts.timestamp,
                       ROW_NUMBER() OVER (PARTITION BY dqdts.entityFQNHash ORDER BY dqdts.timestamp DESC) as rn
                FROM data_quality_data_time_series dqdts
                WHERE dqdts.entityFQNHash IN (SELECT fqnHash FROM suite_test_cases)
            )
            SELECT stc.testSuiteId, lr.testCaseFQN, lr.testCaseStatus, lr.timestamp
            FROM latest_results lr
            INNER JOIN suite_test_cases stc ON lr.entityFQNHash = stc.fqnHash
            WHERE lr.rn = 1
            """,
        connectionType = POSTGRES)
    @UseRowMapper(ResultSummaryRowMapper.class)
    List<ResultSummaryRow> listResultSummariesForTestSuitesInternal(
        @BindList("testSuiteIds") List<String> testSuiteIds);

    default List<ResultSummaryRow> listResultSummariesForTestSuites(List<String> testSuiteIds) {
      return EntityDAO.queryInChunks(testSuiteIds, this::listResultSummariesForTestSuitesInternal);
    }

    record SuiteMaxTimestamp(String testSuiteId, long maxTimestamp) {}

    class SuiteMaxTimestampMapper implements RowMapper<SuiteMaxTimestamp> {
      @Override
      public SuiteMaxTimestamp map(ResultSet rs, StatementContext ctx) throws SQLException {
        return new SuiteMaxTimestamp(rs.getString("testSuiteId"), rs.getLong("maxTimestamp"));
      }
    }

    @SqlQuery(
        """
            SELECT er_sub.fromId as testSuiteId, MAX(dqdts.timestamp) as maxTimestamp
            FROM data_quality_data_time_series dqdts
            INNER JOIN (
                SELECT tc.fqnHash, er.fromId
                FROM entity_relationship er
                INNER JOIN test_case tc ON er.toId = tc.id
                WHERE er.fromEntity = 'testSuite' AND er.toEntity = 'testCase'
                AND er.fromId IN (<testSuiteIds>) AND (tc.deleted = FALSE OR tc.deleted IS NULL)
            ) er_sub ON dqdts.entityFQNHash = er_sub.fqnHash
            GROUP BY er_sub.fromId""")
    @UseRowMapper(SuiteMaxTimestampMapper.class)
    List<SuiteMaxTimestamp> getMaxTimestampForTestSuites(
        @BindList("testSuiteIds") List<String> testSuiteIds);
  }

  interface TestCaseDimensionResultTimeSeriesDAO extends EntityTimeSeriesDAO {
    @Override
    default String getTimeSeriesTableName() {
      return "test_case_dimension_results_time_series";
    }

    @SqlQuery(
        "SELECT json FROM test_case_dimension_results_time_series "
            + "WHERE entityFQNHash = :testCaseFQN AND timestamp >= :startTs AND timestamp <= :endTs "
            + "ORDER BY timestamp DESC")
    List<String> listTestCaseDimensionResults(
        @BindFQN("testCaseFQN") String testCaseFQN,
        @Bind("startTs") Long startTs,
        @Bind("endTs") Long endTs);

    @SqlQuery(
        "SELECT json FROM test_case_dimension_results_time_series "
            + "WHERE entityFQNHash = :testCaseFQN AND dimensionKey = :dimensionKey AND timestamp >= :startTs AND timestamp <= :endTs "
            + "ORDER BY timestamp DESC")
    List<String> listTestCaseDimensionResultsByKey(
        @BindFQN("testCaseFQN") String testCaseFQN,
        @Bind("dimensionKey") String dimensionKey,
        @Bind("startTs") Long startTs,
        @Bind("endTs") Long endTs);

    @SqlQuery(
        "SELECT json FROM test_case_dimension_results_time_series "
            + "WHERE entityFQNHash = :testCaseFQN AND dimensionName = :dimensionName AND timestamp >= :startTs AND timestamp <= :endTs "
            + "ORDER BY timestamp DESC")
    List<String> listTestCaseDimensionResultsByDimensionName(
        @BindFQN("testCaseFQN") String testCaseFQN,
        @Bind("dimensionName") String dimensionName,
        @Bind("startTs") Long startTs,
        @Bind("endTs") Long endTs);

    @SqlQuery(
        "SELECT DISTINCT dimensionKey FROM test_case_dimension_results_time_series "
            + "WHERE entityFQNHash = :testCaseFQN AND timestamp >= :startTs AND timestamp <= :endTs")
    List<String> listAvailableDimensionKeys(
        @BindFQN("testCaseFQN") String testCaseFQN,
        @Bind("startTs") Long startTs,
        @Bind("endTs") Long endTs);

    @SqlUpdate(
        "DELETE FROM test_case_dimension_results_time_series WHERE entityFQNHash = :testCaseFQNHash")
    void deleteAll(@BindFQN("testCaseFQNHash") String testCaseFQN);

    @SqlUpdate(
        "DELETE FROM test_case_dimension_results_time_series WHERE entityFQNHash IN (<testCaseFQNHashes>)")
    void deleteAllBatchInternal(@BindListFQN("testCaseFQNHashes") List<String> testCaseFQNs);

    default void deleteAllBatch(List<String> testCaseFQNs) {
      EntityDAO.updateInChunks(testCaseFQNs, this::deleteAllBatchInternal);
    }
  }

  record TestCaseIncidentGroupCount(
      String groupKey,
      String groupType,
      int incidentCount,
      String severity,
      int statusRank,
      Map<String, Integer> statusCounts,
      String assignees,
      int assigneeCount,
      long firstSeen,
      long lastSeen,
      int tableCount,
      int testDefinitionCount,
      int totalGroups) {}

  record IncidentGroupTrendCount(String groupKey, int sample, int incidentCount) {}

  class IncidentGroupTrendCountMapper implements RowMapper<IncidentGroupTrendCount> {
    @Override
    public IncidentGroupTrendCount map(ResultSet rs, StatementContext ctx) throws SQLException {
      return new IncidentGroupTrendCount(
          rs.getString("groupKey"), rs.getInt("sample"), rs.getInt("incidentCount"));
    }
  }

  record IncidentGroupRelatedKey(String groupKey, String relatedKey) {}

  class IncidentGroupRelatedKeyMapper implements RowMapper<IncidentGroupRelatedKey> {
    @Override
    public IncidentGroupRelatedKey map(ResultSet rs, StatementContext ctx) throws SQLException {
      return new IncidentGroupRelatedKey(rs.getString("groupKey"), rs.getString("relatedKey"));
    }
  }

  class TestCaseIncidentGroupCountMapper implements RowMapper<TestCaseIncidentGroupCount> {
    @Override
    public TestCaseIncidentGroupCount map(ResultSet rs, StatementContext ctx) throws SQLException {
      Map<String, Integer> statusCounts = new LinkedHashMap<>();
      for (TestCaseResolutionStatusTypes status :
          TestCaseResolutionStatusTimeSeriesDAO.OPEN_STATUSES) {
        statusCounts.put(
            status.value(),
            rs.getInt(TestCaseResolutionStatusTimeSeriesDAO.statusCountColumn(status)));
      }
      return new TestCaseIncidentGroupCount(
          rs.getString("groupKey"),
          rs.getString("groupType"),
          rs.getInt("incidentCount"),
          rs.getString("severity"),
          rs.getInt("statusRank"),
          statusCounts,
          rs.getString("assignees"),
          rs.getInt("assigneeCount"),
          rs.getLong("firstSeen"),
          rs.getLong("lastSeen"),
          rs.getInt("tableCount"),
          rs.getInt("testDefinitionCount"),
          rs.getInt("totalGroups"));
    }
  }
}
