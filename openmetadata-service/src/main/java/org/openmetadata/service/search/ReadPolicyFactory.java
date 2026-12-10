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

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.openmetadata.schema.entity.context.ContextMemoryStatus;
import org.openmetadata.service.search.security.ContextMemorySearchVisibility;
import org.openmetadata.service.search.security.FieldVisibility;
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
  private final RBACConditionEvaluator rbacConditionEvaluator;
  private final FieldVisibility fieldVisibility;
  private final BooleanSupplier accessControlEnabled;

  public ReadPolicyFactory(
      RBACConditionEvaluator rbacConditionEvaluator, FieldVisibility fieldVisibility) {
    this(rbacConditionEvaluator, fieldVisibility, SearchUtils::isAccessControlEnabled);
  }

  public ReadPolicyFactory(
      RBACConditionEvaluator rbacConditionEvaluator,
      FieldVisibility fieldVisibility,
      BooleanSupplier accessControlEnabled) {
    this.rbacConditionEvaluator = rbacConditionEvaluator;
    this.fieldVisibility = Objects.requireNonNull(fieldVisibility, "fieldVisibility");
    this.accessControlEnabled =
        Objects.requireNonNull(accessControlEnabled, "accessControlEnabled");
  }

  /** A factory over the default {@link FieldVisibility} rules, for managers outside the gateway. */
  public static ReadPolicyFactory withDefaultVisibility(
      RBACConditionEvaluator rbacConditionEvaluator) {
    return new ReadPolicyFactory(rbacConditionEvaluator, FieldVisibility.defaults());
  }

  /** Builds the policy {@code operation} reads under for {@code scope}. */
  public ReadPolicy forRead(AccessScope scope, ReadOperation<?> operation) {
    SearchAccessDecision decision =
        operation instanceof ReadOperation.Search search ? search.searchAccessDecision() : null;
    return forRead(
        scope,
        operation.index(),
        operation.memoryStatuses(),
        operation.pinnedMemoryAnchors(),
        decision);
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

    if (!subject.isAdmin()
        && (decision == null
            ? accessControlEnabled.getAsBoolean()
            : decision == SearchAccessDecision.ENFORCED)) {
      CompiledPredicate rbac = evaluateRbac(subject);
      clauses.add(rbac.predicate());
      exact = rbac.exact();
    }
    clauses.add(auditReportLeaf(subject));
    clauses.add(new ContextMemoryVisibleTo(subject, memoryStatuses, pinnedAnchors, null));
    return new ReadPolicy(RowPredicate.and(clauses), hiddenFields, exact);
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
