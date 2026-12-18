package org.openmetadata.sdk.entities;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockitoAnnotations;
import org.openmetadata.sdk.models.AllModels;
import org.openmetadata.sdk.models.ListParams;
import org.openmetadata.sdk.models.ListResponse;
import org.openmetadata.sdk.services.dataassets.TableService;
import org.openmetadata.sdk.services.dataassets.TopicService;
import org.openmetadata.sdk.services.teams.TeamService;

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
 * Map<String,String>} the HTTP layer serializes onto the wire). Tests cover the direct conversion,
 * the {@code getData()} collection path, and the auto-paging iterator (which historically funnels
 * through the same {@code toListParams()}).
 */
class EntityListParamsFilterTest {

  @BeforeEach
  void setUp() {
    MockitoAnnotations.openMocks(this);
  }

  // =========================================================================
  // Table: domain, database, databaseSchema
  // =========================================================================

  @Test
  void tableListParams_forwardsDomainDatabaseAndDatabaseSchemaToFilters() {
    Table.TableListParams params =
        Table.TableListParams.builder()
            .domain("analytics")
            .database("dwh.db")
            .databaseSchema("dwh.db.sales")
            .limit(50)
            .fields("owners,tags")
            .after("cursor-after")
            .before("cursor-before")
            .build();

    ListParams lp = params.toListParams();

    assertEquals("analytics", lp.getFilters().get("domain"));
    assertEquals("dwh.db", lp.getFilters().get("database"));
    assertEquals("dwh.db.sales", lp.getFilters().get("databaseSchema"));
    assertEquals(50, lp.getLimit());
    assertEquals("owners,tags", lp.getFields());
    assertEquals("cursor-after", lp.getAfter());
    assertEquals("cursor-before", lp.getBefore());

    Map<String, String> qp = lp.toQueryParams();
    assertEquals("analytics", qp.get("domain"));
    assertEquals("dwh.db", qp.get("database"));
    assertEquals("dwh.db.sales", qp.get("databaseSchema"));
    assertEquals("50", qp.get("limit"));
    assertEquals("owners,tags", qp.get("fields"));
    assertEquals("cursor-after", qp.get("after"));
    assertEquals("cursor-before", qp.get("before"));
  }

  // =========================================================================
  // User: domain, team
  // =========================================================================

  @Test
  void userListParams_forwardsDomainAndTeamToFilters() {
    User.UserListParams params =
        User.UserListParams.builder().domain("eng").team("platform-team").limit(25).build();

    ListParams lp = params.toListParams();

    assertEquals("eng", lp.getFilters().get("domain"));
    assertEquals("platform-team", lp.getFilters().get("team"));
    assertEquals(25, lp.getLimit());

    Map<String, String> qp = lp.toQueryParams();
    assertEquals("eng", qp.get("domain"));
    assertEquals("platform-team", qp.get("team"));
    assertEquals("25", qp.get("limit"));
  }

  // =========================================================================
  // Team: domain, isJoinable (Boolean -> String)
  // =========================================================================

  @Test
  void teamListParams_forwardsDomainAndBooleanIsJoinableToFilters() {
    Team.TeamListParams params =
        Team.TeamListParams.builder().domain("ops").isJoinable(true).build();

    ListParams lp = params.toListParams();

    assertEquals("ops", lp.getFilters().get("domain"));
    assertEquals("true", lp.getFilters().get("isJoinable"));

    Map<String, String> qp = lp.toQueryParams();
    assertEquals("ops", qp.get("domain"));
    assertEquals("true", qp.get("isJoinable"));
  }

  @Test
  void teamListParams_forwardsFalseIsJoinable() {
    Team.TeamListParams params = Team.TeamListParams.builder().isJoinable(false).build();

    ListParams lp = params.toListParams();

    assertEquals("false", lp.getFilters().get("isJoinable"));
    assertEquals("false", lp.toQueryParams().get("isJoinable"));
  }

  // =========================================================================
  // Topic: domain, service
  // =========================================================================

  @Test
  void topicListParams_forwardsDomainAndServiceToFilters() {
    Topic.TopicListParams params =
        Topic.TopicListParams.builder().domain("data").service("kafka-prod").limit(100).build();

    ListParams lp = params.toListParams();

    assertEquals("data", lp.getFilters().get("domain"));
    assertEquals("kafka-prod", lp.getFilters().get("service"));
    assertEquals(100, lp.getLimit());

    Map<String, String> qp = lp.toQueryParams();
    assertEquals("data", qp.get("domain"));
    assertEquals("kafka-prod", qp.get("service"));
    assertEquals("100", qp.get("limit"));
  }

  // =========================================================================
  // Dashboard: domain, service
  // =========================================================================

  @Test
  void dashboardListParams_forwardsDomainAndServiceToFilters() {
    Dashboard.DashboardListParams params =
        Dashboard.DashboardListParams.builder()
            .domain("marketing")
            .service("looker")
            .fields("owners")
            .build();

    ListParams lp = params.toListParams();

    assertEquals("marketing", lp.getFilters().get("domain"));
    assertEquals("looker", lp.getFilters().get("service"));
    assertEquals("owners", lp.getFields());

    Map<String, String> qp = lp.toQueryParams();
    assertEquals("marketing", qp.get("domain"));
    assertEquals("looker", qp.get("service"));
    assertEquals("owners", qp.get("fields"));
  }

  // =========================================================================
  // Container: domain, service
  // =========================================================================

  @Test
  void containerListParams_forwardsDomainAndServiceToFilters() {
    Container.ContainerListParams params =
        Container.ContainerListParams.builder()
            .domain("storage")
            .service("s3-prod")
            .limit(10)
            .build();

    ListParams lp = params.toListParams();

    assertEquals("storage", lp.getFilters().get("domain"));
    assertEquals("s3-prod", lp.getFilters().get("service"));

    Map<String, String> qp = lp.toQueryParams();
    assertEquals("storage", qp.get("domain"));
    assertEquals("s3-prod", qp.get("service"));
  }

  // =========================================================================
  // Pipeline: domain, service
  // =========================================================================

  @Test
  void pipelineListParams_forwardsDomainAndServiceToFilters() {
    Pipeline.PipelineListParams params =
        Pipeline.PipelineListParams.builder()
            .domain("etl")
            .service("airflow-prod")
            .limit(5)
            .build();

    ListParams lp = params.toListParams();

    assertEquals("etl", lp.getFilters().get("domain"));
    assertEquals("airflow-prod", lp.getFilters().get("service"));

    Map<String, String> qp = lp.toQueryParams();
    assertEquals("etl", qp.get("domain"));
    assertEquals("airflow-prod", qp.get("service"));
  }

  // =========================================================================
  // Database: domain, service
  // =========================================================================

  @Test
  void databaseListParams_forwardsDomainAndServiceToFilters() {
    Database.DatabaseListParams params =
        Database.DatabaseListParams.builder().domain("finance").service("snowflake").build();

    ListParams lp = params.toListParams();

    assertEquals("finance", lp.getFilters().get("domain"));
    assertEquals("snowflake", lp.getFilters().get("service"));

    Map<String, String> qp = lp.toQueryParams();
    assertEquals("finance", qp.get("domain"));
    assertEquals("snowflake", qp.get("service"));
  }

  // =========================================================================
  // DatabaseSchema: domain, database
  // =========================================================================

  @Test
  void databaseSchemaListParams_forwardsDomainAndDatabaseToFilters() {
    DatabaseSchema.DatabaseSchemaListParams params =
        DatabaseSchema.DatabaseSchemaListParams.builder()
            .domain("analytics")
            .database("dwh.db")
            .build();

    ListParams lp = params.toListParams();

    assertEquals("analytics", lp.getFilters().get("domain"));
    assertEquals("dwh.db", lp.getFilters().get("database"));

    Map<String, String> qp = lp.toQueryParams();
    assertEquals("analytics", qp.get("domain"));
    assertEquals("dwh.db", qp.get("database"));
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

  private static void assertEmptyFilters(ListParams lp) {
    assertTrue(lp.getFilters().isEmpty(), "empty builder must not add spurious filters");
    assertNull(lp.getLimit());
    assertNull(lp.getFields());
    assertNull(lp.getAfter());
    assertNull(lp.getBefore());
    assertFalse(lp.toQueryParams().containsKey("database"));
    assertFalse(lp.toQueryParams().containsKey("databaseSchema"));
    assertFalse(lp.toQueryParams().containsKey("service"));
    assertFalse(lp.toQueryParams().containsKey("domain"));
    assertFalse(lp.toQueryParams().containsKey("team"));
    assertFalse(lp.toQueryParams().containsKey("isJoinable"));
  }

  // =========================================================================
  // Integration: getData() forwards filters to the entity service
  // =========================================================================

  @Test
  void tableCollection_getData_forwardsFiltersToService() {
    TableService tableService = mock(TableService.class);
    Table.TableListParams params =
        Table.TableListParams.builder().database("my_db").databaseSchema("my_schema").build();
    when(tableService.list(any(ListParams.class)))
        .thenReturn(
            new ListResponse<>(
                Arrays.asList(new org.openmetadata.schema.entity.data.Table().withName("t1"))));

    new Table.TableCollection(tableService, params).getData();

    ListParams sent = captureListParams(tableService, 1).get(0);
    assertEquals("my_db", sent.getFilters().get("database"));
    assertEquals("my_schema", sent.getFilters().get("databaseSchema"));
    assertEquals("my_db", sent.toQueryParams().get("database"));
    assertEquals("my_schema", sent.toQueryParams().get("databaseSchema"));
  }

  @Test
  void topicCollection_autoPagingIterable_forwardsFiltersOnEveryPage() {
    TopicService topicService = mock(TopicService.class);
    Topic.TopicListParams params =
        Topic.TopicListParams.builder().service("kafka-prod").limit(10).build();
    when(topicService.list(any(ListParams.class)))
        .thenReturn(
            topicResponse(
                Arrays.asList(new org.openmetadata.schema.entity.data.Topic().withName("t1")),
                "server-cursor"),
            topicResponse(
                Arrays.asList(new org.openmetadata.schema.entity.data.Topic().withName("t2")),
                null));

    java.util.Iterator<org.openmetadata.schema.entity.data.Topic> it =
        new Topic.TopicCollection(topicService, params).autoPagingIterable().iterator();
    int count = 0;
    while (it.hasNext()) {
      it.next();
      count++;
    }
    assertEquals(2, count);

    List<ListParams> sent = captureListParams(topicService, 2);
    // First page: filters + limit forwarded
    assertEquals("kafka-prod", sent.get(0).getFilters().get("service"));
    assertEquals(10, sent.get(0).getLimit());
    assertNull(sent.get(0).getAfter());
    // Second page: filters + limit still forwarded, cursor from server overrides
    assertEquals("kafka-prod", sent.get(1).getFilters().get("service"));
    assertEquals(10, sent.get(1).getLimit());
    assertEquals("server-cursor", sent.get(1).getAfter());
  }

  // =========================================================================
  // Integration: team auto-paging forwards isJoinable on every page
  // =========================================================================

  @Test
  void teamCollection_autoPaging_forwardsIsJoinableOnEveryPage() {
    TeamService teamService = mock(TeamService.class);
    Team.TeamListParams params = Team.TeamListParams.builder().isJoinable(true).build();
    when(teamService.list(any(ListParams.class)))
        .thenReturn(
            teamResponse(
                Arrays.asList(new org.openmetadata.schema.entity.teams.Team().withName("tm1")),
                "cursor-2"),
            teamResponse(
                Arrays.asList(new org.openmetadata.schema.entity.teams.Team().withName("tm2")),
                null));

    java.util.Iterator<org.openmetadata.schema.entity.teams.Team> it =
        new Team.TeamCollection(teamService, params).autoPagingIterable().iterator();
    int count = 0;
    while (it.hasNext()) {
      it.next();
      count++;
    }
    assertEquals(2, count);

    List<ListParams> sent = captureListParams(teamService, 2);
    assertEquals("true", sent.get(0).getFilters().get("isJoinable"));
    assertEquals("true", sent.get(1).getFilters().get("isJoinable"));
  }

  // =========================================================================
  // Helpers
  // =========================================================================

  private static List<ListParams> captureListParams(
      org.openmetadata.sdk.services.EntityServiceBase<?> service, int expectedCalls) {
    ArgumentCaptor<ListParams> captor = ArgumentCaptor.forClass(ListParams.class);
    verify(service, times(expectedCalls)).list(captor.capture());
    return captor.getAllValues();
  }

  private static <T> ListResponse<T> response(List<T> data, String afterCursor) {
    return afterCursor == null
        ? new ListResponse<>(data)
        : new ListResponse<>(data, new AllModels.Paging().withAfter(afterCursor));
  }

  private static ListResponse<org.openmetadata.schema.entity.data.Topic> topicResponse(
      List<org.openmetadata.schema.entity.data.Topic> data, String afterCursor) {
    return response(data, afterCursor);
  }

  private static ListResponse<org.openmetadata.schema.entity.teams.Team> teamResponse(
      List<org.openmetadata.schema.entity.teams.Team> data, String afterCursor) {
    return response(data, afterCursor);
  }
}
