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
package org.openmetadata.service.projection;

import java.util.List;
import java.util.function.BiFunction;
import java.util.stream.Collectors;
import org.jdbi.v3.core.Handle;
import org.openmetadata.service.jdbi3.locator.ConnectionType;

/**
 * Lets a writing transaction's statements read its own snapshot rows without blocking other
 * writers. On MySQL under REPEATABLE READ, a DML statement that reads a snapshot table by mutation
 * takes shared next-key locks on that index, and the lock on its first row covers the gap where a
 * concurrent writer with a lower mutation id appends its own snapshot rows: two writes of
 * unrelated rows then wait on each other's journal rows. On MySQL the statement instead reads
 * the rows by primary key, one page of ids at a time, found by a plain read that locks nothing;
 * a point read of a unique key locks only the record. PostgreSQL takes no gap locks and runs the
 * statement once.
 */
final class OwnSnapshotRows {
  static final String MUTATION = "projectionMutationId";
  private static final int PAGE = 500;

  private OwnSnapshotRows() {}

  /**
   * Runs {@code statement} with the table reference and predicate that select this mutation's
   * rows of {@code table} (bind {@link #MUTATION}), once per page on MySQL, and returns the sum of
   * what it returned. Rows the statement itself adds to {@code table} are not read again.
   */
  static int apply(
      final Handle handle,
      final ConnectionType dialect,
      final String table,
      final String alias,
      final long mutationId,
      final BiFunction<String, String, Integer> statement) {
    final String owned = alias + ".mutationId = :" + MUTATION;
    if (dialect != ConnectionType.MYSQL) {
      return statement.apply(table + " " + alias, owned);
    }
    final long ceiling =
        handle
            .createQuery("SELECT COALESCE(MAX(id), 0) FROM " + table + " WHERE mutationId = :id")
            .bind("id", mutationId)
            .mapTo(Long.class)
            .one();
    int changed = 0;
    long after = 0;
    List<Long> page;
    do {
      page =
          handle
              .createQuery(
                  "SELECT id FROM "
                      + table
                      + " WHERE mutationId = :id AND id > :after AND id <= :ceiling"
                      + " ORDER BY id LIMIT "
                      + PAGE)
              .bind("id", mutationId)
              .bind("after", after)
              .bind("ceiling", ceiling)
              .mapTo(Long.class)
              .list();
      if (!page.isEmpty()) {
        final String ids = page.stream().map(String::valueOf).collect(Collectors.joining(", "));
        changed =
            Math.addExact(
                changed,
                statement.apply(
                    table + " " + alias + " FORCE INDEX (PRIMARY)",
                    owned + " AND " + alias + ".id IN (" + ids + ")"));
        after = page.getLast();
      }
    } while (page.size() == PAGE);
    return changed;
  }
}
