/*
 *  Copyright 2021 Collate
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

package org.openmetadata.service.security.policyevaluator;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.api.permissions.AccessDecision;
import org.openmetadata.schema.api.permissions.AccessDecision.Decision;
import org.openmetadata.schema.api.permissions.AccessDecision.Reason;
import org.openmetadata.schema.api.permissions.AccessSource;
import org.openmetadata.schema.api.permissions.AccessStep;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.Permission;
import org.openmetadata.schema.type.Permission.Access;
import org.openmetadata.schema.type.ResourceDescriptor;
import org.openmetadata.schema.type.ResourcePermission;
import org.openmetadata.service.ResourceRegistry;
import org.openmetadata.service.exception.CatalogExceptionMessage;
import org.openmetadata.service.security.AuthorizationException;
import org.openmetadata.service.security.policyevaluator.SubjectContext.PolicyContext;
import org.openmetadata.service.security.policyevaluator.SubjectContext.PolicyIterator;
import org.springframework.expression.EvaluationException;

/**
 * PolicyEvaluator for {@link MetadataOperation metadata operations} based on OpenMetadata's internal {@link Policy}
 * format to make access decisions.
 *
 * <p>Policy Evaluation uses the following:
 *
 * <ul>
 *   <li>{@link Policy} which is a collection of `Allow` and `Deny` rules {@link Rule}.
 *   <li>PolicyEvaluator gets {@link OperationContext} with information about the operation, {@link ResourceContext}
 *       with information about the resource on which the operations is being performed, and {@link SubjectContext} with
 *       information about the user performing the operation.
 *   <li>First, all the Deny rules are applied and if there is rule match, then the operation is denied.
 *   <li>Second, all the Allow rules are applied and if there is rule match, then the operation is allowed.
 *   <li>All operations that don't a match rule are not allowed.
 * </ul>
 */
@Slf4j
public class PolicyEvaluator {

  private PolicyEvaluator() {}

  /** Only an absent grant may be satisfied by a more specific authorization. */
  public static final class MissingGrantException extends AuthorizationException {
    private MissingGrantException(String message) {
      super(message);
    }
  }

  /** Both debug APIs supply policies here. Only CompiledRule interprets expressions and operations. */
  static AccessDecision explain(
      SubjectContext subject,
      ResourceContextInterface resource,
      MetadataOperation operation,
      Iterable<PolicyContext> policies,
      boolean includeSteps) {
    return explain(subject, resource, operation, policies, new Explanation(includeSteps, null));
  }

  interface Trace {
    void record(PolicyContext policy, CompiledRule rule, Match match);
  }

  static AccessDecision explain(
      SubjectContext subject,
      ResourceContextInterface resource,
      MetadataOperation operation,
      Iterable<PolicyContext> policies,
      Trace trace) {
    return explain(subject, resource, operation, policies, new Explanation(false, trace));
  }

  private static AccessDecision explain(
      SubjectContext subject,
      ResourceContextInterface resource,
      MetadataOperation operation,
      Iterable<PolicyContext> policies,
      Explanation explanation) {
    if (!subject.isAdmin()) {
      for (PolicyContext policy : policies) {
        for (CompiledRule rule : policy.getRules()) {
          explanation.record(policy, rule, match(subject, resource, operation, policy, rule));
        }
      }
    }
    return explanation.finish(subject, resource);
  }

  enum Match {
    OUT_OF_SCOPE,
    NONE,
    DEFERRED,
    MATCHED,
    FAILED
  }

  private static Match match(
      SubjectContext subject,
      ResourceContextInterface resource,
      MetadataOperation operation,
      PolicyContext policy,
      CompiledRule rule) {
    Match result = Match.OUT_OF_SCOPE;
    if (rule.appliesTo(resource.getResource(), operation)) {
      if (resource.isEntityTypeLevel() && rule.getCondition() != null) {
        result = Match.DEFERRED;
      } else {
        try {
          result = rule.matchExpression(policy, subject, resource) ? Match.MATCHED : Match.NONE;
        } catch (IllegalArgumentException | EvaluationException invalid) {
          result = Match.FAILED;
        }
      }
    }
    return result;
  }

  private static final class Explanation {
    private final List<AccessStep> steps;
    private final List<AccessSource> allows = new ArrayList<>();
    private AccessSource deny;
    private AccessSource possibleDeny;
    private AccessSource possibleAllow;

    private final Trace trace;

    Explanation(boolean includeSteps, Trace trace) {
      this.trace = trace;
      steps = includeSteps ? new ArrayList<>() : null;
    }

    void record(PolicyContext policy, CompiledRule rule, Match match) {
      if (trace != null) {
        trace.record(policy, rule, match);
      } else if (match == Match.FAILED) {
        throw new IllegalArgumentException(
            "Could not evaluate condition on rule " + rule.getName());
      }
      if (steps != null || match == Match.MATCHED || match == Match.DEFERRED) {
        final AccessSource source =
            new AccessSource()
                .withRole(policy.getRoleName())
                .withPath(policy.getPath())
                .withOwnerTeam(policy.getOwnerTeam())
                .withPolicy(policy.getPolicyName())
                .withRule(rule.getName());
        if (steps != null) {
          steps.add(
              new AccessStep()
                  .withSource(source)
                  .withCondition(rule.getCondition())
                  .withConditionResult(conditionResult(rule, match))
                  .withEffect(AccessStep.Effect.fromValue(rule.getEffect().value()))
                  .withMatched(match == Match.MATCHED));
        }
        collect(source, rule.getEffect(), match);
      }
    }

    private static Boolean conditionResult(CompiledRule rule, Match match) {
      return switch (match) {
        case MATCHED -> rule.getCondition() == null ? null : Boolean.TRUE;
        case NONE -> Boolean.FALSE;
        default -> null;
      };
    }

    private void collect(AccessSource source, Rule.Effect effect, Match match) {
      if (match == Match.MATCHED) {
        if (effect == Rule.Effect.ALLOW) {
          allows.add(source);
        } else if (deny == null) {
          deny = source;
        }
      } else if (match == Match.DEFERRED) {
        if (effect == Rule.Effect.DENY && possibleDeny == null) {
          possibleDeny = source;
        } else if (effect == Rule.Effect.ALLOW && possibleAllow == null) {
          possibleAllow = source;
        }
      }
    }

    AccessDecision finish(SubjectContext subject, ResourceContextInterface resource) {
      final AccessDecision result = new AccessDecision().withSteps(steps);
      if (subject.isAdmin()) {
        result.withDecision(Decision.ALLOW).withReason(Reason.ADMIN);
      } else if (deny != null) {
        result.withDecision(Decision.DENY).withReason(Reason.RULE).withDecidedBy(deny);
        if (!allows.isEmpty()) {
          result.setOverruled(allows);
        }
      } else if (subject.isAssignedReviewer(resource)) {
        result.withDecision(Decision.ALLOW).withReason(Reason.REVIEWER);
      } else {
        decideByAllow(result);
      }
      return result;
    }

    private void decideByAllow(AccessDecision result) {
      if (possibleDeny != null && (!allows.isEmpty() || possibleAllow != null)) {
        result
            .withDecision(Decision.CONDITIONAL)
            .withReason(Reason.RULE)
            .withDecidedBy(possibleDeny);
      } else if (!allows.isEmpty()) {
        result
            .withDecision(Decision.ALLOW)
            .withReason(Reason.RULE)
            .withDecidedBy(allows.getFirst());
      } else if (possibleAllow != null) {
        result
            .withDecision(Decision.CONDITIONAL)
            .withReason(Reason.RULE)
            .withDecidedBy(possibleAllow);
      } else {
        result.withDecision(Decision.DENY).withReason(Reason.NO_RULE);
      }
    }
  }

  /** Checks if the policy has rules that give permission to perform an operation on the given entity. */
  public static void hasPermission(
      @NonNull SubjectContext subjectContext,
      @NonNull ResourceContextInterface resourceContext,
      @NonNull OperationContext operationContext) {
    hasPermission(subjectContext, resourceContext, operationContext, false);
  }

  /**
   * Whether one of the subject's own policies allows {@code operation} on {@code resource} under a
   * condition. A request about the type alone cannot decide such a rule, as its condition may read
   * an entity (its owners, domains or tags), so the subject may still be allowed some entities.
   */
  public static boolean hasConditionalAllow(
      @NonNull SubjectContext subjectContext, String resource, MetadataOperation operation) {
    Iterator<PolicyContext> policies = subjectContext.getPolicies(null);
    boolean found = false;
    while (!found && policies.hasNext()) {
      found =
          policies.next().getRules().stream()
              .anyMatch(rule -> isConditionalAllow(rule, resource, operation));
    }
    return found;
  }

  private static boolean isConditionalAllow(
      CompiledRule rule, String resource, MetadataOperation operation) {
    return rule.getEffect() == Rule.Effect.ALLOW
        && !nullOrEmpty(rule.getCondition())
        && rule.appliesTo(resource, operation);
  }

  /**
   * Deny rules always apply; Allow rules are not needed when the caller is already allowed without
   * them (e.g. a reviewer of the entity).
   */
  public static void hasPermission(
      @NonNull SubjectContext subjectContext,
      @NonNull ResourceContextInterface resourceContext,
      @NonNull OperationContext operationContext,
      boolean allowedWithoutRules) {
    // Restore the full set of requested operations so a reused OperationContext evaluates this
    // decision against the complete list, not one drained by a previous decision. Without this,
    // a first success empties the list and every later decision skips deny evaluation and passes
    // the final check vacuously - an authorization bypass.
    operationContext.resetOperations();

    // First run through all the DENY policies
    evaluateDenySubjectPolicies(subjectContext, resourceContext, operationContext);

    if (!allowedWithoutRules) {
      // Next run through all the ALLOW policies based on the user
      evaluateAllowSubjectPolicies(subjectContext, resourceContext, operationContext);

      if (!operationContext
          .getOperations(resourceContext)
          .isEmpty()) { // Some operations have not been allowed
        throw new MissingGrantException(
            CatalogExceptionMessage.permissionNotAllowed(
                subjectContext.user().getName(), operationContext.getOperations(resourceContext)));
      }
    }
  }

  private static void evaluateDenySubjectPolicies(
      SubjectContext subjectContext,
      ResourceContextInterface resourceContext,
      OperationContext operationContext) {
    Iterator<PolicyContext> policyIterator =
        subjectContext.getPolicies(resourceContext.getOwners());
    evaluatePolicies(policyIterator, subjectContext, resourceContext, operationContext, true);
  }

  private static void evaluateAllowSubjectPolicies(
      SubjectContext subjectContext,
      ResourceContextInterface resourceContext,
      OperationContext operationContext) {
    Iterator<PolicyContext> policyIterator =
        subjectContext.getPolicies(resourceContext.getOwners());
    evaluatePolicies(policyIterator, subjectContext, resourceContext, operationContext, false);
  }

  private static void evaluatePolicies(
      Iterator<PolicyContext> policies,
      SubjectContext subjectContext,
      ResourceContextInterface resourceContext,
      OperationContext operationContext,
      boolean evaluateDeny) {
    // When an operation is allowed by a rule, it is removed from operation context
    // When list of operations is empty in the operation context, all operations have been allowed
    while (policies.hasNext() && !operationContext.getOperations(resourceContext).isEmpty()) {
      PolicyContext context = policies.next();
      for (CompiledRule rule : context.getRules()) {
        LOG.debug(
            "evaluating policy for {} {}:{}:{}",
            evaluateDeny ? "deny" : "allow",
            context.getRoleName(),
            context.getPolicyName(),
            rule.getName());
        if (evaluateDeny) {
          rule.evaluateDenyRule(operationContext, subjectContext, resourceContext, context);
        } else {
          rule.evaluateAllowRule(operationContext, subjectContext, resourceContext, context);
        }
      }
    }
  }

  /** Returns a list of operations that a user can perform on all the resources. */
  public static List<ResourcePermission> listPermission(@NonNull SubjectContext subjectContext) {
    Map<String, ResourcePermission> resourcePermissionMap = initResourcePermissions();

    Iterator<PolicyContext> policies = subjectContext.getPolicies(null);
    while (policies.hasNext()) {
      PolicyContext policyContext = policies.next();
      for (CompiledRule rule : policyContext.getRules()) {
        LOG.debug(
            "evaluating {}:{}:{}\n",
            policyContext.getRoleName(),
            policyContext.getPolicyName(),
            rule.getName());
        rule.evaluatePermission(resourcePermissionMap, policyContext);
      }
    }
    return new ArrayList<>(resourcePermissionMap.values());
  }

  /** Returns a list of operations that a user can perform on all the resources. */
  public static List<ResourcePermission> listPermission(@NonNull List<EntityReference> policies) {
    Map<String, ResourcePermission> resourcePermissionMap = initResourcePermissions();
    PolicyIterator policyIterator = new PolicyIterator("", "", null, policies);
    while (policyIterator.hasNext()) {
      PolicyContext policyContext = policyIterator.next();
      for (CompiledRule rule : policyContext.getRules()) {
        LOG.debug(
            "Evaluating {}:{}:{}\n",
            policyContext.getRoleName(),
            policyContext.getPolicyName(),
            rule.getName());
        rule.evaluatePermission(resourcePermissionMap, policyContext);
      }
    }
    return new ArrayList<>(resourcePermissionMap.values());
  }

  /** Returns a list of operations that a user can perform on the given resource/entity type */
  public static ResourcePermission getPermission(
      @NonNull SubjectContext subjectContext, String resourceType) {
    // Initialize all permissions to NOT_ALLOW
    ResourcePermission resourcePermission = getResourcePermission(resourceType, Access.NOT_ALLOW);

    // Iterate through policies and set the permissions to DENY, ALLOW, CONDITIONAL_DENY, or
    // CONDITIONAL_ALLOW
    Iterator<PolicyContext> policies = subjectContext.getPolicies(null);
    while (policies.hasNext()) {
      PolicyContext policyContext = policies.next();
      for (CompiledRule rule : policyContext.getRules()) {
        LOG.debug(
            "evaluating {}:{}:{}\n",
            policyContext.getRoleName(),
            policyContext.getPolicyName(),
            rule.getName());
        rule.evaluatePermission(resourceType, resourcePermission, policyContext);
      }
    }
    return resourcePermission;
  }

  public static ResourcePermission getPermission(
      @NonNull SubjectContext subjectContext, ResourceContextInterface resourceContext) {
    // Initialize all permissions to NOT_ALLOW
    ResourcePermission resourcePermission =
        getResourcePermission(resourceContext.getResource(), Access.NOT_ALLOW);

    // Iterate through policies and set the permissions to DENY, ALLOW, CONDITIONAL_DENY, or
    // CONDITIONAL_ALLOW
    Iterator<PolicyContext> policies = subjectContext.getPolicies(resourceContext.getOwners());
    while (policies.hasNext()) {
      PolicyContext policyContext = policies.next();
      for (CompiledRule rule : policyContext.getRules()) {
        LOG.debug(
            "evaluating {}:{}:{}\n",
            policyContext.getRoleName(),
            policyContext.getPolicyName(),
            rule.getName());
        rule.evaluatePermission(subjectContext, resourceContext, resourcePermission, policyContext);
      }
    }
    return resourcePermission;
  }

  /** Get list of resources with all their permissions set to given Access */
  public static List<ResourcePermission> getResourcePermissions(Access access) {
    List<ResourcePermission> resourcePermissions = new ArrayList<>();
    for (ResourceDescriptor rd : ResourceRegistry.listResourceDescriptors()) {
      List<Permission> permissions = new ArrayList<>();
      for (MetadataOperation operation : rd.getOperations()) {
        permissions.add(new Permission().withOperation(operation).withAccess(access));
      }
      ResourcePermission resourcePermission =
          new ResourcePermission().withResource(rd.getName()).withPermissions(permissions);
      resourcePermissions.add(resourcePermission);
    }
    return resourcePermissions;
  }

  /** Get list of resources with all their permissions set to given Access */
  public static ResourcePermission getResourcePermission(String resource, Access access) {
    ResourceDescriptor rd = ResourceRegistry.getResourceDescriptor(resource);
    List<Permission> permissions = new ArrayList<>();
    for (MetadataOperation operation : rd.getOperations()) {
      permissions.add(new Permission().withOperation(operation).withAccess(access));
    }
    return new ResourcePermission().withResource(rd.getName()).withPermissions(permissions);
  }

  /**
   * Initialize a map of Resource name to ResourcePermission with for each resource permission for all operations set as
   * NOT_ALLOW
   */
  public static Map<String, ResourcePermission> initResourcePermissions() {
    // For each resource, initialize permission for each operation as NOT_ALLOW
    Collection<ResourcePermission> resourcePermissions = getResourcePermissions(Access.NOT_ALLOW);
    Map<String, ResourcePermission> resourcePermissionMap = new HashMap<>();
    resourcePermissions.forEach(rp -> resourcePermissionMap.put(rp.getResource(), rp));
    return resourcePermissionMap;
  }

  /** Removes the redundant permissions from the list. */
  public static List<Permission> trimPermissions(List<Permission> permissions) {
    boolean viewAllPermission = false;
    boolean editAllPermission = false;
    for (Permission p : permissions) {
      if ((p.getOperation().equals(MetadataOperation.VIEW_ALL)
          && (p.getAccess().equals(Access.ALLOW) || p.getAccess().equals(Access.DENY)))) {
        viewAllPermission = true;
      } else if (p.getOperation().equals(MetadataOperation.EDIT_ALL)
          && (p.getAccess().equals(Access.ALLOW) || p.getAccess().equals(Access.DENY))) {
        editAllPermission = true;
      }
    }
    Iterator<Permission> permissionIterator = permissions.listIterator();
    while (permissionIterator.hasNext()) {
      Permission permission = permissionIterator.next();
      if (viewAllPermission
          && permission.getOperation() != MetadataOperation.VIEW_ALL
          && permission.getOperation().value().startsWith("View")) {
        permissionIterator.remove();
      } else if (editAllPermission
          && permission.getOperation() != MetadataOperation.EDIT_ALL
          && OperationContext.isEditOperation(permission.getOperation())) {
        permissionIterator.remove();
      }
    }
    return permissions;
  }
}
