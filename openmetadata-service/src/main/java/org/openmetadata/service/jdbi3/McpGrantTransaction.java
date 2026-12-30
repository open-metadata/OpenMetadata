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

import java.util.function.Function;
import java.util.function.Supplier;
import org.openmetadata.service.Entity;

/** Serializes grant issuance and revocation across servers, on one database connection. */
public class McpGrantTransaction {
  private static final ThreadLocal<OAuthDAOs> CURRENT = new ThreadLocal<>();

  private final Supplier<CollectionDAO> collections;

  public McpGrantTransaction() {
    this(Entity::getCollectionDAO);
  }

  McpGrantTransaction(Supplier<CollectionDAO> collections) {
    this.collections = collections;
  }

  @FunctionalInterface
  public interface Operation<T, E extends Exception> {
    T get() throws E;
  }

  public <T, E extends Exception> T execute(String clientId, Operation<T, E> operation) throws E {
    return collections
        .get()
        .inTransaction(
            dao -> {
              if (dao.oauthClientDAO().lockClient(clientId) == null) {
                throw new IllegalStateException("MCP OAuth client no longer exists");
              }
              CURRENT.set(dao);
              try {
                return operation.get();
              } finally {
                CURRENT.remove();
              }
            });
  }

  /**
   * Ends every MCP grant of a user. Their clients, and those with a sign-in not yet tied to a user,
   * are locked in client ID order first, as issuance locks its client, so a sign-in or refresh in
   * flight either completes before the revoke and is ended, or finds its grant gone. A sign-in that
   * starts after the revoke is a new grant.
   */
  public void revokeUser(final String userName) {
    collections
        .get()
        .useTransaction(
            dao -> {
              dao.mcpConnectionDAO().listClientIdsOfUser(userName).stream()
                  .sorted()
                  .forEach(clientId -> dao.oauthClientDAO().lockClient(clientId));
              dao.oauthRefreshTokenDAO().revokeAllGrantsOfUser(userName);
            });
  }

  /**
   * Ends one user's grant on one client under the lock issuance takes on that client.
   *
   * @throws IllegalStateException when the client does not exist
   */
  public void revokeUserOnClient(final String userName, final String clientId) {
    execute(
        clientId,
        () -> {
          CURRENT.get().mcpConnectionDAO().revokeUserOnClient(clientId, userName);
          return null;
        });
  }

  public static <T> T resolve(Function<OAuthDAOs, T> accessor, T fallback) {
    final OAuthDAOs current = CURRENT.get();
    return current == null ? fallback : accessor.apply(current);
  }
}
