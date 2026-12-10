package org.openmetadata.service.security.listaccess;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.service.Entity.ALL_RESOURCES;
import static org.openmetadata.service.security.listaccess.RowPredicate.ApproxReason.TEAM_SET_TOO_LARGE;
import static org.openmetadata.service.security.listaccess.RowPredicate.FALSE;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.service.Entity;
import org.openmetadata.service.security.DefaultAuthorizer;
import org.openmetadata.service.security.listaccess.RowPredicate.AnyTeamOwner;
import org.openmetadata.service.security.listaccess.RowPredicate.Approx;
import org.openmetadata.service.security.listaccess.TeamTree.TeamSubtree;
import org.openmetadata.service.security.policyevaluator.CompiledRule;

/**
 * Compiles the caller's policies into the rows of one listed type they may read. A row is decided
 * as {@code authorize} decides one entity: an admin reads every row; otherwise no own deny rule and
 * no deny rule of an owning team may fire, and either the caller reviews the row
 * (DefaultAuthorizer.authorizeSubject) or every requested operation has an allow rule whose
 * condition holds (PolicyEvaluator.hasPermission).
 */
public final class RowFilterCompiler {
  private final Caller caller;
  private final TeamTree teams;
  private final List<TeamDenies> teamDenies;

  public RowFilterCompiler(Caller caller, TeamTree teams, List<TeamDenies> teamDenies) {
    this.caller = caller;
    this.teams = teams;
    this.teamDenies = List.copyOf(teamDenies);
  }

  /**
   * NoRows when the caller's policies allow no row, which is when a listing is refused. Reviewer
   * access alone does not open a listing, as it never did at the listing's entry check.
   */
  public RowFilter compile(ListTarget target) {
    return caller.isAdmin() ? RowFilter.ALL_ROWS : RowFilter.of(readableRows(target));
  }

  /**
   * Compiles the caller's policies across every resource type for engines that query multiple
   * entity types at once (search, hybrid search, Data Insights, knowledge graph). Resource-scoped
   * rules stay wrapped in {@link RowPredicate.InResources} so each backend renders them natively.
   */
  public RowFilter compileForAllResources(List<MetadataOperation> operations) {
    return compileForAllResources(operations, false);
  }

  /**
   * Cross-resource compilation that also includes {@code DefaultAuthorizer}'s canonical reviewer
   * override (matched by user id and excluding {@link
   * DefaultAuthorizer#EDIT_RIGHT_REQUIRED_RESOURCES}), so an assigned user reviewer is not excluded
   * by a policy deny before reaching the caller.
   */
  public RowFilter compileForAllResourcesWithReviewerOverride(List<MetadataOperation> operations) {
    return compileForAllResources(operations, true);
  }

  private RowFilter compileForAllResources(
      List<MetadataOperation> operations, boolean includeReviewerOverride) {
    return caller.isAdmin()
        ? RowFilter.ALL_ROWS
        : RowFilter.of(crossResourceDecision(operations, includeReviewerOverride));
  }

  private RowPredicate crossResourceDecision(
      List<MetadataOperation> operations, boolean includeReviewerOverride) {
    ConditionTranslator translator = new ConditionTranslator(caller, teams, null);
    RowPredicate allowed = crossResourceEveryOperationAllowed(operations, translator);
    // A reviewer skips only the Allow rules: Deny rules still apply to them, as in
    // PolicyEvaluator.hasPermission.
    return RowPredicate.and(
        RowPredicate.not(crossResourceOwnDenies(operations, translator)),
        RowPredicate.not(crossResourceOwningTeamDenies(operations, translator)),
        includeReviewerOverride
            ? RowPredicate.or(crossResourceReviewerAccess(), allowed)
            : allowed);
  }

  private RowPredicate crossResourceReviewerAccess() {
    RowPredicate access = FALSE;
    if (caller.userId() != null) {
      access =
          RowPredicate.and(
              RowPredicate.reviewedBy(Set.of(caller.userId())),
              RowPredicate.not(
                  RowPredicate.inResources(DefaultAuthorizer.EDIT_RIGHT_REQUIRED_RESOURCES)));
    }
    return access;
  }

  private RowPredicate crossResourceOwnDenies(
      List<MetadataOperation> operations, ConditionTranslator translator) {
    return RowPredicate.or(
        caller.policies().stream()
            .flatMap(
                policy ->
                    policy.rules().stream()
                        .filter(rule -> deniesAnyCrossResource(rule, operations))
                        .map(rule -> scopedRulePredicate(rule, policy, translator)))
            .toList());
  }

  private RowPredicate crossResourceOwningTeamDenies(
      List<MetadataOperation> operations, ConditionTranslator translator) {
    Set<UUID> visited = caller.visitedTeams();
    return RowPredicate.or(
        teamDenies.stream()
            .filter(team -> !visited.contains(team.teamId()))
            .map(team -> crossResourceOwningTeamDeny(team, operations, translator))
            .toList());
  }

  private RowPredicate crossResourceOwningTeamDeny(
      TeamDenies team, List<MetadataOperation> operations, ConditionTranslator translator) {
    PolicyRules policy = new PolicyRules(Entity.TEAM, team.teamName(), team.denyRules());
    RowPredicate fires =
        RowPredicate.or(
            team.denyRules().stream()
                .filter(rule -> deniesAnyCrossResource(rule, operations))
                .map(rule -> scopedRulePredicate(rule, policy, translator))
                .toList());
    return FALSE.equals(fires)
        ? FALSE
        : RowPredicate.and(ownedByTeamsUnder(teams.subtreeOf(team.teamId())), fires);
  }

  private RowPredicate crossResourceEveryOperationAllowed(
      List<MetadataOperation> operations, ConditionTranslator translator) {
    return RowPredicate.and(
        operations.stream().map(operation -> crossResourceAllowed(operation, translator)).toList());
  }

  private RowPredicate crossResourceAllowed(
      MetadataOperation operation, ConditionTranslator translator) {
    return RowPredicate.or(
        caller.policies().stream()
            .flatMap(
                policy ->
                    policy.rules().stream()
                        .filter(
                            rule ->
                                rule.getEffect() == Rule.Effect.ALLOW
                                    && CompiledRule.matchesOperation(rule, operation))
                        .map(rule -> scopedRulePredicate(rule, policy, translator)))
            .toList());
  }

  private static RowPredicate scopedRulePredicate(
      CompiledRule rule, PolicyRules policy, ConditionTranslator translator) {
    List<String> resources = rule.getResources();
    RowPredicate scoped;
    if (nullOrEmpty(resources)) {
      scoped = FALSE;
    } else {
      RowPredicate condition = translator.translate(rule, policy);
      boolean allResources =
          resources.stream().anyMatch(resource -> ALL_RESOURCES.equalsIgnoreCase(resource));
      scoped =
          allResources
              ? condition
              : RowPredicate.and(RowPredicate.inResources(Set.copyOf(resources)), condition);
    }
    return scoped;
  }

  private static boolean deniesAnyCrossResource(
      CompiledRule rule, List<MetadataOperation> operations) {
    return rule.getEffect() == Rule.Effect.DENY
        && operations.stream()
            .anyMatch(operation -> CompiledRule.matchesOperation(rule, operation));
  }

  private RowPredicate readableRows(ListTarget target) {
    ConditionTranslator translator = new ConditionTranslator(caller, teams, target.listedType());
    RowPredicate notDenied =
        RowPredicate.and(
            RowPredicate.not(ownDenies(target, translator)),
            RowPredicate.not(owningTeamDenies(target, translator)));
    RowPredicate allowed = everyOperationAllowed(target, translator);
    RowPredicate byPolicy =
        RowCoverage.bound(RowPredicate.and(notDenied, allowed), target.storage());
    // A reviewer skips only the Allow rules: Deny rules still apply to them, as in
    // PolicyEvaluator.hasPermission.
    return FALSE.equals(byPolicy)
        ? FALSE
        : RowCoverage.bound(
            RowPredicate.and(notDenied, RowPredicate.or(reviewerAccess(target), allowed)),
            target.storage());
  }

  private RowPredicate ownDenies(ListTarget target, ConditionTranslator translator) {
    return RowPredicate.or(
        caller.policies().stream()
            .flatMap(
                policy ->
                    policy.rules().stream()
                        .filter(rule -> deniesAnyOperation(rule, target))
                        .map(rule -> translator.translate(rule, policy)))
            .toList());
  }

  /**
   * A team that owns a row brings the deny rules of its own policies and of the policies of every
   * team above it, unless the caller already holds them (SubjectContext.getPolicies).
   */
  private RowPredicate owningTeamDenies(ListTarget target, ConditionTranslator translator) {
    Set<UUID> visited = caller.visitedTeams();
    return RowPredicate.or(
        teamDenies.stream()
            .filter(team -> !visited.contains(team.teamId()))
            .map(team -> owningTeamDeny(team, target, translator))
            .toList());
  }

  private RowPredicate owningTeamDeny(
      TeamDenies team, ListTarget target, ConditionTranslator translator) {
    PolicyRules policy = new PolicyRules(Entity.TEAM, team.teamName(), team.denyRules());
    RowPredicate fires =
        RowPredicate.or(
            team.denyRules().stream()
                .filter(rule -> deniesAnyOperation(rule, target))
                .map(rule -> translator.translate(rule, policy))
                .toList());
    return FALSE.equals(fires)
        ? FALSE
        : RowPredicate.and(ownedByTeamsUnder(teams.subtreeOf(team.teamId())), fires);
  }

  private static RowPredicate ownedByTeamsUnder(TeamSubtree subtree) {
    RowPredicate predicate;
    if (subtree.allTeams()) {
      predicate = new AnyTeamOwner();
    } else if (subtree.complete()) {
      predicate = RowPredicate.ownerTeamWithin(subtree.teams());
    } else {
      predicate = new Approx(FALSE, new AnyTeamOwner(), TEAM_SET_TOO_LARGE);
    }
    return predicate;
  }

  private RowPredicate everyOperationAllowed(ListTarget target, ConditionTranslator translator) {
    return RowPredicate.and(
        target.operations().stream()
            .map(operation -> allowed(operation, target, translator))
            .toList());
  }

  private RowPredicate allowed(
      MetadataOperation operation, ListTarget target, ConditionTranslator translator) {
    return RowPredicate.or(
        caller.policies().stream()
            .flatMap(
                policy ->
                    policy.rules().stream()
                        .filter(
                            rule ->
                                rule.getEffect() == Rule.Effect.ALLOW
                                    && rule.appliesTo(target.listedType(), operation))
                        .map(rule -> translator.translate(rule, policy)))
            .toList());
  }

  private static boolean deniesAnyOperation(CompiledRule rule, ListTarget target) {
    return rule.getEffect() == Rule.Effect.DENY
        && target.operations().stream()
            .anyMatch(operation -> rule.appliesTo(target.listedType(), operation));
  }

  /** A reviewer is matched by user id, never through a team, and not on edit-right types. */
  private RowPredicate reviewerAccess(ListTarget target) {
    return DefaultAuthorizer.EDIT_RIGHT_REQUIRED_RESOURCES.contains(target.listedType())
        ? FALSE
        : RowPredicate.reviewedBy(Set.of(caller.userId()));
  }
}
