package org.openmetadata.service.security.policyevaluator;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.openmetadata.schema.type.MetadataOperation.ALL;
import static org.openmetadata.schema.type.MetadataOperation.EDIT_ALL;
import static org.openmetadata.schema.type.MetadataOperation.EDIT_CUSTOM_FIELDS;
import static org.openmetadata.schema.type.MetadataOperation.EDIT_DISPLAY_NAME;
import static org.openmetadata.schema.type.MetadataOperation.EDIT_LINEAGE;
import static org.openmetadata.schema.type.MetadataOperation.VIEW_ALL;
import static org.openmetadata.schema.type.MetadataOperation.VIEW_BASIC;
import static org.openmetadata.schema.type.MetadataOperation.VIEW_QUERIES;
import static org.openmetadata.schema.type.MetadataOperation.VIEW_USAGE;

import jakarta.json.Json;
import jakarta.json.JsonPatch;
import jakarta.ws.rs.core.SecurityContext;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.Permission;
import org.openmetadata.schema.type.Permission.Access;
import org.openmetadata.schema.type.ResourcePermission;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.security.AuthorizationException;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.PolicyDeniedException;
import org.openmetadata.service.security.policyevaluator.SubjectContext.PolicyContext;
import org.openmetadata.service.util.JsonPatchUtils;

class PolicyEvaluatorTest {
  @Test
  public void test_AccessOrderOfPrecedence() {
    //
    // Order of precedence for access Deny > Allow > ConditionalDeny > ConditionalAllow > NotAllow
    //

    // newAccess (Deny|Allow|ConditionDeny|ConditionalAllow|NotAllow) and currentAccess Deny takes
    // precedence
    assertFalse(CompiledRule.overrideAccess(Access.DENY, Access.DENY));
    assertFalse(CompiledRule.overrideAccess(Access.ALLOW, Access.DENY));
    assertFalse(CompiledRule.overrideAccess(Access.CONDITIONAL_DENY, Access.DENY));
    assertFalse(CompiledRule.overrideAccess(Access.CONDITIONAL_ALLOW, Access.DENY));
    assertFalse(CompiledRule.overrideAccess(Access.NOT_ALLOW, Access.DENY));

    // newAccess (Deny) and currentAccess Allow - newAccess Deny takes precedence
    assertTrue(CompiledRule.overrideAccess(Access.DENY, Access.ALLOW));

    // newAccess (Allow|ConditionDeny|ConditionalAllow|NotAllow) and currentAccess Allow takes
    // precedence
    assertFalse(CompiledRule.overrideAccess(Access.ALLOW, Access.ALLOW));
    assertFalse(CompiledRule.overrideAccess(Access.CONDITIONAL_DENY, Access.ALLOW));
    assertFalse(CompiledRule.overrideAccess(Access.CONDITIONAL_ALLOW, Access.ALLOW));
    assertFalse(CompiledRule.overrideAccess(Access.NOT_ALLOW, Access.ALLOW));

    // newAccess (Deny|Allow) and currentAccess ConditionalDeny - newAccess takes precedence
    assertTrue(CompiledRule.overrideAccess(Access.DENY, Access.CONDITIONAL_DENY));
    assertTrue(CompiledRule.overrideAccess(Access.ALLOW, Access.CONDITIONAL_DENY));

    // newAccess (ConditionDeny|ConditionalAllow|NotAllow) and currentAccess ConditionalDeny takes
    // precedence
    assertFalse(CompiledRule.overrideAccess(Access.CONDITIONAL_DENY, Access.CONDITIONAL_DENY));
    assertFalse(CompiledRule.overrideAccess(Access.CONDITIONAL_ALLOW, Access.CONDITIONAL_DENY));
    assertFalse(CompiledRule.overrideAccess(Access.NOT_ALLOW, Access.CONDITIONAL_DENY));

    // newAccess (Deny|Allow|ConditionalDeny) and currentAccess ConditionalAllow - newAccess takes
    // precedence
    assertTrue(CompiledRule.overrideAccess(Access.DENY, Access.CONDITIONAL_ALLOW));
    assertTrue(CompiledRule.overrideAccess(Access.ALLOW, Access.CONDITIONAL_ALLOW));
    assertTrue(CompiledRule.overrideAccess(Access.CONDITIONAL_DENY, Access.CONDITIONAL_ALLOW));

    // newAccess (ConditionalAllow|NotAllow) and currentAccess ConditionalDeny takes precedence
    assertFalse(CompiledRule.overrideAccess(Access.CONDITIONAL_ALLOW, Access.CONDITIONAL_ALLOW));
    assertFalse(CompiledRule.overrideAccess(Access.NOT_ALLOW, Access.CONDITIONAL_ALLOW));

    // newAccess (Deny|Allow|ConditionalDeny|ConditionalAllow) and currentAccess notAllow -
    // newAccess takes precedence
    assertTrue(CompiledRule.overrideAccess(Access.DENY, Access.NOT_ALLOW));
    assertTrue(CompiledRule.overrideAccess(Access.ALLOW, Access.NOT_ALLOW));
    assertTrue(CompiledRule.overrideAccess(Access.CONDITIONAL_DENY, Access.NOT_ALLOW));
    assertTrue(CompiledRule.overrideAccess(Access.CONDITIONAL_ALLOW, Access.NOT_ALLOW));

    // newAccess (ConditionalAllow|NotAllow) and currentAccess ConditionalDeny takes precedence
    assertFalse(CompiledRule.overrideAccess(Access.NOT_ALLOW, Access.NOT_ALLOW));
  }

  @Test
  void trimResourcePermissions() {
    MetadataOperation[] op1 = {
      ALL, VIEW_ALL, VIEW_BASIC, VIEW_QUERIES, EDIT_ALL, EDIT_LINEAGE, EDIT_CUSTOM_FIELDS
    };
    ResourcePermission rp1 = getResourcePermission("r1", Access.DENY, op1);
    rp1.setPermissions(PolicyEvaluator.trimPermissions(rp1.getPermissions()));
    List<MetadataOperation> expectedOp1 = new ArrayList<>(List.of(ALL, VIEW_ALL, EDIT_ALL));

    MetadataOperation[] op2 = {
      ALL, VIEW_BASIC, VIEW_USAGE, EDIT_ALL, EDIT_LINEAGE, EDIT_CUSTOM_FIELDS, EDIT_DISPLAY_NAME
    };
    ResourcePermission rp2 = getResourcePermission("r2", Access.ALLOW, op2);
    rp2.setPermissions(PolicyEvaluator.trimPermissions(rp2.getPermissions()));
    List<MetadataOperation> expectedOp2 =
        new ArrayList<>(List.of(ALL, VIEW_BASIC, VIEW_USAGE, EDIT_ALL));

    List<ResourcePermission> rpList = List.of(rp1, rp2);
    assertEqualsPermissions(expectedOp1, rpList.get(0).getPermissions());
    assertEqualsPermissions(expectedOp2, rpList.get(1).getPermissions());
  }

  @Test
  void trimResourcePermission() {
    MetadataOperation[] operations = {
      ALL, VIEW_ALL, VIEW_BASIC, VIEW_QUERIES, EDIT_ALL, EDIT_LINEAGE, EDIT_CUSTOM_FIELDS
    };
    ResourcePermission rp = getResourcePermission("testResource", Access.ALLOW, operations);
    List<Permission> trimmedPermissions = PolicyEvaluator.trimPermissions(rp.getPermissions());
    rp.setPermissions(trimmedPermissions);
    List<MetadataOperation> expectedOperations = new ArrayList<>(List.of(ALL, VIEW_ALL, EDIT_ALL));
    assertEqualsPermissions(expectedOperations, rp.getPermissions());
  }

  @Test
  void trimPermissions_withNotAllowAccessToViewAll_viewOpsNotTrimmed() {
    List<Permission> permissions =
        getPermissions(OperationContext.getAllOperations(), Access.ALLOW);
    List<MetadataOperation> expectedOperations =
        Arrays.stream(MetadataOperation.values())
            .filter(operation -> !OperationContext.isEditOperation(operation))
            .collect(Collectors.toList());
    expectedOperations.add(EDIT_ALL);
    updateAccess(permissions, VIEW_ALL, Access.NOT_ALLOW);

    List<Permission> actual = PolicyEvaluator.trimPermissions(permissions);
    assertEqualsPermissions(expectedOperations, actual);
  }

  @Test
  void trimPermissions_withConditionalAllowAccessToEditAll_editOpsNotTrimmed() {
    List<Permission> permissions =
        getPermissions(OperationContext.getAllOperations(), Access.ALLOW);
    List<MetadataOperation> expectedOperations =
        Arrays.stream(MetadataOperation.values())
            .filter(operation -> (!operation.value().startsWith("View")))
            .collect(Collectors.toList());
    expectedOperations.add(VIEW_ALL);
    updateAccess(permissions, EDIT_ALL, Access.CONDITIONAL_ALLOW);

    List<Permission> actual = PolicyEvaluator.trimPermissions(permissions);
    assertEqualsPermissions(expectedOperations, actual);
  }

  @Test
  void trimPermissions_withConditionalAccess_notTrimmed() {
    List<Permission> permissions =
        getPermissions(OperationContext.getAllOperations(), Access.ALLOW);
    List<MetadataOperation> expectedOperations = OperationContext.getAllOperations();
    updateAccess(permissions, VIEW_ALL, Access.CONDITIONAL_ALLOW);
    updateAccess(permissions, EDIT_ALL, Access.CONDITIONAL_DENY);

    List<Permission> actual = PolicyEvaluator.trimPermissions(permissions);
    assertEqualsPermissions(expectedOperations, actual);
  }

  @Test
  void aCallerAllowedWithoutRulesIsStillRefusedByADenyRule() {
    SubjectContext subject = subjectWithRules(rule("denyEdit", Rule.Effect.DENY));

    assertThrows(
        PolicyDeniedException.class,
        () -> PolicyEvaluator.hasPermission(subject, tableResource(), editAllOnTable(), true));
  }

  @Test
  void aCallerAllowedWithoutRulesNeedsNoAllowRule() {
    SubjectContext subject = subjectWithRules();

    assertDoesNotThrow(
        () -> PolicyEvaluator.hasPermission(subject, tableResource(), editAllOnTable(), true));
    assertThrows(
        AuthorizationException.class,
        () -> PolicyEvaluator.hasPermission(subject, tableResource(), editAllOnTable()));
  }

  @ParameterizedTest
  @ValueSource(strings = {"copy", "move", "test", "TEST"})
  void skillPackageReadsRequireViewAllBeforeResolvingEdits(String operation) {
    final var resource = mock(ResourceContextInterface.class);
    when(resource.getResource()).thenReturn(Entity.AI_SKILL);
    final var member = Json.createObjectBuilder().add("op", operation);
    if ("test".equalsIgnoreCase(operation)) {
      member.add("path", "/files/0").add("value", "fixture");
    } else {
      member.add("from", "/instructions").add("path", "/description");
    }
    final JsonPatch patch = Json.createPatch(Json.createArrayBuilder().add(member).build());
    final var edit =
        new CompiledRule(
            new Rule()
                .withName("editSkills")
                .withEffect(Rule.Effect.ALLOW)
                .withResources(List.of(Entity.AI_SKILL))
                .withOperations(List.of(EDIT_ALL)));
    final var read =
        new CompiledRule(
            new Rule()
                .withName("readPackage")
                .withEffect(Rule.Effect.ALLOW)
                .withResources(List.of(Entity.AI_SKILL))
                .withOperations(List.of(VIEW_ALL)));
    // Resolving edit operations reads the row and may evaluate the patch to compare tags.
    // An edit-only actor must be refused before that step.
    when(resource.getEntity())
        .thenThrow(new AssertionError("Patch inspected before read authorization"));
    final var denial =
        assertThrows(
            AuthorizationException.class, () -> authorizeSkillPatch(resource, patch, edit));
    assertTrue(denial.getMessage().contains(VIEW_ALL.value()));
    doReturn(null).when(resource).getEntity();
    assertDoesNotThrow(() -> authorizeSkillPatch(resource, patch, edit, read));
    assertDoesNotThrow(
        () ->
            authorizeSkillPatch(
                resource,
                Json.createPatchBuilder().replace("/description", "metadata").build(),
                edit));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "/usedByAgents/0",
        "/dataSources",
        "/changeDescription",
        "/incrementalChangeDescription/fieldsUpdated"
      })
  void skillPatchRequiresTargetVisibilityForUnprojectedSources(final String source) {
    final var resource = mock(ResourceContextInterface.class);
    when(resource.getResource()).thenReturn(Entity.AI_SKILL);
    final var patch = Json.createPatchBuilder().test(source, "fixture").build();
    assertThrows(BadRequestException.class, () -> authorizeSkillPatch(resource, patch));
  }

  private static void authorizeSkillPatch(
      final ResourceContextInterface resource, final JsonPatch patch, final CompiledRule... rules) {
    final SubjectContext subject = subjectWithRules(rules);
    final Authorizer authorizer = mock(Authorizer.class);
    doAnswer(
            call -> {
              PolicyEvaluator.hasPermission(subject, call.getArgument(2), call.getArgument(1));
              return null;
            })
        .when(authorizer)
        .authorize(any(), any(), any());
    JsonPatchUtils.authorize(authorizer, mock(SecurityContext.class), resource, patch);
  }

  @Test
  void reusedPatchChecksTheLabelBeingRemovedFromEachTable() {
    OperationContext request =
        new OperationContext(Entity.TABLE, Json.createPatchBuilder().remove("/tags/0").build());
    SubjectContext subject =
        subjectWithRules(
            viewRule(Rule.Effect.ALLOW, List.of(Entity.TABLE), MetadataOperation.EDIT_TAGS, null));
    ResourceContextInterface classified =
        tableWithLabel("PII.Sensitive", TagLabel.TagSource.CLASSIFICATION);
    ResourceContextInterface glossary =
        tableWithLabel("Business.Term", TagLabel.TagSource.GLOSSARY);

    PolicyEvaluator.hasPermission(subject, classified, request);
    assertThrows(
        PolicyEvaluator.MissingGrantException.class,
        () -> PolicyEvaluator.hasPermission(subject, glossary, request));
  }

  private static ResourceContextInterface tableWithLabel(String fqn, TagLabel.TagSource source) {
    ResourceContextInterface resource = tableResource();
    TagLabel label = new TagLabel().withTagFQN(fqn).withSource(source);
    doReturn(new Table().withTags(List.of(label))).when(resource).getEntity();
    return resource;
  }

  @Test
  void anOwnerConditionedViewIsAConditionalAllowOnTheTypesItNames() {
    SubjectContext subject =
        subjectWithRules(
            viewRule(Rule.Effect.ALLOW, List.of(Entity.GLOSSARY_TERM), VIEW_ALL, "isOwner()"));

    assertTrue(PolicyEvaluator.hasConditionalAllow(subject, Entity.GLOSSARY_TERM, VIEW_ALL));
    assertTrue(PolicyEvaluator.hasConditionalAllow(subject, Entity.GLOSSARY_TERM, VIEW_BASIC));
    assertFalse(PolicyEvaluator.hasConditionalAllow(subject, Entity.METRIC, VIEW_ALL));
  }

  @Test
  void aConditionalAllowOnAllResourcesCoversEveryViewOperation() {
    SubjectContext subject =
        subjectWithRules(viewRule(Rule.Effect.ALLOW, List.of("All"), ALL, "isOwner()"));

    assertTrue(PolicyEvaluator.hasConditionalAllow(subject, Entity.PAGE, VIEW_ALL));
  }

  @Test
  void neitherAnUnconditionalAllowNorAConditionalDenyIsAConditionalAllow() {
    SubjectContext subject =
        subjectWithRules(
            viewRule(Rule.Effect.ALLOW, List.of(Entity.METRIC), VIEW_ALL, null),
            viewRule(Rule.Effect.DENY, List.of(Entity.METRIC), VIEW_ALL, "!isOwner()"));

    assertFalse(PolicyEvaluator.hasConditionalAllow(subject, Entity.METRIC, VIEW_ALL));
  }

  @Test
  void aConditionalAllowOfAnotherOperationDoesNotCount() {
    SubjectContext subject =
        subjectWithRules(
            viewRule(Rule.Effect.ALLOW, List.of(Entity.METRIC), EDIT_ALL, "isOwner()"));

    assertFalse(PolicyEvaluator.hasConditionalAllow(subject, Entity.METRIC, VIEW_ALL));
  }

  private static CompiledRule viewRule(
      Rule.Effect effect, List<String> resources, MetadataOperation operation, String condition) {
    return new CompiledRule(
        new Rule()
            .withName("rule")
            .withEffect(effect)
            .withResources(resources)
            .withOperations(List.of(operation))
            .withCondition(condition));
  }

  private static SubjectContext subjectWithRules(CompiledRule... rules) {
    SubjectContext subject = mock(SubjectContext.class);
    when(subject.user()).thenReturn(new User().withName("reviewer"));
    when(subject.getPolicies(any()))
        .thenAnswer(
            invocation ->
                List.of(new PolicyContext(null, null, "role", "policy", List.of(rules)))
                    .iterator());
    return subject;
  }

  private static CompiledRule rule(String name, Rule.Effect effect) {
    return new CompiledRule(
        new Rule()
            .withName(name)
            .withEffect(effect)
            .withResources(List.of(Entity.TABLE))
            .withOperations(List.of(EDIT_ALL)));
  }

  private static ResourceContextInterface tableResource() {
    ResourceContextInterface resource = mock(ResourceContextInterface.class);
    when(resource.getResource()).thenReturn(Entity.TABLE);
    return resource;
  }

  private static OperationContext editAllOnTable() {
    return new OperationContext(Entity.TABLE, EDIT_ALL);
  }

  public static void assertEqualsPermissions(
      List<MetadataOperation> expectedOperations, List<Permission> actual) {
    assertEquals(expectedOperations.size(), actual.size());

    Comparator<Permission> comparator = Comparator.comparing(Permission::getOperation);
    actual.sort(comparator);
    Collections.sort(expectedOperations);
    for (int i = 0; i < expectedOperations.size(); i++) {
      assertEquals(expectedOperations.get(i).value(), actual.get(i).getOperation().value());
    }
  }

  public static List<Permission> getPermissions(List<MetadataOperation> operations, Access access) {
    ArrayList<Permission> permissions = new ArrayList<>();
    operations.forEach(operation -> permissions.add(getPermission(operation, access)));
    return permissions;
  }

  public static void updateAccess(
      List<Permission> permissions, final MetadataOperation operation, Access access) {
    permissions.forEach(
        permission -> {
          if (permission.getOperation().equals(operation)) permission.setAccess(access);
        });
  }

  public static ResourcePermission getResourcePermission(
      String resourceName, Access access, MetadataOperation... operations) {
    ResourcePermission rp = new ResourcePermission();
    List<Permission> permissions = new ArrayList<>();
    rp.setResource(resourceName);
    for (MetadataOperation operation : operations) {
      permissions.add(new Permission().withAccess(access).withOperation(operation));
    }
    rp.setPermissions(permissions);
    return rp;
  }

  public static Permission getPermission(MetadataOperation operation, Access access) {
    Permission permission = new Permission().withOperation(operation);
    permission.setAccess(access);
    return permission;
  }
}
