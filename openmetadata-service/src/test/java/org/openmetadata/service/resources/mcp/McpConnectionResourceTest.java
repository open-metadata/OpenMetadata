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

package org.openmetadata.service.resources.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.core.SecurityContext;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.api.mcp.McpConnection;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.McpConnectionDAO;
import org.openmetadata.service.jdbi3.McpGrantTransaction;
import org.openmetadata.service.security.AuthorizationException;
import org.openmetadata.service.security.Authorizer;

/** What the per-client revoke deletes is McpGrantRevocationSqlIT's, against real databases. */
class McpConnectionResourceTest {
  private final SecurityContext context = mock(SecurityContext.class);
  private final McpConnectionDAO connections = mock(McpConnectionDAO.class);
  private final McpGrantTransaction transaction = mock(McpGrantTransaction.class);
  private McpConnectionResource resource;

  @BeforeEach
  void setUp() {
    CollectionDAO collections = mock(CollectionDAO.class);
    when(collections.mcpConnectionDAO()).thenReturn(connections);
    when(context.getUserPrincipal()).thenReturn(() -> "admin");
    doThrow(new IllegalStateException("MCP OAuth client no longer exists"))
        .when(transaction)
        .revokeUserOnClient("alice", "missing");
    resource =
        new McpConnectionResource(
            mock(Authorizer.class), new McpConnectionService(collections, transaction));
  }

  @Test
  void onlyAnAdminCanListOrRevoke() {
    Authorizer authorizer = mock(Authorizer.class);
    McpConnectionService service = mock(McpConnectionService.class);
    doThrow(new AuthorizationException("forbidden")).when(authorizer).authorizeAdmin(context);
    McpConnectionResource forbidden = new McpConnectionResource(authorizer, service);

    assertThatThrownBy(() -> forbidden.list(context, null, null, 25, 0))
        .isInstanceOf(AuthorizationException.class);
    assertThatThrownBy(() -> forbidden.revokeUser(context, "alice"))
        .isInstanceOf(AuthorizationException.class);
    assertThatThrownBy(() -> forbidden.revokeUserOnClient(context, "alice", "client-1"))
        .isInstanceOf(AuthorizationException.class);
    verifyNoInteractions(service);
  }

  @Test
  void aWindowThatEndsBeforeItStartsIsRejected() {
    assertThatThrownBy(() -> resource.list(context, 10L, 10L, 25, 0))
        .isInstanceOf(BadRequestException.class);
    verifyNoInteractions(connections);
  }

  @Test
  void listsTheWindowAskedFor() {
    when(connections.listLiveGrants(anyLong()))
        .thenReturn(List.of(new McpConnectionDAO.LiveGrant("alice", "client-1", "Claude", 1, 2)));

    var page = resource.list(context, 100L, 200L, 25, 0);

    assertThat(page.getData()).extracting(McpConnection::getUserName).containsExactly("alice");
    verify(connections).listCallGroups(anyString(), eq("limits"), eq(100L), eq(200L));
  }

  @Test
  void revokingOnAnUnknownClientIsNotFoundAndOnAKnownOneIsNoContent() {
    assertThatThrownBy(() -> resource.revokeUserOnClient(context, "alice", "missing"))
        .isInstanceOf(NotFoundException.class);
    assertThat(resource.revokeUserOnClient(context, "alice", "client-1").getStatus())
        .isEqualTo(204);
    assertThat(resource.revokeUser(context, "alice").getStatus()).isEqualTo(204);
  }
}
