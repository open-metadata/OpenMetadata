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
package org.openmetadata.service.search.security;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.openmetadata.service.search.security.DataInsightSnapshotFields.Attribute;
import org.openmetadata.service.search.security.DataInsightSnapshotFields.Availability;
import org.openmetadata.service.search.security.SearchPolicyPushdown.Target;
import org.openmetadata.service.security.listaccess.RowPredicate;
import org.openmetadata.service.security.listaccess.RowPredicate.And;
import org.openmetadata.service.security.listaccess.RowPredicate.Approx;
import org.openmetadata.service.security.listaccess.RowPredicate.ApproxReason;
import org.openmetadata.service.security.listaccess.RowPredicate.AuditReportVisibleTo;
import org.openmetadata.service.security.listaccess.RowPredicate.CertifiedAny;
import org.openmetadata.service.security.listaccess.RowPredicate.Cond;
import org.openmetadata.service.security.listaccess.RowPredicate.Const;
import org.openmetadata.service.security.listaccess.RowPredicate.ContextMemoryVisibleTo;
import org.openmetadata.service.security.listaccess.RowPredicate.ExactDomains;
import org.openmetadata.service.security.listaccess.RowPredicate.InDomains;
import org.openmetadata.service.security.listaccess.RowPredicate.InResources;
import org.openmetadata.service.security.listaccess.RowPredicate.IsAdminUser;
import org.openmetadata.service.security.listaccess.RowPredicate.IsBotUser;
import org.openmetadata.service.security.listaccess.RowPredicate.NoDomain;
import org.openmetadata.service.security.listaccess.RowPredicate.NoOwner;
import org.openmetadata.service.security.listaccess.RowPredicate.Not;
import org.openmetadata.service.security.listaccess.RowPredicate.Or;
import org.openmetadata.service.security.listaccess.RowPredicate.OwnerMatch;
import org.openmetadata.service.security.listaccess.RowPredicate.ReviewedBy;
import org.openmetadata.service.security.listaccess.RowPredicate.ServiceEnvironmentAny;
import org.openmetadata.service.security.listaccess.RowPredicate.ServiceNameAny;
import org.openmetadata.service.security.listaccess.RowPredicate.ServiceTaggedAny;
import org.openmetadata.service.security.listaccess.RowPredicate.ServiceTypeAny;
import org.openmetadata.service.security.listaccess.RowPredicate.TaggedAll;
import org.openmetadata.service.security.listaccess.RowPredicate.TaggedAny;

/**
 * Rewrites a caller's compiled search policy for the Data Insights snapshot copy ({@code
 * di-data-assets-*}). The copy mixes many entity types in one wildcard and holds fewer fields than
 * the live indexes, so the policy is evaluated once per snapshot type: a resource rule becomes a
 * constant, a leaf on an attribute the type lacks decides the same for every row, and a leaf on an
 * attribute the copy does not hold becomes unknown, which excludes the rows and marks the policy
 * inexact. Types that end up with the same predicate share one partition guarded by {@code
 * entityType.keyword}. The data-quality documents the wildcard also reaches are live documents and
 * keep the live rendering
 * (ADR:2026-12-10-data-insights-snapshot-charts-apply-the-callers-search-policy).
 */
public final class DataInsightSnapshotPolicy {
  /**
   * Rows of {@code entityTypes}, rendered with {@code target}. {@code rows} already holds the
   * partition guard.
   */
  public record Partition(Target target, Set<String> entityTypes, RowPredicate rows) {
    public Partition {
      Objects.requireNonNull(target, "target");
      entityTypes = Set.copyOf(entityTypes);
      Objects.requireNonNull(rows, "rows");
    }
  }

  /**
   * The rewritten policy. {@code unrestricted} means no filter at all; otherwise a row is kept when
   * one partition keeps it, and an empty list keeps nothing. {@code exact} is false when some
   * reachable row could not be judged on the copy. No row of {@code excludedIndexes} is kept.
   */
  public record Rewrite(
      boolean unrestricted,
      List<Partition> partitions,
      boolean exact,
      Set<String> excludedIndexes) {
    public static final Rewrite UNRESTRICTED = new Rewrite(true, List.of(), true);
    public static final Rewrite NO_ROWS = new Rewrite(false, List.of(), true);

    public Rewrite {
      partitions = List.copyOf(partitions);
      excludedIndexes = Set.copyOf(excludedIndexes);
    }

    public Rewrite(boolean unrestricted, List<Partition> partitions, boolean exact) {
      this(unrestricted, partitions, exact, Set.of());
    }

    public Rewrite withExact(boolean isExact) {
      return new Rewrite(unrestricted, partitions, isExact, excludedIndexes);
    }

    /**
     * This rewrite with the rows of {@code indexes} left out. Rows the caller may view can be among
     * them, so the result is not exact.
     */
    public Rewrite excluding(Set<String> indexes) {
      return new Rewrite(unrestricted, partitions, false, indexes);
    }

    /** Whether some partition decides a row by its owners. */
    public boolean readsOwners() {
      return partitions.stream().anyMatch(partition -> mentionsOwners(partition.rows()));
    }
  }

  private DataInsightSnapshotPolicy() {}

  /**
   * Partitions {@code rbac} over the snapshot types and the live data-quality types. The result's
   * {@code exact} covers only what this rewrite adds; the caller combines it with the exactness of
   * rendering each partition.
   */
  public static Rewrite rewrite(RowPredicate rbac) {
    Objects.requireNonNull(rbac, "rbac");
    Rewrite rewrite;
    if (RowPredicate.TRUE.equals(rbac)) {
      rewrite = Rewrite.UNRESTRICTED;
    } else {
      List<Partition> partitions = new ArrayList<>(snapshotPartitions(rbac));
      if (!RowPredicate.FALSE.equals(rbac)) {
        partitions.add(
            guarded(Target.ENTITY_INDEX, DataInsightSnapshotFields.LIVE_ALIAS_TYPES, rbac));
      }
      rewrite = new Rewrite(false, partitions, partitions.stream().allMatch(p -> exact(p.rows())));
    }
    return rewrite;
  }

  private static List<Partition> snapshotPartitions(RowPredicate rbac) {
    Map<RowPredicate, Set<String>> typesByPredicate = new LinkedHashMap<>();
    for (String entityType : DataInsightSnapshotFields.snapshotTypes()) {
      RowPredicate evaluated = evaluateForSnapshot(rbac, entityType);
      if (!RowPredicate.FALSE.equals(evaluated)) {
        typesByPredicate.computeIfAbsent(evaluated, key -> new LinkedHashSet<>()).add(entityType);
      }
    }
    List<Partition> partitions = new ArrayList<>();
    typesByPredicate.forEach(
        (rows, types) -> partitions.add(guarded(Target.DI_SNAPSHOT, types, rows)));
    return partitions;
  }

  private static Partition guarded(Target target, Set<String> types, RowPredicate rows) {
    return new Partition(
        target, types, RowPredicate.and(RowPredicate.inResources(Set.copyOf(types)), rows));
  }

  /**
   * {@code rbac} for the snapshot rows of {@code entityType}; for a type in {@link
   * DataInsightSnapshotFields#LEFT_OUT_WHEN_UNJUDGED}, no row when the policy cannot judge it.
   */
  private static RowPredicate evaluateForSnapshot(RowPredicate rbac, String entityType) {
    RowPredicate evaluated = evaluateFor(rbac, entityType);
    return DataInsightSnapshotFields.LEFT_OUT_WHEN_UNJUDGED.contains(entityType)
            && !exact(evaluated)
        ? RowPredicate.FALSE
        : evaluated;
  }

  /** {@code predicate} as it decides the snapshot documents of {@code entityType}. */
  public static RowPredicate evaluateFor(RowPredicate predicate, String entityType) {
    return switch (predicate) {
      case Const constant -> constant;
      case And and -> RowPredicate.and(evaluateAll(and.all(), entityType));
      case Or or -> RowPredicate.or(evaluateAll(or.any(), entityType));
      case Not not -> RowPredicate.not(evaluateFor(not.negated(), entityType));
      case Approx approx -> evaluateApprox(approx, entityType);
      case Cond leaf -> evaluateLeaf(leaf, entityType);
    };
  }

  private static List<RowPredicate> evaluateAll(List<RowPredicate> parts, String entityType) {
    return parts.stream().map(part -> evaluateFor(part, entityType)).toList();
  }

  private static RowPredicate evaluateApprox(Approx approx, String entityType) {
    RowPredicate lower = evaluateFor(approx.lower(), entityType);
    RowPredicate upper = evaluateFor(approx.upper(), entityType);
    return lower.equals(upper) ? lower : new Approx(lower, upper, approx.reason());
  }

  private static RowPredicate evaluateLeaf(Cond leaf, String entityType) {
    return switch (leaf) {
      case InResources resources -> new Const(namesType(resources.resources(), entityType));
      case IsAdminUser ignored -> RowPredicate.FALSE;
      case IsBotUser ignored -> RowPredicate.FALSE;
      case AuditReportVisibleTo ignored -> RowPredicate.TRUE;
      case ContextMemoryVisibleTo ignored -> RowPredicate.TRUE;
      case OwnerMatch owner -> byAttribute(owner, entityType, Attribute.OWNERS);
      case NoOwner noOwner -> byAttribute(noOwner, entityType, Attribute.OWNERS);
      case InDomains domains -> byAttribute(domains, entityType, Attribute.DOMAINS);
      case ExactDomains domains -> byAttribute(domains, entityType, Attribute.DOMAINS);
      case NoDomain noDomain -> byAttribute(noDomain, entityType, Attribute.DOMAINS);
      case TaggedAny tagged -> byAttribute(tagged, entityType, Attribute.TAGS);
      case TaggedAll tagged -> byAttribute(tagged, entityType, Attribute.TAGS);
      case ReviewedBy reviewed -> byAttribute(reviewed, entityType, Attribute.REVIEWERS);
      case CertifiedAny certified -> byAttribute(certified, entityType, Attribute.CERTIFICATION);
      case ServiceTaggedAny service -> byAttribute(service, entityType, Attribute.SERVICE);
      case ServiceNameAny service -> byAttribute(service, entityType, Attribute.SERVICE);
      case ServiceEnvironmentAny service -> byAttribute(service, entityType, Attribute.SERVICE);
      case ServiceTypeAny service -> byAvailability(service, serviceTypeAvailability(entityType));
    };
  }

  private static boolean namesType(Set<String> resources, String entityType) {
    return resources.stream().anyMatch(resource -> resource.equalsIgnoreCase(entityType));
  }

  private static RowPredicate byAttribute(Cond leaf, String entityType, Attribute attribute) {
    return byAvailability(leaf, DataInsightSnapshotFields.availability(entityType, attribute));
  }

  private static RowPredicate byAvailability(Cond leaf, Availability availability) {
    return switch (availability) {
      case SAME -> leaf;
      case ABSENT -> new Const(holdsWithoutTheAttribute(leaf));
      case UNKNOWN -> RowPredicate.unknown(ApproxReason.COPY_LACKS_ATTRIBUTE);
    };
  }

  /** What a leaf decides on a row of a type that has no such attribute at all. */
  private static boolean holdsWithoutTheAttribute(Cond leaf) {
    return leaf instanceof NoOwner
        || leaf instanceof NoDomain
        || (leaf instanceof TaggedAll all && all.tagFqns().isEmpty());
  }

  /**
   * A service-type rule matches {@code serviceType} or the resolved {@code service.id}, so it is
   * judged when both are, and absent only when both are.
   */
  private static Availability serviceTypeAvailability(String entityType) {
    Availability service = DataInsightSnapshotFields.availability(entityType, Attribute.SERVICE);
    Availability serviceType =
        DataInsightSnapshotFields.availability(entityType, Attribute.SERVICE_TYPE);
    Availability combined = Availability.SAME;
    if (service == Availability.UNKNOWN || serviceType == Availability.UNKNOWN) {
      combined = Availability.UNKNOWN;
    } else if (service == Availability.ABSENT && serviceType == Availability.ABSENT) {
      combined = Availability.ABSENT;
    }
    return combined;
  }

  private static boolean exact(RowPredicate predicate) {
    return RowPredicate.exact(predicate);
  }

  private static boolean mentionsOwners(RowPredicate predicate) {
    return switch (predicate) {
      case And and -> and.all().stream().anyMatch(DataInsightSnapshotPolicy::mentionsOwners);
      case Or or -> or.any().stream().anyMatch(DataInsightSnapshotPolicy::mentionsOwners);
      case Not not -> mentionsOwners(not.negated());
      case Approx approx -> mentionsOwners(approx.lower()) || mentionsOwners(approx.upper());
      case Const ignored -> false;
      case Cond leaf -> leaf instanceof OwnerMatch || leaf instanceof NoOwner;
    };
  }
}
