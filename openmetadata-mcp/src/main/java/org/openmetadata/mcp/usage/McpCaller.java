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

package org.openmetadata.mcp.usage;

import com.auth0.jwt.JWT;
import com.auth0.jwt.exceptions.JWTDecodeException;
import com.auth0.jwt.interfaces.DecodedJWT;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.openmetadata.schema.auth.ServiceTokenType;
import org.openmetadata.schema.entity.app.mcp.McpToolCallUsage.TokenKind;
import org.openmetadata.service.security.jwt.JWTTokenGenerator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Who made a tool call and with which credential, as its usage row records it.
 * ADR:2026-11-12-mcp-registration-policy-and-admin-revocation
 */
public record McpCaller(
    String userName,
    String clientName,
    TokenKind tokenKind,
    String oauthClientId,
    String actingBotUser) {
  private static final Logger LOG = LoggerFactory.getLogger(McpCaller.class);
  private static final Map<String, TokenKind> KIND_BY_TOKEN_TYPE =
      Map.of(
          ServiceTokenType.BOT.value(), TokenKind.BOT,
          ServiceTokenType.PERSONAL_ACCESS.value(), TokenKind.PERSONAL_ACCESS_TOKEN);

  /** Reads the credential from the token JwtFilter has already verified for this call. */
  public static McpCaller of(
      final String userName,
      final String clientName,
      final String token,
      final String actingBotUser) {
    final Optional<DecodedJWT> jwt = decoded(token);
    final String clientId =
        jwt.map(t -> t.getClaim(JWTTokenGenerator.CLIENT_ID_CLAIM).asString()).orElse(null);
    final String tokenType =
        jwt.map(t -> t.getClaim(JWTTokenGenerator.TOKEN_TYPE).asString()).orElse(null);
    final TokenKind kind = kindOf(tokenType, clientId);
    return new McpCaller(
        userName, clientName, kind, kind == TokenKind.O_AUTH ? clientId : null, actingBotUser);
  }

  /** Recording never fails the call it records, so a token that is not a JWT counts as Other. */
  private static Optional<DecodedJWT> decoded(final String token) {
    Optional<DecodedJWT> jwt;
    try {
      jwt = Optional.of(JWT.decode(token));
    } catch (JWTDecodeException e) {
      LOG.debug("MCP caller token is not a JWT, recording its kind as Other: {}", e.getMessage());
      jwt = Optional.empty();
    }
    return jwt;
  }

  /** Only an MCP client's sign-in issues a user token that names its client. */
  static TokenKind kindOf(final String tokenType, final String clientId) {
    final boolean isOAuth = ServiceTokenType.OM_USER.value().equals(tokenType) && clientId != null;
    return isOAuth
        ? TokenKind.O_AUTH
        : KIND_BY_TOKEN_TYPE.getOrDefault(
            Objects.requireNonNullElse(tokenType, ""), TokenKind.OTHER);
  }
}
