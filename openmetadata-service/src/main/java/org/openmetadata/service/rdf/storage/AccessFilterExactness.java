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

package org.openmetadata.service.rdf.storage;

import java.util.function.Supplier;
import org.openmetadata.service.rdf.KnowledgeGraphAccess;
import org.openmetadata.service.security.listaccess.AccessScope;

/**
 * Tells a caller that reports completeness whether the access filter of the graph read it ran was
 * exact, without changing what the read methods return. The store reports each request it got an
 * answer to, on the thread that asked for it; {@link #observe} collects those reports.
 *
 * <p>A read under an access filter that nothing reported is not exact: a missing report never
 * turns into a complete answer. A read without an access filter is exact without a report
 * (ADR:2026-12-22-graph-reads-say-when-the-access-filter-may-hide-rows).
 */
public final class AccessFilterExactness {
  private static final ThreadLocal<AccessFilterExactness> OBSERVED = new ThreadLocal<>();

  private boolean reported;
  private boolean exact = true;

  private AccessFilterExactness() {}

  /**
   * Runs {@code read} on this thread and returns its body with whether every graph request it made
   * for {@code scope} had an exact access filter. Observations do not nest.
   */
  public static SparqlReadResult observe(final AccessScope scope, final Supplier<String> read) {
    if (OBSERVED.get() != null) {
      throw new IllegalStateException("A graph read is already observed on this thread");
    }
    final boolean filtered = KnowledgeGraphAccess.filtersFor(scope);
    final AccessFilterExactness observed = new AccessFilterExactness();
    OBSERVED.set(observed);
    try {
      final String body = read.get();
      return new SparqlReadResult(body, observed.exact && (observed.reported || !filtered));
    } finally {
      OBSERVED.remove();
    }
  }

  /** Called by a store once per answered request; does nothing when no caller is observing. */
  public static void report(final boolean exact) {
    final AccessFilterExactness observed = OBSERVED.get();
    if (observed != null) {
      observed.reported = true;
      observed.exact &= exact;
    }
  }
}
