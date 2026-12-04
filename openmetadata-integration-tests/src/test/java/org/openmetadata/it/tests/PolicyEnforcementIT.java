package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.DatabaseTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateGlossary;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateTeam;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.ForbiddenException;
import org.openmetadata.service.Entity;

/**
 * Which policies apply to a request: whether a disabled policy still counts, what an owning team's
 * policies give to outsiders, and who counts as a reviewer. Every user inherits DataConsumer, which grants EditDescription but not
 * EditDisplayName, so display-name edits are the probe here.
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
public class PolicyEnforcementIT {

  private static final String PERSONAL_TAG = "PersonalData.Personal";

  @Test
  void aDisabledPolicyGrantsNothing(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Policy policy =
        admin
            .policies()
            .create(
                new CreatePolicy()
                    .withName(ns.prefix("displayNamePolicy"))
                    .withDescription("Grants display name edits on glossaries")
                    .withRules(
                        List.of(
                            allowRule("displayNameRule", MetadataOperation.EDIT_DISPLAY_NAME)
                                .withResources(List.of(Entity.GLOSSARY)))));
    Role role =
        admin
            .roles()
            .create(
                new CreateRole()
                    .withName(ns.prefix("displayNameRole"))
                    .withDescription("Role carrying the display name policy")
                    .withPolicies(List.of(policy.getFullyQualifiedName())));
    User user = createUser(ns, "roleholder", role, null);
    Glossary glossary = createGlossary(ns, "adminOwnedGlossary", adminOwner(), null);
    OpenMetadataClient asUser = clientFor(user);

    assertDoesNotThrow(
        () -> asUser.glossaries().patch(glossary.getId(), renameTo("Granted while enabled")));

    admin
        .policies()
        .patch(
            policy.getId(),
            JsonUtils.readTree("[{\"op\":\"replace\",\"path\":\"/enabled\",\"value\":false}]"));

    assertThrows(
        ForbiddenException.class,
        () -> asUser.glossaries().patch(glossary.getId(), renameTo("Refused once disabled")));
  }

  @Test
  void anOwningTeamsAllowRulesApplyOnlyToItsMembers(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Policy policy =
        admin
            .policies()
            .create(
                new CreatePolicy()
                    .withName(ns.prefix("teamDisplayNamePolicy"))
                    .withDescription("Grants display name edits everywhere")
                    .withRules(
                        List.of(
                            allowRule(
                                "teamDisplayNameRule", MetadataOperation.EDIT_DISPLAY_NAME))));
    Team team =
        admin
            .teams()
            .create(
                new CreateTeam()
                    .withName(ns.prefix("owningTeam"))
                    .withDescription("Team that owns a glossary")
                    .withTeamType(CreateTeam.TeamType.GROUP)
                    .withPolicies(List.of(policy.getId())));
    Glossary glossary =
        createGlossary(ns, "teamOwnedGlossary", List.of(team.getEntityReference()), null);
    User outsider = createUser(ns, "outsider", null, null);
    User member = createUser(ns, "member", null, team);

    assertThrows(
        ForbiddenException.class,
        () -> clientFor(outsider).glossaries().patch(glossary.getId(), renameTo("By outsider")));
    assertDoesNotThrow(
        () -> clientFor(member).glossaries().patch(glossary.getId(), renameTo("By member")));
  }

  @Test
  void aReviewerTeamDoesNotMakeAUserOfTheSameNameAReviewer(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    String sharedName = shortName("reviewers");
    Team reviewerTeam =
        admin
            .teams()
            .create(
                new CreateTeam()
                    .withName(sharedName)
                    .withDescription("Team that reviews a glossary")
                    .withTeamType(CreateTeam.TeamType.GROUP));
    Glossary glossary =
        createGlossary(
            ns, "reviewedGlossary", adminOwner(), List.of(reviewerTeam.getEntityReference()));
    User namesake = ns.trackRoot(Entity.USER, createUserNamed(sharedName, null, null));

    assertThrows(
        ForbiddenException.class,
        () -> clientFor(namesake).glossaries().patch(glossary.getId(), renameTo("By namesake")));
  }

  /**
   * OrganizationPolicy lets every user view everything, so "ViewAll only for owners" is modelled
   * the way it takes effect on a seeded server: a ViewAll deny for everything the user does not
   * own. A database does not inherit its service's owners, so the owner is set on both, as the
   * Playwright spec did; the schema inherits it from the database.
   */
  @Test
  void aViewAllForOwnersOpensOnlyTheOwnedServiceAndItsChildren(TestNamespace ns) {
    User user = createUser(ns, "viewowned", viewOnlyWhereRole(ns, "viewOwned", "isOwner()"), null);
    ServiceHierarchy owned = createServiceHierarchy(ns);
    ServiceHierarchy other = createServiceHierarchy(ns);
    JsonNode ownedByUser =
        addPatch("/owners", List.of(Map.of("id", user.getId(), "type", Entity.USER)));
    OpenMetadataClient admin = SdkClients.adminClient();
    admin.databaseServices().patch(owned.service().getId(), ownedByUser);
    admin.databases().patch(owned.database().getId(), ownedByUser);

    assertViewOnlyThe(clientFor(user), owned, other);
  }

  /** Same as the owner case, with the condition on a tag the service passes down. */
  @Test
  void aViewAllForATagOpensOnlyTheTaggedServiceAndItsChildren(TestNamespace ns) {
    User user =
        createUser(
            ns,
            "viewtagged",
            viewOnlyWhereRole(ns, "viewTagged", "matchAnyTag('" + PERSONAL_TAG + "')"),
            null);
    ServiceHierarchy tagged = createServiceHierarchy(ns);
    ServiceHierarchy other = createServiceHierarchy(ns);
    SdkClients.adminClient()
        .databaseServices()
        .patch(
            tagged.service().getId(),
            addPatch(
                "/tags",
                List.of(
                    new TagLabel()
                        .withTagFQN(PERSONAL_TAG)
                        .withSource(TagLabel.TagSource.CLASSIFICATION)
                        .withLabelType(TagLabel.LabelType.MANUAL)
                        .withState(TagLabel.State.CONFIRMED))));

    assertViewOnlyThe(clientFor(user), tagged, other);
  }

  private record ServiceHierarchy(
      DatabaseService service, Database database, DatabaseSchema schema) {}

  private static ServiceHierarchy createServiceHierarchy(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    Database database = DatabaseTestFactory.create(ns, service.getFullyQualifiedName());
    return new ServiceHierarchy(
        service, database, DatabaseSchemaTestFactory.create(ns, database.getFullyQualifiedName()));
  }

  private static void assertViewOnlyThe(
      OpenMetadataClient asUser, ServiceHierarchy visible, ServiceHierarchy hidden) {
    assertDoesNotThrow(() -> asUser.databaseServices().get(visible.service().getId()));
    assertDoesNotThrow(() -> asUser.databases().get(visible.database().getId()));
    assertDoesNotThrow(() -> asUser.databaseSchemas().get(visible.schema().getId()));
    assertThrows(
        ForbiddenException.class, () -> asUser.databaseServices().get(hidden.service().getId()));
    assertThrows(ForbiddenException.class, () -> asUser.databases().get(hidden.database().getId()));
    assertThrows(
        ForbiddenException.class, () -> asUser.databaseSchemas().get(hidden.schema().getId()));
  }

  private static Role viewOnlyWhereRole(TestNamespace ns, String name, String condition) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Rule denyElsewhere =
        new Rule()
            .withName(name + "Rule")
            .withResources(List.of(Entity.ALL_RESOURCES))
            .withOperations(List.of(MetadataOperation.VIEW_ALL))
            .withEffect(Rule.Effect.DENY)
            .withCondition("!" + condition);
    Policy policy =
        ns.trackRoot(
            Entity.POLICY,
            admin
                .policies()
                .create(
                    new CreatePolicy()
                        .withName(ns.prefix(name + "Policy"))
                        .withDescription("Hides what the condition does not match")
                        .withRules(List.of(denyElsewhere))));
    return ns.trackRoot(
        Entity.ROLE,
        admin
            .roles()
            .create(
                new CreateRole()
                    .withName(ns.prefix(name + "Role"))
                    .withDescription("Role carrying " + name + "Policy")
                    .withPolicies(List.of(policy.getFullyQualifiedName()))));
  }

  private static JsonNode addPatch(String path, Object value) {
    return JsonUtils.valueToTree(List.of(Map.of("op", "add", "path", path, "value", value)));
  }

  private static Rule allowRule(String name, MetadataOperation operation) {
    return new Rule()
        .withName(name)
        .withResources(List.of(Entity.ALL_RESOURCES))
        .withOperations(List.of(operation))
        .withEffect(Rule.Effect.ALLOW);
  }

  private static Glossary createGlossary(
      TestNamespace ns,
      String name,
      List<EntityReference> owners,
      List<EntityReference> reviewers) {
    CreateGlossary request =
        new CreateGlossary().withName(ns.prefix(name)).withDescription("Glossary for policy tests");
    if (owners != null) {
      request.withOwners(owners);
    }
    if (reviewers != null) {
      request.withReviewers(reviewers);
    }
    return ns.trackRoot(Entity.GLOSSARY, SdkClients.adminClient().glossaries().create(request));
  }

  private static List<EntityReference> adminOwner() {
    return List.of(SdkClients.adminClient().users().getByName("admin").getEntityReference());
  }

  private static String shortName(String suffix) {
    return "pe_" + suffix + "_" + UUID.randomUUID().toString().substring(0, 8);
  }

  private static User createUser(TestNamespace ns, String suffix, Role role, Team team) {
    return ns.trackRoot(Entity.USER, createUserNamed(shortName(suffix), role, team));
  }

  private static User createUserNamed(String name, Role role, Team team) {
    CreateUser request = new CreateUser().withName(name).withEmail(name + "@test.openmetadata.org");
    if (role != null) {
      request.withRoles(List.of(role.getId()));
    }
    if (team != null) {
      request.withTeams(List.of(team.getId()));
    }
    return SdkClients.adminClient().users().create(request);
  }

  private static OpenMetadataClient clientFor(User user) {
    return SdkClients.createClient(user.getEmail(), user.getEmail(), new String[] {});
  }

  private static JsonNode renameTo(String displayName) {
    return JsonUtils.valueToTree(
        List.of(Map.of("op", "add", "path", "/displayName", "value", displayName)));
  }
}
