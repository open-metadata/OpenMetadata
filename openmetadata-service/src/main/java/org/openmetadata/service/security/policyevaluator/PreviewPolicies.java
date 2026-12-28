package org.openmetadata.service.security.policyevaluator;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.openmetadata.schema.api.permissions.AccessAssignment;
import org.openmetadata.schema.api.permissions.AccessDraft;
import org.openmetadata.schema.api.permissions.AccessPrincipal;
import org.openmetadata.schema.api.permissions.DraftPolicy;
import org.openmetadata.schema.api.permissions.DraftRole;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.service.Entity;
import org.openmetadata.service.security.AuthorizationException;
import org.openmetadata.service.security.policyevaluator.SubjectContext.PolicyContext;
import org.openmetadata.service.security.policyevaluator.SubjectContext.PreviewMembership;
import org.openmetadata.service.security.policyevaluator.TeamHierarchyResolver.TeamNode;

/** Request-local inputs. Replacing a role must also change the set of policies reached from it. */
final class PreviewPolicies {
  interface Saved {
    List<String> policies(String role);

    SavedPolicy policy(String name);
  }

  record SavedPolicy(Boolean enabled, List<CompiledRule> rules) {
    static SavedPolicy from(Policy policy) {
      return new SavedPolicy(policy.getEnabled(), CompiledRule.enforcedRules(policy));
    }
  }

  record Inputs(SubjectContext subject, List<PolicyContext> policies, Set<UUID> teams) {}

  private final Saved saved;
  private final Map<String, DraftPolicy> replacements;
  private final Map<String, List<String>> roles;
  private final List<AccessAssignment> assignments;

  PreviewPolicies(Saved saved, AccessDraft draft) {
    this.saved = saved;
    replacements =
        draft.getPolicies().stream()
            .collect(Collectors.toMap(DraftPolicy::getName, policy -> policy));
    roles =
        draft.getRoles().stream()
            .collect(Collectors.toMap(DraftRole::getName, DraftRole::getPolicies));
    assignments = draft.getAssignments();
  }

  /** Check names before any draft reference can cause a repository lookup. */
  void checkSelfReferences(Inputs baseline) {
    final Set<String> visibleRoles = baseline.subject().preview().roles();
    final Set<String> visiblePolicies =
        baseline.policies().stream().map(PolicyContext::getPolicyName).collect(Collectors.toSet());
    final boolean outsideRole =
        assignments.stream()
            .map(AccessAssignment::getRole)
            .anyMatch(name -> !roles.containsKey(name) && !visibleRoles.contains(name));
    final boolean outsidePolicy =
        roles.values().stream()
            .flatMap(List::stream)
            .anyMatch(name -> !replacements.containsKey(name) && !visiblePolicies.contains(name));
    final boolean outsideEdit =
        replacements.values().stream()
            .anyMatch(
                policy ->
                    policy.getBaseVersion() != null && !visiblePolicies.contains(policy.getName()));
    if (outsideRole || outsidePolicy || outsideEdit) {
      throw new AuthorizationException(
          "Self previews may only reference assigned or draft roles and policies");
    }
  }

  Inputs resolve(AccessPrincipal principal, User user, Map<UUID, TeamNode> hierarchy) {
    final Walk walk = new Walk(hierarchy);
    if (!Boolean.TRUE.equals(user.getIsBot())) {
      final List<String> prefix =
          principal.getType() == AccessPrincipal.Type.USER ? List.of(user.getName()) : List.of();
      walk.visit(listOrEmpty(user.getTeams()), prefix, false);
    }
    if (principal.getType() == AccessPrincipal.Type.USER) {
      walk.addRoles(Entity.USER, List.of(user.getName()), listOrEmpty(user.getRoles()));
    }
    final PreviewMembership membership =
        new PreviewMembership(Set.copyOf(walk.teams), Set.copyOf(walk.roleNames));
    return new Inputs(
        new SubjectContext(user, null, null, membership),
        List.copyOf(walk.policies),
        Set.copyOf(walk.visited));
  }

  List<PolicyContext> withOwnerDenies(
      Inputs inputs, List<EntityReference> owners, Map<UUID, TeamNode> hierarchy) {
    List<PolicyContext> result = inputs.policies();
    if (!hierarchy.isEmpty()) {
      final Walk walk = new Walk(hierarchy);
      walk.visited.addAll(inputs.teams());
      walk.policies.addAll(inputs.policies());
      walk.visit(owners, List.of(), true);
      result = walk.policies;
    }
    return result;
  }

  private List<CompiledRule> rulesFor(String name, String role) {
    final DraftPolicy replacement = replacements.get(name);
    final List<CompiledRule> rules;
    if (replacement == null) {
      rules = saved.policy(name).rules();
    } else {
      // A direct team attachment or a saved role already identifies an existing policy.
      final boolean existing =
          role == null || !roles.containsKey(role) || replacement.getBaseVersion() != null;
      final Boolean enabled = existing ? saved.policy(name).enabled() : Boolean.TRUE;
      rules =
          CompiledRule.enforcedRules(
              new Policy().withEnabled(enabled).withRules(replacement.getRules()));
    }
    return rules;
  }

  private final class Walk {
    private final Map<UUID, TeamNode> hierarchy;
    private final Set<UUID> visited = new HashSet<>();
    private final Set<String> teams = new HashSet<>();
    private final Set<String> roleNames = new HashSet<>();
    private final List<PolicyContext> policies = new ArrayList<>();

    Walk(Map<UUID, TeamNode> hierarchy) {
      this.hierarchy = hierarchy;
    }

    void visit(List<EntityReference> roots, List<String> prefix, boolean ownerOnly) {
      for (EntityReference root : roots) {
        final TeamNode node = hierarchy.get(root.getId());
        if (node != null && visited.add(node.id())) {
          final List<String> path = new ArrayList<>(prefix);
          path.add(node.name());
          teams.add(node.name());
          visit(node.parents(), path, ownerOnly);
          if (!ownerOnly) {
            addRoles(Entity.TEAM, path, node.defaultRoles());
          }
          for (EntityReference policy : node.policies()) {
            addPolicy(Entity.TEAM, path, null, policy.getName(), ownerOnly);
          }
        }
      }
    }

    void addRoles(String type, List<String> path, List<EntityReference> current) {
      final Set<String> names = new LinkedHashSet<>();
      current.forEach(role -> names.add(role.getName()));
      assignments.stream()
          .filter(
              a ->
                  type.equals(a.getTo().getType().value())
                      && path.getLast().equals(a.getTo().getName()))
          .map(AccessAssignment::getRole)
          .forEach(names::add);
      roleNames.addAll(names);
      for (String name : names) {
        final List<String> attached =
            roles.containsKey(name) ? roles.get(name) : saved.policies(name);
        attached.forEach(policy -> addPolicy(type, path, name, policy, false));
      }
    }

    void addPolicy(String type, List<String> path, String role, String name, boolean ownerOnly) {
      final List<CompiledRule> rules = rulesFor(name, role);
      final List<CompiledRule> applicable =
          ownerOnly
              ? rules.stream().filter(rule -> rule.getEffect() == Rule.Effect.DENY).toList()
              : rules;
      policies.add(
          new PolicyContext(
              type,
              path.getLast(),
              role,
              name,
              applicable,
              path.reversed(),
              ownerOnly ? path.getFirst() : null));
    }
  }
}
