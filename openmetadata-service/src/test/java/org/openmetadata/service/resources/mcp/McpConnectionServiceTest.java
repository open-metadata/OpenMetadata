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
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.api.mcp.McpConnection;
import org.openmetadata.schema.api.mcp.McpConnection.ConnectionKind;
import org.openmetadata.schema.api.mcp.McpConnectionList;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.McpConnectionDAO;
import org.openmetadata.service.jdbi3.McpConnectionDAO.CallGroup;
import org.openmetadata.service.jdbi3.McpConnectionDAO.ClientName;
import org.openmetadata.service.jdbi3.McpConnectionDAO.LiveGrant;
import org.openmetadata.service.jdbi3.McpConnectionDAO.UserFacts;
import org.openmetadata.service.jdbi3.McpGrantTransaction;

class McpConnectionServiceTest {
  private static final LiveGrant ALICE_ON_CLAUDE =
      new LiveGrant("alice", "client-1", "Claude", 1_000L, 5_000L);

  @Test
  void anOAuthGrantShowsItsOwnCallsAndAnEndedGrantKeepsItsCallsWithNothingToRevoke() {
    final List<McpConnection> rows =
        McpConnectionService.merge(
            List.of(ALICE_ON_CLAUDE),
            List.of(
                new CallGroup(
                    "alice", "Claude Desktop", "OAuth", "client-1", null, 2_000L, 6_000L, 3),
                new CallGroup("Alice", "VS Code", "OAuth", "client-1", null, 3_000L, 9_000L, 1),
                new CallGroup("alice", "Cursor", "OAuth", "client-ended", null, 400L, 9_500L, 5),
                new CallGroup("alice", "Zed", "OAuth", "client-ended", null, 100L, 800L, 1)));

    assertThat(rows)
        .extracting(
            McpConnection::getClientId,
            McpConnection::getConnectedSince,
            McpConnection::getLastRefreshedAt,
            McpConnection::getLastUsed,
            McpConnection::getCalls)
        .containsExactly(
            tuple("client-ended", 100L, null, 9_500L, 6),
            tuple("client-1", 1_000L, 5_000L, 9_000L, 4));
    assertThat(rows).extracting(McpConnection::getKind).containsOnly(ConnectionKind.O_AUTH);
  }

  @Test
  void anEndedGrantKeepsItsClientsRegisteredNameAndAnUnnamedClientKeepsItsLabel() {
    final McpConnectionDAO connections = mock(McpConnectionDAO.class);
    when(connections.listCallGroups(anyString(), anyString(), anyLong(), anyLong()))
        .thenReturn(
            List.of(
                new CallGroup("alice", "Claude Desktop", "OAuth", "client-1", null, 1L, 30L, 2),
                new CallGroup("alice", "Cursor", "OAuth", "client-gone", null, 1L, 20L, 1),
                new CallGroup("alice", "Zed", "OAuth", "client-unnamed", null, 1L, 10L, 1)));
    when(connections.listClientNames(anyList()))
        .thenReturn(
            List.of(new ClientName("client-1", "Claude"), new ClientName("client-unnamed", null)));
    final CollectionDAO collections = mock(CollectionDAO.class);
    when(collections.mcpConnectionDAO()).thenReturn(connections);

    final List<McpConnection> rows =
        new McpConnectionService(collections, mock(McpGrantTransaction.class))
            .list(0L, 100L, 25, 0)
            .getData();

    assertThat(rows)
        .extracting(McpConnection::getClientId, McpConnection::getClientName)
        .containsExactly(
            tuple("client-1", "Claude"),
            tuple("client-gone", "Cursor"),
            tuple("client-unnamed", "Zed"));
  }

  @Test
  void personalAccessTokenCallsAndABotsCallsAsTheUserGetTheirOwnRows() {
    final McpConnectionDAO connections = mock(McpConnectionDAO.class);
    when(connections.listCallGroups(anyString(), anyString(), anyLong(), anyLong()))
        .thenReturn(
            List.of(
                new CallGroup("bob", "Cursor", "PersonalAccessToken", null, null, 1L, 30L, 7),
                recordedBefore("bob", "Cursor", 1L, 20L, 2),
                new CallGroup("bob", null, "Bot", null, "ingestion-bot", 1L, 10L, 4),
                new CallGroup("bob", "Cursor", "Bot", null, "ingestion-bot", 1L, 5L, 3)));
    when(connections.listUserFacts(anyList(), anyString(), anyString(), anyString(), anyInt()))
        .thenReturn(
            List.of(
                new UserFacts("bob", false, null, true),
                new UserFacts("ingestion-bot", true, "ingestion-bot-entity", false)));
    final CollectionDAO collections = mock(CollectionDAO.class);
    when(collections.mcpConnectionDAO()).thenReturn(connections);

    final List<McpConnection> rows =
        new McpConnectionService(collections, mock(McpGrantTransaction.class))
            .list(0L, 100L, 25, 0)
            .getData();

    assertThat(rows)
        .extracting(
            McpConnection::getUserName,
            McpConnection::getKind,
            McpConnection::getClientName,
            McpConnection::getBotName,
            McpConnection::getCalls,
            McpConnection::getHasPersonalAccessTokens)
        .containsExactly(
            tuple("bob", ConnectionKind.PERSONAL_ACCESS_TOKEN, "Cursor", null, 7, true),
            tuple("bob", ConnectionKind.UNKNOWN, "Cursor", null, 2, true),
            tuple("bob", ConnectionKind.BOT, null, "ingestion-bot-entity", 4, null),
            tuple("bob", ConnectionKind.BOT, "Cursor", "ingestion-bot-entity", 3, null));
  }

  @Test
  void anOAuthRowShowsItsSignInAndLastRefreshButNoCalls() {
    final McpConnection row =
        McpConnectionService.merge(
                List.of(ALICE_ON_CLAUDE),
                List.of(recordedBefore("alice", "Claude Desktop", 2_000L, 9_000L, 4)))
            .stream()
            .filter(connection -> connection.getKind() == ConnectionKind.O_AUTH)
            .findFirst()
            .orElseThrow();

    assertThat(row.getClientName()).isEqualTo("Claude");
    assertThat(row.getConnectedSince()).isEqualTo(1_000L);
    assertThat(row.getLastRefreshedAt()).isEqualTo(5_000L);
    assertThat(row.getLastUsed()).isNull();
    assertThat(row.getCalls()).isNull();
  }

  @Test
  void twoSpellingsOfOneUsersGrantOnAClientAreOneRow() {
    final List<McpConnection> rows =
        McpConnectionService.merge(
            List.of(
                new LiveGrant("Alice", "client-1", "Claude", 3_000L, 4_000L),
                new LiveGrant("alice", "client-1", "Claude", 1_000L, 2_000L)),
            List.of());

    assertThat(rows)
        .extracting(McpConnection::getConnectedSince, McpConnection::getLastRefreshedAt)
        .containsExactly(tuple(1_000L, 4_000L));
  }

  @Test
  void callsOfOneUserAndClientLabelAddUpAcrossSpellings() {
    final McpConnection row =
        McpConnectionService.merge(
                List.of(),
                List.of(
                    recordedBefore("erin", "Zed", 50L, 60L, 2),
                    recordedBefore("Erin", "Zed", 40L, 55L, 1)))
            .getFirst();

    assertThat(row.getConnectedSince()).isEqualTo(40L);
    assertThat(row.getLastUsed()).isEqualTo(60L);
    assertThat(row.getCalls()).isEqualTo(3);
  }

  @Test
  void rowsAreOrderedByWhenTheyWereLastSeenAndPagedWithTheirTotal() {
    final List<McpConnection> rows =
        McpConnectionService.merge(
            List.of(ALICE_ON_CLAUDE, new LiveGrant("bob", "client-2", "Cursor", 1L, 9_000L)),
            List.of(recordedBefore("carol", "VS Code", 1L, 7_000L, 1)));

    final McpConnectionList page = McpConnectionService.page(rows, 2, 1);

    assertThat(page.getPaging().getTotal()).isEqualTo(3);
    assertThat(page.getData())
        .extracting(McpConnection::getUserName)
        .containsExactly("carol", "alice");
    assertThat(McpConnectionService.page(rows, 25, 10).getData()).isEmpty();
  }

  @Test
  void aCallerIsABotRowLinkedToItsOwnBotOrAPersonWithOrWithoutTokens() throws Exception {
    final McpConnectionDAO connections = mock(McpConnectionDAO.class);
    when(connections.listCallGroups(anyString(), anyString(), anyLong(), anyLong()))
        .thenReturn(
            List.of(
                recordedBefore("ingestion-bot", null, 1L, 40L, 1),
                recordedBefore("bob", "Cursor", 1L, 30L, 7),
                recordedBefore("carol", "Cursor", 1L, 20L, 2),
                recordedBefore("gone", "Cursor", 1L, 10L, 1)));
    when(connections.listUserFacts(anyList(), anyString(), anyString(), anyString(), anyInt()))
        .thenReturn(
            List.of(
                new UserFacts("ingestion-bot", true, "ingestion-bot-entity", false),
                new UserFacts("bob", false, null, true),
                new UserFacts("carol", false, null, false)));
    final CollectionDAO collections = mock(CollectionDAO.class);
    when(collections.mcpConnectionDAO()).thenReturn(connections);

    final List<McpConnection> rows =
        new McpConnectionService(collections, mock(McpGrantTransaction.class))
            .list(0L, 100L, 25, 0)
            .getData();

    assertThat(rows)
        .extracting(
            McpConnection::getUserName,
            McpConnection::getKind,
            McpConnection::getBotName,
            McpConnection::getHasPersonalAccessTokens)
        .containsExactly(
            tuple("ingestion-bot", ConnectionKind.BOT, "ingestion-bot-entity", null),
            tuple("bob", ConnectionKind.UNKNOWN, null, true),
            tuple("carol", ConnectionKind.UNKNOWN, null, false),
            tuple("gone", ConnectionKind.UNKNOWN, null, false));
  }

  /** Calls recorded before usage rows named their credential. */
  private static CallGroup recordedBefore(
      final String userName,
      final String clientName,
      final long firstCall,
      final long lastCall,
      final int calls) {
    return new CallGroup(userName, clientName, null, null, null, firstCall, lastCall, calls);
  }
}
