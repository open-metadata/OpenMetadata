package org.openmetadata.service.security.policyevaluator;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.permissions.AccessDecision;
import org.openmetadata.schema.api.permissions.AccessEvaluation;
import org.openmetadata.schema.api.permissions.EvaluateAccess;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.PolicyRepository;
import org.openmetadata.service.jdbi3.RoleRepository;
import org.openmetadata.service.jdbi3.TeamRepository;
import org.openmetadata.service.jdbi3.UserRepository;
import org.openmetadata.service.security.policyevaluator.PermissionDebugInfo.DirectRolePermission;
import org.openmetadata.service.security.policyevaluator.PermissionDebugInfo.InheritedPermission;
import org.openmetadata.service.security.policyevaluator.PermissionDebugInfo.PermissionSummary;
import org.openmetadata.service.security.policyevaluator.PermissionDebugInfo.PolicyInfo;
import org.openmetadata.service.security.policyevaluator.PermissionDebugInfo.RolePermission;
import org.openmetadata.service.security.policyevaluator.PermissionDebugInfo.RuleInfo;
import org.openmetadata.service.security.policyevaluator.PermissionDebugInfo.TeamPermission;
import org.openmetadata.service.security.policyevaluator.PermissionEvaluationDebugInfo.ConditionEvaluation;
import org.openmetadata.service.security.policyevaluator.PermissionEvaluationDebugInfo.EvaluationSummary;
import org.openmetadata.service.security.policyevaluator.PermissionEvaluationDebugInfo.PolicyEvaluationStep;

@Slf4j
public class PermissionDebugService {
  private static final String TEAM_FIELDS = "parents,defaultRoles,policies";
  private static final String ALLOW_EFFECT = Rule.Effect.ALLOW.value();
  private static final String DENY_EFFECT = Rule.Effect.DENY.value();

  private final UserRepository userRepository;
  private final TeamRepository teamRepository;
  private final RoleRepository roleRepository;
  private final PolicyRepository policyRepository;

  public PermissionDebugService() {
    this.userRepository = (UserRepository) Entity.getEntityRepository(Entity.USER);
    this.teamRepository = (TeamRepository) Entity.getEntityRepository(Entity.TEAM);
    this.roleRepository = (RoleRepository) Entity.getEntityRepository(Entity.ROLE);
    this.policyRepository = (PolicyRepository) Entity.getEntityRepository(Entity.POLICY);
  }

  public AccessEvaluation evaluateAccess(EvaluateAccess request, boolean selfOnly) {
    return new AccessPreview(
            userRepository, teamRepository, roleRepository, policyRepository, request, selfOnly)
        .evaluate(request);
  }

  public PermissionDebugInfo debugTeamPermissionsByName(String name) {
    final Team team = teamRepository.getByName(null, name, teamRepository.getFields(TEAM_FIELDS));
    final PermissionDebugInfo result = new PermissionDebugInfo();
    result.setUser(team.getEntityReference());
    final Set<UUID> visited = new HashSet<>();
    visited.add(team.getId());
    processTeamHierarchy(team, result, 0, visited);
    generateSummary(result);
    return result;
  }

  public PermissionDebugInfo debugUserPermissionsByName(String userName) {
    User user = userRepository.getByName(null, userName, userRepository.getFields("*"));
    return debugUserPermissions(user);
  }

  private PermissionDebugInfo debugUserPermissions(User user) {
    PermissionDebugInfo debugInfo = new PermissionDebugInfo();
    debugInfo.setUser(user.getEntityReference());

    // Process direct roles
    processDirectRoles(user, debugInfo);

    // Process team permissions (including hierarchy)
    processTeamPermissions(user, debugInfo);

    // Process other inherited permissions (domain, owner, etc.)
    processOtherInheritedPermissions(user, debugInfo);

    // Generate summary
    generateSummary(debugInfo);

    return debugInfo;
  }

  private void processDirectRoles(User user, PermissionDebugInfo debugInfo) {
    for (EntityReference roleRef : listOrEmpty(user.getRoles())) {
      Role role = roleRepository.get(null, roleRef.getId(), roleRepository.getFields("*"));
      DirectRolePermission directRole = new DirectRolePermission();
      directRole.setRole(role.getEntityReference());

      // Get policies for this role
      if (role.getPolicies() != null) {
        for (EntityReference policyRef : role.getPolicies()) {
          Policy policy =
              policyRepository.get(null, policyRef.getId(), policyRepository.getFields("*"));
          PolicyInfo policyInfo = convertPolicyToInfo(policy);
          directRole.getPolicies().add(policyInfo);
        }
      }

      debugInfo.getDirectRoles().add(directRole);
    }
  }

  private void processTeamPermissions(User user, PermissionDebugInfo debugInfo) {
    Set<UUID> visited = new HashSet<>();
    for (EntityReference teamRef : listOrEmpty(user.getTeams())) {
      if (visited.add(teamRef.getId())) {
        Team team =
            teamRepository.get(null, teamRef.getId(), teamRepository.getFields(TEAM_FIELDS));
        processTeamHierarchy(team, debugInfo, 0, visited);
      }
    }
  }

  private void processTeamHierarchy(
      Team team, PermissionDebugInfo debugInfo, int level, Set<UUID> visited) {
    TeamPermission teamPermission = new TeamPermission();
    teamPermission.setTeam(team.getEntityReference());
    teamPermission.setTeamType(team.getTeamType().value());
    teamPermission.setHierarchyLevel(level);

    // Build team hierarchy path
    List<EntityReference> hierarchy = new ArrayList<>();
    Team currentTeam = team;
    final Set<UUID> path = new HashSet<>();
    while (currentTeam != null && path.add(currentTeam.getId())) {
      hierarchy.add(currentTeam.getEntityReference());
      if (currentTeam.getParents() != null && !currentTeam.getParents().isEmpty()) {
        // Get the first parent (assuming single parent for simplicity)
        EntityReference parentRef = currentTeam.getParents().get(0);
        currentTeam =
            teamRepository.get(null, parentRef.getId(), teamRepository.getFields(TEAM_FIELDS));
      } else {
        currentTeam = null;
      }
    }
    teamPermission.setTeamHierarchy(hierarchy);

    // Process team's default roles
    if (team.getDefaultRoles() != null) {
      for (EntityReference roleRef : team.getDefaultRoles()) {
        Role role = roleRepository.get(null, roleRef.getId(), roleRepository.getFields("*"));
        RolePermission rolePermission = new RolePermission();
        rolePermission.setRole(role.getEntityReference());
        rolePermission.setInheritedFrom(team.getName());
        rolePermission.setDefaultRole(true);

        // Get policies for this role
        if (role.getPolicies() != null) {
          for (EntityReference policyRef : role.getPolicies()) {
            Policy policy =
                policyRepository.get(null, policyRef.getId(), policyRepository.getFields("*"));
            PolicyInfo policyInfo = convertPolicyToInfo(policy);
            rolePermission.getPolicies().add(policyInfo);
          }
        }

        teamPermission.getRolePermissions().add(rolePermission);
      }
    }

    // Process team's direct policies
    if (team.getPolicies() != null) {
      for (EntityReference policyRef : team.getPolicies()) {
        Policy policy =
            policyRepository.get(null, policyRef.getId(), policyRepository.getFields("*"));
        PolicyInfo policyInfo = convertPolicyToInfo(policy);
        teamPermission.getDirectPolicies().add(policyInfo);
      }
    }

    debugInfo.getTeamPermissions().add(teamPermission);

    // Process parent teams, each ancestor once
    if (team.getParents() != null && !team.getParents().isEmpty()) {
      for (EntityReference parentRef : team.getParents()) {
        if (visited.add(parentRef.getId())) {
          Team parentTeam =
              teamRepository.get(null, parentRef.getId(), teamRepository.getFields(TEAM_FIELDS));
          processTeamHierarchy(parentTeam, debugInfo, level + 1, visited);
        }
      }
    }
  }

  private void processOtherInheritedPermissions(User user, PermissionDebugInfo debugInfo) {
    // Check if user is admin
    if (Boolean.TRUE.equals(user.getIsAdmin())) {
      InheritedPermission adminPermission = new InheritedPermission();
      adminPermission.setPermissionType("ADMIN");
      adminPermission.setDescription("User has admin privileges");
      debugInfo.getInheritedPermissions().add(adminPermission);
    }

    // Check domain permissions
    if (user.getDomains() != null && !user.getDomains().isEmpty()) {
      for (EntityReference domainRef : user.getDomains()) {
        InheritedPermission domainPermission = new InheritedPermission();
        domainPermission.setPermissionType("DOMAIN_ACCESS");
        domainPermission.setSource(domainRef);
        domainPermission.setDescription("Access to domain: " + domainRef.getName());
        debugInfo.getInheritedPermissions().add(domainPermission);
      }
    }
  }

  private PolicyInfo convertPolicyToInfo(Policy policy) {
    PolicyInfo policyInfo = new PolicyInfo();
    policyInfo.setPolicy(policy.getEntityReference());

    if (policy.getRules() != null) {
      for (Rule rule : policy.getRules()) {
        RuleInfo ruleInfo = new RuleInfo();
        ruleInfo.setName(rule.getName());
        ruleInfo.setEffect(normalizeEffect(rule.getEffect()));

        if (rule.getOperations() != null) {
          ruleInfo.setOperations(
              rule.getOperations().stream()
                  .map(MetadataOperation::value)
                  .collect(Collectors.toList()));
        }

        if (rule.getResources() != null) {
          ruleInfo.setResources(rule.getResources());
        }

        if (rule.getCondition() != null) {
          ruleInfo.setCondition(rule.getCondition());
        }

        policyInfo.getRules().add(ruleInfo);
      }

      // Determine overall policy effect
      boolean hasAllow = policyInfo.getRules().stream().anyMatch(r -> isAllowEffect(r.getEffect()));
      boolean hasDeny = policyInfo.getRules().stream().anyMatch(r -> isDenyEffect(r.getEffect()));

      if (hasDeny && hasAllow) {
        policyInfo.setEffect("MIXED");
      } else if (hasDeny) {
        policyInfo.setEffect("DENY");
      } else {
        policyInfo.setEffect("ALLOW");
      }
    }

    return policyInfo;
  }

  private void generateSummary(PermissionDebugInfo debugInfo) {
    PermissionSummary summary = new PermissionSummary();

    // Count direct roles
    summary.setDirectRoles(debugInfo.getDirectRoles().size());

    // Count total unique roles
    Set<String> uniqueRoles = new HashSet<>();
    debugInfo.getDirectRoles().forEach(dr -> uniqueRoles.add(dr.getRole().getName()));
    debugInfo
        .getTeamPermissions()
        .forEach(
            tp -> tp.getRolePermissions().forEach(rp -> uniqueRoles.add(rp.getRole().getName())));
    summary.setTotalRoles(uniqueRoles.size());
    summary.setInheritedRoles(summary.getTotalRoles() - summary.getDirectRoles());

    // Count policies and rules
    Set<String> uniquePolicies = new HashSet<>();
    int totalRules = 0;
    Set<String> allowedOps = new HashSet<>();
    Set<String> deniedOps = new HashSet<>();

    // From direct roles
    for (DirectRolePermission drp : debugInfo.getDirectRoles()) {
      for (PolicyInfo pi : drp.getPolicies()) {
        uniquePolicies.add(pi.getPolicy().getName());
        totalRules += pi.getRules().size();
        collectOperations(pi, allowedOps, deniedOps);
      }
    }

    // From teams
    Set<String> uniqueTeams = new HashSet<>();
    int maxDepth = 0;
    for (TeamPermission tp : debugInfo.getTeamPermissions()) {
      uniqueTeams.add(tp.getTeam().getName());
      maxDepth = Math.max(maxDepth, tp.getHierarchyLevel());

      for (RolePermission rp : tp.getRolePermissions()) {
        for (PolicyInfo pi : rp.getPolicies()) {
          uniquePolicies.add(pi.getPolicy().getName());
          totalRules += pi.getRules().size();
          collectOperations(pi, allowedOps, deniedOps);
        }
      }

      for (PolicyInfo pi : tp.getDirectPolicies()) {
        uniquePolicies.add(pi.getPolicy().getName());
        totalRules += pi.getRules().size();
        collectOperations(pi, allowedOps, deniedOps);
      }
    }

    summary.setTotalPolicies(uniquePolicies.size());
    summary.setTotalRules(totalRules);
    summary.setTeamCount(uniqueTeams.size());
    summary.setMaxHierarchyDepth(maxDepth);
    summary.setEffectiveOperations(new ArrayList<>(allowedOps));
    summary.setDeniedOperations(new ArrayList<>(deniedOps));

    debugInfo.setSummary(summary);
  }

  private void collectOperations(PolicyInfo policy, Set<String> allowedOps, Set<String> deniedOps) {
    for (RuleInfo rule : policy.getRules()) {
      if (isAllowEffect(rule.getEffect())) {
        allowedOps.addAll(rule.getOperations());
      } else if (isDenyEffect(rule.getEffect())) {
        deniedOps.addAll(rule.getOperations());
      }
    }
  }

  public PermissionEvaluationDebugInfo debugPermissionEvaluation(
      String userName, String resourceType, String resourceIdOrFqn, MetadataOperation operation) {
    final long startTime = System.currentTimeMillis();
    final User user = userRepository.getByName(null, userName, userRepository.getFields("*"));
    final SubjectContext subject = new SubjectContext(user, null);
    final PermissionEvaluationDebugInfo result = new PermissionEvaluationDebugInfo();
    result.setUser(user.getEntityReference());
    result.setResource(resourceType);
    result.setResourceId(resourceIdOrFqn);
    result.setOperation(operation);

    final ResourceContextInterface resource =
        subject.isAdmin() && resourceIdOrFqn == null
            ? PreviewResource.type(resourceType)
            : resolveResource(resourceType, resourceIdOrFqn);
    final List<PolicyEvaluationStep> steps = result.getEvaluationSteps();
    final AccessDecision decision =
        PolicyEvaluator.explain(
            subject,
            resource,
            operation,
            () -> subject.getPolicies(resource.getOwners()),
            (policy, rule, match) ->
                steps.add(createEvaluationStep(steps.size() + 1, policy, rule, match)));
    summarizeEvaluation(result, decision, startTime);
    return result;
  }

  private ResourceContext<?> resolveResource(String resourceType, String identifier) {
    final ResourceContext<?> context;
    if (identifier == null || identifier.isBlank()) {
      context = new ResourceContext<>(resourceType);
    } else {
      context = resolveAsset(resourceType, identifier, Entity.getEntityRepository(resourceType));
    }
    return context;
  }

  private <T extends EntityInterface<?>> ResourceContext<T> resolveAsset(
      String resourceType, String identifier, EntityRepository<T> repository) {
    UUID id = null;
    try {
      id = UUID.fromString(identifier);
    } catch (IllegalArgumentException invalidUuid) {
      LOG.debug("Resolving {} by fully qualified name", resourceType);
    }
    final T asset =
        id == null
            ? repository.getByName(null, identifier, repository.getFields("*"))
            : repository.get(null, id, repository.getFields("*"));
    return new ResourceContext<>(resourceType, asset, repository);
  }

  private void summarizeEvaluation(
      PermissionEvaluationDebugInfo result, AccessDecision decision, long startTime) {
    final EvaluationSummary summary = summarizeRules(result.getEvaluationSteps());
    final boolean allowed = decision.getDecision() == AccessDecision.Decision.ALLOW;
    result.setAllowed(allowed);
    result.setFinalDecision(allowed ? "ALLOWED" : "DENIED");
    summary.getReasonsForDecision().add(decisionReason(decision));
    summary.setEvaluationTimeMs(System.currentTimeMillis() - startTime);
    result.setSummary(summary);
  }

  private EvaluationSummary summarizeRules(List<PolicyEvaluationStep> steps) {
    final EvaluationSummary summary = new EvaluationSummary();
    final List<PolicyEvaluationStep> matches =
        steps.stream().filter(PolicyEvaluationStep::isMatched).toList();
    summary.setTotalPoliciesEvaluated(
        (int) steps.stream().map(s -> s.getPolicy().getName()).distinct().count());
    summary.setTotalRulesEvaluated(steps.size());
    summary.setMatchingRules(matches.size());
    summary.setAppliedPolicies(
        matches.stream().map(s -> s.getPolicy().getName()).distinct().toList());
    summary.setDenyRules((int) matches.stream().filter(s -> isDenyEffect(s.getEffect())).count());
    summary.setAllowRules((int) matches.stream().filter(s -> isAllowEffect(s.getEffect())).count());
    return summary;
  }

  private String decisionReason(AccessDecision decision) {
    return switch (decision.getReason()) {
      case ADMIN -> "Admins skip every policy";
      case REVIEWER -> "Reviewer of this asset";
      case RULE -> decision.getDecision() == AccessDecision.Decision.ALLOW
          ? "Allowed by matching ALLOW rule(s)"
          : "Denied by explicit DENY rule(s)";
      case NO_RULE -> "No matching ALLOW rules found";
    };
  }

  private PolicyEvaluationStep createEvaluationStep(
      int stepNumber,
      SubjectContext.PolicyContext policyContext,
      CompiledRule rule,
      PolicyEvaluator.Match match) {
    PolicyEvaluationStep step = new PolicyEvaluationStep();
    step.setStepNumber(stepNumber);

    // Create policy reference
    EntityReference policyRef = new EntityReference();
    policyRef.setName(policyContext.getPolicyName());
    policyRef.setType(Entity.POLICY);
    step.setPolicy(policyRef);

    step.setRule(rule.getName());
    step.setEffect(normalizeEffect(rule.getEffect()));

    // Determine source based on entity type and role
    String entityType = policyContext.getEntityType();
    String entityName = policyContext.getEntityName();
    String roleName = policyContext.getRoleName();

    if (Entity.USER.equals(entityType)) {
      if (roleName != null) {
        step.setSource("DIRECT_ROLE");
        EntityReference roleRef = new EntityReference();
        roleRef.setName(roleName);
        roleRef.setType(Entity.ROLE);
        step.setSourceEntity(roleRef);
      } else {
        step.setSource("USER_POLICY");
        EntityReference userRef = new EntityReference();
        userRef.setName(entityName);
        userRef.setType(Entity.USER);
        step.setSourceEntity(userRef);
      }
    } else if (Entity.TEAM.equals(entityType)) {
      if (roleName != null) {
        step.setSource("TEAM_ROLE");
      } else {
        step.setSource("TEAM_POLICY");
      }
      EntityReference teamRef = new EntityReference();
      teamRef.setName(entityName);
      teamRef.setType(Entity.TEAM);
      step.setSourceEntity(teamRef);
    }

    step.setMatched(match == PolicyEvaluator.Match.MATCHED);
    step.setMatchReason(
        switch (match) {
          case MATCHED -> "Matched: operation, resource, and conditions all satisfied";
          case OUT_OF_SCOPE -> "Not matched: resource or operation outside rule scope";
          case DEFERRED -> "Condition requires an asset";
          case FAILED, NONE -> "Condition evaluation failed";
        });
    if (rule.getCondition() != null && match != PolicyEvaluator.Match.OUT_OF_SCOPE) {
      final ConditionEvaluation condition = new ConditionEvaluation();
      condition.setCondition(rule.getCondition());
      condition.setResult(step.isMatched());
      condition.setEvaluationDetails(
          match == PolicyEvaluator.Match.FAILED
              ? "Condition evaluation failed: invalid expression"
              : "Condition evaluated to " + step.isMatched());
      step.getConditionEvaluations().add(condition);
    }
    return step;
  }

  private String normalizeEffect(Rule.Effect effect) {
    return effect == null ? null : effect.value();
  }

  private boolean isAllowEffect(String effect) {
    return ALLOW_EFFECT.equals(effect);
  }

  private boolean isDenyEffect(String effect) {
    return DENY_EFFECT.equals(effect);
  }
}
