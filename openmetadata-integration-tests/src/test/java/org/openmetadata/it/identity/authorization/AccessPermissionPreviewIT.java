package org.openmetadata.it.identity.authorization;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.StreamSupport;
import org.apache.http.client.HttpResponseException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.factories.TeamHierarchyTestFactory;
import org.openmetadata.it.factories.UserTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.permissions.AccessAssignment;
import org.openmetadata.schema.api.permissions.AccessCheck;
import org.openmetadata.schema.api.permissions.AccessDecision.Decision;
import org.openmetadata.schema.api.permissions.AccessDraft;
import org.openmetadata.schema.api.permissions.AccessEvaluation;
import org.openmetadata.schema.api.permissions.AccessPrincipal;
import org.openmetadata.schema.api.permissions.AccessPrincipal.Type;
import org.openmetadata.schema.api.permissions.AccessWhatIf;
import org.openmetadata.schema.api.permissions.DraftPolicy;
import org.openmetadata.schema.api.permissions.DraftRole;
import org.openmetadata.schema.api.permissions.EvaluateAccess;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateTeam;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.sdk.test.util.RestClient;
import org.openmetadata.service.Entity;

@ExtendWith(TestNamespaceExtension.class)
class AccessPermissionPreviewIT {
  private static final String PATH = "v1/permissions/debug/evaluate";
  private static final String TEAM = "v1/permissions/debug/team/";
  private static final String ADMIN = "admin";
  private static final String ALL = "all";
  private static final String OTHER = "Other";

  @Test
  void inheritedAccessShowsOnlyTheMemberWhoseDraftDiffers(TestNamespace ns)
      throws HttpResponseException {
    final Team group =
        ns.trackRoot(
            Entity.TEAM,
            TeamHierarchyTestFactory.team(
                new CreateTeam()
                    .withName(ns.shortPrefix("preview"))
                    .withTeamType(CreateTeam.TeamType.GROUP)));
    final String member = createMember(ns, group, "one");
    createMember(ns, group, "two");
    final RestClient admin = RestClient.admin();
    final JsonNode debug = admin.get(TEAM + group.getName(), JsonNode.class);
    assertEquals(group.getId().toString(), debug.at("/user/id").asText());
    assertTrue(
        StreamSupport.stream(debug.required("teamPermissions").spliterator(), false)
            .anyMatch(team -> Entity.ORGANIZATION_NAME.equals(team.at("/team/name").asText())));
    final EvaluateAccess request =
        request(principal(Type.TEAM, group.getName())).withIncludeSteps(true);
    final var result =
        admin
            .create(PATH, request.withDraft(denyView(ns, member)), AccessEvaluation.class)
            .getResults()
            .getFirst();
    assertEquals(Decision.ALLOW, result.getSaved().getDecision());
    assertFalse(result.getSaved().getSteps().isEmpty());
    assertEquals(2, result.getMembersTotal());
    assertEquals(2, result.getMembersChecked());
    assertEquals(1, result.getMembers().size());
    assertEquals(member, result.getMembers().getFirst().getPrincipal().getName());
    assertEquals(Decision.DENY, result.getMembers().getFirst().getWithDraft().getDecision());
    final var again =
        admin.create(PATH, request.withDraft(null), AccessEvaluation.class).getResults().getFirst();
    assertTrue(again.getMembers().isEmpty());
  }

  @Test
  void selfMayPreviewButCannotAddAnotherPrincipalOrInspectATeam(TestNamespace ns)
      throws HttpResponseException {
    final var user = UserTestFactory.createUser(ns, "self");
    final var client = RestClient.forUser(user.getEmail(), new String[] {});
    final AccessPrincipal self = principal(Type.USER, user.getName());
    final EvaluateAccess request = request(self);
    assertEquals(1, client.create(PATH, request, AccessEvaluation.class).getResults().size());
    request.setPrincipals(List.of(self, principal(Type.USER, ADMIN)));
    assertEquals(
        403,
        assertThrows(
                HttpResponseException.class,
                () -> client.create(PATH, request, AccessEvaluation.class))
            .getStatusCode());
    assertEquals(
        403,
        assertThrows(
                HttpResponseException.class,
                () -> client.get(TEAM + Entity.ORGANIZATION_NAME, JsonNode.class))
            .getStatusCode());
  }

  @Test
  void replacingRulesDoesNotEnableADisabledPolicy(TestNamespace ns) throws HttpResponseException {
    final var admin = SdkClients.adminClient();
    final var rule =
        new Rule()
            .withName("read")
            .withEffect(Rule.Effect.ALLOW)
            .withOperations(List.of(MetadataOperation.VIEW_BASIC))
            .withResources(List.of(Entity.TABLE));
    final var policy =
        ns.trackRoot(
            Entity.POLICY,
            admin
                .policies()
                .create(
                    new CreatePolicy()
                        .withName(ns.shortPrefix("disabled"))
                        .withEnabled(false)
                        .withRules(List.of(rule))));
    assertFalse(policy.getEnabled());
    final var role =
        ns.trackRoot(
            Entity.ROLE,
            admin
                .roles()
                .create(
                    new CreateRole()
                        .withName(ns.shortPrefix("reader"))
                        .withPolicies(List.of(policy.getName()))));
    final String name = ns.shortPrefix("reader");
    final var user =
        ns.trackRoot(
            Entity.USER,
            admin
                .users()
                .create(
                    new CreateUser()
                        .withName(name)
                        .withEmail(name + "@example.com")
                        .withRoles(List.of(role.getId()))));
    final var draft =
        new AccessDraft()
            .withPolicies(
                List.of(
                    new DraftPolicy()
                        .withName(policy.getName())
                        .withBaseVersion(policy.getVersion())
                        .withRules(List.of(rule.withEffect(Rule.Effect.DENY)))));
    final var preview = request(principal(Type.USER, name)).withDraft(draft).withIncludeSteps(true);
    final var result =
        RestClient.forUser(user.getEmail(), new String[] {})
            .create(PATH, preview, AccessEvaluation.class)
            .getResults()
            .getFirst();
    assertEquals(Decision.ALLOW, result.getSaved().getDecision());
    assertEquals(Decision.ALLOW, result.getWithDraft().getDecision());
    assertTrue(
        result.getWithDraft().getSteps().stream()
            .noneMatch(step -> policy.getName().equals(step.getSource().getPolicy())));
  }

  @Test
  void selfDraftCannotImportAnotherRolesSavedRules(TestNamespace ns) throws HttpResponseException {
    final var user = UserTestFactory.createUser(ns, "draft");
    final var client = RestClient.forUser(user.getEmail(), new String[] {});
    final var draft = denyView(ns, user.getName());
    final var preview =
        request(principal(Type.USER, user.getName())).withDraft(draft).withIncludeSteps(true);
    final var own = client.create(PATH, preview, AccessEvaluation.class).getResults().getFirst();
    assertEquals(Decision.DENY, own.getWithDraft().getDecision());
    final var supplied = draft.getPolicies().getFirst();
    supplied.setBaseVersion(0.1);
    assertEquals(
        403,
        assertThrows(
                HttpResponseException.class,
                () -> client.create(PATH, preview, AccessEvaluation.class))
            .getStatusCode());
    supplied.setBaseVersion(null);
    draft.getRoles().getFirst().setPolicies(List.of("DataStewardPolicy"));
    assertEquals(
        403,
        assertThrows(
                HttpResponseException.class,
                () -> client.create(PATH, preview, AccessEvaluation.class))
            .getStatusCode());
    draft.setRoles(List.of());
    draft.getAssignments().getFirst().setRole("DataSteward");
    assertEquals(
        403,
        assertThrows(
                HttpResponseException.class,
                () -> client.create(PATH, preview, AccessEvaluation.class))
            .getStatusCode());
    assertTrue(
        RestClient.admin()
            .create(PATH, preview, AccessEvaluation.class)
            .getResults()
            .getFirst()
            .getWithDraft()
            .getSteps()
            .stream()
            .anyMatch(step -> "DataStewardPolicy".equals(step.getSource().getPolicy())));
  }

  @Test
  void selfPreviewCannotAddAnUnrelatedOwnerTeam(TestNamespace ns) throws HttpResponseException {
    final var group =
        ns.trackRoot(
            Entity.TEAM,
            TeamHierarchyTestFactory.team(
                new CreateTeam()
                    .withName(ns.shortPrefix("outside"))
                    .withTeamType(CreateTeam.TeamType.GROUP)));
    final var user = UserTestFactory.createUser(ns, "owner");
    final var client = RestClient.forUser(user.getEmail(), new String[] {});
    final var self = principal(Type.USER, user.getName());
    final var preview = request(self).withIncludeSteps(true);
    final var changes =
        new AccessWhatIf().withOwners(List.of(principal(Type.TEAM, group.getName())));
    preview.getChecks().getFirst().setWhatIf(changes);
    assertEquals(
        403,
        assertThrows(
                HttpResponseException.class,
                () -> client.create(PATH, preview, AccessEvaluation.class))
            .getStatusCode());
    assertEquals(
        1, RestClient.admin().create(PATH, preview, AccessEvaluation.class).getResults().size());
    changes.setOwners(List.of(self));
    assertEquals(1, client.create(PATH, preview, AccessEvaluation.class).getResults().size());
    changes.setOwners(List.of());
    assertEquals(1, client.create(PATH, preview, AccessEvaluation.class).getResults().size());
  }

  @Test
  void emptyOwnersEvaluateConditionsWhileMissingOwnersDeferThem(TestNamespace ns)
      throws HttpResponseException {
    final var user = UserTestFactory.createUser(ns, "condition");
    final var draft = denyView(ns, user.getName());
    final var rule = draft.getPolicies().getFirst().getRules().getFirst();
    rule.setCondition("isOwner()");
    final var preview =
        request(principal(Type.USER, user.getName())).withDraft(draft).withIncludeSteps(true);
    final var client = RestClient.forUser(user.getEmail(), new String[] {});
    final var check = preview.getChecks().getFirst();
    check.setWhatIf(new AccessWhatIf());
    final var deferred = draftStep(client, preview, rule.getName());
    assertFalse(deferred.has("conditionResult"));
    check.setWhatIf(new AccessWhatIf().withOwners(List.of()));
    final var evaluated = draftStep(client, preview, rule.getName());
    assertFalse(evaluated.required("conditionResult").booleanValue());
    assertFalse(evaluated.required("source").has("ownerTeam"));
  }

  private JsonNode draftStep(RestClient client, EvaluateAccess request, String rule)
      throws HttpResponseException {
    final var steps = client.create(PATH, request, JsonNode.class).at("/results/0/withDraft/steps");
    return StreamSupport.stream(steps.spliterator(), false)
        .filter(step -> rule.equals(step.at("/source/rule").asText()))
        .findFirst()
        .orElseThrow();
  }

  @Test
  void invalidInputsIdentifyTheOffendingField(TestNamespace ns) {
    final AccessPrincipal admin = principal(Type.USER, ADMIN);
    final EvaluateAccess invalidResource = request(admin);
    invalidResource.getChecks().getFirst().setResource(ns.shortPrefix("unknown"));
    assertInvalidField(invalidResource, "resource");
    assertInvalidField(
        Map.of(
            "principals", List.of(admin),
            "checks", List.of(Map.of("resource", Entity.TABLE, "operation", "unknown"))),
        "operation");
    final AccessDraft invalidCondition = denyView(ns, ADMIN);
    invalidCondition.getPolicies().getFirst().getRules().getFirst().setCondition("unknown()");
    assertInvalidField(request(admin).withDraft(invalidCondition), "condition");
    invalidCondition.getPolicies().getFirst().getRules().getFirst().setCondition("");
    assertInvalidField(request(admin).withDraft(invalidCondition), "condition");
  }

  private void assertInvalidField(Object payload, String field) {
    final HttpResponseException failure =
        assertThrows(
            HttpResponseException.class,
            () -> RestClient.admin().create(PATH, payload, AccessEvaluation.class));
    assertEquals(400, failure.getStatusCode(), failure::getMessage);
    assertTrue(failure.getMessage().toLowerCase(Locale.ROOT).contains(field), failure::getMessage);
  }

  @Test
  void unknownPrincipalsAreNotTreatedAsUnassignedUsers(TestNamespace ns) {
    final EvaluateAccess request = request(principal(Type.USER, ns.shortPrefix("absent")));
    assertEquals(
        404,
        assertThrows(
                HttpResponseException.class,
                () -> RestClient.admin().create(PATH, request, AccessEvaluation.class))
            .getStatusCode());
  }

  @Test
  void missingAssetsAreNotTreatedAsTypeChecks(TestNamespace ns) {
    final EvaluateAccess request = request(principal(Type.USER, ADMIN));
    request.getChecks().getFirst().setAssetFqn(ns.shortPrefix("noasset"));
    assertEquals(
        404,
        assertThrows(
                HttpResponseException.class,
                () -> RestClient.admin().create(PATH, request, AccessEvaluation.class))
            .getStatusCode());
  }

  @Test
  void allRegisteredResourcesHaveGroups() throws HttpResponseException {
    final JsonNode resources =
        RestClient.admin().get("v1/policies/resources", JsonNode.class).required("data");
    assertFalse(resources.isEmpty());
    assertEquals(
        List.of(),
        StreamSupport.stream(resources.spliterator(), false)
            .filter(node -> !ALL.equals(node.path("name").asText()))
            .filter(node -> OTHER.equals(node.path("group").asText(OTHER)))
            .map(node -> node.path("name").asText())
            .toList());
  }

  private String createMember(TestNamespace ns, Team team, String prefix) {
    final String name = ns.shortPrefix(prefix);
    final var create =
        new CreateUser()
            .withName(name)
            .withEmail(name + "@example.com")
            .withTeams(List.of(team.getId()));
    return ns.trackRoot(Entity.USER, SdkClients.adminClient().users().create(create)).getName();
  }

  private AccessPrincipal principal(Type type, String name) {
    return new AccessPrincipal().withType(type).withName(name);
  }

  private EvaluateAccess request(AccessPrincipal principal) {
    return new EvaluateAccess()
        .withPrincipals(List.of(principal))
        .withChecks(
            List.of(
                new AccessCheck()
                    .withOperation(MetadataOperation.VIEW_BASIC)
                    .withResource(Entity.TABLE)));
  }

  private AccessDraft denyView(TestNamespace ns, String member) {
    final Rule rule =
        new Rule()
            .withName("denyView")
            .withEffect(Rule.Effect.DENY)
            .withResources(List.of(Entity.TABLE))
            .withOperations(List.of(MetadataOperation.VIEW_BASIC));
    final DraftPolicy policy =
        new DraftPolicy().withName(ns.shortPrefix("policy")).withRules(List.of(rule));
    final DraftRole role =
        new DraftRole().withName(ns.shortPrefix("role")).withPolicies(List.of(policy.getName()));
    return new AccessDraft()
        .withPolicies(List.of(policy))
        .withRoles(List.of(role))
        .withAssignments(
            List.of(
                new AccessAssignment()
                    .withRole(role.getName())
                    .withTo(principal(Type.USER, member))));
  }
}
