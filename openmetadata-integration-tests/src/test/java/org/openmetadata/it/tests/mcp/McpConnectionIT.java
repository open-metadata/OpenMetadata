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

package org.openmetadata.it.tests.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openmetadata.it.tests.CredentialFixtures;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.mcp.auth.RefreshToken;
import org.openmetadata.mcp.server.auth.repository.OAuthTokenRepository;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.auth.PersonalAccessToken;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.service.Entity;

/**
 * The administrator connections view lists who called MCP and through which client, and its two
 * revokes end exactly the grants they name. ADR:2026-11-12-mcp-registration-policy-and-admin-revocation
 */
class McpConnectionIT extends McpTestBase {
  private static final String OAUTH = "OAuth";
  private static final String UNKNOWN = "Unknown";

  private record Client(String id, String secret, String name) {}

  @BeforeAll
  static void setup() throws Exception {
    initAuth();
  }

  @Test
  void adminSeesWhoIsConnectedAndRevokesOneClientThenTheWholeUser() throws Exception {
    final String suffix = UUID.randomUUID().toString().substring(0, 8);
    final User person = createUser("mcp_conn_" + suffix);
    final User tokenOwner = createUser("mcp_pat_" + suffix);
    final User bystander = createUser("mcp_other_" + suffix);
    final Client first = register("Connections IT first " + suffix);
    final Client second = register("Connections IT second " + suffix);
    try {
      final String onFirst = signIn(first, person.getName());
      final String onSecond = signIn(second, person.getName());
      final String bystanderOnFirst = signIn(first, bystander.getName());
      final PersonalAccessToken pat = CredentialFixtures.createPat(tokenOwner, "mcp-" + suffix);
      callTool(onFirst);
      callTool(pat.getJwtToken());

      final JsonNode listed = listConnections();
      final JsonNode viaFirst = find(listed, person.getName(), OAUTH, first.id()).orElseThrow();
      assertThat(viaFirst.get("clientName").asText()).isEqualTo(first.name());
      assertThat(viaFirst.get("lastRefreshedAt").asLong())
          .isGreaterThanOrEqualTo(viaFirst.get("connectedSince").asLong());
      // Calls do not name their grant yet, so an OAuth row carries none.
      assertThat(viaFirst.has("calls")).isFalse();
      assertThat(find(listed, person.getName(), OAUTH, second.id())).isPresent();
      final JsonNode tokenCalls = find(listed, tokenOwner.getName(), UNKNOWN, null).orElseThrow();
      assertThat(tokenCalls.get("calls").asInt()).isPositive();
      assertThat(tokenCalls.get("hasPersonalAccessTokens").asBoolean()).isTrue();
      assertThat(listed.toString()).doesNotContain(onFirst, pat.getJwtToken());
      final JsonNode secondRow =
          OBJECT_MAPPER.readTree(getResponse("mcp/connections?limit=1&offset=1", authToken).body());
      // Other tests add rows meanwhile, so only the page's shape is stable.
      assertThat(secondRow.get("data")).hasSize(1);
      assertThat(secondRow.at("/paging/offset").asInt()).isEqualTo(1);
      assertThat(secondRow.at("/paging/total").asInt()).isGreaterThanOrEqualTo(3);

      assertThat(revoke(person.getName() + "/clients/" + first.id()).statusCode()).isEqualTo(204);
      assertThat(mcpStatus(onFirst)).isEqualTo(401);
      assertThat(mcpStatus(onSecond)).isEqualTo(200);
      assertThat(mcpStatus(bystanderOnFirst)).isEqualTo(200);
      assertThat(revoke(person.getName() + "/clients/missing-" + suffix).statusCode())
          .isEqualTo(404);

      assertThat(revoke(person.getName()).statusCode()).isEqualTo(204);
      assertThat(mcpStatus(onSecond)).isEqualTo(401);
      assertThat(mcpStatus(bystanderOnFirst)).isEqualTo(200);
      final JsonNode afterRevoke = listConnections();
      assertThat(find(afterRevoke, person.getName(), OAUTH, first.id())).isEmpty();
      assertThat(find(afterRevoke, person.getName(), OAUTH, second.id())).isEmpty();
      assertThat(find(afterRevoke, bystander.getName(), OAUTH, first.id())).isPresent();

      assertThat(
              putResponse(
                      "users/security/token/revoke?removeAll=true&username=" + tokenOwner.getName(),
                      Map.of(),
                      authToken)
                  .statusCode())
          .isEqualTo(200);
      assertThat(
              find(listConnections(), tokenOwner.getName(), UNKNOWN, null)
                  .orElseThrow()
                  .get("hasPersonalAccessTokens")
                  .asBoolean())
          .isFalse();
    } finally {
      Entity.getCollectionDAO().oauthClientDAO().deleteWithGrants(first.id());
      Entity.getCollectionDAO().oauthClientDAO().deleteWithGrants(second.id());
      List.of(person, tokenOwner, bystander)
          .forEach(user -> SdkClients.adminClient().users().delete(user.getId().toString()));
    }
  }

  @Test
  void onlyAnAdminCanSeeOrRevokeConnections() throws Exception {
    final String name = "mcp_conn_reader_" + UUID.randomUUID().toString().substring(0, 8);
    final User reader = createUser(name);
    try {
      final String token = "Bearer " + tokenFor(name);
      assertThat(getResponse("mcp/connections", token).statusCode()).isEqualTo(403);
      assertThat(deleteResponse("mcp/connections/" + name, token).statusCode()).isEqualTo(403);
      assertThat(deleteResponse("mcp/connections/" + name + "/clients/any", token).statusCode())
          .isEqualTo(403);
      assertThat(getResponse("mcp/connections?limit=0", authToken).statusCode()).isEqualTo(400);
      assertThat(getResponse("mcp/connections?startTs=10&endTs=10", authToken).statusCode())
          .isEqualTo(400);
    } finally {
      SdkClients.adminClient().users().delete(reader.getId().toString());
    }
  }

  private static User createUser(final String name) {
    return SdkClients.adminClient()
        .users()
        .create(new CreateUser().withName(name).withEmail(name + "@test.openmetadata.org"));
  }

  private Client register(final String name) throws Exception {
    final Map<String, Object> registration =
        Map.of(
            "client_name", name,
            "redirect_uris", List.of("http://127.0.0.1:9090/callback"),
            "grant_types", List.of("authorization_code", "refresh_token"),
            "response_types", List.of("code"),
            "token_endpoint_auth_method", "client_secret_post");
    final HttpResponse<String> response =
        HTTP_CLIENT.send(
            HttpRequest.newBuilder()
                .uri(URI.create(getMcpUrl("/mcp/register")))
                .header("Content-Type", "application/json")
                .POST(
                    HttpRequest.BodyPublishers.ofString(
                        OBJECT_MAPPER.writeValueAsString(registration)))
                .timeout(Duration.ofSeconds(30))
                .build(),
            HttpResponse.BodyHandlers.ofString());
    assertThat(response.statusCode()).isEqualTo(201);
    final JsonNode client = OBJECT_MAPPER.readTree(response.body());
    return new Client(client.get("client_id").asText(), client.get("client_secret").asText(), name);
  }

  /** A grant as a sign-in stores it, then a refresh for a real access token on that client. */
  private String signIn(final Client client, final String userName) throws Exception {
    final String refreshToken = UUID.randomUUID().toString();
    final long expiresAt = System.currentTimeMillis() + Duration.ofDays(1).toMillis();
    new OAuthTokenRepository()
        .storeRefreshToken(
            new RefreshToken(refreshToken, client.id(), List.of(), expiresAt),
            client.id(),
            userName,
            List.of());
    final String form =
        "grant_type=refresh_token&refresh_token="
            + refreshToken
            + "&client_id="
            + client.id()
            + "&client_secret="
            + client.secret();
    final HttpResponse<String> response =
        HTTP_CLIENT.send(
            HttpRequest.newBuilder()
                .uri(URI.create(getMcpUrl("/mcp/token")))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form))
                .timeout(Duration.ofSeconds(30))
                .build(),
            HttpResponse.BodyHandlers.ofString());
    assertThat(response.statusCode()).isEqualTo(200);
    return OBJECT_MAPPER.readTree(response.body()).get("access_token").asText();
  }

  private void callTool(final String token) throws Exception {
    executeMcpRequest(
        McpTestUtils.createSearchMetadataToolCall("connections", 1, "table"), "Bearer " + token);
  }

  private int mcpStatus(final String token) throws Exception {
    return HTTP_CLIENT
        .send(
            HttpRequest.newBuilder()
                .uri(URI.create(getMcpUrl("/mcp")))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .header("Authorization", "Bearer " + token)
                .POST(
                    HttpRequest.BodyPublishers.ofString(
                        OBJECT_MAPPER.writeValueAsString(McpTestUtils.createInitializeRequest())))
                .timeout(Duration.ofSeconds(30))
                .build(),
            HttpResponse.BodyHandlers.ofString())
        .statusCode();
  }

  private static JsonNode listConnections() throws Exception {
    final HttpResponse<String> response = getResponse("mcp/connections?limit=1000", authToken);
    assertThat(response.statusCode()).isEqualTo(200);
    return OBJECT_MAPPER.readTree(response.body()).get("data");
  }

  private static HttpResponse<String> revoke(final String path) throws Exception {
    return deleteResponse("mcp/connections/" + path, authToken);
  }

  private static Optional<JsonNode> find(
      JsonNode rows, String userName, String kind, String clientId) {
    return StreamSupport.stream(rows.spliterator(), false)
        .filter(row -> userName.equals(row.get("userName").asText()))
        .filter(row -> kind.equals(row.get("kind").asText()))
        .filter(row -> clientId == null || clientId.equals(row.path("clientId").asText(null)))
        .findFirst();
  }
}
