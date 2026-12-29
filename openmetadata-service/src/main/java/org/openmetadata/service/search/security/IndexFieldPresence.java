/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
package org.openmetadata.service.search.security;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import java.util.Collection;
import java.util.Set;
import org.openmetadata.service.Entity;
import org.openmetadata.service.security.listaccess.RowPredicate;
import org.openmetadata.service.security.listaccess.RowPredicate.And;
import org.openmetadata.service.security.listaccess.RowPredicate.AnyTeamOwner;
import org.openmetadata.service.security.listaccess.RowPredicate.Approx;
import org.openmetadata.service.security.listaccess.RowPredicate.Cond;
import org.openmetadata.service.security.listaccess.RowPredicate.Const;
import org.openmetadata.service.security.listaccess.RowPredicate.ExactDomains;
import org.openmetadata.service.security.listaccess.RowPredicate.InDomains;
import org.openmetadata.service.security.listaccess.RowPredicate.NoDomain;
import org.openmetadata.service.security.listaccess.RowPredicate.NoOwner;
import org.openmetadata.service.security.listaccess.RowPredicate.Not;
import org.openmetadata.service.security.listaccess.RowPredicate.Or;
import org.openmetadata.service.security.listaccess.RowPredicate.OwnedBy;
import org.openmetadata.service.security.listaccess.RowPredicate.OwnerTeamWithin;
import org.openmetadata.service.security.listaccess.RowPredicate.OwnerUnderTeams;

/**
 * Whether the search index(es) a read reaches map the top-level {@code owners} and {@code domains}
 * fields that the RBAC row predicate negates.
 *
 * <p>{@code SearchPolicyPushdown} renders {@link NoOwner} / {@link NoDomain} (and the positive
 * owner/domain leaves under {@code Not(...)}) by negating an {@code exists}/nested query over those
 * fields. On an index that does not map the field, the inner query matches nothing and the negation
 * matches every document, so the pushed-down filter (the sole access-control filter of a search,
 * aggregate or export read) would leak every row of that index. To fail closed instead, the pushdown
 * asks this type whether the target index provably lacks the field, and renders {@code match_none}
 * for the affected leaves.
 *
 * <p>The user index maps no {@code owners} field either, but its documents carry {@code entityType}
 * and an {@code id.keyword}, which the owner leaves branch on directly; it is therefore not listed
 * here. The Data Insights snapshot copy maps {@code owners} (nested) and {@code domains}; a snapshot
 * read renders each partition on its own target and never reaches this type with {@code false}.
 *
 * <p>Keep the two sets in sync with the shipped mappings under
 * {@code openmetadata-spec/src/main/resources/elasticsearch/en/}; {@code
 * IndexFieldPresenceMappingGuardTest} enforces both directions of that drift.
 */
public record IndexFieldPresence(boolean ownersMapped, boolean domainsMapped) {
  /** Every field the RBAC leaves negate is mapped. */
  public static final IndexFieldPresence MAPPED = new IndexFieldPresence(true, true);

  /**
   * Entity types whose live search index maps no top-level {@code owners} field. The test-case
   * result and resolution status indices carry owners only nested under {@code testCase}; the MCP
   * execution index carries them only under {@code server}.
   */
  private static final Set<String> NO_TOP_LEVEL_OWNERS =
      Set.of(Entity.MCP_EXECUTION, Entity.TEST_CASE_RESULT, Entity.TEST_CASE_RESOLUTION_STATUS);

  /**
   * Entity types whose live search index maps no top-level {@code domains} field. The MCP
   * execution index carries only a singular {@code domain}.
   */
  private static final Set<String> NO_TOP_LEVEL_DOMAINS = Set.of(Entity.MCP_EXECUTION);

  public static IndexFieldPresence of(boolean ownersMapped, boolean domainsMapped) {
    return ownersMapped && domainsMapped
        ? MAPPED
        : new IndexFieldPresence(ownersMapped, domainsMapped);
  }

  /** Entity types the registry treats as mapping no top-level {@code owners}. */
  static Set<String> noTopLevelOwnersTypes() {
    return NO_TOP_LEVEL_OWNERS;
  }

  /** Entity types the registry treats as mapping no top-level {@code domains}. */
  static Set<String> noTopLevelDomainsTypes() {
    return NO_TOP_LEVEL_DOMAINS;
  }

  /**
   * Field presence for a read that reaches {@code entityTypes}. An empty set (the index could not be
   * resolved, or the read names nothing the server manages) keeps both fields mapped, so legacy
   * paths and unrecognised index expressions keep their current rendering rather than refusing.
   */
  public static IndexFieldPresence forEntityTypes(Collection<String> entityTypes) {
    boolean empty = nullOrEmpty(entityTypes);
    boolean ownersMapped = empty || entityTypes.stream().noneMatch(NO_TOP_LEVEL_OWNERS::contains);
    boolean domainsMapped = empty || entityTypes.stream().noneMatch(NO_TOP_LEVEL_DOMAINS::contains);
    return of(ownersMapped, domainsMapped);
  }

  /**
   * Whether {@code leaf} reads a top-level {@code owners} / {@code domains} field this presence marks
   * unmapped on the target index, so it cannot be answered and must fail closed.
   */
  boolean isUnmappedLeaf(Cond leaf) {
    return (!ownersMapped && readsOwnersField(leaf)) || (!domainsMapped && readsDomainsField(leaf));
  }

  private static boolean readsOwnersField(Cond leaf) {
    return leaf instanceof OwnedBy
        || leaf instanceof OwnerTeamWithin
        || leaf instanceof AnyTeamOwner
        || leaf instanceof OwnerUnderTeams
        || leaf instanceof NoOwner;
  }

  private static boolean readsDomainsField(Cond leaf) {
    return leaf instanceof InDomains || leaf instanceof ExactDomains || leaf instanceof NoDomain;
  }

  /**
   * Whether {@code predicate} references any owner/domain leaf whose field this presence marks
   * unmapped, so the rendered plan (and the {@link
   * org.openmetadata.service.search.ReadPolicy#exact()} flag that mirrors it) is inexact. Used at
   * policy-build time to fold field-aware inexactness into {@code ReadPolicy.exact} before the
   * search gateway checks it; matches the render-time marking in {@code SearchPolicyPushdown}.
   */
  public boolean referencesUnmappedField(RowPredicate predicate) {
    return switch (predicate) {
      case Cond leaf -> isUnmappedLeaf(leaf);
      case And and -> and.all().stream().anyMatch(this::referencesUnmappedField);
      case Or or -> or.any().stream().anyMatch(this::referencesUnmappedField);
      case Not not -> referencesUnmappedField(not.negated());
      case Approx approx -> referencesUnmappedField(approx.lower())
          || referencesUnmappedField(approx.upper());
      case Const ignored -> false;
    };
  }
}
