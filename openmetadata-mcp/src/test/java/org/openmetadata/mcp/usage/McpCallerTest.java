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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import com.auth0.jwt.JWT;
import com.auth0.jwt.JWTCreator;
import com.auth0.jwt.algorithms.Algorithm;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.auth.ServiceTokenType;
import org.openmetadata.schema.entity.app.mcp.McpToolCallUsage.TokenKind;
import org.openmetadata.service.security.jwt.JWTTokenGenerator;

class McpCallerTest {
  private static final Algorithm SIGNER = Algorithm.HMAC256("mcp-caller-test");

  @Test
  void theTokenDecidesTheKindAndOnlyAnOAuthTokenKeepsItsClient() {
    final Stream<McpCaller> callers =
        Stream.of(
                token(ServiceTokenType.OM_USER, "client-1"),
                token(ServiceTokenType.OM_USER, null),
                token(ServiceTokenType.PERSONAL_ACCESS, null),
                token(ServiceTokenType.BOT, "client-1"),
                token(null, null),
                "not-a-jwt")
            .map(token -> McpCaller.of("alice", "Claude Desktop", token, null));

    assertThat(callers)
        .extracting(McpCaller::tokenKind, McpCaller::oauthClientId)
        .containsExactly(
            tuple(TokenKind.O_AUTH, "client-1"),
            tuple(TokenKind.OTHER, null),
            tuple(TokenKind.PERSONAL_ACCESS_TOKEN, null),
            tuple(TokenKind.BOT, null),
            tuple(TokenKind.OTHER, null),
            tuple(TokenKind.OTHER, null));
  }

  @Test
  void aBotCallingAsAUserKeepsBothNames() {
    final McpCaller caller =
        McpCaller.of("alice", null, token(ServiceTokenType.BOT, null), "ingestion-bot");

    assertThat(caller)
        .extracting(McpCaller::userName, McpCaller::tokenKind, McpCaller::actingBotUser)
        .containsExactly("alice", TokenKind.BOT, "ingestion-bot");
  }

  private static String token(final ServiceTokenType tokenType, final String clientId) {
    final JWTCreator.Builder builder = JWT.create().withSubject("alice");
    if (tokenType != null) {
      builder.withClaim(JWTTokenGenerator.TOKEN_TYPE, tokenType.value());
    }
    if (clientId != null) {
      builder.withClaim(JWTTokenGenerator.CLIENT_ID_CLAIM, clientId);
    }
    return builder.sign(SIGNER);
  }
}
