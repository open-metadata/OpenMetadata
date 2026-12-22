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
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openmetadata.it.tests.CredentialFixtures;
import org.openmetadata.it.util.OssTestServer;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.mcp.auth.RefreshToken;
import org.openmetadata.mcp.server.auth.repository.OAuthTokenRepository;
import org.openmetadata.schema.api.CreateBot;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.auth.JWTAuthMechanism;
import org.openmetadata.schema.auth.JWTTokenExpiry;
import org.openmetadata.schema.auth.PersonalAccessToken;
import org.openmetadata.schema.entity.Bot;
import org.openmetadata.schema.entity.teams.AuthenticationMechanism;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.service.Entity;

/**
 * The administrator connections view lists who called MCP and through which client, and its two
 * revokes end exactly the grants they name. ADR:2026-11-12-mcp-registration-policy-and-admin-revocation
 */
class McpConnectionIT extends McpTestBase {
  private static final String OAUTH = "OAuth";
  private static final String PERSONAL_ACCESS_TOKEN = "PersonalAccessToken";
  private static final String BOT = "Bot";
  private static final String FORWARDED_FOR = "X-Forwarded-For";
  private static final String IMPERSONATE_USER = "X-Impersonate-User";
  private static final AtomicInteger FORWARDED_ADDRESSES = new AtomicInteger();

  private record Client(String id, String secret, String name) {}

  @BeforeAll
  static void setup() throws Exception {
    assumeFalse(
        OssTestServer.isExternalMode(),
        "Seeds and removes OAuth grants in the embedded server's database");
    initAuth();
  }

  @Test
  void listsSignInsPerClientAndTokenCallsWithoutTokens() throws Exception {
    withFixture(
        fixture -> {
          final String onFirst = signIn(fixture.first(), fixture.person().getName());
          signIn(fixture.second(), fixture.person().getName());
          final PersonalAccessToken pat = callWithPersonalAccessToken(fixture);
          callTool(onFirst);
          final JsonNode listed = listConnections();
          assertSignInRow(listed, fixture);
          assertThat(find(listed, fixture.person().getName(), OAUTH, fixture.second().id()))
              .isPresent();
          assertTokenCallRow(listed, fixture.tokenOwner(), true);
          assertThat(listed.toString()).doesNotContain(onFirst, pat.getJwtToken());
        });
  }

  @Test
  void pagesConnectionsByOffset() throws Exception {
    withFixture(
        fixture -> {
          signIn(fixture.first(), fixture.person().getName());
          signIn(fixture.second(), fixture.person().getName());
          signIn(fixture.first(), fixture.bystander().getName());
          final JsonNode secondRow =
              OBJECT_MAPPER.readTree(
                  getResponse("mcp/connections?limit=1&offset=1", authToken).body());
          // Other tests add rows meanwhile, so only the page's shape is stable.
          assertThat(secondRow.get("data")).hasSize(1);
          assertThat(secondRow.at("/paging/offset").asInt()).isEqualTo(1);
          assertThat(secondRow.at("/paging/total").asInt()).isGreaterThanOrEqualTo(3);
        });
  }

  @Test
  void revokingOneClientEndsOnlyThatSignIn() throws Exception {
    withFixture(
        fixture -> {
          final String person = fixture.person().getName();
          final String onFirst = signIn(fixture.first(), person);
          final String onSecond = signIn(fixture.second(), person);
          final String bystanderOnFirst = signIn(fixture.first(), fixture.bystander().getName());
          callTool(onFirst);
          assertThat(revoke(person + "/clients/" + fixture.first().id()).statusCode())
              .isEqualTo(204);
          assertThat(mcpStatus(onFirst)).isEqualTo(401);
          assertThat(mcpStatus(onSecond)).isEqualTo(200);
          assertThat(mcpStatus(bystanderOnFirst)).isEqualTo(200);
          // The ended sign-in keeps its call, with no refresh left to revoke.
          final JsonNode ended =
              find(listConnections(), person, OAUTH, fixture.first().id()).orElseThrow();
          assertThat(ended.get("calls").asInt()).isEqualTo(1);
          assertThat(ended.has("lastRefreshedAt")).isFalse();
          assertThat(ended.get("clientName").asText()).isEqualTo(fixture.first().name());
          assertThat(revoke(person + "/clients/missing-" + fixture.suffix()).statusCode())
              .isEqualTo(404);
        });
  }

  @Test
  void revokingTheUserEndsEverySignInOfThatUserOnly() throws Exception {
    withFixture(
        fixture -> {
          final String person = fixture.person().getName();
          final String onFirst = signIn(fixture.first(), person);
          final String onSecond = signIn(fixture.second(), person);
          final String bystanderOnFirst = signIn(fixture.first(), fixture.bystander().getName());
          assertThat(revoke(person).statusCode()).isEqualTo(204);
          assertThat(List.of(mcpStatus(onFirst), mcpStatus(onSecond))).containsOnly(401);
          assertThat(mcpStatus(bystanderOnFirst)).isEqualTo(200);
          assertOnlyTheBystanderIsSignedIn(listConnections(), fixture);
        });
  }

  @Test
  void listsAGrantThatOnlyALiveAccessTokenStillConnects() throws Exception {
    withFixture(
        fixture -> {
          final String person = fixture.person().getName();
          final String clientId = fixture.first().id();
          final long now = System.currentTimeMillis();
          // A refresh just before the grant ended: the refresh token expired, its access token not.
          Entity.getCollectionDAO()
              .oauthRefreshTokenDAO()
              .insert(
                  "refresh-ended-" + fixture.suffix(),
                  "encrypted",
                  clientId,
                  person,
                  "[]",
                  now - 1);
          Entity.getCollectionDAO()
              .oauthAccessTokenDAO()
              .insert(
                  "access-live-" + fixture.suffix(),
                  "encrypted",
                  clientId,
                  person,
                  "[]",
                  now + Duration.ofMinutes(10).toMillis());
          assertThat(find(listConnections(), person, OAUTH, clientId)).isPresent();
          assertThat(revoke(person + "/clients/" + clientId).statusCode()).isEqualTo(204);
          assertThat(find(listConnections(), person, OAUTH, clientId)).isEmpty();
        });
  }

  @Test
  void revokingPersonalAccessTokensClearsTheFlag() throws Exception {
    withFixture(
        fixture -> {
          callWithPersonalAccessToken(fixture);
          assertTokenCallRow(listConnections(), fixture.tokenOwner(), true);
          final String revokeTokens =
              "users/security/token/revoke?removeAll=true&username="
                  + fixture.tokenOwner().getName();
          assertThat(putResponse(revokeTokens, Map.of(), authToken).statusCode()).isEqualTo(200);
          assertTokenCallRow(listConnections(), fixture.tokenOwner(), false);
        });
  }

  @Test
  void listsABotsCallsAsTheUserUnderThatBot() throws Exception {
    withFixture(
        fixture -> {
          final User botUser = createBotUser("mcpbot" + fixture.suffix());
          final Bot bot =
              SdkClients.adminClient()
                  .bots()
                  .create(
                      new CreateBot()
                          .withName(botUser.getName() + "_bot")
                          .withBotUser(botUser.getName())
                          .withAllowImpersonation(true));
          try {
            final String botToken =
                SdkClients.adminClient()
                    .users()
                    .generateToken(botUser.getId(), JWTTokenExpiry.Seven)
                    .getJWTToken();
            callToolAs(botToken, fixture.person().getName());
            final JsonNode asPerson =
                find(listConnections(), fixture.person().getName(), BOT, null).orElseThrow();
            assertThat(asPerson.get("botName").asText()).isEqualTo(bot.getName());
            assertThat(asPerson.get("calls").asInt()).isEqualTo(1);
          } finally {
            SdkClients.adminClient().bots().delete(bot.getId());
            SdkClients.adminClient().users().delete(botUser.getId());
          }
        });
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

  /** A person, a token owner and a bystander, and two registered MCP clients; removed after. */
  private record Fixture(
      User person, User tokenOwner, User bystander, Client first, Client second, String suffix) {}

  @FunctionalInterface
  private interface FixtureTest {
    void run(Fixture fixture) throws Exception;
  }

  private void withFixture(final FixtureTest test) throws Exception {
    final String suffix = UUID.randomUUID().toString().substring(0, 8);
    final Fixture fixture =
        new Fixture(
            createUser("mcp_conn_" + suffix),
            createUser("mcp_pat_" + suffix),
            createUser("mcp_other_" + suffix),
            register("Connections IT first " + suffix),
            register("Connections IT second " + suffix),
            suffix);
    try {
      test.run(fixture);
    } finally {
      cleanUp(fixture);
    }
  }

  private static void cleanUp(final Fixture fixture) {
    Entity.getCollectionDAO().oauthClientDAO().deleteWithGrants(fixture.first().id());
    Entity.getCollectionDAO().oauthClientDAO().deleteWithGrants(fixture.second().id());
    List.of(fixture.person(), fixture.tokenOwner(), fixture.bystander())
        .forEach(user -> SdkClients.adminClient().users().delete(user.getId().toString()));
  }

  private PersonalAccessToken callWithPersonalAccessToken(final Fixture fixture) throws Exception {
    final PersonalAccessToken pat =
        CredentialFixtures.createPat(fixture.tokenOwner(), "mcp-" + fixture.suffix());
    callTool(pat.getJwtToken());
    return pat;
  }

  private static void assertSignInRow(final JsonNode listed, final Fixture fixture) {
    final JsonNode viaFirst =
        find(listed, fixture.person().getName(), OAUTH, fixture.first().id()).orElseThrow();
    assertThat(viaFirst.get("clientName").asText()).isEqualTo(fixture.first().name());
    assertThat(viaFirst.get("lastRefreshedAt").asLong())
        .isGreaterThanOrEqualTo(viaFirst.get("connectedSince").asLong());
    // The tool call made with the first client's token counts on that sign-in, nowhere else.
    assertThat(viaFirst.get("calls").asInt()).isEqualTo(1);
    assertThat(viaFirst.has("lastUsed")).isTrue();
    assertThat(
            find(listed, fixture.person().getName(), OAUTH, fixture.second().id())
                .orElseThrow()
                .has("calls"))
        .isFalse();
    assertThat(
            StreamSupport.stream(listed.spliterator(), false)
                .filter(row -> fixture.person().getName().equals(row.get("userName").asText()))
                .map(row -> row.get("kind").asText()))
        .containsOnly(OAUTH);
  }

  private static void assertTokenCallRow(
      final JsonNode listed, final User tokenOwner, final boolean holdsTokens) {
    final JsonNode tokenCalls =
        find(listed, tokenOwner.getName(), PERSONAL_ACCESS_TOKEN, null).orElseThrow();
    assertThat(tokenCalls.get("calls").asInt()).isPositive();
    assertThat(tokenCalls.get("hasPersonalAccessTokens").asBoolean()).isEqualTo(holdsTokens);
  }

  private static void assertOnlyTheBystanderIsSignedIn(
      final JsonNode listed, final Fixture fixture) {
    final String person = fixture.person().getName();
    assertThat(find(listed, person, OAUTH, fixture.first().id())).isEmpty();
    assertThat(find(listed, person, OAUTH, fixture.second().id())).isEmpty();
    assertThat(find(listed, fixture.bystander().getName(), OAUTH, fixture.first().id()))
        .isPresent();
  }

  private static User createUser(final String name) {
    return SdkClients.adminClient()
        .users()
        .create(new CreateUser().withName(name).withEmail(name + "@test.openmetadata.org"));
  }

  // JwtFilter reads a bot's user name from its email local-part, so the two must match.
  private static User createBotUser(final String name) {
    return SdkClients.adminClient()
        .users()
        .create(
            new CreateUser()
                .withName(name)
                .withEmail(name + "@test.com")
                .withIsBot(true)
                .withAuthenticationMechanism(
                    new AuthenticationMechanism()
                        .withAuthType(AuthenticationMechanism.AuthType.JWT)
                        .withConfig(
                            new JWTAuthMechanism().withJWTTokenExpiry(JWTTokenExpiry.Unlimited))));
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
                .header(FORWARDED_FOR, nextForwardedAddress())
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
                .header(FORWARDED_FOR, nextForwardedAddress())
                .POST(HttpRequest.BodyPublishers.ofString(form))
                .timeout(Duration.ofSeconds(30))
                .build(),
            HttpResponse.BodyHandlers.ofString());
    assertThat(response.statusCode()).isEqualTo(200);
    return OBJECT_MAPPER.readTree(response.body()).get("access_token").asText();
  }

  // Registration and token requests are limited per address, and the server trusts
  // X-Forwarded-For from a loopback peer, so each request gets its own address instead of
  // sharing the loopback allowance with every other MCP test on this server.
  private static String nextForwardedAddress() {
    return "192.0.2." + (1 + FORWARDED_ADDRESSES.getAndIncrement() % 250);
  }

  private void callTool(final String token) throws Exception {
    executeMcpRequest(
        McpTestUtils.createSearchMetadataToolCall("connections", 1, "table"), "Bearer " + token);
  }

  private void callToolAs(final String botToken, final String userName) throws Exception {
    final HttpResponse<String> response =
        postMcp(
            McpTestUtils.createSearchMetadataToolCall("connections", 1, "table"),
            "Authorization",
            "Bearer " + botToken,
            IMPERSONATE_USER,
            userName);
    assertThat(response.statusCode()).isEqualTo(200);
  }

  private int mcpStatus(final String token) throws Exception {
    return postMcp(McpTestUtils.createInitializeRequest(), "Authorization", "Bearer " + token)
        .statusCode();
  }

  private HttpResponse<String> postMcp(final Object body, final String... headers)
      throws Exception {
    return HTTP_CLIENT.send(
        HttpRequest.newBuilder()
            .uri(URI.create(getMcpUrl("/mcp")))
            .header("Content-Type", "application/json")
            .header("Accept", "application/json, text/event-stream")
            .headers(headers)
            .POST(HttpRequest.BodyPublishers.ofString(OBJECT_MAPPER.writeValueAsString(body)))
            .timeout(Duration.ofSeconds(30))
            .build(),
        HttpResponse.BodyHandlers.ofString());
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
      final JsonNode rows, final String userName, final String kind, final String clientId) {
    return StreamSupport.stream(rows.spliterator(), false)
        .filter(row -> userName.equals(row.get("userName").asText()))
        .filter(row -> kind.equals(row.get("kind").asText()))
        .filter(row -> clientId == null || clientId.equals(row.path("clientId").asText(null)))
        .findFirst();
  }
}
