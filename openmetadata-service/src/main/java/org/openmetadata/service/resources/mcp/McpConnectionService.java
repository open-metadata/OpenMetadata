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
import org.openmetadata.schema.entity.app.mcp.McpToolCallUsage.TokenKind;
import org.openmetadata.schema.type.Paging;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.service.Entity;
import org.openmetadata.service.apps.bundles.mcp.McpAppConstants;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.McpConnectionDAO;
import org.openmetadata.service.jdbi3.McpConnectionDAO.CallGroup;
import org.openmetadata.service.jdbi3.McpConnectionDAO.ClientName;
import org.openmetadata.service.jdbi3.McpConnectionDAO.LiveGrant;
import org.openmetadata.service.jdbi3.McpConnectionDAO.UserFacts;
import org.openmetadata.service.jdbi3.McpGrantTransaction;

/**
 * Who reaches MCP, and ending their MCP OAuth grants. OAuth rows come from live grants with the
 * calls they made, and from calls of grants that have ended; other rows from calls grouped by
 * user, client label and credential.
 * ADR:2026-11-12-mcp-registration-policy-and-admin-revocation
 */
public class McpConnectionService {
  private static final Comparator<McpConnection> MOST_RECENT_FIRST =
      Comparator.comparing(McpConnectionService::lastSeen, Comparator.reverseOrder())
          .thenComparing(McpConnection::getUserName)
          .thenComparing(McpConnection::getKind)
          .thenComparing(McpConnectionService::clientOf);
  private static final Map<String, ConnectionKind> KIND_BY_TOKEN =
      Map.of(
          TokenKind.O_AUTH.value(), ConnectionKind.O_AUTH,
          TokenKind.PERSONAL_ACCESS_TOKEN.value(), ConnectionKind.PERSONAL_ACCESS_TOKEN);

  private final CollectionDAO collections;
  private final McpGrantTransaction grants;

  public McpConnectionService() {
    this(Entity.getCollectionDAO(), new McpGrantTransaction());
  }

  McpConnectionService(final CollectionDAO collections, final McpGrantTransaction grants) {
    this.collections = collections;
    this.grants = grants;
  }

  /** A bot's calls as a user keep the client label too, so two clients stay two rows. */
  private record Key(String userName, ConnectionKind kind, String client, String label) {}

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
    nameEndedGrants(page.getData(), connections);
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
   * One row per user and OAuth client with the calls its grant made, and one per user, client label
   * and credential for other calls. Merged in memory: the rows grow with users times clients, not
   * with calls.
   */
  static List<McpConnection> merge(final List<LiveGrant> live, final List<CallGroup> calls) {
    final Map<Key, McpConnection> rows = new LinkedHashMap<>();
    live.stream()
        .map(McpConnectionService::fromGrant)
        .forEach(row -> rows.merge(keyOf(row), row, McpConnectionService::sameGrant));
    // The usage schema does not require a user name; a row without one cannot be shown.
    calls.stream()
        .filter(group -> group.userName() != null)
        .map(McpConnectionService::fromCalls)
        .forEach(row -> addCalls(rows, row));
    final List<McpConnection> merged = new ArrayList<>(rows.values());
    merged.sort(MOST_RECENT_FIRST);
    return merged;
  }

  /**
   * OAuth calls join their live grant. Calls through a grant that has ended stay as an OAuth row
   * with no last refresh, which offers no revoke, until they leave the window.
   */
  private static void addCalls(final Map<Key, McpConnection> rows, final McpConnection row) {
    rows.merge(
        keyOf(row),
        row,
        (kept, calls) -> isLiveGrant(kept) ? withGrantCalls(kept, calls) : sameCaller(kept, calls));
  }

  private static boolean isLiveGrant(final McpConnection row) {
    return row.getLastRefreshedAt() != null;
  }

  private static Key keyOf(final McpConnection row) {
    final String client =
        switch (row.getKind()) {
          case O_AUTH -> row.getClientId();
          case BOT -> row.getBotName();
          default -> row.getClientName();
        };
    final String label = row.getKind() == ConnectionKind.BOT ? row.getClientName() : null;
    return new Key(normalized(row.getUserName()), row.getKind(), client, label);
  }

  /** Two spellings of one user's name on one client: the earliest sign-in, the latest refresh. */
  private static McpConnection sameGrant(final McpConnection kept, final McpConnection other) {
    return kept.withConnectedSince(Math.min(kept.getConnectedSince(), other.getConnectedSince()))
        .withLastRefreshedAt(Math.max(kept.getLastRefreshedAt(), other.getLastRefreshedAt()));
  }

  /** The grant keeps its sign-in time; its calls add their count and last call. */
  private static McpConnection withGrantCalls(
      final McpConnection grant, final McpConnection calls) {
    return grant
        .withLastUsed(
            Math.max(Objects.requireNonNullElse(grant.getLastUsed(), 0L), calls.getLastUsed()))
        .withCalls(Objects.requireNonNullElse(grant.getCalls(), 0) + calls.getCalls());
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

  /**
   * The recorded credential decides the kind. Rows recorded before it, and other tokens, stay
   * Unknown until describeCallers learns whether the user is a bot; a bot's calls as a user keep
   * the bot's user name in botName until describeCallers finds its bot.
   */
  private static McpConnection fromCalls(final CallGroup group) {
    final ConnectionKind kind = kindOf(group);
    return new McpConnection()
        .withUserName(group.userName())
        .withKind(kind)
        .withClientId(kind == ConnectionKind.O_AUTH ? group.oauthClientId() : null)
        .withClientName(group.clientName())
        .withBotName(kind == ConnectionKind.BOT ? group.actingBotUser() : null)
        .withConnectedSince(group.firstCall())
        .withLastUsed(group.lastCall())
        .withCalls(group.calls());
  }

  /** A bot calling as a user uses the bot's token, so the acting bot decides before the token. */
  static ConnectionKind kindOf(final CallGroup group) {
    return group.actingBotUser() != null
        ? ConnectionKind.BOT
        : KIND_BY_TOKEN.getOrDefault(
            Objects.requireNonNullElse(group.tokenKind(), ""), ConnectionKind.UNKNOWN);
  }

  /** For the call rows on the page: bot or person, the bot to link, and token holding. */
  private static void describeCallers(
      final List<McpConnection> rows, final McpConnectionDAO connections) {
    final List<McpConnection> callers =
        rows.stream().filter(row -> row.getKind() != ConnectionKind.O_AUTH).toList();
    final Map<String, UserFacts> facts = factsByName(callers, connections);
    callers.forEach(row -> describe(row, facts.get(normalized(describedUser(row)))));
  }

  /**
   * An ended grant's row has only its calls' client label, so it takes the client's registered
   * name while the client is still registered.
   */
  private static void nameEndedGrants(
      final List<McpConnection> rows, final McpConnectionDAO connections) {
    final List<McpConnection> ended =
        rows.stream()
            .filter(row -> row.getKind() == ConnectionKind.O_AUTH && !isLiveGrant(row))
            .toList();
    final Map<String, String> names =
        connections
            .listClientNames(ended.stream().map(McpConnection::getClientId).distinct().toList())
            .stream()
            // Registration does not require a name; an unnamed client keeps its calls' label.
            .filter(client -> client.clientName() != null)
            .collect(Collectors.toMap(ClientName::clientId, ClientName::clientName, (a, b) -> a));
    ended.forEach(
        row -> row.setClientName(names.getOrDefault(row.getClientId(), row.getClientName())));
  }

  /** A bot's calls as a user are described by the bot's own user. */
  private static String describedUser(final McpConnection row) {
    return row.getKind() == ConnectionKind.BOT ? row.getBotName() : row.getUserName();
  }

  /** Facts per lower-cased user name: one row may keep a spelling the account does not use. */
  private static Map<String, UserFacts> factsByName(
      final List<McpConnection> callers, final McpConnectionDAO connections) {
    return connections
        .listUserFacts(
            callers.stream().map(row -> normalized(describedUser(row))).distinct().toList(),
            TokenType.PERSONAL_ACCESS_TOKEN.value(),
            Entity.USER,
            Entity.BOT,
            Relationship.CONTAINS.ordinal())
        .stream()
        .collect(
            Collectors.toMap(
                fact -> normalized(fact.userName()), Function.identity(), (a, b) -> a));
  }

  /**
   * Before describe, a Bot row is a bot's calls as a user: it links the bot that owns that bot's
   * user. A user that no longer exists stays Unknown, with no token to revoke.
   */
  static void describe(final McpConnection row, final UserFacts facts) {
    switch (row.getKind()) {
      case BOT -> row.setBotName(facts == null ? null : facts.botName());
      case PERSONAL_ACCESS_TOKEN -> row.setHasPersonalAccessTokens(
          facts != null && facts.holdsPersonalAccessTokens());
      default -> describeOtherCaller(row, facts);
    }
  }

  private static void describeOtherCaller(final McpConnection row, final UserFacts facts) {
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

  /** An OAuth row is seen by its last call or its last refresh, whichever came later. */
  private static long lastSeen(final McpConnection row) {
    return Math.max(
        Objects.requireNonNullElse(row.getLastUsed(), 0L),
        Objects.requireNonNullElse(row.getLastRefreshedAt(), 0L));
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
