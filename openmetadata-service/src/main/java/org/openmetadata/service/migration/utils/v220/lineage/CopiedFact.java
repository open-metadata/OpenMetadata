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

package org.openmetadata.service.migration.utils.v220.lineage;

import java.util.Comparator;
import java.util.Objects;
import java.util.SortedSet;

/** One stored reason for an edge, as the relationship row states it and as the new tables hold it. */
record CopiedFact(
    Key key, long createdAt, long lastSeenAt, Payload payload, SortedSet<Mapping> mappings) {

  /** How far a stored edge may lag behind its row: unchanged lineage moves it once an hour. */
  static final long LAST_SEEN_LAG_MS = 60 * 60 * 1000L;

  /** {@code viaId} is empty for an edge that runs through no pipeline. */
  record Key(String fromId, String toId, String viaId, int source) {
    Pair pair() {
      return new Pair(fromId, toId);
    }

    /** A row says Manual for a person's edge and a bot's alike, so either code stands for it. */
    boolean names(final Key other) {
      return pair().equals(other.pair())
          && viaId.equals(other.viaId)
          && SourceCodes.shownAs(source) == SourceCodes.shownAs(other.source);
    }
  }

  record Pair(String fromId, String toId) {}

  record Payload(
      String sql, String description, String tempTables, String createdBy, String updatedBy) {
    /** Whoever sent the edge last may differ while an unchanged edge waits for its hourly write. */
    boolean matches(final Payload stored) {
      return Objects.equals(sql, stored.sql)
          && Objects.equals(description, stored.description)
          && Objects.equals(tempTables, stored.tempTables)
          && (createdBy == null || createdBy.equals(stored.createdBy));
    }
  }

  /** {@code function(from) -> to}. */
  record Mapping(ColumnName to, String function, SortedSet<ColumnName> from)
      implements Comparable<Mapping> {
    private static final Comparator<Mapping> ORDER =
        Comparator.comparing(Mapping::to)
            .thenComparing(Mapping::function, Comparator.nullsFirst(Comparator.naturalOrder()))
            .thenComparing(mapping -> mapping.from().toString());

    @Override
    public int compareTo(final Mapping other) {
      return ORDER.compare(this, other);
    }
  }

  /** {@code whole} marks a name kept in full because it is not inside the asset. */
  record ColumnName(String name, boolean whole) implements Comparable<ColumnName> {
    @Override
    public int compareTo(final ColumnName other) {
      return Comparator.comparing(ColumnName::name)
          .thenComparing(ColumnName::whole)
          .compare(this, other);
    }
  }

  /** Whether {@code stored} says what this row says. A row without times says nothing of them. */
  boolean matches(final CopiedFact stored) {
    return key.names(stored.key)
        && (createdAt == 0 || createdAt == stored.createdAt)
        && (lastSeenAt == 0 || Math.abs(lastSeenAt - stored.lastSeenAt) < LAST_SEEN_LAG_MS)
        && payload.matches(stored.payload)
        && mappings.equals(stored.mappings);
  }
}
