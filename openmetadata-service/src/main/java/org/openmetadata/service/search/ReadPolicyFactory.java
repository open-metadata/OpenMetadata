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

import jakarta.ws.rs.core.Response;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import org.openmetadata.schema.entity.context.ContextMemoryStatus;
import org.openmetadata.sdk.exception.SearchException;
import org.openmetadata.service.Entity;
import org.openmetadata.service.search.security.ContextMemorySearchVisibility;
import org.openmetadata.service.search.security.DataInsightCopyIndexes;
import org.openmetadata.service.search.security.DataInsightSnapshotPolicy;
import org.openmetadata.service.search.security.FieldVisibility;
import org.openmetadata.service.search.security.IndexFieldPresence;
import org.openmetadata.service.search.security.NonNestedOwnerIndexes;
import org.openmetadata.service.search.security.RBACConditionEvaluator;
import org.openmetadata.service.search.security.RBACConditionEvaluator.CompiledPredicate;
import org.openmetadata.service.security.listaccess.AccessScope;
import org.openmetadata.service.security.listaccess.RowPredicate;
import org.openmetadata.service.security.listaccess.RowPredicate.AuditReportVisibleTo;
import org.openmetadata.service.security.listaccess.RowPredicate.ContextMemoryVisibleTo;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

/**
 * Single translation point turning an {@link AccessScope} and target index into an engine-neutral
 * {@link ReadPolicy}.
 */
public final class ReadPolicyFactory {
  private static final String MIXED_INDEXES_REFUSED =
      "The index expression reaches both the Data Insights snapshot indexes and live indexes, which"
          + " are filtered differently; read them separately";
  private static final String UNRECOGNISED_INDEX_REFUSED =
      "Search access control accepts only entity index names, their aliases and the Data Insights"
          + " snapshot indexes";
  private final RBACConditionEvaluator rbacConditionEvaluator;
  private final FieldVisibility fieldVisibility;
  private final BooleanSupplier accessControlEnabled;
  private final Function<String, NonNestedOwnerIndexes.Found> nonNestedOwnerIndexes;

  public ReadPolicyFactory(
      RBACConditionEvaluator rbacConditionEvaluator, FieldVisibility fieldVisibility) {
    this(rbacConditionEvaluator, fieldVisibility, SearchUtils::isAccessControlEnabled);
  }

  public ReadPolicyFactory(
      RBACConditionEvaluator rbacConditionEvaluator,
      FieldVisibility fieldVisibility,
      BooleanSupplier accessControlEnabled) {
    this(
        rbacConditionEvaluator,
        fieldVisibility,
        accessControlEnabled,
        ReadPolicyFactory::lookUpNonNestedOwnerIndexes);
  }

  /**
   * {@code nonNestedOwnerIndexes} answers, for an index expression, which indexes it reaches map
   * {@code owners} but not as nested.
   */
  public ReadPolicyFactory(
      RBACConditionEvaluator rbacConditionEvaluator,
      FieldVisibility fieldVisibility,
      BooleanSupplier accessControlEnabled,
      Function<String, NonNestedOwnerIndexes.Found> nonNestedOwnerIndexes) {
    this.rbacConditionEvaluator = rbacConditionEvaluator;
    this.fieldVisibility = Objects.requireNonNull(fieldVisibility, "fieldVisibility");
    this.accessControlEnabled =
        Objects.requireNonNull(accessControlEnabled, "accessControlEnabled");
    this.nonNestedOwnerIndexes =
        Objects.requireNonNull(nonNestedOwnerIndexes, "nonNestedOwnerIndexes");
  }

  private static NonNestedOwnerIndexes.Found lookUpNonNestedOwnerIndexes(String index) {
    SearchRepository searchRepository = Entity.getSearchRepository();
    return searchRepository == null
        ? NonNestedOwnerIndexes.Found.NONE
        : searchRepository.getNonNestedOwnerIndexes(index);
  }

  /** A factory over the default {@link FieldVisibility} rules, for managers outside the gateway. */
  public static ReadPolicyFactory withDefaultVisibility(
      RBACConditionEvaluator rbacConditionEvaluator) {
    return new ReadPolicyFactory(rbacConditionEvaluator, FieldVisibility.defaults());
  }

  /**
   * Builds the policy {@code operation} reads under for {@code scope}. A read of the Data Insights
   * snapshot copy gets the copy's own rendering; a filtered read whose indexes mix the copy with
   * live indexes is refused, since no single rendering fits both.
   */
  public ReadPolicy forRead(AccessScope scope, ReadOperation<?> operation) {
    SearchAccessDecision decision =
        operation instanceof ReadOperation.Search search ? search.searchAccessDecision() : null;
    ReadPolicy policy =
        forRead(
            scope,
            operation.index(),
            operation.memoryStatuses(),
            operation.pinnedMemoryAnchors(),
            decision);
    boolean filtered = isFiltered(scope, decision);
    return switch (classify(operation.index())) {
      case NONE -> policy;
      case COPY_ONLY -> forSnapshot(scope, policy, filtered, operation.index());
      case MIXED -> requireUnfiltered(filtered, policy, MIXED_INDEXES_REFUSED);
      case UNRECOGNISED -> requireUnfiltered(filtered, policy, UNRECOGNISED_INDEX_REFUSED);
    };
  }

  private static DataInsightCopyIndexes.Reach classify(String index) {
    SearchRepository searchRepository = Entity.getSearchRepository();
    String clusterAlias = searchRepository == null ? null : searchRepository.getClusterAlias();
    Set<String> liveNames =
        searchRepository == null ? Set.of() : searchRepository.getKnownIndexNames();
    return DataInsightCopyIndexes.reach(index, clusterAlias, liveNames);
  }

  /**
   * The caller's policy rewritten for the snapshot copy. The audit-report and context-memory leaves
   * are left out: the copy holds neither kind of document.
   */
  private ReadPolicy forSnapshot(
      AccessScope scope, ReadPolicy livePolicy, boolean filtered, String index) {
    DataInsightSnapshotPolicy.Rewrite rewrite =
        filtered
            ? withoutNonNestedOwners(snapshotRewrite(((AccessScope.User) scope).subject()), index)
            : DataInsightSnapshotPolicy.Rewrite.UNRESTRICTED;
    return new ReadPolicy(livePolicy.rows(), livePolicy.hiddenFields(), rewrite.exact(), rewrite);
  }

  /**
   * Owner conditions are nested queries, which an index whose {@code owners} is a plain object
   * answers wrongly on one engine and with a failed shard on the other. Rather than depend on
   * either, a rewrite that reads owners leaves such indexes out and is no longer exact, so reads
   * that need exact rows are refused. When they are every index the read reaches, it reads no rows.
   */
  private DataInsightSnapshotPolicy.Rewrite withoutNonNestedOwners(
      DataInsightSnapshotPolicy.Rewrite rewrite, String index) {
    NonNestedOwnerIndexes.Found found =
        rewrite.readsOwners()
            ? nonNestedOwnerIndexes.apply(index)
            : NonNestedOwnerIndexes.Found.NONE;
    DataInsightSnapshotPolicy.Rewrite result = rewrite;
    if (found.everyIndex()) {
      result = DataInsightSnapshotPolicy.Rewrite.NO_ROWS.excluding(found.indexes());
    } else if (!found.indexes().isEmpty()) {
      result = rewrite.excluding(found.indexes());
    }
    return result;
  }

  private static ReadPolicy requireUnfiltered(boolean filtered, ReadPolicy policy, String refusal) {
    if (filtered) {
      throw SearchException.withStatus(Response.Status.FORBIDDEN, refusal);
    }
    return policy;
  }

  /** Whether a read in {@code scope} is filtered by the caller's search policy. */
  public boolean filtersRows(AccessScope scope) {
    return isFiltered(scope, null);
  }

  private boolean isFiltered(AccessScope scope, SearchAccessDecision decision) {
    return scope instanceof AccessScope.User user && appliesRbac(user.subject(), decision);
  }

  private DataInsightSnapshotPolicy.Rewrite snapshotRewrite(SubjectContext subject) {
    DataInsightSnapshotPolicy.Rewrite rewrite =
        rbacConditionEvaluator == null
            ? null
            : rbacConditionEvaluator.compileSnapshotRewrite(subject);
    return rewrite != null ? rewrite : DataInsightSnapshotPolicy.Rewrite.NO_ROWS;
  }

  /** Builds a {@link ReadPolicy} for {@code scope} reading {@code index}. */
  public ReadPolicy forRead(AccessScope scope, String index) {
    return forRead(scope, index, ContextMemorySearchVisibility.SEARCHABLE_STATUSES, List.of());
  }

  /** Builds a {@link ReadPolicy} with explicit context-memory statuses and pinned anchors. */
  public ReadPolicy forRead(
      AccessScope scope,
      String index,
      List<ContextMemoryStatus> memoryStatuses,
      List<String> pinnedAnchors) {
    return forRead(scope, index, memoryStatuses, pinnedAnchors, null);
  }

  private ReadPolicy forRead(
      AccessScope scope,
      String index,
      List<ContextMemoryStatus> memoryStatuses,
      List<String> pinnedAnchors,
      SearchAccessDecision decision) {
    Objects.requireNonNull(scope, "scope");
    return switch (scope) {
      case AccessScope.System ignored -> ReadPolicy.UNRESTRICTED;
      case AccessScope.User user -> buildUserPolicy(
          user.subject(), index, memoryStatuses, pinnedAnchors, decision);
    };
  }

  private ReadPolicy buildUserPolicy(
      SubjectContext subject,
      String index,
      List<ContextMemoryStatus> memoryStatuses,
      List<String> pinnedAnchors,
      SearchAccessDecision decision) {
    Set<String> hiddenFields = fieldVisibility.hiddenFields(AccessScope.forUser(subject), index);
    List<RowPredicate> clauses = new ArrayList<>();
    boolean exact = true;
    IndexFieldPresence fieldPresence = resolveFieldPresence(index);

    if (appliesRbac(subject, decision)) {
      CompiledPredicate rbac = evaluateRbac(subject);
      clauses.add(rbac.predicate());
      exact = rbac.exact();
    }
    clauses.add(auditReportLeaf(subject));
    clauses.add(new ContextMemoryVisibleTo(subject, memoryStatuses, pinnedAnchors, null));
    RowPredicate rows = RowPredicate.and(clauses);
    // Fold field-aware rendering inexactness into ReadPolicy.exact before the search gateway checks
    // it: an owner/domain leaf the target index does not map renders match_none and is inexact, so
    // an exact-count/aggregate read fails closed (forbidden) rather than returning an empty or
    // partial result labelled exact.
    exact = exact && !fieldPresence.referencesUnmappedField(rows);
    return new ReadPolicy(rows, hiddenFields, exact, null, fieldPresence);
  }

  /**
   * Whether the live index expression a read names maps the top-level {@code owners} / {@code
   * domains} fields the RBAC row predicate negates. A directly-named time-series index (e.g.
   * {@code mcpExecution}) resolves to a type whose mapping lacks the field; the common search targets
   * ({@code table}, {@code mcpServer}, the {@code all}/{@code dataAsset} aliases) keep both mapped.
   * An empty or unrecognised index keeps both mapped, so legacy and system reads are unchanged. The
   * Data Insights snapshot path renders its own partitions and does not carry this.
   */
  private IndexFieldPresence resolveFieldPresence(String index) {
    SearchRepository searchRepository = Entity.getSearchRepository();
    List<String> entityTypes =
        searchRepository == null ? List.of() : searchRepository.getEntityTypesForIndex(index);
    return IndexFieldPresence.forEntityTypes(entityTypes);
  }

  private boolean appliesRbac(SubjectContext subject, SearchAccessDecision decision) {
    return !subject.isAdmin()
        && (decision == null
            ? accessControlEnabled.getAsBoolean()
            : decision == SearchAccessDecision.ENFORCED);
  }

  private CompiledPredicate evaluateRbac(SubjectContext subject) {
    CompiledPredicate compiled;
    if (rbacConditionEvaluator == null) {
      compiled = new CompiledPredicate(RowPredicate.FALSE, true);
    } else {
      CompiledPredicate cached = rbacConditionEvaluator.compileCachedPredicate(subject);
      compiled = cached != null ? cached : new CompiledPredicate(RowPredicate.FALSE, true);
    }
    return compiled;
  }

  private static AuditReportVisibleTo auditReportLeaf(SubjectContext subject) {
    UUID requesterId = subject.user() != null ? subject.user().getId() : null;
    return new AuditReportVisibleTo(requesterId, subject.isAdmin());
  }
}
