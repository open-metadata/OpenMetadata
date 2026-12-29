package org.openmetadata.service.security.policyevaluator;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.LoadingCache;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.openmetadata.schema.api.permissions.AccessCheck;
import org.openmetadata.schema.api.permissions.AccessDecision;
import org.openmetadata.schema.api.permissions.AccessDraft;
import org.openmetadata.schema.api.permissions.AccessEvaluation;
import org.openmetadata.schema.api.permissions.AccessMember;
import org.openmetadata.schema.api.permissions.AccessPrincipal;
import org.openmetadata.schema.api.permissions.AccessPrincipal.Type;
import org.openmetadata.schema.api.permissions.AccessResult;
import org.openmetadata.schema.api.permissions.EvaluateAccess;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.ResourceRegistry;
import org.openmetadata.service.jdbi3.ListFilter;
import org.openmetadata.service.jdbi3.PolicyRepository;
import org.openmetadata.service.jdbi3.RoleRepository;
import org.openmetadata.service.jdbi3.TeamRepository;
import org.openmetadata.service.jdbi3.UserRepository;
import org.openmetadata.service.security.AuthorizationException;
import org.openmetadata.service.security.policyevaluator.PreviewPolicies.Inputs;
import org.openmetadata.service.security.policyevaluator.PreviewPolicies.SavedPolicy;
import org.openmetadata.service.security.policyevaluator.TeamHierarchyResolver.TeamNode;
import org.openmetadata.service.util.FreshReadScope;

/** One invocation reads the saved graph once and projects the proposed edits without publishing them. */
final class AccessPreview {
  private static final int MEMBER_LIMIT = 200;
  private static final int MAX_DEFINITIONS = 512;
  private static final String USER_FIELDS = "roles,teams,isAdmin,domains";
  private final UserRepository users;
  private final TeamRepository teams;
  private final PreviewPolicies saved;
  private final PreviewPolicies proposed;
  private final boolean steps;
  private final boolean selfOnly;

  AccessPreview(
      UserRepository users,
      TeamRepository teams,
      RoleRepository roles,
      PolicyRepository policies,
      EvaluateAccess request,
      boolean selfOnly) {
    this.selfOnly = selfOnly;
    this.users = users;
    this.teams = teams;
    final Definitions definitions = new Definitions(roles, policies);
    saved = new PreviewPolicies(definitions, new AccessDraft());
    final AccessDraft draft = request.getDraft();
    if (draft != null) {
      validateDraft(draft);
    }
    proposed = draft == null ? null : new PreviewPolicies(definitions, draft);
    steps = Boolean.TRUE.equals(request.getIncludeSteps());
  }

  static void validateDraft(AccessDraft draft) {
    final Set<String> roles = new HashSet<>();
    for (var role : draft.getRoles()) {
      if (role == null
          || !roles.add(role.getName())
          || role.getPolicies().stream().anyMatch(name -> name == null || name.isBlank())) {
        throw new IllegalArgumentException("Invalid or duplicate draft.roles entry");
      }
    }
    final RuleEvaluator validator = new RuleEvaluator(false, roles);
    final Set<String> policies = new HashSet<>();
    for (var policy : draft.getPolicies()) {
      if (policy == null || !policies.add(policy.getName())) {
        throw new IllegalArgumentException("Invalid or duplicate draft.policies name");
      }
      policy.getRules().forEach(rule -> validateRule(rule, validator));
    }
    if (draft.getAssignments().stream()
        .anyMatch(assignment -> assignment == null || assignment.getTo() == null)) {
      throw new IllegalArgumentException("Invalid draft.assignments entry");
    }
  }

  private static void validateRule(Rule rule, RuleEvaluator validator) {
    if (rule == null
        || nullOrEmpty(rule.getOperations())
        || rule.getOperations().stream().anyMatch(Objects::isNull)) {
      throw new IllegalArgumentException("Missing draft rule operation");
    }
    if (nullOrEmpty(rule.getResources())) {
      throw new IllegalArgumentException("Missing draft rule resource");
    }
    rule.getResources().forEach(ResourceRegistry::getResourceDescriptor);
    try {
      CompiledRule.validateExpression(rule.getCondition(), Boolean.class, validator);
    } catch (IllegalArgumentException error) {
      throw new IllegalArgumentException(
          "Invalid condition on rule " + rule.getName() + ": " + error.getMessage(), error);
    }
  }

  AccessEvaluation evaluate(EvaluateAccess request) {
    final List<AccessResult> results = new ArrayList<>();
    try (FreshReadScope.Handle ignored = FreshReadScope.enter()) {
      final List<Target> targets = request.getChecks().stream().map(Target::resolve).toList();
      for (AccessPrincipal principal : request.getPrincipals()) {
        if (principal == null) {
          throw new IllegalArgumentException("Missing principal");
        }
        results.addAll(evaluatePrincipal(principal, targets));
      }
    }
    return new AccessEvaluation().withResults(results);
  }

  private List<AccessResult> evaluatePrincipal(AccessPrincipal principal, List<Target> targets) {
    final boolean team = principal.getType() == Type.TEAM;
    final User user =
        team
            ? teamSubject(principal.getName())
            : users.getByName(null, principal.getName(), users.getFields(USER_FIELDS));
    final Comparison baseline =
        compare(principal, user, TeamHierarchyResolver.closure(listOrEmpty(user.getTeams())));
    final List<AccessResult> results =
        targets.stream().map(t -> result(principal, baseline, t)).toList();
    if (team) {
      final ResultList<User> page = members(principal.getName());
      results.forEach(
          r ->
              r.withMembersChecked(page.getData().size())
                  .withMembersTotal(page.getPaging().getTotal()));
      final List<EntityReference> roots =
          page.getData().stream()
              .flatMap(member -> listOrEmpty(member.getTeams()).stream())
              .toList();
      final Map<UUID, TeamNode> hierarchy = TeamHierarchyResolver.closure(roots);
      page.getData().forEach(member -> addDifferences(member, targets, results, hierarchy));
    }
    return results;
  }

  private User teamSubject(String name) {
    final Team team = teams.getByName(null, name, teams.getFields("domains"));
    final List<EntityReference> roots = List.of(team.getEntityReference());
    return new User().withTeams(roots).withDomains(TeamHierarchyResolver.domainsForTeams(roots));
  }

  private ResultList<User> members(String team) {
    final ListFilter filter = new ListFilter(Include.NON_DELETED);
    if (Entity.ORGANIZATION_NAME.equals(team)) {
      filter.addQueryParam("isBot", "false");
    } else {
      filter.addQueryParam(Entity.TEAM, team);
      final List<String> ids = teams.getSubtreeTeamIds(team);
      if (!ids.isEmpty()) {
        filter.addQueryParam("teamIds", String.join(",", ids));
      }
    }
    return users.listAfter(null, users.getFields(USER_FIELDS), filter, MEMBER_LIMIT, null);
  }

  private Comparison compare(AccessPrincipal principal, User user, Map<UUID, TeamNode> hierarchy) {
    final Inputs baseline = saved.resolve(principal, user, hierarchy);
    if (selfOnly && proposed != null && !baseline.subject().isAdmin()) {
      proposed.checkSelfReferences(baseline);
    }
    return new Comparison(
        baseline, proposed == null ? null : proposed.resolve(principal, user, hierarchy));
  }

  private AccessResult result(AccessPrincipal principal, Comparison inputs, Target target) {
    if (selfOnly && !inputs.saved().subject().isAdmin()) {
      target.checkSelfOwners(inputs.saved().teams());
    }
    final AccessResult result =
        new AccessResult()
            .withPrincipal(principal)
            .withCheck(target.check())
            .withMembersChecked(0)
            .withMembersTotal(0)
            .withSaved(decide(saved, inputs.saved(), target, steps));
    if (proposed != null) {
      result.setWithDraft(decide(proposed, inputs.proposed(), target, steps));
    }
    return result;
  }

  private void addDifferences(
      User user, List<Target> targets, List<AccessResult> results, Map<UUID, TeamNode> hierarchy) {
    final AccessPrincipal principal =
        new AccessPrincipal().withType(Type.USER).withName(user.getName());
    final Comparison inputs = compare(principal, user, hierarchy);
    for (int index = 0; index < targets.size(); index++) {
      final Target target = targets.get(index);
      final AccessResult result = results.get(index);
      final AccessDecision before = decide(saved, inputs.saved(), target, false);
      final AccessDecision after =
          proposed == null ? null : decide(proposed, inputs.proposed(), target, false);
      if (before.getDecision() != result.getSaved().getDecision()
          || (after != null && after.getDecision() != result.getWithDraft().getDecision())) {
        result
            .getMembers()
            .add(
                new AccessMember().withPrincipal(principal).withSaved(before).withWithDraft(after));
      }
    }
  }

  private static AccessDecision decide(
      PreviewPolicies policies, Inputs inputs, Target target, boolean steps) {
    return PolicyEvaluator.explain(
        inputs.subject(),
        target.resource(),
        target.check().getOperation(),
        policies.withOwnerDenies(inputs, target.owners(), target.hierarchy()),
        steps);
  }

  private record Comparison(Inputs saved, Inputs proposed) {}

  private record Target(
      AccessCheck check,
      PreviewResource resource,
      List<EntityReference> owners,
      Map<UUID, TeamNode> hierarchy) {
    void checkSelfOwners(Set<UUID> memberTeams) {
      if (!owners.isEmpty() && check.getWhatIf() != null && check.getWhatIf().getOwners() != null) {
        final Set<UUID> allowed = new HashSet<>(memberTeams);
        if (resource.asset() != null) {
          listOrEmpty(resource.asset().getOwners()).stream()
              .filter(owner -> Entity.TEAM.equals(owner.getType()))
              .map(EntityReference::getId)
              .forEach(allowed::add);
        }
        if (owners.stream().anyMatch(owner -> !allowed.contains(owner.getId()))) {
          throw new AuthorizationException("Self previews cannot add unrelated owner teams");
        }
      }
    }

    static Target resolve(AccessCheck check) {
      if (check == null || check.getOperation() == null) {
        throw new IllegalArgumentException("Missing checks.operation");
      }
      final PreviewResource resource = PreviewResource.resolve(check);
      final List<EntityReference> owners =
          listOrEmpty(resource.getOwners()).stream()
              .filter(ref -> Entity.TEAM.equals(ref.getType()))
              .toList();
      return new Target(check, resource, owners, TeamHierarchyResolver.closure(owners));
    }
  }

  /** Only persisted definitions enter these bounded, request-local lookups. */
  private static final class Definitions implements PreviewPolicies.Saved {
    private final LoadingCache<String, List<String>> roles;
    private final LoadingCache<String, SavedPolicy> policies;

    Definitions(RoleRepository roleRepository, PolicyRepository policyRepository) {
      roles =
          Caffeine.newBuilder()
              .maximumSize(MAX_DEFINITIONS)
              .build(
                  name ->
                      listOrEmpty(
                              roleRepository
                                  .getByName(null, name, roleRepository.getFields("policies"))
                                  .getPolicies())
                          .stream()
                          .map(EntityReference::getName)
                          .toList());
      policies =
          Caffeine.newBuilder()
              .maximumSize(MAX_DEFINITIONS)
              .build(
                  name ->
                      SavedPolicy.from(
                          policyRepository.getByName(
                              null, name, policyRepository.getFields("rules"))));
    }

    public List<String> policies(String role) {
      return roles.get(role);
    }

    public SavedPolicy policy(String policy) {
      return policies.get(policy);
    }
  }
}
