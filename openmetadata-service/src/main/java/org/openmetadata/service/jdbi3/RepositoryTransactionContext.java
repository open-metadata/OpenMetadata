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

import java.util.Objects;
import java.util.function.Supplier;
import org.jdbi.v3.core.transaction.TransactionIsolationLevel;

final class RepositoryTransactionContext {
  private static final ThreadLocal<OpenTransaction> CURRENT = new ThreadLocal<>();

  private RepositoryTransactionContext() {}

  static CollectionDAO currentDAO() {
    final OpenTransaction current = CURRENT.get();
    return current == null ? null : current.dao();
  }

  /**
   * Fails fast when a unit that needs {@code isolation} would join a transaction opened without it:
   * a transaction cannot change its level after its first statement.
   */
  static void requireIsolation(final TransactionIsolationLevel isolation) {
    final OpenTransaction current = CURRENT.get();
    final TransactionIsolationLevel active = current == null ? null : current.isolation();
    if (isolation != null && isolation != active) {
      throw new IllegalStateException(
          "Cannot join an open transaction at isolation "
              + active
              + " from a repository requiring "
              + isolation);
    }
  }

  static CollectionDAO requireCurrentDAO() {
    CollectionDAO currentDAO = currentDAO();
    if (currentDAO == null) {
      throw new IllegalStateException("No repository transaction is active");
    }
    return currentDAO;
  }

  static void runWith(CollectionDAO transactionDAO, Runnable operation) {
    callWith(
        transactionDAO,
        () -> {
          operation.run();
          return null;
        });
  }

  static <R> R callWith(final CollectionDAO transactionDAO, final Supplier<R> operation) {
    return callWith(transactionDAO, null, operation);
  }

  static <R> R callWith(
      final CollectionDAO transactionDAO,
      final TransactionIsolationLevel isolation,
      final Supplier<R> operation) {
    final OpenTransaction previous = CURRENT.get();
    CURRENT.set(new OpenTransaction(Objects.requireNonNull(transactionDAO), isolation));
    try {
      return operation.get();
    } finally {
      restore(previous);
    }
  }

  private static void restore(final OpenTransaction previous) {
    if (previous == null) {
      CURRENT.remove();
    } else {
      CURRENT.set(previous);
    }
  }

  /** {@code isolation} is the level its owner asked for; null is the connection's own. */
  private record OpenTransaction(CollectionDAO dao, TransactionIsolationLevel isolation) {}
}
