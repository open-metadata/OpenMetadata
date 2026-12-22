package org.openmetadata.service.security.listaccess;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.openmetadata.schema.entity.context.ContextMemoryStatus;
import org.openmetadata.service.security.listaccess.TeamTree.TeamMembers;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

/**
 * A condition on the rows of one listed entity type. Each leaf reads a row's effective value, with
 * inheritance applied, as {@code authorize} reads it. {@link RowFilterCompiler} builds it from the
 * caller's policies and {@link SqlRowFilterRenderer} turns it into a WHERE fragment
 * (ADR:2026-11-13-a-listing-filters-its-rows-in-sql-compiled-from-the-callers-policies).
 */
public sealed interface RowPredicate {
  RowPredicate TRUE = new Const(true);
  RowPredicate FALSE = new Const(false);

  record And(List<RowPredicate> all) implements RowPredicate {
    public And {
      all = List.copyOf(all);
    }
  }

  record Or(List<RowPredicate> any) implements RowPredicate {
    public Or {
      any = List.copyOf(any);
    }
  }

  record Not(RowPredicate negated) implements RowPredicate {}

  /** Exists while compiling. {@link RowFilter#of} turns a constant plan into all rows or none. */
  record Const(boolean value) implements RowPredicate {}

  /**
   * A condition SQL cannot decide exactly: {@code lower} implies it, and it implies {@code upper}.
   * The renderer picks the bound that keeps the SQL a superset of the readable rows, and the per-row
   * check decides the rest.
   */
  record Approx(RowPredicate lower, RowPredicate upper, ApproxReason reason)
      implements RowPredicate {}

  enum ApproxReason {
    UNTRANSLATED_CONDITION,
    TYPE_NOT_COVERED,
    TAGS,
    TEAM_SET_TOO_LARGE,
    /** The rows are a stored copy that does not hold the attribute the condition reads. */
    COPY_LACKS_ATTRIBUTE
  }

  /** A condition on one effective value of the row. */
  sealed interface Cond extends RowPredicate
      permits OwnerMatch,
          NoOwner,
          InDomains,
          ExactDomains,
          NoDomain,
          TaggedAny,
          TaggedAll,
          ReviewedBy,
          CertifiedAny,
          ServiceTaggedAny,
          ServiceTypeAny,
          ServiceEnvironmentAny,
          ServiceNameAny,
          InResources,
          IsAdminUser,
          IsBotUser,
          AuditReportVisibleTo,
          ContextMemoryVisibleTo {}

  /** The row has an owner that the condition accepts. */
  sealed interface OwnerMatch extends Cond
      permits OwnedBy, OwnerTeamWithin, AnyTeamOwner, OwnerUnderTeams {}

  /** An owner of the row, user or team, is one of {@code owners}. */
  record OwnedBy(Set<UUID> owners) implements OwnerMatch {
    public OwnedBy {
      owners = nonEmpty(owners, "owners");
    }
  }

  record NoOwner() implements Cond {}

  /**
   * A team owner of the row is one of {@code teams}. It selects the rows whose owning team brings
   * its deny rules to the caller, and a user owner never brings any.
   */
  record OwnerTeamWithin(Set<UUID> teams) implements OwnerMatch {
    public OwnerTeamWithin {
      teams = nonEmpty(teams, "teams");
    }
  }

  /**
   * Any live team owns the row. Used as the exact predicate for an {@code Organization}-attached
   * owning-team deny (every team sits under {@code Organization}) and as the upper bound when a
   * team subtree exceeds {@link TeamPolicySnapshot#MAX_SUBTREE_TEAMS}.
   */
  record AnyTeamOwner() implements OwnerMatch {}

  /**
   * A team owner of the row is one of {@code teams}, or a user owner is a member of one. That is the
   * row half of {@code matchTeam()}, which counts both. Non-SQL pushdown engines also receive the
   * bounded set of live member user ids when {@code membersComplete} is true, and Fuseki the digest
   * of every live member ({@code memberDigest}, null when there are too many to load).
   */
  record OwnerUnderTeams(
      Set<UUID> teams, Set<UUID> members, boolean membersComplete, String memberDigest)
      implements OwnerMatch {
    public OwnerUnderTeams {
      teams = nonEmpty(teams, "teams");
      members = Set.copyOf(members);
    }

    public OwnerUnderTeams(Set<UUID> teams, Set<UUID> members, boolean membersComplete) {
      this(teams, members, membersComplete, null);
    }

    public OwnerUnderTeams(Set<UUID> teams) {
      this(teams, Set.of(), false, null);
    }
  }

  /**
   * A domain of the row is one of {@code domainFqns} (or their {@code domainIds}) or a sub-domain
   * of one.
   */
  record InDomains(Set<String> domainFqns, Set<UUID> domainIds) implements Cond {
    public InDomains {
      domainFqns = Set.copyOf(domainFqns);
      domainIds = Set.copyOf(domainIds);
      if (domainFqns.isEmpty() && domainIds.isEmpty()) {
        throw new IllegalArgumentException("A row condition needs at least one of its domains");
      }
    }

    public InDomains(Set<String> domainFqns) {
      this(domainFqns, Set.of());
    }
  }

  /** A domain of the row is one of {@code domainFqns} exactly; sub-domains are not included. */
  record ExactDomains(Set<String> domainFqns) implements Cond {
    public ExactDomains {
      domainFqns = nonEmpty(domainFqns, "domains");
    }
  }

  record NoDomain() implements Cond {}

  record TaggedAny(Set<String> tagFqns) implements Cond {
    public TaggedAny {
      tagFqns = Set.copyOf(tagFqns);
    }
  }

  record TaggedAll(Set<String> tagFqns) implements Cond {
    public TaggedAll {
      tagFqns = Set.copyOf(tagFqns);
    }
  }

  /** A reviewer of the row, user or team, is one of {@code reviewers}. */
  record ReviewedBy(Set<UUID> reviewers) implements Cond {
    public ReviewedBy {
      reviewers = nonEmpty(reviewers, "reviewers");
    }
  }

  /** The row carries one of {@code certificationFqns} as its certification label. */
  record CertifiedAny(Set<String> certificationFqns) implements Cond {
    public CertifiedAny {
      certificationFqns = nonEmpty(certificationFqns, "certifications");
    }
  }

  /** The row's parent service (or the service itself) carries one of {@code tagFqns}. */
  record ServiceTaggedAny(Set<String> tagFqns) implements Cond {
    public ServiceTaggedAny {
      tagFqns = nonEmpty(tagFqns, "service tags");
    }
  }

  /** The row's parent service (or the service itself) has one of {@code serviceTypes}. */
  record ServiceTypeAny(Set<String> serviceTypes) implements Cond {
    public ServiceTypeAny {
      serviceTypes = nonEmpty(serviceTypes, "service types");
    }
  }

  /** The row's parent service (or the service itself) has one of {@code environments}. */
  record ServiceEnvironmentAny(Set<String> environments) implements Cond {
    public ServiceEnvironmentAny {
      environments = nonEmpty(environments, "service environments");
    }
  }

  /** The row's parent service (or the service itself) has one of {@code serviceNames}. */
  record ServiceNameAny(Set<String> serviceNames) implements Cond {
    public ServiceNameAny {
      serviceNames = nonEmpty(serviceNames, "service names");
    }
  }

  /**
   * The entity type is one of {@code resources}. Single-type SQL compilation folds this away at
   * compile time; cross-resource engines (search, graph) render it as an index or type filter.
   */
  record InResources(Set<String> resources) implements Cond {
    public InResources {
      resources = nonEmpty(resources, "resources");
    }
  }

  /** The target entity is an admin user ({@code isAdminUser()}). */
  record IsAdminUser() implements Cond {}

  /** The target entity is a bot user ({@code isBotUser()}). */
  record IsBotUser() implements Cond {}

  /** Saved audit reports are visible only to admins and their requester ({@code requestedBy.id}). */
  record AuditReportVisibleTo(UUID requesterId, boolean admin) implements Cond {}

  /** Context memory documents are visible according to shareConfig, statuses, and anchor rules. */
  record ContextMemoryVisibleTo(
      SubjectContext subject,
      List<ContextMemoryStatus> statuses,
      List<String> pinnedAnchors,
      Set<String> listingAnchors)
      implements Cond {
    public ContextMemoryVisibleTo {
      statuses = statuses == null ? List.of() : List.copyOf(statuses);
      pinnedAnchors = pinnedAnchors == null ? List.of() : List.copyOf(pinnedAnchors);
      listingAnchors = listingAnchors == null ? null : Set.copyOf(listingAnchors);
    }
  }

  static RowPredicate and(RowPredicate... parts) {
    return and(Arrays.asList(parts));
  }

  static RowPredicate and(Collection<RowPredicate> parts) {
    return combine(parts, true);
  }

  static RowPredicate or(RowPredicate... parts) {
    return or(Arrays.asList(parts));
  }

  static RowPredicate or(Collection<RowPredicate> parts) {
    return combine(parts, false);
  }

  /**
   * Flattens nested nodes of the same kind, drops the constant that changes nothing, and collapses
   * to the constant that decides the whole: FALSE for a conjunction, TRUE for a disjunction.
   */
  private static RowPredicate combine(Collection<RowPredicate> parts, boolean conjunction) {
    RowPredicate deciding = conjunction ? FALSE : TRUE;
    Set<RowPredicate> kept = new LinkedHashSet<>();
    for (RowPredicate part : parts) {
      kept.addAll(sameKindChildren(part, conjunction));
    }
    kept.remove(conjunction ? TRUE : FALSE);
    RowPredicate combined;
    if (kept.contains(deciding)) {
      combined = deciding;
    } else if (kept.size() <= 1) {
      combined = kept.isEmpty() ? not(deciding) : kept.iterator().next();
    } else {
      List<RowPredicate> children = new ArrayList<>(kept);
      combined = conjunction ? new And(children) : new Or(children);
    }
    return combined;
  }

  private static List<RowPredicate> sameKindChildren(RowPredicate part, boolean conjunction) {
    List<RowPredicate> children = List.of(part);
    if (conjunction && part instanceof And and) {
      children = and.all();
    } else if (!conjunction && part instanceof Or or) {
      children = or.any();
    }
    return children;
  }

  static RowPredicate not(RowPredicate predicate) {
    return switch (predicate) {
      case Const constant -> new Const(!constant.value());
      case Not not -> not.negated();
      default -> new Not(predicate);
    };
  }

  /** A condition nothing is known about: every row may or may not satisfy it. */
  static RowPredicate unknown(ApproxReason reason) {
    return new Approx(FALSE, TRUE, reason);
  }

  /** A leaf over no values would render {@code IN ()}; the factories fold it to FALSE instead. */
  private static <T> Set<T> nonEmpty(Set<T> values, String what) {
    if (values.isEmpty()) {
      throw new IllegalArgumentException("A row condition needs at least one of its " + what);
    }
    return Set.copyOf(values);
  }

  static RowPredicate ownedBy(Set<UUID> owners) {
    return owners.isEmpty() ? FALSE : new OwnedBy(owners);
  }

  static RowPredicate ownerTeamWithin(Set<UUID> teams) {
    return teams.isEmpty() ? FALSE : new OwnerTeamWithin(teams);
  }

  static RowPredicate ownerUnderTeams(Set<UUID> teams) {
    return ownerUnderTeams(teams, TeamMembers.unexpanded());
  }

  static RowPredicate ownerUnderTeams(Set<UUID> teams, TeamMembers members) {
    return teams.isEmpty()
        ? FALSE
        : new OwnerUnderTeams(teams, members.users(), members.complete(), members.digest());
  }

  static RowPredicate inDomains(Set<String> domainFqns) {
    return inDomains(domainFqns, Set.of());
  }

  static RowPredicate inDomains(Set<String> domainFqns, Set<UUID> domainIds) {
    return domainFqns.isEmpty() && domainIds.isEmpty()
        ? FALSE
        : new InDomains(domainFqns, domainIds);
  }

  static RowPredicate exactDomains(Set<String> domainFqns) {
    return domainFqns.isEmpty() ? FALSE : new ExactDomains(domainFqns);
  }

  static RowPredicate reviewedBy(Set<UUID> reviewers) {
    return reviewers.isEmpty() ? FALSE : new ReviewedBy(reviewers);
  }

  static RowPredicate certifiedAny(Set<String> certificationFqns) {
    return certificationFqns.isEmpty() ? FALSE : new CertifiedAny(certificationFqns);
  }

  static RowPredicate serviceTaggedAny(Set<String> tagFqns) {
    return tagFqns.isEmpty() ? FALSE : new ServiceTaggedAny(tagFqns);
  }

  static RowPredicate serviceTypeAny(Set<String> serviceTypes) {
    return serviceTypes.isEmpty() ? FALSE : new ServiceTypeAny(serviceTypes);
  }

  static RowPredicate serviceEnvironmentAny(Set<String> environments) {
    return environments.isEmpty() ? FALSE : new ServiceEnvironmentAny(environments);
  }

  static RowPredicate serviceNameAny(Set<String> serviceNames) {
    return serviceNames.isEmpty() ? FALSE : new ServiceNameAny(serviceNames);
  }

  static RowPredicate inResources(Set<String> resources) {
    return resources.isEmpty() ? FALSE : new InResources(resources);
  }

  /** No approximation remains, so SQL decides every row the way {@code authorize} does. */
  static boolean exact(RowPredicate predicate) {
    return switch (predicate) {
      case And and -> and.all().stream().allMatch(RowPredicate::exact);
      case Or or -> or.any().stream().allMatch(RowPredicate::exact);
      case Not not -> exact(not.negated());
      case Approx ignored -> false;
      case Const ignored -> true;
      case Cond ignored -> true;
    };
  }
}
