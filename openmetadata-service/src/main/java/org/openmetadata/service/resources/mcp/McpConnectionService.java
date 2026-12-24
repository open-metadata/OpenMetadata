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

import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.NotFoundException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.openmetadata.schema.api.mcp.McpConnection;
import org.openmetadata.schema.api.mcp.McpConnection.ConnectionKind;
import org.openmetadata.schema.api.mcp.McpConnectionList;
import org.openmetadata.schema.auth.TokenType;
import org.openmetadata.schema.entity.app.AppExtension;
import org.openmetadata.schema.type.Paging;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.service.Entity;
import org.openmetadata.service.apps.bundles.mcp.McpAppConstants;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.McpConnectionDAO;
import org.openmetadata.service.jdbi3.McpConnectionDAO.CallGroup;
import org.openmetadata.service.jdbi3.McpConnectionDAO.LiveGrant;
import org.openmetadata.service.jdbi3.McpConnectionDAO.UserFacts;
import org.openmetadata.service.jdbi3.McpGrantTransaction;

/**
 * Who reaches MCP, and ending their MCP OAuth grants. Usage rows do not record the token or OAuth
 * client yet, so calls are not attributed to a grant: OAuth rows come from live grants, other rows
 * from calls grouped by user and client label.
 * ADR:2026-11-12-mcp-registration-policy-and-admin-revocation
 */
public class McpConnectionService {
  private static final Comparator<McpConnection> MOST_RECENT_FIRST =
      Comparator.comparing(McpConnectionService::lastSeen, Comparator.reverseOrder())
          .thenComparing(McpConnection::getUserName)
          .thenComparing(McpConnection::getKind)
          .thenComparing(McpConnectionService::clientOf);

  private final CollectionDAO collections;
  private final McpGrantTransaction grants;

  public McpConnectionService() {
    this(Entity.getCollectionDAO(), new McpGrantTransaction());
  }

  McpConnectionService(final CollectionDAO collections, final McpGrantTransaction grants) {
    this.collections = collections;
    this.grants = grants;
  }

  private record Key(String userName, boolean isOAuth, String client) {}

  /** One page of connections over the window, most recently seen first. */
  public McpConnectionList list(
      final Long startTs, final Long endTs, final int limit, final int offset) {
    final long from = McpUsageResource.resolveStart(startTs);
    final long to = McpUsageResource.resolveEnd(endTs);
    if (from >= to) {
      throw new BadRequestException("startTs must be before endTs");
    }
    final McpConnectionDAO connections = collections.mcpConnectionDAO();
    final McpConnectionList page =
        page(
            merge(
                connections.listLiveGrants(System.currentTimeMillis()),
                callGroups(connections, from, to)),
            limit,
            offset);
    describeCallers(page.getData(), connections);
    return page;
  }

  private static List<CallGroup> callGroups(
      final McpConnectionDAO connections, final long from, final long to) {
    return connections.listCallGroups(
        McpAppConstants.MCP_APP_NAME, AppExtension.ExtensionType.LIMITS.toString(), from, to);
  }

  public void revokeUser(final String userName) {
    grants.revokeUser(userName);
  }

  /** Ends the user's grant on one client, under the same client lock issuance takes. */
  public void revokeUserOnClient(final String userName, final String clientId) {
    try {
      grants.revokeUserOnClient(userName, clientId);
    } catch (IllegalStateException e) {
      throw new NotFoundException("MCP OAuth client not found", e);
    }
  }

  /**
   * One row per user and OAuth client, and one per user and client label for calls. Merged in
   * memory: the rows grow with users times clients, not with calls.
   */
  static List<McpConnection> merge(final List<LiveGrant> live, final List<CallGroup> calls) {
    final Map<Key, McpConnection> rows = new LinkedHashMap<>();
    live.forEach(
        grant ->
            rows.merge(
                new Key(normalized(grant.userName()), true, grant.clientId()),
                fromGrant(grant),
                McpConnectionService::sameGrant));
    // The usage schema does not require a user name; a row without one cannot be shown.
    calls.stream()
        .filter(group -> group.userName() != null)
        .forEach(
            group ->
                rows.merge(
                    new Key(normalized(group.userName()), false, group.clientName()),
                    fromCalls(group),
                    McpConnectionService::sameCaller));
    final List<McpConnection> merged = new ArrayList<>(rows.values());
    merged.sort(MOST_RECENT_FIRST);
    return merged;
  }

  /** Two spellings of one user's name on one client: the earliest sign-in, the latest refresh. */
  private static McpConnection sameGrant(final McpConnection kept, final McpConnection other) {
    return kept.withConnectedSince(Math.min(kept.getConnectedSince(), other.getConnectedSince()))
        .withLastRefreshedAt(Math.max(kept.getLastRefreshedAt(), other.getLastRefreshedAt()));
  }

  private static McpConnection sameCaller(final McpConnection kept, final McpConnection other) {
    return kept.withConnectedSince(Math.min(kept.getConnectedSince(), other.getConnectedSince()))
        .withLastUsed(Math.max(kept.getLastUsed(), other.getLastUsed()))
        .withCalls(kept.getCalls() + other.getCalls());
  }

  private static McpConnection fromGrant(final LiveGrant grant) {
    return new McpConnection()
        .withUserName(grant.userName())
        .withKind(ConnectionKind.O_AUTH)
        .withClientId(grant.clientId())
        .withClientName(grant.clientName())
        .withConnectedSince(grant.signedInAt())
        .withLastRefreshedAt(grant.refreshedAt());
  }

  /** Unknown until describeCallers learns whether the user is a bot. */
  private static McpConnection fromCalls(final CallGroup group) {
    return new McpConnection()
        .withUserName(group.userName())
        .withKind(ConnectionKind.UNKNOWN)
        .withClientName(group.clientName())
        .withConnectedSince(group.firstCall())
        .withLastUsed(group.lastCall())
        .withCalls(group.calls());
  }

  /** For the call rows on the page: bot or person, the bot to link, and token holding. */
  private static void describeCallers(
      final List<McpConnection> rows, final McpConnectionDAO connections) {
    final List<McpConnection> callers =
        rows.stream().filter(row -> row.getKind() != ConnectionKind.O_AUTH).toList();
    final Map<String, UserFacts> facts = factsByName(callers, connections);
    callers.forEach(row -> describe(row, facts.get(normalized(row.getUserName()))));
  }

  /** Facts per lower-cased user name: one row may keep a spelling the account does not use. */
  private static Map<String, UserFacts> factsByName(
      final List<McpConnection> callers, final McpConnectionDAO connections) {
    return connections
        .listUserFacts(
            callers.stream().map(row -> normalized(row.getUserName())).distinct().toList(),
            TokenType.PERSONAL_ACCESS_TOKEN.value(),
            Entity.USER,
            Entity.BOT,
            Relationship.CONTAINS.ordinal())
        .stream()
        .collect(
            Collectors.toMap(
                fact -> normalized(fact.userName()), Function.identity(), (a, b) -> a));
  }

  /** A user that no longer exists stays Unknown, with no token to revoke. */
  static void describe(final McpConnection row, final UserFacts facts) {
    final boolean isBot = facts != null && facts.isBot();
    row.setKind(isBot ? ConnectionKind.BOT : ConnectionKind.UNKNOWN);
    row.setBotName(isBot ? facts.botName() : null);
    row.setHasPersonalAccessTokens(
        isBot ? null : facts != null && facts.holdsPersonalAccessTokens());
  }

  /** Grants written before 2.1 may hold the identity provider's spelling of the name. */
  private static String normalized(final String userName) {
    return userName.toLowerCase(Locale.ROOT);
  }

  private static long lastSeen(final McpConnection row) {
    return Objects.requireNonNullElse(row.getLastUsed(), row.getLastRefreshedAt());
  }

  private static String clientOf(final McpConnection row) {
    return Objects.requireNonNullElse(
        row.getClientId(), Objects.requireNonNullElse(row.getClientName(), ""));
  }

  static McpConnectionList page(
      final List<McpConnection> merged, final int limit, final int offset) {
    final int from = Math.min(offset, merged.size());
    final int to = (int) Math.min((long) from + limit, merged.size());
    return new McpConnectionList()
        .withData(new ArrayList<>(merged.subList(from, to)))
        .withPaging(new Paging().withOffset(offset).withLimit(limit).withTotal(merged.size()));
  }
}
