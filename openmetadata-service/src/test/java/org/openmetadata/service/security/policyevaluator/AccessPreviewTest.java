package org.openmetadata.service.security.policyevaluator;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.spy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.apache.commons.io.IOUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.common.utils.CommonUtil;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.permissions.AccessAssignment;
import org.openmetadata.schema.api.permissions.AccessDecision;
import org.openmetadata.schema.api.permissions.AccessDecision.Decision;
import org.openmetadata.schema.api.permissions.AccessDecision.Reason;
import org.openmetadata.schema.api.permissions.AccessDraft;
import org.openmetadata.schema.api.permissions.AccessPrincipal;
import org.openmetadata.schema.api.permissions.AccessWhatIf;
import org.openmetadata.schema.api.permissions.DraftPolicy;
import org.openmetadata.schema.api.permissions.DraftRole;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.services.ingestionPipelines.IngestionPipeline;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.security.PolicyDeniedException;
import org.openmetadata.service.security.policyevaluator.PreviewPolicies.SavedPolicy;
import org.openmetadata.service.security.policyevaluator.SubjectContext.PolicyContext;
import org.openmetadata.service.security.policyevaluator.TeamHierarchyResolver.TeamNode;

class AccessPreviewTest {
  private final SubjectContext subject = new SubjectContext(new User().withName("alex"), null);

  private static Stream<String> seedPolicies() throws IOException {
    return CommonUtil.getResources(Pattern.compile(".*json/data/policy/[^/]+[.]json$")).stream()
        .distinct()
        .sorted();
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("seedPolicies")
  void debuggerAgreesWithEnforcementForEachSeed(String path) throws IOException {
    final Policy seed =
        JsonUtils.readValue(
            IOUtils.resourceToString("/" + path, StandardCharsets.UTF_8), Policy.class);
    final var policies =
        List.of(
            new PolicyContext(
                Entity.USER,
                subject.user().getName(),
                "seed",
                seed.getName(),
                CompiledRule.enforcedRules(seed)));
    // Isolate the seed at the cache boundary. Enforcement reads it separately for deny and allow.
    final var principal = spy(subject);
    doAnswer(ignored -> policies.iterator()).when(principal).getPolicies(any());

    final var results =
        seedProbes().stream().map(probe -> compareEnforcement(principal, policies, probe)).toList();
    assertTrue(
        results.stream().anyMatch(result -> result.getDecision() == Decision.DENY),
        "No refusal exercised");
    assertEquals(
        seed.getRules().stream().map(Rule::getEffect).map(Enum::name).collect(Collectors.toSet()),
        results.stream()
            .filter(result -> result.getReason() == Reason.RULE)
            .map(result -> result.getDecision().name())
            .collect(Collectors.toSet()),
        "Probes must exercise each effect declared by the seed");
  }

  private static AccessDecision compareEnforcement(
      SubjectContext principal, List<PolicyContext> policies, Probe probe) {
    final var asset = probe.asset();
    final var operation = new OperationContext(asset.getResource(), probe.operation());
    final var preview =
        PolicyEvaluator.explain(principal, asset, probe.operation(), policies, true);
    final Executable enforce = () -> PolicyEvaluator.hasPermission(principal, asset, operation);
    final String label =
        asset.getResource()
            + " "
            + probe.operation()
            + " "
            + asset.getEntity()
            + " owners "
            + asset.getOwners();
    switch (preview.getDecision()) {
      case ALLOW -> {
        assertEquals(Reason.RULE, preview.getReason(), label);
        assertDoesNotThrow(enforce, label);
      }
      case DENY -> {
        if (preview.getReason() == Reason.RULE) {
          assertThrows(PolicyDeniedException.class, enforce, label);
        } else {
          assertEquals(Reason.NO_RULE, preview.getReason(), label);
          assertThrows(PolicyEvaluator.MissingGrantException.class, enforce, label);
        }
      }
      case CONDITIONAL -> fail("Unexpected conditional decision for " + label);
    }
    return preview;
  }

  private record Probe(ResourceContextInterface asset, MetadataOperation operation) {}

  private List<Probe> seedProbes() {
    final var alex = new EntityReference().withType(Entity.USER).withName(subject.user().getName());
    final var task =
        new TaskResourceContext(new Task().withId(UUID.randomUUID()).withCreatedBy(alex));
    final var table = asset(Entity.TABLE, new Table());
    final var user = asset(Entity.USER, new User().withIsAdmin(false));
    return List.of(
        new Probe(table, MetadataOperation.VIEW_BASIC),
        new Probe(table, MetadataOperation.EDIT_DISPLAY_NAME),
        new Probe(asset(Entity.TABLE, new Table(), alex), MetadataOperation.EDIT_DESCRIPTION),
        new Probe(user, MetadataOperation.IMPERSONATE),
        new Probe(asset(Entity.USER, new User().withIsAdmin(true)), MetadataOperation.IMPERSONATE),
        new Probe(user, MetadataOperation.CREATE),
        new Probe(
            asset(Entity.INGESTION_PIPELINE, new IngestionPipeline()),
            MetadataOperation.VIEW_BASIC),
        new Probe(asset(Entity.ONTOLOGY, new Ontology()), MetadataOperation.VIEW_BASIC),
        new Probe(new SeedAsset("scim", null, List.of()), MetadataOperation.VIEW_SCIM),
        new Probe(task, MetadataOperation.CLOSE_TASK),
        new Probe(task, MetadataOperation.RESOLVE_TASK),
        new Probe(
            asset(Entity.DATABASE_SERVICE, new DatabaseService(), alex), MetadataOperation.TRIGGER),
        new Probe(
            asset(Entity.DATABASE_SERVICE, new DatabaseService()), MetadataOperation.TRIGGER));
  }

  private record SeedAsset(String type, EntityInterface<?> entity, List<EntityReference> owners)
      implements ResourceContextInterface {
    @Override
    public String getResource() {
      return type;
    }

    @Override
    public EntityInterface<?> getEntity() {
      return entity;
    }

    @Override
    public List<EntityReference> getOwners() {
      return owners;
    }

    @Override
    public List<EntityReference> getDomains() {
      return List.of();
    }

    @Override
    public List<TagLabel> getTags() {
      return List.of();
    }
  }

  private static SeedAsset asset(
      String type, EntityInterface<?> entity, EntityReference... owners) {
    entity.setId(UUID.randomUUID());
    return new SeedAsset(type, entity, List.of(owners));
  }

  @Test
  void conditionalDenyDoesNotOverruleAMatchedAllow() {
    var rules = List.of(rule(Rule.Effect.ALLOW, null), rule(Rule.Effect.DENY, "isOwner()"));
    var decision =
        PolicyEvaluator.explain(
            subject,
            PreviewResource.type(Entity.TABLE),
            MetadataOperation.VIEW_BASIC,
            List.of(policy(rules)),
            false);
    assertEquals(Decision.CONDITIONAL, decision.getDecision());
    assertEquals("deny", decision.getDecidedBy().getRule());
    assertNull(decision.getOverruled());
    assertNull(decision.getSteps());
  }

  @Test
  void explicitDenyBeatsAllowRegardlessOfOrder() {
    var rules = List.of(rule(Rule.Effect.ALLOW, null), rule(Rule.Effect.DENY, null));
    var decision =
        PolicyEvaluator.explain(
            subject,
            PreviewResource.type(Entity.TABLE),
            MetadataOperation.VIEW_BASIC,
            List.of(policy(rules)),
            true);
    assertEquals(Decision.DENY, decision.getDecision());
    assertEquals(Reason.RULE, decision.getReason());
    assertEquals(1, decision.getOverruled().size());
    assertEquals("allow", decision.getOverruled().getFirst().getRule());
    assertEquals(2, decision.getSteps().size());
  }

  @Test
  void traceSeparatesSkippedConditionsFromFalseResults() {
    final var outside = rule(Rule.Effect.ALLOW, "isOwner()");
    outside.setOperations(List.of(MetadataOperation.DELETE));
    final var policies =
        List.of(
            policy(
                List.of(
                    outside,
                    rule(Rule.Effect.ALLOW, null),
                    rule(Rule.Effect.DENY, "isOwner()"),
                    rule(Rule.Effect.ALLOW, "noOwner()"))));
    final var asset =
        new PreviewResource(
            Entity.TABLE, null, new AccessWhatIf().withOwners(List.of()), List.of());
    final var result =
        PolicyEvaluator.explain(subject, asset, MetadataOperation.VIEW_BASIC, policies, true);
    final var steps = result.getSteps();
    assertNull(steps.get(0).getConditionResult());
    assertNull(steps.get(1).getConditionResult());
    assertEquals(Boolean.FALSE, steps.get(2).getConditionResult());
    assertEquals(Boolean.TRUE, steps.get(3).getConditionResult());
    assertNull(result.getDecidedBy().getOwnerTeam());
    assertNull(result.getOverruled());
    final var deferred =
        PolicyEvaluator.explain(
            subject,
            PreviewResource.type(Entity.TABLE),
            MetadataOperation.VIEW_BASIC,
            policies,
            true);
    assertNull(deferred.getSteps().get(2).getConditionResult());
  }

  @Test
  void omittedOverridesPreserveValuesWhileEmptyArraysClearThem() {
    final var omitted = JsonUtils.readValue("{}", AccessWhatIf.class);
    final var cleared =
        JsonUtils.readValue(
            """
        {"owners":[],"tags":[],"domains":[]}
        """, AccessWhatIf.class);
    assertNull(omitted.getOwners());
    assertNull(omitted.getTags());
    assertNull(omitted.getDomains());
    assertEquals(List.of(), cleared.getOwners());
    assertEquals(List.of(), cleared.getTags());
    assertEquals(List.of(), cleared.getDomains());
  }

  @Test
  void reviewerUsesTheSameOntologyExceptionAndDenyPrecedenceAsEnforcement() {
    final var id = UUID.randomUUID();
    final var reviewer = new SubjectContext(new User().withId(id).withName("alex"), null);
    final var asset =
        new Glossary()
            .withId(UUID.randomUUID())
            .withReviewers(List.of(new EntityReference().withType(Entity.USER).withId(id)));
    final var context = new ResourceContext<>(Entity.GLOSSARY, asset, null);
    final var glossary = new PreviewResource(Entity.GLOSSARY, context, null, null);
    final var operation = MetadataOperation.EDIT_DISPLAY_NAME;
    assertEquals(
        Reason.REVIEWER,
        PolicyEvaluator.explain(reviewer, glossary, operation, List.of(), false).getReason());
    assertEquals(
        Decision.DENY,
        PolicyEvaluator.explain(
                reviewer,
                glossary,
                operation,
                List.of(policy(List.of(rule(Rule.Effect.DENY, null)))),
                false)
            .getDecision());
    for (String type :
        List.of(
            Entity.ONTOLOGY,
            Entity.ONTOLOGY_CONCEPT,
            Entity.ONTOLOGY_PROPERTY,
            Entity.ONTOLOGY_RELEASE,
            Entity.ONTOLOGY_AXIOM,
            Entity.ONTOLOGY_SHAPE,
            Entity.ONTOLOGY_CHANGE_SET)) {
      final var restricted = new PreviewResource(type, context, null, null);
      assertEquals(
          Reason.NO_RULE,
          PolicyEvaluator.explain(reviewer, restricted, operation, List.of(), false).getReason(),
          type);
    }
  }

  @Test
  void unnamedPolicyContextHasNoPath() {
    assertEquals(List.of(), new PolicyContext(null, null, "role", "policy", List.of()).getPath());
  }

  @Test
  void omittedConditionIsUnconditionalButAnEmptyExpressionIsInvalid() {
    final var policy =
        new DraftPolicy().withName("edit").withRules(List.of(rule(Rule.Effect.ALLOW, null)));
    final var draft = new AccessDraft().withPolicies(List.of(policy));
    AccessPreview.validateDraft(draft);
    policy.getRules().getFirst().setCondition("");
    final var failure =
        assertThrows(IllegalArgumentException.class, () -> AccessPreview.validateDraft(draft));
    assertTrue(failure.getMessage().contains("condition"));
  }

  @Test
  void inheritedSourcesStartAtOrganizationAndDirectRolesComeLast() {
    final var group = team("group");
    final var org = team(Entity.ORGANIZATION_NAME);
    final var parent = team("department");
    final var ref = new EntityReference().withName("read");
    final var user = new User().withName("alex").withTeams(List.of(group)).withRoles(List.of(ref));
    final var principal =
        new AccessPrincipal().withName(user.getName()).withType(AccessPrincipal.Type.USER);
    final var hierarchy =
        Map.of(
            group.getId(),
                new TeamNode(
                    group.getId(), group.getName(), List.of(parent), List.of(ref), List.of()),
            parent.getId(),
                new TeamNode(
                    parent.getId(), parent.getName(), List.of(org), List.of(ref), List.of()),
            org.getId(),
                new TeamNode(org.getId(), org.getName(), List.of(), List.of(ref), List.of()));
    final var draft =
        new AccessDraft()
            .withRoles(List.of(new DraftRole().withName("read").withPolicies(List.of("rule"))))
            .withPolicies(
                List.of(
                    new DraftPolicy()
                        .withName("rule")
                        .withRules(List.of(rule(Rule.Effect.ALLOW, null)))));
    final var inputs =
        new PreviewPolicies(new EmptyCatalog(), draft).resolve(principal, user, hierarchy);
    assertEquals(
        List.of(
            List.of(Entity.ORGANIZATION_NAME, "department", "group", "alex"),
            List.of("department", "group", "alex"),
            List.of("group", "alex"),
            List.of("alex")),
        inputs.policies().stream().map(PolicyContext::getPath).toList());
  }

  @Test
  void invalidUnassignedConditionIsRejected() {
    var draft =
        new AccessDraft()
            .withPolicies(
                List.of(
                    new DraftPolicy()
                        .withName("orphan")
                        .withRules(List.of(rule(Rule.Effect.DENY, "unknownCondition()")))));
    var error =
        assertThrows(IllegalArgumentException.class, () -> AccessPreview.validateDraft(draft));
    assertTrue(error.getMessage().contains("condition"));
  }

  private PolicyContext policy(List<CompiledRule> rules) {
    return new PolicyContext(Entity.USER, "alex", "editor", "edit", rules);
  }

  private CompiledRule rule(Rule.Effect effect, String condition) {
    return new CompiledRule(
        new Rule()
            .withName(effect.value())
            .withEffect(effect)
            .withResources(List.of(Entity.ALL_RESOURCES))
            .withOperations(List.of(MetadataOperation.ALL))
            .withCondition(condition));
  }

  @Test
  void roleReplacementAndAssignmentCannotPublishDraftRules() {
    final EntityReference group = team("group");
    final EntityReference parent = team("department");
    final EntityReference org = team(Entity.ORGANIZATION_NAME);
    final Map<UUID, TeamNode> graph =
        Map.of(
            group.getId(),
            node(group, List.of(parent)),
            parent.getId(),
            node(parent, List.of(org)),
            org.getId(),
            node(org, List.of()));
    final User user = new User().withName("alex").withTeams(List.of(group));
    final AccessPrincipal principal =
        new AccessPrincipal().withType(AccessPrincipal.Type.USER).withName(user.getName());
    final AccessDraft draft =
        new AccessDraft()
            .withRoles(
                List.of(new DraftRole().withName("newRole").withPolicies(List.of("newPolicy"))))
            .withPolicies(
                List.of(
                    new DraftPolicy()
                        .withName("newPolicy")
                        .withRules(List.of(rule(Rule.Effect.ALLOW, "hasAnyRole('newRole')")))))
            .withAssignments(
                List.of(
                    new AccessAssignment()
                        .withRole("newRole")
                        .withTo(
                            new AccessPrincipal()
                                .withName(org.getName())
                                .withType(AccessPrincipal.Type.TEAM))));
    AccessPreview.validateDraft(draft);
    final PreviewPolicies saved = new PreviewPolicies(new EmptyCatalog(), new AccessDraft());
    final PreviewPolicies proposed = new PreviewPolicies(new EmptyCatalog(), draft);
    final PreviewResource asset =
        new PreviewResource(
            Entity.TABLE, null, new AccessWhatIf().withOwners(List.of()), List.of());
    final var before = saved.resolve(principal, user, graph);
    final var after = proposed.resolve(principal, user, graph);
    assertEquals(Decision.DENY, decision(before, asset).getDecision());
    assertEquals(Decision.ALLOW, decision(after, asset).getDecision());
    assertEquals(
        List.of(Entity.ORGANIZATION_NAME, "department", "group", "alex"),
        decision(after, asset).getDecidedBy().getPath());
    assertEquals(
        Decision.DENY, decision(saved.resolve(principal, user, graph), asset).getDecision());
  }

  @Test
  void replacingExistingRoleRemovesPreviouslyReachablePolicy() {
    final User user =
        new User().withName("alex").withRoles(List.of(new EntityReference().withName("role")));
    final AccessPrincipal principal =
        new AccessPrincipal().withName("alex").withType(AccessPrincipal.Type.USER);
    final PreviewPolicies.Saved catalog =
        new PreviewPolicies.Saved() {
          public List<String> policies(String name) {
            return List.of("read");
          }

          public SavedPolicy policy(String name) {
            return new SavedPolicy(true, List.of(rule(Rule.Effect.ALLOW, null)));
          }
        };
    final var draft =
        new AccessDraft()
            .withRoles(List.of(new DraftRole().withName("role").withPolicies(List.of())));
    final var saved =
        new PreviewPolicies(catalog, new AccessDraft()).resolve(principal, user, Map.of());
    final var changed = new PreviewPolicies(catalog, draft).resolve(principal, user, Map.of());
    assertEquals(Decision.ALLOW, decision(saved, PreviewResource.type(Entity.TABLE)).getDecision());
    assertEquals(
        Decision.DENY, decision(changed, PreviewResource.type(Entity.TABLE)).getDecision());
  }

  @Test
  void ownerOnlyTeamSuppliesDeniesAndUsesTheDraftReplacement() {
    final var owner = team("outside");
    final var ref = new EntityReference().withName("guard");
    final var parent = team("parent");
    final var node =
        new TeamNode(owner.getId(), owner.getName(), List.of(parent), List.of(ref), List.of());
    final var ancestor =
        new TeamNode(parent.getId(), parent.getName(), List.of(), List.of(ref), List.of(ref));
    final var draft =
        new AccessDraft()
            .withPolicies(
                List.of(
                    new DraftPolicy()
                        .withName(ref.getName())
                        .withRules(
                            List.of(rule(Rule.Effect.ALLOW, null), rule(Rule.Effect.DENY, null)))));
    draft.setRoles(
        List.of(new DraftRole().withName(ref.getName()).withPolicies(List.of(ref.getName()))));
    final var graph = new PreviewPolicies(new EmptyCatalog(), draft);
    final var input = new PreviewPolicies.Inputs(subject, List.of(), Set.of());
    final var resource =
        new PreviewResource(Entity.TABLE, null, new AccessWhatIf(), List.of(owner));
    final var policies =
        graph.withOwnerDenies(
            input, resource.getOwners(), Map.of(owner.getId(), node, parent.getId(), ancestor));
    final var result =
        PolicyEvaluator.explain(subject, resource, MetadataOperation.VIEW_BASIC, policies, true);
    assertEquals(Decision.DENY, result.getDecision());
    assertEquals(1, result.getSteps().size());
    assertEquals(List.of(parent.getName(), owner.getName()), result.getDecidedBy().getPath());
    assertNull(result.getDecidedBy().getRole());
    assertEquals(owner.getName(), result.getDecidedBy().getOwnerTeam());
    assertEquals(owner.getName(), result.getSteps().getFirst().getSource().getOwnerTeam());
    assertNull(result.getOverruled());
  }

  @Test
  void hypotheticalDomainRequiresMembershipEvenWithoutAnAsset() {
    final var policies = List.of(policy(List.of(rule(Rule.Effect.ALLOW, "hasDomain()"))));
    final var resource =
        new PreviewResource(
            Entity.TABLE,
            null,
            new AccessWhatIf().withDomains(List.of("Finance.Payroll")),
            List.of());
    final var parent =
        new SubjectContext(
            new User()
                .withName("parent")
                .withDomains(List.of(new EntityReference().withFullyQualifiedName("Finance"))),
            null);
    assertEquals(
        Decision.DENY,
        PolicyEvaluator.explain(subject, resource, MetadataOperation.VIEW_BASIC, policies, false)
            .getDecision());
    assertEquals(
        Decision.ALLOW,
        PolicyEvaluator.explain(parent, resource, MetadataOperation.VIEW_BASIC, policies, false)
            .getDecision());
  }

  @Test
  void attributesAreLocalToOneHypotheticalCheck() {
    final var policy =
        policy(
            List.of(
                rule(
                    Rule.Effect.ALLOW,
                    "isOwner() && matchAnyTag('Tier.Gold') && matchAnyDomain('Finance')")));
    final var whatIf =
        new AccessWhatIf().withTags(List.of("Tier.Gold")).withDomains(List.of("Finance"));
    final var owner =
        new EntityReference().withType(Entity.USER).withName(subject.user().getName());
    final var withOwner = new PreviewResource(Entity.TABLE, null, whatIf, List.of(owner));
    final var cleared = new PreviewResource(Entity.TABLE, null, whatIf, List.of());
    assertEquals(
        Decision.ALLOW,
        PolicyEvaluator.explain(
                subject, withOwner, MetadataOperation.VIEW_BASIC, List.of(policy), false)
            .getDecision());
    assertEquals(
        Decision.DENY,
        PolicyEvaluator.explain(
                subject, cleared, MetadataOperation.VIEW_BASIC, List.of(policy), false)
            .getDecision());
  }

  private static final class EmptyCatalog implements PreviewPolicies.Saved {
    public List<String> policies(String name) {
      return List.of();
    }

    public SavedPolicy policy(String name) {
      return new SavedPolicy(true, List.of());
    }
  }

  private AccessDecision decision(PreviewPolicies.Inputs inputs, PreviewResource resource) {
    return PolicyEvaluator.explain(
        inputs.subject(), resource, MetadataOperation.VIEW_BASIC, inputs.policies(), false);
  }

  private TeamNode node(EntityReference team, List<EntityReference> parents) {
    return new TeamNode(team.getId(), team.getName(), parents, List.of(), List.of());
  }

  private EntityReference team(String name) {
    return new EntityReference().withId(UUID.randomUUID()).withType(Entity.TEAM).withName(name);
  }
}
