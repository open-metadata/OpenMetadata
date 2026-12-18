package org.openmetadata.sdk.entities;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.openmetadata.sdk.services.dataassets.TableService;
import org.openmetadata.sdk.services.dataassets.TopicService;
import org.openmetadata.sdk.services.databases.DatabaseSchemaService;
import org.openmetadata.sdk.services.teams.TeamService;
import org.openmetadata.sdk.services.teams.UserService;
import org.openmetadata.sdk.testing.EmbeddedHttpServer;
import org.openmetadata.sdk.testing.EmbeddedHttpServer.ReceivedRequest;
import org.openmetadata.sdk.testing.EmbeddedHttpServer.StubResponse;

/**
 * End-to-end wire tests that verify builder-set list filters reach the HTTP query string through a
 * real {@link org.openmetadata.sdk.network.OpenMetadataHttpClient} against an embedded loopback
 * server.
 *
 * <p>Before the fix, the entity wrapper {@code *ListParams.toListParams()} silently dropped every
 * filter field; the resulting HTTP request carried no {@code database}, {@code service}, {@code
 * team}, {@code isJoinable}, or {@code domain} query parameter and the server returned the full
 * unfiltered listing. These tests assert the filters are present on the wire for representative
 * wrappers spanning every filter type ({@code setDatabase}, {@code setDatabaseSchema}, {@code
 * setService}, {@code setDomain}, and the {@code addFilter}-based {@code team} / {@code
 * isJoinable}), including across an auto-paged second request.
 */
class EntityListParamsWireTest {

  private static final String EMPTY_LIST = "{\"data\":[],\"paging\":{\"total\":0}}";

  @Test
  void tableListParams_databaseAndDatabaseSchemaAndDomainReachTheWire() throws IOException {
    try (EmbeddedHttpServer server = EmbeddedHttpServer.start("/v1/tables")) {
      server.respond(200, EMPTY_LIST);

      final Table.TableListParams params =
          Table.TableListParams.builder()
              .database("dwh.db")
              .databaseSchema("dwh.db.sales")
              .domain("analytics")
              .limit(50)
              .fields("owners")
              .build();

      new Table.TableCollection(new TableService(server.httpClient()), params).getData();

      final ReceivedRequest request = server.requests().getFirst();
      final Map<String, String> queryParams = request.query();
      assertEquals("dwh.db", queryParams.get("database"));
      assertEquals("dwh.db.sales", queryParams.get("databaseSchema"));
      assertEquals("analytics", queryParams.get("domain"));
      assertEquals("50", queryParams.get("limit"));
      assertEquals("owners", queryParams.get("fields"));
      assertEquals("GET", request.method());
    }
  }

  @Test
  void teamListParams_isJoinableAndDomainReachTheWire() throws IOException {
    try (EmbeddedHttpServer server = EmbeddedHttpServer.start("/v1/teams")) {
      server.respond(200, EMPTY_LIST);

      final Team.TeamListParams params =
          Team.TeamListParams.builder().isJoinable(true).domain("ops").build();

      new Team.TeamCollection(new TeamService(server.httpClient()), params)
          .autoPagingIterable()
          .iterator()
          .hasNext();

      final ReceivedRequest request = server.requests().getFirst();
      final Map<String, String> queryParams = request.query();
      assertEquals("true", queryParams.get("isJoinable"));
      assertEquals("ops", queryParams.get("domain"));
    }
  }

  @Test
  void topicListParams_serviceAndDomainReachTheWire() throws IOException {
    try (EmbeddedHttpServer server = EmbeddedHttpServer.start("/v1/topics")) {
      server.respond(200, EMPTY_LIST);

      final Topic.TopicListParams params =
          Topic.TopicListParams.builder().service("kafka-prod").domain("data").build();

      new Topic.TopicCollection(new TopicService(server.httpClient()), params)
          .autoPagingIterable()
          .iterator()
          .hasNext();

      final ReceivedRequest request = server.requests().getFirst();
      final Map<String, String> queryParams = request.query();
      assertEquals("kafka-prod", queryParams.get("service"));
      assertEquals("data", queryParams.get("domain"));
    }
  }

  @Test
  void userListParams_teamAndDomainReachTheWire() throws IOException {
    try (EmbeddedHttpServer server = EmbeddedHttpServer.start("/v1/users")) {
      server.respond(200, EMPTY_LIST);

      final User.UserListParams params =
          User.UserListParams.builder().team("platform-team").domain("eng").build();

      new User.UserCollection(new UserService(server.httpClient()), params)
          .autoPagingIterable()
          .iterator()
          .hasNext();

      final ReceivedRequest request = server.requests().getFirst();
      final Map<String, String> queryParams = request.query();
      assertEquals("platform-team", queryParams.get("team"));
      assertEquals("eng", queryParams.get("domain"));
    }
  }

  @Test
  void databaseSchemaListParams_databaseAndDomainReachTheWire() throws IOException {
    try (EmbeddedHttpServer server = EmbeddedHttpServer.start("/v1/databaseSchemas")) {
      server.respond(200, EMPTY_LIST);

      final DatabaseSchema.DatabaseSchemaListParams params =
          DatabaseSchema.DatabaseSchemaListParams.builder()
              .database("dwh.db")
              .domain("analytics")
              .build();

      new DatabaseSchema.DatabaseSchemaCollection(
              new DatabaseSchemaService(server.httpClient()), params)
          .autoPagingIterable()
          .iterator()
          .hasNext();

      final ReceivedRequest request = server.requests().getFirst();
      final Map<String, String> queryParams = request.query();
      assertEquals("dwh.db", queryParams.get("database"));
      assertEquals("analytics", queryParams.get("domain"));
    }
  }

  @Test
  void tableListParams_emptyBuilder_sendsNoFilterQueryParams() throws IOException {
    try (EmbeddedHttpServer server = EmbeddedHttpServer.start("/v1/tables")) {
      server.respond(200, EMPTY_LIST);

      new Table.TableCollection(
              new TableService(server.httpClient()), Table.TableListParams.builder().build())
          .getData();

      final Map<String, String> queryParams = server.requests().getFirst().query();
      assertTrue(!queryParams.containsKey("database"), "no spurious database filter");
      assertTrue(!queryParams.containsKey("databaseSchema"), "no spurious databaseSchema filter");
      assertTrue(!queryParams.containsKey("domain"), "no spurious domain filter");
      assertTrue(!queryParams.containsKey("service"), "no spurious service filter");
    }
  }

  @Test
  void topicListParams_autoPaging_forwardsFiltersAndCursorAcrossBothRequests() throws IOException {
    try (EmbeddedHttpServer server = EmbeddedHttpServer.start("/v1/topics")) {
      respondTwoEmptyPages(server, "server-cursor");

      final Topic.TopicListParams params =
          Topic.TopicListParams.builder().service("kafka-prod").domain("data").limit(10).build();

      new Topic.TopicCollection(new TopicService(server.httpClient()), params)
          .autoPagingIterable()
          .iterator()
          .forEachRemaining(ignored -> {});

      final List<ReceivedRequest> requests = server.requests();
      assertEquals(2, requests.size(), "auto-paging must issue two requests for two pages");
      assertEquals("kafka-prod", requests.get(0).query().get("service"));
      assertEquals("data", requests.get(0).query().get("domain"));
      assertEquals("10", requests.get(0).query().get("limit"));
      assertNull(requests.get(0).query().get("after"));
      assertEquals("kafka-prod", requests.get(1).query().get("service"));
      assertEquals("data", requests.get(1).query().get("domain"));
      assertEquals("server-cursor", requests.get(1).query().get("after"));
    }
  }

  @Test
  void teamListParams_autoPaging_forwardsIsJoinableAcrossBothRequests() throws IOException {
    try (EmbeddedHttpServer server = EmbeddedHttpServer.start("/v1/teams")) {
      respondTwoEmptyPages(server, "cursor-2");

      final Team.TeamListParams params =
          Team.TeamListParams.builder().isJoinable(true).domain("ops").build();

      new Team.TeamCollection(new TeamService(server.httpClient()), params)
          .autoPagingIterable()
          .iterator()
          .forEachRemaining(ignored -> {});

      final List<ReceivedRequest> requests = server.requests();
      assertEquals(2, requests.size(), "auto-paging must issue two requests for two pages");
      assertEquals("true", requests.get(0).query().get("isJoinable"));
      assertEquals("ops", requests.get(0).query().get("domain"));
      assertNull(requests.get(0).query().get("after"));
      assertEquals("true", requests.get(1).query().get("isJoinable"));
      assertEquals("ops", requests.get(1).query().get("domain"));
      assertEquals("cursor-2", requests.get(1).query().get("after"));
    }
  }

  // =========================================================================
  // Helpers
  // =========================================================================

  /**
   * Serves an empty first page that carries {@code firstPageAfter} as the paging cursor, then a
   * terminal empty page with no cursor — so a single auto-paging traversal issues exactly two
   * requests. The request that has no {@code after} query param gets the cursor-bearing page.
   */
  private static void respondTwoEmptyPages(EmbeddedHttpServer server, String firstPageAfter) {
    final String firstPage =
        "{\"data\":[],\"paging\":{\"total\":0,\"after\":\"%s\"}}".formatted(firstPageAfter);
    server.respondWith(
        request ->
            StubResponse.json(200, request.query().get("after") == null ? firstPage : EMPTY_LIST));
  }
}
