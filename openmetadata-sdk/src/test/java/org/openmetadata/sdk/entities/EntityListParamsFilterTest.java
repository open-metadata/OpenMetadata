package org.openmetadata.sdk.entities;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.openmetadata.sdk.models.ListParams;

/**
 * Regression tests for the SDK entity wrapper {@code *ListParams.toListParams()} conversion.
 *
 * <p>Before the fix, every Stripe-style entity wrapper's {@code toListParams()} copied only {@code
 * limit}/{@code before}/{@code after}/{@code fields} and silently dropped the filter fields the
 * builder accepted ({@code database}, {@code databaseSchema}, {@code service}, {@code team}, {@code
 * isJoinable}, {@code domain}). The filters never reached {@link ListParams#getFilters()} and never
 * became HTTP query parameters, so a filtered listing returned the full unfiltered result set with
 * no error and no warning.
 *
 * <p>These tests pin that, for all nine affected wrappers, the builder-set filters are forwarded to
 * {@link ListParams#getFilters()} and appear in {@link ListParams#toQueryParams()} (the exact {@code
 * Map<String,String>} the HTTP layer serializes onto the wire). The matching end-to-end coverage —
 * that the same filters survive {@code getData()} and auto-paging onto a real HTTP server — lives
 * in {@link EntityListParamsWireTest}.
 */
class EntityListParamsFilterTest {

  private static final String DOMAIN_ANALYTICS = "analytics";
  private static final String DATABASE_DWH_DB = "dwh.db";

  // =========================================================================
  // Table: domain, database, databaseSchema
  // =========================================================================

  @Test
  void tableListParams_forwardsDomainDatabaseAndDatabaseSchemaToFilters() {
    final ListParams listParams =
        Table.TableListParams.builder()
            .domain(DOMAIN_ANALYTICS)
            .database(DATABASE_DWH_DB)
            .databaseSchema("dwh.db.sales")
            .limit(50)
            .fields("owners,tags")
            .after("cursor-after")
            .before("cursor-before")
            .build()
            .toListParams();

    assertFilterOnWire(listParams, "domain", DOMAIN_ANALYTICS);
    assertFilterOnWire(listParams, "database", DATABASE_DWH_DB);
    assertFilterOnWire(listParams, "databaseSchema", "dwh.db.sales");
    assertEquals(50, listParams.getLimit());
    assertEquals("owners,tags", listParams.getFields());
    assertEquals("cursor-after", listParams.getAfter());
    assertEquals("cursor-before", listParams.getBefore());
    assertScalarOnWire(listParams, "limit", "50");
    assertScalarOnWire(listParams, "fields", "owners,tags");
    assertScalarOnWire(listParams, "after", "cursor-after");
    assertScalarOnWire(listParams, "before", "cursor-before");
  }

  // =========================================================================
  // User: domain, team
  // =========================================================================

  @Test
  void userListParams_forwardsDomainAndTeamToFilters() {
    final ListParams listParams =
        User.UserListParams.builder()
            .domain("eng")
            .team("platform-team")
            .limit(25)
            .build()
            .toListParams();

    assertFilterOnWire(listParams, "domain", "eng");
    assertFilterOnWire(listParams, "team", "platform-team");
    assertEquals(25, listParams.getLimit());
    assertScalarOnWire(listParams, "limit", "25");
  }

  // =========================================================================
  // Team: domain, isJoinable (Boolean -> String)
  // =========================================================================

  @Test
  void teamListParams_forwardsDomainAndBooleanIsJoinableToFilters() {
    final ListParams listParams =
        Team.TeamListParams.builder().domain("ops").isJoinable(true).build().toListParams();

    assertFilterOnWire(listParams, "domain", "ops");
    assertFilterOnWire(listParams, "isJoinable", "true");
  }

  @Test
  void teamListParams_forwardsFalseIsJoinable() {
    final ListParams listParams =
        Team.TeamListParams.builder().isJoinable(false).build().toListParams();

    assertFilterOnWire(listParams, "isJoinable", "false");
  }

  // =========================================================================
  // Topic: domain, service
  // =========================================================================

  @Test
  void topicListParams_forwardsDomainAndServiceToFilters() {
    final ListParams listParams =
        Topic.TopicListParams.builder()
            .domain("data")
            .service("kafka-prod")
            .limit(100)
            .build()
            .toListParams();

    assertFilterOnWire(listParams, "domain", "data");
    assertFilterOnWire(listParams, "service", "kafka-prod");
    assertEquals(100, listParams.getLimit());
    assertScalarOnWire(listParams, "limit", "100");
  }

  // =========================================================================
  // Dashboard / Container / Pipeline / Database: domain + service
  // =========================================================================

  @Test
  void dashboardListParams_forwardsDomainAndServiceToFilters() {
    final ListParams listParams =
        Dashboard.DashboardListParams.builder()
            .domain("marketing")
            .service("looker")
            .fields("owners")
            .build()
            .toListParams();

    assertFilterOnWire(listParams, "domain", "marketing");
    assertFilterOnWire(listParams, "service", "looker");
    assertEquals("owners", listParams.getFields());
    assertScalarOnWire(listParams, "fields", "owners");
  }

  @Test
  void containerListParams_forwardsDomainAndServiceToFilters() {
    final ListParams listParams =
        Container.ContainerListParams.builder()
            .domain("storage")
            .service("s3-prod")
            .limit(10)
            .build()
            .toListParams();

    assertFilterOnWire(listParams, "domain", "storage");
    assertFilterOnWire(listParams, "service", "s3-prod");
  }

  @Test
  void pipelineListParams_forwardsDomainAndServiceToFilters() {
    final ListParams listParams =
        Pipeline.PipelineListParams.builder()
            .domain("etl")
            .service("airflow-prod")
            .limit(5)
            .build()
            .toListParams();

    assertFilterOnWire(listParams, "domain", "etl");
    assertFilterOnWire(listParams, "service", "airflow-prod");
  }

  @Test
  void databaseListParams_forwardsDomainAndServiceToFilters() {
    final ListParams listParams =
        Database.DatabaseListParams.builder()
            .domain("finance")
            .service("snowflake")
            .build()
            .toListParams();

    assertFilterOnWire(listParams, "domain", "finance");
    assertFilterOnWire(listParams, "service", "snowflake");
  }

  // =========================================================================
  // DatabaseSchema: domain, database
  // =========================================================================

  @Test
  void databaseSchemaListParams_forwardsDomainAndDatabaseToFilters() {
    final ListParams listParams =
        DatabaseSchema.DatabaseSchemaListParams.builder()
            .domain(DOMAIN_ANALYTICS)
            .database(DATABASE_DWH_DB)
            .build()
            .toListParams();

    assertFilterOnWire(listParams, "domain", DOMAIN_ANALYTICS);
    assertFilterOnWire(listParams, "database", DATABASE_DWH_DB);
  }

  // =========================================================================
  // Empty builders produce no filters (no spurious filters)
  // =========================================================================

  @Test
  void allEmptyBuilders_produceNoFilters() {
    assertEmptyFilters(Table.TableListParams.builder().build().toListParams());
    assertEmptyFilters(User.UserListParams.builder().build().toListParams());
    assertEmptyFilters(Team.TeamListParams.builder().build().toListParams());
    assertEmptyFilters(Topic.TopicListParams.builder().build().toListParams());
    assertEmptyFilters(Dashboard.DashboardListParams.builder().build().toListParams());
    assertEmptyFilters(Container.ContainerListParams.builder().build().toListParams());
    assertEmptyFilters(Pipeline.PipelineListParams.builder().build().toListParams());
    assertEmptyFilters(Database.DatabaseListParams.builder().build().toListParams());
    assertEmptyFilters(DatabaseSchema.DatabaseSchemaListParams.builder().build().toListParams());
  }

  // =========================================================================
  // Helpers
  // =========================================================================

  /** A filter survives both the in-memory {@link ListParams} and the serialized query string. */
  private static void assertFilterOnWire(ListParams listParams, String key, String expected) {
    assertEquals(expected, listParams.getFilters().get(key), key);
    assertEquals(expected, listParams.toQueryParams().get(key), key);
  }

  /** A scalar (limit/fields/after/before) is carried onto the query string as a string. */
  private static void assertScalarOnWire(ListParams listParams, String key, String expected) {
    assertEquals(expected, listParams.toQueryParams().get(key), key);
  }

  private static void assertEmptyFilters(ListParams listParams) {
    assertTrue(listParams.getFilters().isEmpty(), "empty builder must not add spurious filters");
    assertNull(listParams.getLimit());
    assertNull(listParams.getFields());
    assertNull(listParams.getAfter());
    assertNull(listParams.getBefore());
    final Map<String, String> queryParams = listParams.toQueryParams();
    assertFalse(queryParams.containsKey("database"));
    assertFalse(queryParams.containsKey("databaseSchema"));
    assertFalse(queryParams.containsKey("service"));
    assertFalse(queryParams.containsKey("domain"));
    assertFalse(queryParams.containsKey("team"));
    assertFalse(queryParams.containsKey("isJoinable"));
  }
}
