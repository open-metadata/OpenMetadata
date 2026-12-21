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
package org.openmetadata.service.search;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.openmetadata.service.search.security.DataInsightSnapshotPolicy;
import org.openmetadata.service.search.security.IndexFieldPresence;
import org.openmetadata.service.security.listaccess.RowPredicate;
import org.openmetadata.service.security.listaccess.RowPredicate.And;
import org.openmetadata.service.security.listaccess.RowPredicate.Approx;
import org.openmetadata.service.security.listaccess.RowPredicate.ContextMemoryVisibleTo;
import org.openmetadata.service.security.listaccess.RowPredicate.Not;
import org.openmetadata.service.security.listaccess.RowPredicate.Or;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

/**
 * Engine-neutral search read plan combining row-level access predicates (RBAC, audit-report
 * visibility, context-memory visibility), hidden {@code _source} fields, and whether the row
 * predicate is exact (so exact-count/aggregation operations refuse inexact lower bounds rather than
 * silently undercounting). A read of the Data Insights snapshot copy also carries {@code snapshot},
 * the caller's policy rewritten for that copy, which engines render in place of {@code rows}.
 */
public record ReadPolicy(
    RowPredicate rows,
    Set<String> hiddenFields,
    boolean exact,
    DataInsightSnapshotPolicy.Rewrite snapshot,
    IndexFieldPresence fieldPresence) {
  public static final ReadPolicy UNRESTRICTED = new ReadPolicy(RowPredicate.TRUE, Set.of(), true);

  public ReadPolicy {
    rows = Objects.requireNonNull(rows, "rows");
    hiddenFields = Set.copyOf(Objects.requireNonNull(hiddenFields, "hiddenFields"));
    fieldPresence = fieldPresence == null ? IndexFieldPresence.MAPPED : fieldPresence;
  }

  public ReadPolicy(RowPredicate rows, Set<String> hiddenFields, boolean exact) {
    this(rows, hiddenFields, exact, null, IndexFieldPresence.MAPPED);
  }

  public ReadPolicy(
      RowPredicate rows,
      Set<String> hiddenFields,
      boolean exact,
      DataInsightSnapshotPolicy.Rewrite snapshot) {
    this(rows, hiddenFields, exact, snapshot, IndexFieldPresence.MAPPED);
  }

  /** Whether this policy reads the Data Insights snapshot copy with its own rewrite. */
  public boolean readsSnapshot() {
    return snapshot != null;
  }

  /**
   * Whether this policy carries a caller's audit-report and context-memory visibility. A user
   * policy always does; the unrestricted system policy does not, so request builders keep their
   * org-wide-only memory default for it.
   */
  public boolean appliesCallerVisibility() {
    return !rows.equals(RowPredicate.TRUE);
  }

  /** The context-memory leaf of the row predicate, absent for a system read. */
  public Optional<ContextMemoryVisibleTo> memoryVisibility() {
    return findMemoryLeaf(rows);
  }

  /** The caller this policy was built for, or {@code null} for a system read. */
  public SubjectContext subject() {
    return memoryVisibility().map(ContextMemoryVisibleTo::subject).orElse(null);
  }

  /** The same policy with every context-memory leaf listing memories through {@code anchors}. */
  public ReadPolicy withMemoryListingAnchors(Set<String> anchors) {
    Objects.requireNonNull(anchors, "anchors");
    return new ReadPolicy(withAnchors(rows, anchors), hiddenFields, exact, snapshot, fieldPresence);
  }

  private static Optional<ContextMemoryVisibleTo> findMemoryLeaf(RowPredicate predicate) {
    return switch (predicate) {
      case ContextMemoryVisibleTo memory -> Optional.of(memory);
      case And and -> firstMemoryLeaf(and.all());
      case Or or -> firstMemoryLeaf(or.any());
      case Not not -> findMemoryLeaf(not.negated());
      case Approx approx -> firstMemoryLeaf(List.of(approx.lower(), approx.upper()));
      default -> Optional.empty();
    };
  }

  private static Optional<ContextMemoryVisibleTo> firstMemoryLeaf(List<RowPredicate> predicates) {
    return predicates.stream()
        .map(ReadPolicy::findMemoryLeaf)
        .flatMap(Optional::stream)
        .findFirst();
  }

  private static RowPredicate withAnchors(RowPredicate predicate, Set<String> anchors) {
    return switch (predicate) {
      case ContextMemoryVisibleTo memory -> new ContextMemoryVisibleTo(
          memory.subject(), memory.statuses(), memory.pinnedAnchors(), anchors);
      case And and -> new And(and.all().stream().map(part -> withAnchors(part, anchors)).toList());
      case Or or -> new Or(or.any().stream().map(part -> withAnchors(part, anchors)).toList());
      case Not not -> new Not(withAnchors(not.negated(), anchors));
      case Approx approx -> new Approx(
          withAnchors(approx.lower(), anchors),
          withAnchors(approx.upper(), anchors),
          approx.reason());
      default -> predicate;
    };
  }
}
