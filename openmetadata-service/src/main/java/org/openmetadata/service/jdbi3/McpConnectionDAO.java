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

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.stream.Stream;
import org.jdbi.v3.core.mapper.RowMapper;
import org.jdbi.v3.core.statement.StatementContext;
import org.jdbi.v3.sqlobject.config.RegisterRowMapper;
import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.customizer.BindList;
import org.jdbi.v3.sqlobject.statement.SqlQuery;
import org.jdbi.v3.sqlobject.statement.SqlUpdate;
import org.openmetadata.service.jdbi3.locator.ConnectionAwareSqlQuery;
import org.openmetadata.service.jdbi3.locator.ConnectionAwareSqlUpdate;

/**
 * Reads behind the administrator MCP connections view and the statements of a per-client revoke.
 * No token value, hash or credential is selected.
 * ADR:2026-11-12-mcp-registration-policy-and-admin-revocation
 *
 * <p>User names follow OAuthRefreshTokenDAO.revokeAllGrantsOfUser: plain on MySQL, whose grant
 * tables already ignore case and keep their user-name indexes usable, LOWER() on PostgreSQL.
 */
public interface McpConnectionDAO {
  /** A live grant of one user on one client, from its first sign-in to its last refresh. */
  record LiveGrant(
      String userName, String clientId, String clientName, long signedInAt, long refreshedAt) {}

  /**
   * Recorded tool calls of one user through one client label and credential in the window. Rows
   * written before the credential was recorded have no token kind, OAuth client or acting bot.
   */
  record CallGroup(
      String userName,
      String clientName,
      String tokenKind,
      String oauthClientId,
      String actingBotUser,
      long firstCall,
      long lastCall,
      int calls) {}

  /** A registered client's name, for OAuth rows whose grant has ended. */
  record ClientName(String clientId, String clientName) {}

  /** What the view shows about a user: bot or person, the bot owning it, and token holding. */
  record UserFacts(
      String userName, boolean isBot, String botName, boolean holdsPersonalAccessTokens) {}

  /**
   * Every grant a client can still use: by its refresh token, or only by an access token. A refresh
   * near the grant's end issues an access token that outlives it, and the cleanup job may already
   * have deleted the expired refresh rows.
   */
  default List<LiveGrant> listLiveGrants(final long now) {
    return Stream.concat(listRefreshableGrants(now).stream(), listAccessOnlyGrants(now).stream())
        .toList();
  }

  /**
   * Every grant with an unrevoked, unexpired refresh token. A refresh stores a new row and keeps the
   * grant's expires_at, so the rows sharing it are one grant: the earliest is the sign-in and the
   * latest the last refresh, revoked rows included. Rows written before grants used the account's
   * own name may spell it differently, so spellings of one name group together.
   */
  @SqlQuery(
      "SELECT MIN(r.user_name) AS user_name, r.client_id, c.client_name, "
          + "MIN(r.created_at) AS signed_in_at, MAX(r.created_at) AS refreshed_at "
          + "FROM oauth_refresh_tokens r "
          + "JOIN (SELECT DISTINCT client_id, user_name, expires_at FROM oauth_refresh_tokens "
          + "WHERE revoked = FALSE AND expires_at > :now) live ON live.client_id = r.client_id "
          + "AND live.user_name = r.user_name AND live.expires_at = r.expires_at "
          + "JOIN oauth_clients c ON c.client_id = r.client_id "
          + "GROUP BY LOWER(r.user_name), r.client_id, c.client_name")
  @RegisterRowMapper(LiveGrantMapper.class)
  List<LiveGrant> listRefreshableGrants(@Bind("now") long now);

  /**
   * A user and client that only a live access token still connects. Its sign-in time is gone with
   * the refresh rows, so both times come from the live access tokens.
   */
  @SqlQuery(
      "SELECT MIN(a.user_name) AS user_name, a.client_id, c.client_name, "
          + "MIN(a.created_at) AS signed_in_at, MAX(a.created_at) AS refreshed_at "
          + "FROM oauth_access_tokens a JOIN oauth_clients c ON c.client_id = a.client_id "
          + "WHERE a.expires_at > :now AND NOT EXISTS (SELECT 1 FROM oauth_refresh_tokens r "
          + "WHERE r.client_id = a.client_id AND LOWER(r.user_name) = LOWER(a.user_name) "
          + "AND r.revoked = FALSE AND r.expires_at > :now) "
          + "GROUP BY LOWER(a.user_name), a.client_id, c.client_name")
  @RegisterRowMapper(LiveGrantMapper.class)
  List<LiveGrant> listAccessOnlyGrants(@Bind("now") long now);

  @ConnectionAwareSqlQuery(
      value =
          "SELECT json->>'$.userName' AS user_name, json->>'$.clientName' AS client_name, "
              + "json->>'$.tokenKind' AS token_kind, json->>'$.oauthClientId' AS oauth_client_id, "
              + "json->>'$.actingBotUser' AS acting_bot_user, "
              + "MIN(timestamp) AS first_call, MAX(timestamp) AS last_call, COUNT(*) AS calls "
              + "FROM apps_extension_time_series WHERE appName = :appName "
              + "AND extension = :extension AND timestamp >= :startTs AND timestamp < :endTs "
              + "GROUP BY json->>'$.userName', json->>'$.clientName', json->>'$.tokenKind', "
              + "json->>'$.oauthClientId', json->>'$.actingBotUser'",
      connectionType = MYSQL)
  @ConnectionAwareSqlQuery(
      value =
          "SELECT json->>'userName' AS user_name, json->>'clientName' AS client_name, "
              + "json->>'tokenKind' AS token_kind, json->>'oauthClientId' AS oauth_client_id, "
              + "json->>'actingBotUser' AS acting_bot_user, "
              + "MIN(timestamp) AS first_call, MAX(timestamp) AS last_call, COUNT(*) AS calls "
              + "FROM apps_extension_time_series WHERE appName = :appName "
              + "AND extension = :extension AND timestamp >= :startTs AND timestamp < :endTs "
              + "GROUP BY json->>'userName', json->>'clientName', json->>'tokenKind', "
              + "json->>'oauthClientId', json->>'actingBotUser'",
      connectionType = POSTGRES)
  @RegisterRowMapper(CallGroupMapper.class)
  List<CallGroup> listCallGroups(
      @Bind("appName") String appName,
      @Bind("extension") String extension,
      @Bind("startTs") long startTs,
      @Bind("endTs") long endTs);

  @SqlQuery("SELECT client_id, client_name FROM oauth_clients WHERE client_id IN (<clientIds>)")
  @RegisterRowMapper(ClientNameMapper.class)
  List<ClientName> listClientNames(
      @BindList(value = "clientIds", onEmpty = BindList.EmptyHandling.NULL_STRING)
          List<String> clientIds);

  /**
   * For the given users: whether each is a bot, the bot owning it (a bot's name need not match its
   * user's), and whether it still holds a token of the type.
   */
  // Callers pass lower-cased names; Postgres compares in lower case, MySQL's collation already
  // does.
  @ConnectionAwareSqlQuery(
      value =
          "SELECT u.name AS user_name, u.isBot AS is_bot, b.name AS bot_name, EXISTS ("
              + "SELECT 1 FROM user_tokens t WHERE t.userId = u.id AND t.tokenType = :tokenType) "
              + "AS holds_tokens FROM user_entity u "
              + "LEFT JOIN entity_relationship r ON r.toId = u.id AND r.toEntity = :userEntity "
              + "AND r.fromEntity = :botEntity AND r.relation = :relation "
              + "LEFT JOIN bot_entity b ON b.id = r.fromId WHERE u.name IN (<userNames>)",
      connectionType = MYSQL)
  @ConnectionAwareSqlQuery(
      value =
          "SELECT u.name AS user_name, u.isBot AS is_bot, b.name AS bot_name, EXISTS ("
              + "SELECT 1 FROM user_tokens t WHERE t.userId = u.id AND t.tokenType = :tokenType) "
              + "AS holds_tokens FROM user_entity u "
              + "LEFT JOIN entity_relationship r ON r.toId = u.id AND r.toEntity = :userEntity "
              + "AND r.fromEntity = :botEntity AND r.relation = :relation "
              + "LEFT JOIN bot_entity b ON b.id = r.fromId WHERE LOWER(u.name) IN (<userNames>)",
      connectionType = POSTGRES)
  @RegisterRowMapper(UserFactsMapper.class)
  List<UserFacts> listUserFacts(
      @BindList(value = "userNames", onEmpty = BindList.EmptyHandling.NULL_STRING)
          List<String> userNames,
      @Bind("tokenType") String tokenType,
      @Bind("userEntity") String userEntity,
      @Bind("botEntity") String botEntity,
      @Bind("relation") int relation);

  /**
   * The clients a user holds or is about to hold a grant on, so a revoke can lock them before it
   * deletes. A Basic Auth sign-in names no user until it writes its first code, in the transaction
   * that also deletes its pending request, so every client with a pending request not yet tied to
   * a user is included too.
   */
  @ConnectionAwareSqlQuery(
      value =
          "SELECT client_id FROM oauth_refresh_tokens WHERE user_name = :userName AND revoked = FALSE "
              + "UNION SELECT client_id FROM oauth_access_tokens WHERE user_name = :userName "
              + "UNION SELECT client_id FROM oauth_authorization_codes WHERE user_name = :userName "
              + "UNION SELECT client_id FROM mcp_pending_auth_requests "
              + "WHERE consent_user_name IS NULL OR LOWER(consent_user_name) = LOWER(:userName)",
      connectionType = MYSQL)
  @ConnectionAwareSqlQuery(
      value =
          "SELECT client_id FROM oauth_refresh_tokens "
              + "WHERE LOWER(user_name) = LOWER(:userName) AND revoked = FALSE "
              + "UNION SELECT client_id FROM oauth_access_tokens "
              + "WHERE LOWER(user_name) = LOWER(:userName) "
              + "UNION SELECT client_id FROM oauth_authorization_codes "
              + "WHERE LOWER(user_name) = LOWER(:userName) "
              + "UNION SELECT client_id FROM mcp_pending_auth_requests "
              + "WHERE consent_user_name IS NULL OR LOWER(consent_user_name) = LOWER(:userName)",
      connectionType = POSTGRES)
  List<String> listClientIdsOfUser(@Bind("userName") String userName);

  /**
   * Ends a user's grant on one client: waiting consents and codes first, so neither can start a new
   * grant, then the tokens. Run it under the client's lock (McpGrantTransaction.revokeUserOnClient).
   */
  default void revokeUserOnClient(final String clientId, final String userName) {
    deletePendingConsentsOnClient(clientId, userName);
    deleteAuthorizationCodesOnClient(clientId, userName);
    revokeRefreshTokensOnClient(clientId, userName);
    deleteAccessTokensOnClient(clientId, userName);
  }

  @SqlUpdate(
      "DELETE FROM mcp_pending_auth_requests WHERE client_id = :clientId "
          + "AND LOWER(consent_user_name) = LOWER(:userName)")
  void deletePendingConsentsOnClient(
      @Bind("clientId") String clientId, @Bind("userName") String userName);

  @ConnectionAwareSqlUpdate(
      value =
          "DELETE FROM oauth_authorization_codes WHERE client_id = :clientId "
              + "AND user_name = :userName",
      connectionType = MYSQL)
  @ConnectionAwareSqlUpdate(
      value =
          "DELETE FROM oauth_authorization_codes WHERE client_id = :clientId "
              + "AND LOWER(user_name) = LOWER(:userName)",
      connectionType = POSTGRES)
  void deleteAuthorizationCodesOnClient(
      @Bind("clientId") String clientId, @Bind("userName") String userName);

  @ConnectionAwareSqlUpdate(
      value =
          "UPDATE oauth_refresh_tokens SET revoked = TRUE WHERE client_id = :clientId "
              + "AND user_name = :userName AND revoked = FALSE",
      connectionType = MYSQL)
  @ConnectionAwareSqlUpdate(
      value =
          "UPDATE oauth_refresh_tokens SET revoked = TRUE WHERE client_id = :clientId "
              + "AND LOWER(user_name) = LOWER(:userName) AND revoked = FALSE",
      connectionType = POSTGRES)
  void revokeRefreshTokensOnClient(
      @Bind("clientId") String clientId, @Bind("userName") String userName);

  @ConnectionAwareSqlUpdate(
      value =
          "DELETE FROM oauth_access_tokens WHERE client_id = :clientId AND user_name = :userName",
      connectionType = MYSQL)
  @ConnectionAwareSqlUpdate(
      value =
          "DELETE FROM oauth_access_tokens WHERE client_id = :clientId "
              + "AND LOWER(user_name) = LOWER(:userName)",
      connectionType = POSTGRES)
  void deleteAccessTokensOnClient(
      @Bind("clientId") String clientId, @Bind("userName") String userName);

  class LiveGrantMapper implements RowMapper<LiveGrant> {
    @Override
    public LiveGrant map(final ResultSet result, final StatementContext context)
        throws SQLException {
      return new LiveGrant(
          result.getString("user_name"),
          result.getString("client_id"),
          result.getString("client_name"),
          result.getTimestamp("signed_in_at").getTime(),
          result.getTimestamp("refreshed_at").getTime());
    }
  }

  class CallGroupMapper implements RowMapper<CallGroup> {
    @Override
    public CallGroup map(final ResultSet result, final StatementContext context)
        throws SQLException {
      return new CallGroup(
          result.getString("user_name"),
          result.getString("client_name"),
          result.getString("token_kind"),
          result.getString("oauth_client_id"),
          result.getString("acting_bot_user"),
          result.getLong("first_call"),
          result.getLong("last_call"),
          result.getInt("calls"));
    }
  }

  class ClientNameMapper implements RowMapper<ClientName> {
    @Override
    public ClientName map(final ResultSet result, final StatementContext context)
        throws SQLException {
      return new ClientName(result.getString("client_id"), result.getString("client_name"));
    }
  }

  class UserFactsMapper implements RowMapper<UserFacts> {
    @Override
    public UserFacts map(final ResultSet result, final StatementContext context)
        throws SQLException {
      return new UserFacts(
          result.getString("user_name"),
          result.getBoolean("is_bot"),
          result.getString("bot_name"),
          result.getBoolean("holds_tokens"));
    }
  }
}
