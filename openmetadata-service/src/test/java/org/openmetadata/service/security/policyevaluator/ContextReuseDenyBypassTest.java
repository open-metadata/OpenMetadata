package org.openmetadata.service.security.policyevaluator;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.spy;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.service.Entity;
import org.openmetadata.service.security.PolicyDeniedException;
import org.openmetadata.service.security.policyevaluator.SubjectContext.PolicyContext;

class ContextReuseDenyBypassTest {
  private final SubjectContext subject = subjectWithPolicies();
  private final ResourceContextInterface owned = policyResource("caller");
  private final ResourceContextInterface other = policyResource("someone-else");

  @Test
  void freshOperationContextEnforcesConditionalDeny() {
    assertDoesNotThrow(() -> PolicyEvaluator.hasPermission(subject, owned, viewPolicy()));
    assertThrows(
        PolicyDeniedException.class,
        () -> PolicyEvaluator.hasPermission(subject, other, viewPolicy()));
  }

  @Test
  void reusedOperationContextEnforcesConditionalDenyAfterAllow() {
    OperationContext context = viewPolicy();
    PolicyEvaluator.hasPermission(subject, owned, context);
    assertThrows(
        PolicyDeniedException.class, () -> PolicyEvaluator.hasPermission(subject, other, context));
  }

  @Test
  void reusedOperationContextEnforcesDenyAfterDeny() {
    OperationContext context = viewPolicy();
    assertThrows(
        PolicyDeniedException.class, () -> PolicyEvaluator.hasPermission(subject, other, context));
    assertThrows(
        PolicyDeniedException.class, () -> PolicyEvaluator.hasPermission(subject, other, context));
  }

  @Test
  void reusedOperationContextAllowsOwnedPolicies() {
    OperationContext context = viewPolicy();
    PolicyEvaluator.hasPermission(subject, owned, context);
    assertDoesNotThrow(() -> PolicyEvaluator.hasPermission(subject, owned, context));
  }

  @Test
  void resetOperationsRestoresDrainedList() {
    OperationContext context = viewPolicy();
    PolicyEvaluator.hasPermission(subject, owned, context);
    assertTrue(context.getOperations(owned).isEmpty());
    context.resetOperations();
    assertEquals(List.of(MetadataOperation.VIEW_ALL), context.getOperations(owned));
  }

  private static OperationContext viewPolicy() {
    return new OperationContext(Entity.POLICY, MetadataOperation.VIEW_ALL);
  }

  private static SubjectContext subjectWithPolicies() {
    SubjectContext subject = spy(new SubjectContext(new User().withName("caller"), null));
    List<PolicyContext> policies = policies();
    doAnswer(invocation -> policies.iterator()).when(subject).getPolicies(anyList());
    return subject;
  }

  private static List<PolicyContext> policies() {
    CompiledRule allowRule =
        new CompiledRule(
            new Rule()
                .withName("allow-view-all")
                .withResources(List.of(Entity.POLICY))
                .withOperations(List.of(MetadataOperation.VIEW_ALL))
                .withEffect(Rule.Effect.ALLOW));
    CompiledRule denyRule =
        new CompiledRule(
            new Rule()
                .withName("deny-not-owner")
                .withResources(List.of(Entity.POLICY))
                .withOperations(List.of(MetadataOperation.VIEW_ALL))
                .withEffect(Rule.Effect.DENY)
                .withCondition("!isOwner()"));
    PolicyContext policyContext =
        new PolicyContext(
            Entity.ROLE, "callerRole", "callerRole", "callerPolicy", List.of(allowRule, denyRule));
    return List.of(policyContext);
  }

  private static ResourceContextInterface policyResource(String ownerName) {
    EntityReference owner = userRef(ownerName);
    return new ResourceContextInterface() {
      @Override
      public String getResource() {
        return Entity.POLICY;
      }

      @Override
      public List<EntityReference> getOwners() {
        return List.of(owner);
      }

      @Override
      public List<TagLabel> getTags() {
        return null;
      }

      @Override
      public EntityInterface<?> getEntity() {
        return null;
      }

      @Override
      public List<EntityReference> getDomains() {
        return null;
      }

      @Override
      public boolean isEntityTypeLevel() {
        return false;
      }
    };
  }

  private static EntityReference userRef(String name) {
    return new EntityReference().withType(Entity.USER).withName(name).withFullyQualifiedName(name);
  }
}
