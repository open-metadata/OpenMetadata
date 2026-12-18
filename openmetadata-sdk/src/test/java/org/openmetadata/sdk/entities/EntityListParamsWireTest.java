package org.openmetadata.sdk.entities;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.openmetadata.sdk.testing.EmbeddedHttpServer;
import org.openmetadata.sdk.testing.EmbeddedHttpServer.ReceivedRequest;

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
 * isJoinable}).
 */
class EntityListParamsWireTest {

  private static final String EMPTY_LIST = "{\"data\":[],\"paging\":{\"total\":0}}";

  @Test
  void tableListParams_databaseAndDatabaseSchemaAndDomainReachTheWire() throws IOException {
    try (EmbeddedHttpServer server = EmbeddedHttpServer.start("/v1/tables")) {
      server.respond(200, EMPTY_LIST);

      Table.TableListParams params =
          Table.TableListParams.builder()
              .database("dwh.db")
              .databaseSchema("dwh.db.sales")
              .domain("analytics")
              .limit(50)
              .fields("owners")
              .build();

      new Table.TableCollection(
              new org.openmetadata.sdk.services.dataassets.TableService(server.httpClient()),
              params)
          .getData();

      ReceivedRequest req = server.requests().getFirst();
      Map<String, String> q = req.query();
      assertEquals("dwh.db", q.get("database"));
      assertEquals("dwh.db.sales", q.get("databaseSchema"));
      assertEquals("analytics", q.get("domain"));
      assertEquals("50", q.get("limit"));
      assertEquals("owners", q.get("fields"));
      assertEquals("GET", req.method());
    }
  }

  @Test
  void teamListParams_isJoinableAndDomainReachTheWire() throws IOException {
    try (EmbeddedHttpServer server = EmbeddedHttpServer.start("/v1/teams")) {
      server.respond(200, EMPTY_LIST);

      Team.TeamListParams params =
          Team.TeamListParams.builder().isJoinable(true).domain("ops").build();

      new Team.TeamCollection(
              new org.openmetadata.sdk.services.teams.TeamService(server.httpClient()), params)
          .autoPagingIterable()
          .iterator()
          .hasNext();

      ReceivedRequest req = server.requests().getFirst();
      Map<String, String> q = req.query();
      assertEquals("true", q.get("isJoinable"));
      assertEquals("ops", q.get("domain"));
    }
  }

  @Test
  void topicListParams_serviceAndDomainReachTheWire() throws IOException {
    try (EmbeddedHttpServer server = EmbeddedHttpServer.start("/v1/topics")) {
      server.respond(200, EMPTY_LIST);

      Topic.TopicListParams params =
          Topic.TopicListParams.builder().service("kafka-prod").domain("data").build();

      new Topic.TopicCollection(
              new org.openmetadata.sdk.services.dataassets.TopicService(server.httpClient()),
              params)
          .autoPagingIterable()
          .iterator()
          .hasNext();

      ReceivedRequest req = server.requests().getFirst();
      Map<String, String> q = req.query();
      assertEquals("kafka-prod", q.get("service"));
      assertEquals("data", q.get("domain"));
    }
  }

  @Test
  void userListParams_teamAndDomainReachTheWire() throws IOException {
    try (EmbeddedHttpServer server = EmbeddedHttpServer.start("/v1/users")) {
      server.respond(200, EMPTY_LIST);

      User.UserListParams params =
          User.UserListParams.builder().team("platform-team").domain("eng").build();

      new User.UserCollection(
              new org.openmetadata.sdk.services.teams.UserService(server.httpClient()), params)
          .autoPagingIterable()
          .iterator()
          .hasNext();

      ReceivedRequest req = server.requests().getFirst();
      Map<String, String> q = req.query();
      assertEquals("platform-team", q.get("team"));
      assertEquals("eng", q.get("domain"));
    }
  }

  @Test
  void databaseSchemaListParams_databaseAndDomainReachTheWire() throws IOException {
    try (EmbeddedHttpServer server = EmbeddedHttpServer.start("/v1/databaseSchemas")) {
      server.respond(200, EMPTY_LIST);

      DatabaseSchema.DatabaseSchemaListParams params =
          DatabaseSchema.DatabaseSchemaListParams.builder()
              .database("dwh.db")
              .domain("analytics")
              .build();

      new DatabaseSchema.DatabaseSchemaCollection(
              new org.openmetadata.sdk.services.databases.DatabaseSchemaService(
                  server.httpClient()),
              params)
          .autoPagingIterable()
          .iterator()
          .hasNext();

      ReceivedRequest req = server.requests().getFirst();
      Map<String, String> q = req.query();
      assertEquals("dwh.db", q.get("database"));
      assertEquals("analytics", q.get("domain"));
    }
  }

  @Test
  void tableListParams_emptyBuilder_sendsNoFilterQueryParams() throws IOException {
    try (EmbeddedHttpServer server = EmbeddedHttpServer.start("/v1/tables")) {
      server.respond(200, EMPTY_LIST);

      new Table.TableCollection(
              new org.openmetadata.sdk.services.dataassets.TableService(server.httpClient()),
              Table.TableListParams.builder().build())
          .getData();

      ReceivedRequest req = server.requests().getFirst();
      Map<String, String> q = req.query();
      assertTrue(!q.containsKey("database"), "no spurious database filter");
      assertTrue(!q.containsKey("databaseSchema"), "no spurious databaseSchema filter");
      assertTrue(!q.containsKey("domain"), "no spurious domain filter");
      assertTrue(!q.containsKey("service"), "no spurious service filter");
    }
  }
}
