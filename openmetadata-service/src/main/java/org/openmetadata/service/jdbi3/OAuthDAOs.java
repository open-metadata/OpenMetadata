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

import static org.openmetadata.service.jdbi3.locator.ConnectionType.MYSQL;
import static org.openmetadata.service.jdbi3.locator.ConnectionType.POSTGRES;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Base64;
import java.util.List;
import org.jdbi.v3.core.mapper.RowMapper;
import org.jdbi.v3.core.statement.StatementContext;
import org.jdbi.v3.sqlobject.CreateSqlObject;
import org.jdbi.v3.sqlobject.config.RegisterRowMapper;
import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.statement.SqlQuery;
import org.jdbi.v3.sqlobject.statement.SqlUpdate;
import org.jdbi.v3.sqlobject.transaction.Transaction;
import org.openmetadata.schema.api.mcp.OAuthClient;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.jdbi3.locator.ConnectionAwareSqlUpdate;
import org.openmetadata.service.jdbi3.oauth.OAuthRecords;
import org.openmetadata.service.util.jdbi.BindJson;

public interface OAuthDAOs {
  /**
   * The SHA-256 key the OAuth token tables store a token under. One definition, shared by the MCP
   * repository that writes rows and JwtFilter that looks access tokens up.
   */
  static String hashToken(String token) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      byte[] hash = digest.digest(token.getBytes(StandardCharsets.UTF_8));
      return Base64.getEncoder().encodeToString(hash);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 algorithm not available", e);
    }
  }

  @CreateSqlObject
  OAuthClientDAO oauthClientDAO();

  @CreateSqlObject
  OAuthAuthorizationCodeDAO oauthAuthorizationCodeDAO();

  @CreateSqlObject
  OAuthAccessTokenDAO oauthAccessTokenDAO();

  @CreateSqlObject
  OAuthRefreshTokenDAO oauthRefreshTokenDAO();

  @CreateSqlObject
  McpPendingAuthRequestDAO mcpPendingAuthRequestDAO();

  @CreateSqlObject
  SsoTestLoginSessionDAO ssoTestLoginSessionDAO();

  @CreateSqlObject
  McpConnectionDAO mcpConnectionDAO();

  interface OAuthClientDAO {
    @SqlQuery("SELECT client_id FROM oauth_clients WHERE client_id = :clientId FOR UPDATE")
    String lockClient(@Bind("clientId") String clientId);

    @SqlQuery(
        "SELECT c.client_id, c.client_name, c.redirect_uris, c.created_at, "
            + "(SELECT COUNT(*) FROM oauth_access_tokens a WHERE a.client_id = c.client_id AND a.expires_at > :now) AS active_access_tokens, "
            + "(SELECT COUNT(*) FROM oauth_refresh_tokens r WHERE r.client_id = c.client_id AND r.expires_at > :now AND r.revoked = FALSE) AS active_refresh_tokens "
            + "FROM oauth_clients c WHERE c.client_id > :after ORDER BY c.client_id LIMIT :limit")
    @RegisterRowMapper(OAuthClientInventoryMapper.class)
    List<OAuthClient> listClients(
        @Bind("after") String after, @Bind("limit") int limit, @Bind("now") long now);

    default List<OAuthClient> listClients(String after, int limit) {
      return listClients(after, limit, System.currentTimeMillis());
    }

    @SqlQuery("SELECT COUNT(*) FROM oauth_clients")
    int countClients();

    @SqlUpdate("DELETE FROM oauth_refresh_tokens WHERE client_id = :clientId")
    void deleteRefreshTokens(@Bind("clientId") String clientId);

    @SqlUpdate("DELETE FROM oauth_access_tokens WHERE client_id = :clientId")
    void deleteAccessTokens(@Bind("clientId") String clientId);

    @SqlUpdate("DELETE FROM oauth_authorization_codes WHERE client_id = :clientId")
    void deleteAuthorizationCodes(@Bind("clientId") String clientId);

    /** Revoke existing grants and pending sign-ins while retaining the registered client. */
    @Transaction
    default boolean revokeGrants(String clientId) {
      final boolean exists = lockClient(clientId) != null;
      if (exists) {
        deletePendingRequests(clientId);
        deleteAuthorizationCodes(clientId);
        deleteRefreshTokens(clientId);
        deleteAccessTokens(clientId);
      }
      return exists;
    }

    @SqlUpdate("DELETE FROM oauth_clients WHERE client_id = :clientId")
    int deleteClient(@Bind("clientId") String clientId);

    @SqlUpdate("DELETE FROM mcp_pending_auth_requests WHERE client_id = :clientId")
    void deletePendingRequests(@Bind("clientId") String clientId);

    /** Foreign keys revoke codes and tokens; pending sign-ins have no foreign key. */
    @Transaction
    default int deleteWithGrants(String clientId) {
      final int deleted = deleteClient(clientId);
      deletePendingRequests(clientId);
      return deleted;
    }

    @SqlQuery(
        "SELECT id, client_id, client_secret_encrypted, client_name, redirect_uris, grant_types, token_endpoint_auth_method, scopes FROM oauth_clients WHERE client_id = :clientId")
    @RegisterRowMapper(SystemTokenDAOs.OAuthClientRowMapper.class)
    OAuthRecords.OAuthClientRecord findByClientId(@Bind("clientId") String clientId);

    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO oauth_clients (client_id, client_secret_encrypted, client_name, redirect_uris, grant_types, token_endpoint_auth_method, scopes) VALUES (:clientId, :clientSecret, :clientName, :redirectUris ::jsonb, :grantTypes ::jsonb, :authMethod, :scopes ::jsonb)",
        connectionType = POSTGRES)
    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO oauth_clients (client_id, client_secret_encrypted, client_name, redirect_uris, grant_types, token_endpoint_auth_method, scopes) VALUES (:clientId, :clientSecret, :clientName, :redirectUris, :grantTypes, :authMethod, :scopes)",
        connectionType = MYSQL)
    void insert(
        @Bind("clientId") String clientId,
        @Bind("clientSecret") String clientSecret,
        @Bind("clientName") String clientName,
        @BindJson("redirectUris") String redirectUris,
        @BindJson("grantTypes") String grantTypes,
        @Bind("authMethod") String authMethod,
        @BindJson("scopes") String scopes);

    @SqlUpdate("DELETE FROM oauth_clients WHERE client_id = :clientId")
    void delete(@Bind("clientId") String clientId);
  }

  class OAuthClientInventoryMapper implements RowMapper<OAuthClient> {
    @Override
    public OAuthClient map(ResultSet result, StatementContext context) throws SQLException {
      return new OAuthClient()
          .withClientId(result.getString("client_id"))
          .withClientName(result.getString("client_name"))
          .withRedirectUris(JsonUtils.readObjects(result.getString("redirect_uris"), String.class))
          .withIssuedAt(result.getTimestamp("created_at").getTime())
          .withActiveAccessTokens(result.getInt("active_access_tokens"))
          .withActiveRefreshTokens(result.getInt("active_refresh_tokens"));
    }
  }

  interface OAuthAuthorizationCodeDAO {
    @SqlQuery(
        "SELECT code, client_id, user_name, code_challenge, code_challenge_method, redirect_uri, scopes, expires_at, used FROM oauth_authorization_codes WHERE code = :code")
    @RegisterRowMapper(SystemTokenDAOs.OAuthAuthorizationCodeRowMapper.class)
    OAuthRecords.OAuthAuthorizationCodeRecord findByCode(@Bind("code") String code);

    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO oauth_authorization_codes (code, client_id, user_name, code_challenge, code_challenge_method, redirect_uri, scopes, expires_at) VALUES (:code, :clientId, :userName, :codeChallenge, :codeChallengeMethod, :redirectUri, :scopes ::jsonb, :expiresAt)",
        connectionType = POSTGRES)
    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO oauth_authorization_codes (code, client_id, user_name, code_challenge, code_challenge_method, redirect_uri, scopes, expires_at) VALUES (:code, :clientId, :userName, :codeChallenge, :codeChallengeMethod, :redirectUri, :scopes, :expiresAt)",
        connectionType = MYSQL)
    void insert(
        @Bind("code") String code,
        @Bind("clientId") String clientId,
        @Bind("userName") String userName,
        @Bind("codeChallenge") String codeChallenge,
        @Bind("codeChallengeMethod") String codeChallengeMethod,
        @Bind("redirectUri") String redirectUri,
        @BindJson("scopes") String scopes,
        @Bind("expiresAt") long expiresAt);

    @SqlUpdate(
        "UPDATE oauth_authorization_codes SET used = TRUE WHERE code = :code AND used = FALSE")
    int markAsUsedAtomic(@Bind("code") String code);

    @SqlUpdate("DELETE FROM oauth_authorization_codes WHERE code = :code")
    void delete(@Bind("code") String code);

    @SqlUpdate("DELETE FROM oauth_authorization_codes WHERE expires_at < :currentTime")
    void deleteExpired(@Bind("currentTime") long currentTime);
  }

  interface OAuthAccessTokenDAO {
    @SqlQuery(
        "SELECT id, token_hash, access_token_encrypted, client_id, user_name, scopes, expires_at FROM oauth_access_tokens WHERE token_hash = :tokenHash")
    @RegisterRowMapper(SystemTokenDAOs.OAuthAccessTokenRowMapper.class)
    OAuthRecords.OAuthAccessTokenRecord findByTokenHash(@Bind("tokenHash") String tokenHash);

    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO oauth_access_tokens (token_hash, access_token_encrypted, client_id, user_name, scopes, expires_at) VALUES (:tokenHash, :accessTokenEncrypted, :clientId, :userName, :scopes ::jsonb, :expiresAt)",
        connectionType = POSTGRES)
    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO oauth_access_tokens (token_hash, access_token_encrypted, client_id, user_name, scopes, expires_at) VALUES (:tokenHash, :accessTokenEncrypted, :clientId, :userName, :scopes, :expiresAt)",
        connectionType = MYSQL)
    void insert(
        @Bind("tokenHash") String tokenHash,
        @Bind("accessTokenEncrypted") String accessTokenEncrypted,
        @Bind("clientId") String clientId,
        @Bind("userName") String userName,
        @BindJson("scopes") String scopes,
        @Bind("expiresAt") long expiresAt);

    @SqlUpdate("DELETE FROM oauth_access_tokens WHERE token_hash = :tokenHash")
    void delete(@Bind("tokenHash") String tokenHash);

    @SqlUpdate("DELETE FROM oauth_access_tokens WHERE expires_at < :currentTime")
    void deleteExpired(@Bind("currentTime") long currentTime);
  }

  interface OAuthRefreshTokenDAO {
    @SqlQuery(
        "SELECT id, token_hash, refresh_token_encrypted, client_id, user_name, scopes, expires_at, revoked FROM oauth_refresh_tokens WHERE token_hash = :tokenHash")
    @RegisterRowMapper(SystemTokenDAOs.OAuthRefreshTokenRowMapper.class)
    OAuthRecords.OAuthRefreshTokenRecord findByTokenHash(@Bind("tokenHash") String tokenHash);

    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO oauth_refresh_tokens (token_hash, refresh_token_encrypted, client_id, user_name, scopes, expires_at) VALUES (:tokenHash, :refreshTokenEncrypted, :clientId, :userName, :scopes ::jsonb, :expiresAt)",
        connectionType = POSTGRES)
    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO oauth_refresh_tokens (token_hash, refresh_token_encrypted, client_id, user_name, scopes, expires_at) VALUES (:tokenHash, :refreshTokenEncrypted, :clientId, :userName, :scopes, :expiresAt)",
        connectionType = MYSQL)
    void insert(
        @Bind("tokenHash") String tokenHash,
        @Bind("refreshTokenEncrypted") String refreshTokenEncrypted,
        @Bind("clientId") String clientId,
        @Bind("userName") String userName,
        @BindJson("scopes") String scopes,
        @Bind("expiresAt") long expiresAt);

    @SqlUpdate("UPDATE oauth_refresh_tokens SET revoked = TRUE WHERE token_hash = :tokenHash")
    void revoke(@Bind("tokenHash") String tokenHash);

    @SqlUpdate(
        "UPDATE oauth_refresh_tokens SET revoked = TRUE WHERE token_hash = :tokenHash AND revoked = FALSE")
    int revokeAtomic(@Bind("tokenHash") String tokenHash);

    @SqlUpdate("DELETE FROM oauth_refresh_tokens WHERE token_hash = :tokenHash")
    void delete(@Bind("tokenHash") String tokenHash);

    @SqlUpdate("DELETE FROM oauth_refresh_tokens WHERE expires_at < :currentTime")
    void deleteExpired(@Bind("currentTime") long currentTime);

    @SqlUpdate(
        "UPDATE oauth_refresh_tokens SET revoked = TRUE WHERE client_id = :clientId AND user_name = :userName AND revoked = FALSE")
    void revokeAllForUser(@Bind("clientId") String clientId, @Bind("userName") String userName);

    @SqlUpdate(
        "DELETE FROM oauth_access_tokens WHERE client_id = :clientId AND user_name = :userName")
    void deleteAccessTokensForUser(
        @Bind("clientId") String clientId, @Bind("userName") String userName);

    /**
     * Revokes a refresh token and deletes the access tokens of its grant in one transaction. Apart, a
     * failure after the first write would leave the access tokens valid, and a retry would find the
     * refresh token already revoked and nothing left to do. The revoke goes first so a refresh racing
     * it fails its rotation.
     */
    @Transaction
    default void revokeWithAccessTokens(String tokenHash, String clientId, String userName) {
      revoke(tokenHash);
      deleteAccessTokensForUser(clientId, userName);
    }

    @SqlUpdate(
        "DELETE FROM mcp_pending_auth_requests WHERE LOWER(consent_user_name) = LOWER(:userName)")
    void deletePendingConsentsOfUser(@Bind("userName") String userName);

    @ConnectionAwareSqlUpdate(
        value = "DELETE FROM oauth_authorization_codes WHERE user_name = :userName",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value = "DELETE FROM oauth_authorization_codes WHERE LOWER(user_name) = LOWER(:userName)",
        connectionType = POSTGRES)
    void deleteAuthorizationCodesOfUser(@Bind("userName") String userName);

    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE oauth_refresh_tokens SET revoked = TRUE WHERE user_name = :userName AND revoked = FALSE",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE oauth_refresh_tokens SET revoked = TRUE WHERE LOWER(user_name) = LOWER(:userName) AND revoked = FALSE",
        connectionType = POSTGRES)
    void revokeRefreshTokensOfUser(@Bind("userName") String userName);

    @ConnectionAwareSqlUpdate(
        value = "DELETE FROM oauth_access_tokens WHERE user_name = :userName",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value = "DELETE FROM oauth_access_tokens WHERE LOWER(user_name) = LOWER(:userName)",
        connectionType = POSTGRES)
    void deleteAccessTokensOfUser(@Bind("userName") String userName);

    /**
     * Ends every grant held under a user name, on all clients, and any sign-in waiting for its
     * consent. Grants are keyed by name only, so a later account with the same name would otherwise
     * take them over. Names compare ignoring case: rows written before grants were stored under the
     * account's own name may hold the provider's spelling of it. Waiting consents and codes go first,
     * so neither can start a new grant.
     *
     * <p>On MySQL the grant tables' utf8mb4_unicode_ci collation already ignores case, so the MySQL
     * queries on them compare names plainly and use the user-name indexes added in 2.0.8. Wrapped in
     * LOWER() they scanned and locked every user's rows, and a token refresh by any other user
     * deadlocked against the delete.
     */
    @Transaction
    default void revokeAllGrantsOfUser(String userName) {
      deletePendingConsentsOfUser(userName);
      deleteAuthorizationCodesOfUser(userName);
      revokeRefreshTokensOfUser(userName);
      deleteAccessTokensOfUser(userName);
    }
  }

  interface McpPendingAuthRequestDAO {
    @SqlQuery(
        "SELECT auth_request_id, client_id, code_challenge, code_challenge_method, redirect_uri, mcp_state, scopes, pac4j_state, pac4j_nonce, pac4j_code_verifier, expires_at FROM mcp_pending_auth_requests WHERE auth_request_id = :authRequestId")
    @RegisterRowMapper(McpPendingAuthRequestRowMapper.class)
    OAuthRecords.McpPendingAuthRequest findByAuthRequestId(
        @Bind("authRequestId") String authRequestId);

    @SqlQuery(
        "SELECT auth_request_id, client_id, code_challenge, code_challenge_method, redirect_uri, mcp_state, scopes, pac4j_state, pac4j_nonce, pac4j_code_verifier, expires_at FROM mcp_pending_auth_requests WHERE pac4j_state = :pac4jState")
    @RegisterRowMapper(McpPendingAuthRequestRowMapper.class)
    OAuthRecords.McpPendingAuthRequest findByPac4jState(@Bind("pac4jState") String pac4jState);

    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO mcp_pending_auth_requests (auth_request_id, client_id, code_challenge, code_challenge_method, redirect_uri, mcp_state, scopes, pac4j_state, pac4j_nonce, pac4j_code_verifier, expires_at) VALUES (:authRequestId, :clientId, :codeChallenge, :codeChallengeMethod, :redirectUri, :mcpState, :scopes ::jsonb, :pac4jState, :pac4jNonce, :pac4jCodeVerifier, :expiresAt)",
        connectionType = POSTGRES)
    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO mcp_pending_auth_requests (auth_request_id, client_id, code_challenge, code_challenge_method, redirect_uri, mcp_state, scopes, pac4j_state, pac4j_nonce, pac4j_code_verifier, expires_at) VALUES (:authRequestId, :clientId, :codeChallenge, :codeChallengeMethod, :redirectUri, :mcpState, :scopes, :pac4jState, :pac4jNonce, :pac4jCodeVerifier, :expiresAt)",
        connectionType = MYSQL)
    void insert(
        @Bind("authRequestId") String authRequestId,
        @Bind("clientId") String clientId,
        @Bind("codeChallenge") String codeChallenge,
        @Bind("codeChallengeMethod") String codeChallengeMethod,
        @Bind("redirectUri") String redirectUri,
        @Bind("mcpState") String mcpState,
        @BindJson("scopes") String scopes,
        @Bind("pac4jState") String pac4jState,
        @Bind("pac4jNonce") String pac4jNonce,
        @Bind("pac4jCodeVerifier") String pac4jCodeVerifier,
        @Bind("expiresAt") long expiresAt);

    @SqlUpdate(
        "UPDATE mcp_pending_auth_requests SET pac4j_state = :pac4jState, pac4j_nonce = :pac4jNonce, pac4j_code_verifier = :pac4jCodeVerifier WHERE auth_request_id = :authRequestId")
    void updatePac4jSession(
        @Bind("authRequestId") String authRequestId,
        @Bind("pac4jState") String pac4jState,
        @Bind("pac4jNonce") String pac4jNonce,
        @Bind("pac4jCodeVerifier") String pac4jCodeVerifier);

    @SqlUpdate(
        "UPDATE mcp_pending_auth_requests SET consent_token_hash = :consentTokenHash, consent_user_name = :userName, expires_at = :expiresAt WHERE auth_request_id = :authRequestId AND consent_user_name IS NULL AND expires_at > :currentTime")
    int storeConsent(
        @Bind("authRequestId") String authRequestId,
        @Bind("consentTokenHash") String consentTokenHash,
        @Bind("userName") String userName,
        @Bind("expiresAt") long expiresAt,
        @Bind("currentTime") long currentTime);

    @SqlUpdate(
        "UPDATE mcp_pending_auth_requests SET consent_token_hash = NULL WHERE auth_request_id = :authRequestId AND consent_token_hash = :consentTokenHash AND expires_at > :currentTime")
    int claimConsent(
        @Bind("authRequestId") String authRequestId,
        @Bind("consentTokenHash") String consentTokenHash,
        @Bind("currentTime") long currentTime);

    @SqlQuery(
        "SELECT consent_user_name FROM mcp_pending_auth_requests WHERE auth_request_id = :authRequestId")
    String findConsentUserName(@Bind("authRequestId") String authRequestId);

    @SqlUpdate("DELETE FROM mcp_pending_auth_requests WHERE auth_request_id = :authRequestId")
    void delete(@Bind("authRequestId") String authRequestId);

    @SqlUpdate("DELETE FROM mcp_pending_auth_requests WHERE expires_at < :currentTime")
    void deleteExpired(@Bind("currentTime") long currentTime);
  }

  /**
   * SSO Test Login state (#28784). Each change of state is a single conditional UPDATE, so the
   * requests of one test can reach any server, and of two racing requests only the first acts.
   */
  interface SsoTestLoginSessionDAO {
    String COLUMNS =
        "test_session_id, admin_principal, protocol, status, pending_state, result, expires_at";

    @SqlUpdate(
        "INSERT INTO sso_test_login_session ("
            + COLUMNS
            + ") VALUES (:testSessionId, "
            + ":adminPrincipal, :protocol, :status, :pendingState, :result, :expiresAt)")
    void insert(
        @Bind("testSessionId") String testSessionId,
        @Bind("adminPrincipal") String adminPrincipal,
        @Bind("protocol") String protocol,
        @Bind("status") String status,
        @Bind("pendingState") String pendingState,
        @Bind("result") String result,
        @Bind("expiresAt") long expiresAt);

    @SqlQuery(
        "SELECT "
            + COLUMNS
            + " FROM sso_test_login_session "
            + "WHERE test_session_id = :testSessionId AND expires_at > :now")
    @RegisterRowMapper(SsoTestLoginSessionRowMapper.class)
    OAuthRecords.SsoTestLoginSession findLive(
        @Bind("testSessionId") String testSessionId, @Bind("now") long now);

    @SqlUpdate(
        "UPDATE sso_test_login_session SET status = 'claimed', credentials_submitted_at = :now "
            + "WHERE test_session_id = :testSessionId AND status = 'pending' AND expires_at > :now")
    int claimForCredentials(@Bind("testSessionId") String testSessionId, @Bind("now") long now);

    @SqlUpdate(
        "UPDATE sso_test_login_session SET status = 'completed', result = :result, "
            + "pending_state = NULL, expires_at = :expiresAt WHERE test_session_id = :testSessionId "
            + "AND status IN ('pending', 'claimed') AND expires_at > :now")
    int complete(
        @Bind("testSessionId") String testSessionId,
        @Bind("result") String result,
        @Bind("expiresAt") long expiresAt,
        @Bind("now") long now);

    @SqlQuery(
        "SELECT COUNT(*) FROM sso_test_login_session "
            + "WHERE admin_principal = :adminPrincipal AND credentials_submitted_at > :since")
    int countCredentialTestsSince(
        @Bind("adminPrincipal") String adminPrincipal, @Bind("since") long since);

    @SqlQuery(
        "SELECT COUNT(*) FROM sso_test_login_session "
            + "WHERE admin_principal = :adminPrincipal AND expires_at > :now")
    int countLive(@Bind("adminPrincipal") String adminPrincipal, @Bind("now") long now);

    @SqlUpdate(
        "UPDATE sso_test_login_session SET pending_state = NULL "
            + "WHERE expires_at < :now AND pending_state IS NOT NULL")
    void clearExpiredSecrets(@Bind("now") long now);

    /** Keeps expired rows that still count towards the credential-test limit window. */
    @SqlUpdate(
        "DELETE FROM sso_test_login_session WHERE expires_at < :now "
            + "AND (credentials_submitted_at IS NULL OR credentials_submitted_at < :windowStart)")
    void deleteExpired(@Bind("now") long now, @Bind("windowStart") long windowStart);
  }

  class SsoTestLoginSessionRowMapper implements RowMapper<OAuthRecords.SsoTestLoginSession> {
    @Override
    public OAuthRecords.SsoTestLoginSession map(ResultSet rs, StatementContext ctx)
        throws SQLException {
      return new OAuthRecords.SsoTestLoginSession(
          rs.getString("test_session_id"),
          rs.getString("admin_principal"),
          rs.getString("protocol"),
          rs.getString("status"),
          rs.getString("pending_state"),
          rs.getString("result"),
          rs.getLong("expires_at"));
    }
  }

  class McpPendingAuthRequestRowMapper implements RowMapper<OAuthRecords.McpPendingAuthRequest> {
    @Override
    public OAuthRecords.McpPendingAuthRequest map(ResultSet rs, StatementContext ctx)
        throws SQLException {
      String scopesJson = rs.getString("scopes");
      List<String> scopes =
          scopesJson != null
              ? org.openmetadata.schema.utils.JsonUtils.readValue(
                  scopesJson, new com.fasterxml.jackson.core.type.TypeReference<List<String>>() {})
              : List.of();
      return new OAuthRecords.McpPendingAuthRequest(
          rs.getString("auth_request_id"),
          rs.getString("client_id"),
          rs.getString("code_challenge"),
          rs.getString("code_challenge_method"),
          rs.getString("redirect_uri"),
          rs.getString("mcp_state"),
          scopes,
          rs.getString("pac4j_state"),
          rs.getString("pac4j_nonce"),
          rs.getString("pac4j_code_verifier"),
          rs.getLong("expires_at"));
    }
  }
}
