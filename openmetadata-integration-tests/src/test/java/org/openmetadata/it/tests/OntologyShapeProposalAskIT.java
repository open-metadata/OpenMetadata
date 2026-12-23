/*
 *  Copyright 2026 Collate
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

package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.it.tests.OntologyMappingFixtures.admin;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.declare;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.declareKey;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.literals;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.on;
import static org.openmetadata.it.tests.OntologyShapeCheckProposalIT.ACCOUNTS;
import static org.openmetadata.it.tests.OntologyShapeCheckProposalIT.approve;
import static org.openmetadata.it.tests.OntologyShapeCheckProposalIT.checkOf;
import static org.openmetadata.it.tests.OntologyShapeCheckProposalIT.checkOfConstraint;
import static org.openmetadata.it.tests.OntologyShapeCheckProposalIT.checks;
import static org.openmetadata.it.tests.OntologyShapeCheckProposalIT.generated;
import static org.openmetadata.it.tests.OntologyShapeCheckProposalIT.hasTestSuite;
import static org.openmetadata.it.tests.OntologyShapeCheckProposalIT.listed;
import static org.openmetadata.it.tests.OntologyShapeCheckProposalIT.openTasks;
import static org.openmetadata.it.tests.OntologyShapeCheckProposalIT.ranged;
import static org.openmetadata.it.tests.OntologyShapeCheckProposalIT.release;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.util.RdfAccessFixtures;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.ActivateOntologyRelease;
import org.openmetadata.schema.api.tasks.ResolveTask;
import org.openmetadata.schema.api.teams.CreateTeam;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.OntologyRelease;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.tests.type.TestCaseStatus;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.TaskEntityStatus;
import org.openmetadata.schema.type.TaskResolutionType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;
import org.openmetadata.service.ontology.OntologyCheckReconcileQueue;

/**
 * Who is asked to accept a proposed test, who may, and what a reader who may not view the task or
 * the test is shown (ADR:2026-12-01-a-shape-check-reaches-its-table-as-a-proposed-test).
 */
@ExtendWith(TestNamespaceExtension.class)
class OntologyShapeProposalAskIT extends BaseOntologyApprovalIT {
  private static final String DENIED = "operation CreateTests denied by role";

  private static List<String> assignees(final JsonNode task) {
    final List<String> names = new ArrayList<>();
    task.path("assignees").forEach(assignee -> names.add(assignee.path("name").asText()));
    return names;
  }

  private static Set<String> platformAdminNames() {
    final Set<String> names = new HashSet<>();
    String after = null;
    do {
      final String path =
          after == null
              ? "/v1/users?isAdmin=true&limit=1000"
              : "/v1/users?isAdmin=true&limit=1000&after=" + after;
      final JsonNode page =
          JsonUtils.readTree(admin().getHttpClient().executeForString(HttpMethod.GET, path, null));
      page.path("data").forEach(user -> names.add(user.path("name").asText()));
      after = page.path("paging").path("after").asText(null);
    } while (!nullOrEmpty(after));
    return names;
  }

  private static void assertAdminFallback(
      final List<String> assigned, final Set<String> knownAdmins) {
    assertTrue(
        assigned.contains(Entity.ADMIN_USER_NAME),
        "expected admin fallback to include " + Entity.ADMIN_USER_NAME + ": " + assigned);
    for (final String name : assigned) {
      if (!knownAdmins.contains(name)) {
        final JsonNode user =
            JsonUtils.readTree(
                admin()
                    .getHttpClient()
                    .executeForString(
                        HttpMethod.GET, "/v1/users/name/" + name + "?include=all", null));
        assertTrue(user.path("isAdmin").asBoolean(), "non-admin assigned on fallback: " + name);
      }
    }
  }

  private static void ownedBy(final String path, final String type, final EntityReference owner) {
    admin()
        .getHttpClient()
        .executeForString(
            HttpMethod.PATCH,
            path,
            JsonUtils.readTree(
                "[{\"op\":\"add\",\"path\":\"/owners\",\"value\":[{\"id\":\""
                    + owner.getId()
                    + "\",\"type\":\""
                    + type
                    + "\"}]}]"));
  }

  private static Ontology ontologyWith(final TestNamespace ns, final String name) {
    return createOntology(ns, name);
  }

  private static JsonNode onlyTask(final OntologyConcept account) {
    final List<JsonNode> open = openTasks(account);
    assertEquals(1, open.size());
    assertEquals("Ingestion", open.getFirst().path("payload").path("source").asText());
    return open.getFirst();
  }

  private static OpenMetadataException refused(final OpenMetadataClient who, final String taskId) {
    return assertThrows(
        OpenMetadataException.class,
        () ->
            who.tasks()
                .resolve(
                    taskId, new ResolveTask().withResolutionType(TaskResolutionType.Approved)));
  }

  private static Role mayCreate(final RdfAccessFixtures access) {
    return access.allowRole(MetadataOperation.CREATE_TESTS, Entity.TABLE);
  }

  @Test
  void teamMembers(final TestNamespace ns) {
    final Ontology ontology = ontologyWith(ns, "assignteam");
    try (OntologyShapeFixture fixture =
            new OntologyShapeFixture(ns, ontology, ACCOUNTS).withRows();
        RdfAccessFixtures access = new RdfAccessFixtures("pra")) {
      fixture.bindAll();
      declareKey(fixture, "accounts", List.of("id"), "email");
      final Role deny = access.denyRole(MetadataOperation.CREATE_TESTS, Entity.TABLE);
      final OpenMetadataClient ok =
          OntologyBindingFixtures.client(access.userToken("mok", List.of()));
      final OpenMetadataClient denied =
          OntologyBindingFixtures.client(access.userToken("mdeny", List.of(deny.getId())));
      final EntityReference okUser = OntologyBindingFixtures.readerReference(ok);
      final EntityReference deniedUser = OntologyBindingFixtures.readerReference(denied);
      final Team team =
          admin()
              .teams()
              .create(
                  new CreateTeam()
                      .withName("team" + access.suffix())
                      .withTeamType(CreateTeam.TeamType.GROUP)
                      .withUsers(List.of(okUser.getId(), deniedUser.getId())));
      try {
        final String tableId = fixture.table("accounts").getId().toString();
        ownedBy("/v1/tables/" + tableId, "team", team.getEntityReference());
        declare(ontology, fixture, "AccountShape", "Account", listed(fixture));
        release(ns, ontology);
        final OntologyConcept account = fixture.type("Account");
        final JsonNode task = onlyTask(account);
        assertEquals(List.of(okUser.getName()), assignees(task));

        final String taskId = task.path("id").asText();
        final OpenMetadataException refusal = refused(denied, taskId);
        assertEquals(403, refusal.getStatusCode());
        assertTrue(refusal.getMessage().contains(DENIED), refusal.getMessage());
        assertEquals(0, generated(fixture.table("accounts").getFullyQualifiedName(), "all").size());
        assertFalse(hasTestSuite(tableId));

        ok.tasks()
            .resolve(taskId, new ResolveTask().withResolutionType(TaskResolutionType.Approved));

        final List<JsonNode> tests =
            generated(fixture.table("accounts").getFullyQualifiedName(), "all");
        assertEquals(1, tests.size());
        assertEquals(okUser.getName(), tests.getFirst().path("updatedBy").asText());
        final String suiteId = tests.getFirst().path("testSuite").path("id").asText();
        final JsonNode suite =
            JsonUtils.readTree(
                admin()
                    .getHttpClient()
                    .executeForString(
                        HttpMethod.GET,
                        "/v1/dataQuality/testSuites/" + suiteId + "?fields=pipelines",
                        null));
        assertEquals(1, suite.path("pipelines").size());
      } finally {
        admin().teams().delete(team.getId().toString());
      }
    }
  }

  @Test
  void deniedOwner(final TestNamespace ns) {
    final Ontology ontology = ontologyWith(ns, "assigndenied");
    try (OntologyShapeFixture fixture =
            new OntologyShapeFixture(ns, ontology, ACCOUNTS).withRows();
        RdfAccessFixtures access = new RdfAccessFixtures("prb")) {
      fixture.bindAll();
      declareKey(fixture, "accounts", List.of("id"), "email");
      final Role deny = access.denyRole(MetadataOperation.CREATE_TESTS, Entity.TABLE);
      final EntityReference deniedOwner =
          OntologyBindingFixtures.readerReference(
              OntologyBindingFixtures.client(access.userToken("odeny", List.of(deny.getId()))));
      final EntityReference ontologyOwner =
          OntologyBindingFixtures.readerReference(
              OntologyBindingFixtures.client(
                  access.userToken("oont", List.of(mayCreate(access).getId()))));
      ownedBy("/v1/tables/" + fixture.table("accounts").getId(), "user", deniedOwner);
      ownedBy("/v1/ontologies/" + ontology.getId(), "user", ontologyOwner);
      declare(ontology, fixture, "AccountShape", "Account", listed(fixture));

      release(ns, ontology);

      assertEquals(List.of(ontologyOwner.getName()), assignees(onlyTask(fixture.type("Account"))));
    }
  }

  @Test
  void noTableOwner(final TestNamespace ns) {
    final Ontology ontology = ontologyWith(ns, "assignontology");
    try (OntologyShapeFixture fixture =
            new OntologyShapeFixture(ns, ontology, ACCOUNTS).withRows();
        RdfAccessFixtures access = new RdfAccessFixtures("prc")) {
      fixture.bindAll();
      declareKey(fixture, "accounts", List.of("id"), "email");
      declare(
          ontology, fixture, "AccountShape", "Account", listed(fixture), ranged(fixture, "120"));
      final Set<String> knownAdmins = platformAdminNames();
      release(ns, ontology);
      knownAdmins.addAll(platformAdminNames());
      final OntologyConcept account = fixture.type("Account");
      for (final JsonNode task : openTasks(account)) {
        assertAdminFallback(assignees(task), knownAdmins);
      }

      final EntityReference ontologyOwner =
          OntologyBindingFixtures.readerReference(
              OntologyBindingFixtures.client(
                  access.userToken("oont", List.of(mayCreate(access).getId()))));
      ownedBy("/v1/ontologies/" + ontology.getId(), "user", ontologyOwner);
      final String emailTask =
          checkOf(checks(account), "email").getProposal().getTask().getId().toString();
      OntologyShapeCheckProposalIT.cancel(emailTask);
      OntologyShapeCheckProposalIT.cancel(
          checkOf(checks(account), "age").getProposal().getTask().getId().toString());
      OntologyCheckReconcileQueue.instance().afterActivation(ontology.getId(), "admin");
      OntologyShapeCheckProposalIT.settle();

      final List<JsonNode> asked = openTasks(account);
      assertEquals(2, asked.size());
      for (final JsonNode task : asked) {
        assertEquals(List.of(ontologyOwner.getName()), assignees(task));
      }
    }
  }

  @Test
  void noOneMay(final TestNamespace ns) {
    final Ontology ontology = ontologyWith(ns, "assignnone");
    try (OntologyShapeFixture fixture =
            new OntologyShapeFixture(ns, ontology, ACCOUNTS).withRows();
        RdfAccessFixtures access = new RdfAccessFixtures("prg")) {
      fixture.bindAll();
      declareKey(fixture, "accounts", List.of("id"), "email");
      final Role deny = access.denyRole(MetadataOperation.CREATE_TESTS, Entity.TABLE);
      final OpenMetadataClient tableOwner =
          OntologyBindingFixtures.client(access.userToken("tdeny", List.of(deny.getId())));
      final EntityReference tableOwnerUser = OntologyBindingFixtures.readerReference(tableOwner);
      final EntityReference ontologyOwnerUser =
          OntologyBindingFixtures.readerReference(
              OntologyBindingFixtures.client(access.userToken("odeny", List.of(deny.getId()))));
      final String tableId = fixture.table("accounts").getId().toString();
      final String tableFqn = fixture.table("accounts").getFullyQualifiedName();
      ownedBy("/v1/tables/" + tableId, "user", tableOwnerUser);
      ownedBy("/v1/ontologies/" + ontology.getId(), "user", ontologyOwnerUser);
      declare(
          ontology, fixture, "AccountShape", "Account", listed(fixture), ranged(fixture, "120"));

      release(ns, ontology);

      final OntologyConcept account = fixture.type("Account");
      final List<JsonNode> filed = openTasks(account);
      assertEquals(2, filed.size());
      for (final JsonNode task : filed) {
        assertEquals(List.of(tableOwnerUser.getName()), assignees(task));
      }
      final String emailTask = taskOf(account, "email-listed");
      final String ageTask = taskOf(account, "age-range");

      final OpenMetadataException refusal = refused(tableOwner, emailTask);
      assertEquals(403, refusal.getStatusCode());
      assertTrue(refusal.getMessage().contains(DENIED), refusal.getMessage());
      assertEquals(TaskEntityStatus.Open, admin().tasks().get(emailTask).getStatus());
      assertEquals(0, generated(tableFqn, "all").size());
      assertFalse(hasTestSuite(tableId));

      approve(ageTask);
      assertEquals(1, generated(tableFqn, "all").size());
      assertTrue(hasTestSuite(tableId));
    }
  }

  @Test
  void deniedOwnerMayNotReject(final TestNamespace ns) {
    final Ontology ontology = ontologyWith(ns, "assignreject");
    try (OntologyShapeFixture fixture =
            new OntologyShapeFixture(ns, ontology, ACCOUNTS).withRows();
        RdfAccessFixtures access = new RdfAccessFixtures("prh")) {
      fixture.bindAll();
      declareKey(fixture, "accounts", List.of("id"), "email");
      final Role deny = access.denyRole(MetadataOperation.CREATE_TESTS, Entity.TABLE);
      final OpenMetadataClient tableOwner =
          OntologyBindingFixtures.client(access.userToken("rdeny", List.of(deny.getId())));
      final String tableId = fixture.table("accounts").getId().toString();
      final String tableFqn = fixture.table("accounts").getFullyQualifiedName();
      final EntityReference ownerUser = OntologyBindingFixtures.readerReference(tableOwner);
      ownedBy("/v1/tables/" + tableId, "user", ownerUser);
      declare(ontology, fixture, "AccountShape", "Account", listed(fixture));
      release(ns, ontology);
      final OntologyConcept account = fixture.type("Account");
      final String taskId = taskOf(account, "email-listed");

      final OpenMetadataException refusal =
          assertThrows(
              OpenMetadataException.class,
              () ->
                  tableOwner
                      .tasks()
                      .resolve(
                          taskId,
                          new ResolveTask().withResolutionType(TaskResolutionType.Rejected)));

      assertEquals(403, refusal.getStatusCode());
      assertEquals(
          "Principal: CatalogPrincipal{name='"
              + ownerUser.getName()
              + "'} operation CreateTests denied by role "
              + deny.getName()
              + ", policy "
              + deny.getName().replace("Role", "Policy")
              + ", rule prhdeny",
          refusal.getMessage());
      assertEquals(TaskEntityStatus.Open, admin().tasks().get(taskId).getStatus());

      admin()
          .tasks()
          .resolve(taskId, new ResolveTask().withResolutionType(TaskResolutionType.Rejected));

      assertEquals(TaskEntityStatus.Rejected, admin().tasks().get(taskId).getStatus());
      assertEquals(0, generated(tableFqn, "all").size());
      assertFalse(hasTestSuite(tableId));
    }
  }

  @Test
  void lostTheRight(final TestNamespace ns) {
    final Ontology ontology = ontologyWith(ns, "assignlost");
    try (OntologyShapeFixture fixture =
            new OntologyShapeFixture(ns, ontology, ACCOUNTS).withRows();
        RdfAccessFixtures access = new RdfAccessFixtures("prd")) {
      fixture.bindAll();
      declareKey(fixture, "accounts", List.of("id"), "email");
      final Role allow = access.allowRole(MetadataOperation.CREATE_TESTS, Entity.TABLE);
      final Role deny = access.denyRole(MetadataOperation.CREATE_TESTS, Entity.TABLE);
      final OpenMetadataClient assignee =
          OntologyBindingFixtures.client(access.userToken("assignee", List.of(allow.getId())));
      final EntityReference user = OntologyBindingFixtures.readerReference(assignee);
      final String tableId = fixture.table("accounts").getId().toString();
      ownedBy("/v1/tables/" + tableId, "user", user);
      declare(ontology, fixture, "AccountShape", "Account", listed(fixture));
      release(ns, ontology);
      final JsonNode task = onlyTask(fixture.type("Account"));
      assertEquals(List.of(user.getName()), assignees(task));

      admin()
          .getHttpClient()
          .executeForString(
              HttpMethod.PATCH,
              "/v1/users/" + user.getId(),
              JsonUtils.readTree(
                  "[{\"op\":\"add\",\"path\":\"/roles/-\",\"value\":{\"id\":\""
                      + deny.getId()
                      + "\",\"type\":\"role\"}}]"));
      final String taskId = task.path("id").asText();
      final OpenMetadataException refusal = refused(assignee, taskId);

      assertEquals(403, refusal.getStatusCode());
      assertTrue(refusal.getMessage().contains(DENIED), refusal.getMessage());
      assertEquals(TaskEntityStatus.Open, admin().tasks().get(taskId).getStatus());
      assertEquals(0, generated(fixture.table("accounts").getFullyQualifiedName(), "all").size());
      assertFalse(hasTestSuite(tableId));
    }
  }

  private static JsonNode taskWithFiler(final String taskId) {
    return JsonUtils.readTree(
        admin()
            .getHttpClient()
            .executeForString(
                HttpMethod.GET, "/v1/tasks/" + taskId + "?fields=assignees,createdBy", null));
  }

  private static void activateAs(
      final OpenMetadataClient activator, final TestNamespace ns, final Ontology ontology) {
    final OntologyRelease release = capture(ontology);
    // Only the requester or the deciding reviewer may publish a reviewed release first.
    final var review =
        submitAs(activator, ns, Entity.ONTOLOGY_RELEASE, release.getFullyQualifiedName());
    SdkClients.user1Client()
        .tasks()
        .resolve(review.getId().toString(), decision(TaskResolutionType.Approved));
    activator
        .ontologies()
        .activate(
            ontology.getId(),
            new ActivateOntologyRelease()
                .withReleaseId(release.getId())
                .withExpectedActivationRevision(
                    admin().ontologies().state(ontology.getId()).getActivationRevision()));
    OntologyShapeCheckProposalIT.settle();
  }

  @Test
  void theOwnerWhoActivatesMayApprove(final TestNamespace ns) {
    final Ontology ontology = ontologyWith(ns, "filerapprove");
    try (OntologyShapeFixture fixture =
            new OntologyShapeFixture(ns, ontology, ACCOUNTS).withRows();
        RdfAccessFixtures access = new RdfAccessFixtures("pri")) {
      fixture.bindAll();
      declareKey(fixture, "accounts", List.of("id"), "email");
      final OpenMetadataClient owner =
          OntologyBindingFixtures.client(access.userToken("filer", List.of()));
      final EntityReference ownerUser = OntologyBindingFixtures.readerReference(owner);
      final String tableFqn = fixture.table("accounts").getFullyQualifiedName();
      ownedBy("/v1/tables/" + fixture.table("accounts").getId(), "user", ownerUser);
      ownedBy("/v1/ontologies/" + ontology.getId(), "user", ownerUser);
      declare(ontology, fixture, "AccountShape", "Account", listed(fixture));

      activateAs(owner, ns, ontology);

      final JsonNode filed = onlyTask(fixture.type("Account"));
      final JsonNode task = taskWithFiler(filed.path("id").asText());
      assertEquals("governance-bot", task.path("createdBy").path("name").asText());
      assertEquals("governance-bot", task.path("updatedBy").asText());
      assertEquals(List.of(ownerUser.getName()), assignees(task));
      assertEquals(0, generated(tableFqn, "all").size());
      final String taskId = filed.path("id").asText();
      assertFalse(
          owner.tasks().listCreated(null, null, null, null, 1000).getData().stream()
              .anyMatch(listed -> listed.getId().toString().equals(taskId)));
      assertTrue(
          owner.tasks().listAssigned(null, null, null, null, 1000).getData().stream()
              .anyMatch(listed -> listed.getId().toString().equals(taskId)));

      owner
          .tasks()
          .resolve(
              filed.path("id").asText(),
              new ResolveTask().withResolutionType(TaskResolutionType.Approved));

      assertEquals(1, generated(tableFqn, "all").size());

      admin().users().delete(ownerUser.getId());
      assertEquals(
          "governance-bot",
          JsonUtils.readTree(
                  admin()
                      .getHttpClient()
                      .executeForString(
                          HttpMethod.GET, "/v1/tasks/" + taskId + "?fields=createdBy", null))
              .path("createdBy")
              .path("name")
              .asText());
    }
  }

  @Test
  void theOwnerWhoWritesABindingMayReject(final TestNamespace ns) {
    final Ontology ontology = ontologyWith(ns, "filerreject");
    try (OntologyShapeFixture fixture =
            new OntologyShapeFixture(ns, ontology, ACCOUNTS).withRows();
        RdfAccessFixtures access = new RdfAccessFixtures("prj")) {
      declareKey(fixture, "accounts", List.of("id"), "email");
      final OpenMetadataClient owner =
          OntologyBindingFixtures.client(access.userToken("binder", List.of()));
      final EntityReference ownerUser = OntologyBindingFixtures.readerReference(owner);
      final String tableFqn = fixture.table("accounts").getFullyQualifiedName();
      ownedBy("/v1/tables/" + fixture.table("accounts").getId(), "user", ownerUser);
      ownedBy("/v1/ontologies/" + ontology.getId(), "user", ownerUser);
      declare(ontology, fixture, "AccountShape", "Account", listed(fixture));
      release(ns, ontology);
      assertEquals(0, openTasks(fixture.type("Account")).size());

      fixture.bindAll(owner);
      OntologyShapeCheckProposalIT.settle();

      final JsonNode filed = onlyTask(fixture.type("Account"));
      final JsonNode task = taskWithFiler(filed.path("id").asText());
      assertEquals("governance-bot", task.path("createdBy").path("name").asText());
      assertEquals(List.of(ownerUser.getName()), assignees(task));

      owner
          .tasks()
          .resolve(
              filed.path("id").asText(),
              new ResolveTask().withResolutionType(TaskResolutionType.Rejected));

      assertEquals(
          TaskEntityStatus.Rejected, admin().tasks().get(filed.path("id").asText()).getStatus());
      assertEquals(0, generated(tableFqn, "all").size());
    }
  }

  @Test
  void blindReaders(final TestNamespace ns) {
    final Ontology ontology = ontologyWith(ns, "readers");
    try (OntologyShapeFixture fixture =
            new OntologyShapeFixture(ns, ontology, ACCOUNTS).withRows();
        RdfAccessFixtures noTask = new RdfAccessFixtures("pre");
        RdfAccessFixtures noTest = new RdfAccessFixtures("prf")) {
      fixture.bindAll();
      declareKey(fixture, "accounts", List.of("id"), "email");
      declare(
          ontology,
          fixture,
          "AccountShape",
          "Account",
          on(fixture, "l1", "accountEmail").withIn(literals("a")),
          on(fixture, "l2", "accountEmail").withIn(literals("b")),
          on(fixture, "l3", "accountEmail").withIn(literals("c")),
          ranged(fixture, "120"));
      release(ns, ontology);
      final OntologyConcept account = fixture.type("Account");
      approve(taskOf(account, "l1"));
      approve(taskOf(account, "age-range"));
      admin()
          .tasks()
          .resolve(
              taskOf(account, "l3"),
              new ResolveTask().withResolutionType(TaskResolutionType.Rejected));
      final String ageTest =
          proposalOf(admin(), account, "age-range").getTestCase().getFullyQualifiedName();
      admin()
          .getHttpClient()
          .executeForString(
              HttpMethod.POST,
              "/v1/dataQuality/testCases/testCaseResults/"
                  + java.net.URLEncoder.encode(ageTest, java.nio.charset.StandardCharsets.UTF_8),
              Map.of(
                  "timestamp", 1_700_000_000_000L, "testCaseStatus", "Failed", "result", "3 hits"));
      final OpenMetadataClient taskBlind =
          OntologyBindingFixtures.client(
              noTask.userToken(
                  "notask", List.of(noTask.denyRole(MetadataOperation.ALL, Entity.TASK).getId())));
      final OpenMetadataClient testBlind =
          OntologyBindingFixtures.client(
              noTest.userToken(
                  "notest",
                  List.of(noTest.denyRole(MetadataOperation.ALL, Entity.TEST_CASE).getId())));

      assertEquals(
          "{\"state\":\"accepted\",\"testCase\":{\"id\":\""
              + proposalOf(admin(), account, "l1").getTestCase().getId()
              + "\",\"type\":\"testCase\",\"name\":\""
              + proposalOf(admin(), account, "l1").getTestCase().getName()
              + "\",\"fullyQualifiedName\":\""
              + proposalOf(admin(), account, "l1").getTestCase().getFullyQualifiedName()
              + "\",\"description\":"
              + JsonUtils.pojoToJson(
                  proposalOf(admin(), account, "l1").getTestCase().getDescription())
              + ",\"displayName\":\""
              + proposalOf(admin(), account, "l1").getTestCase().getDisplayName()
              + "\",\"deleted\":false}}",
          json(proposalOf(admin(), account, "l1")).replaceAll(",\"href\":\"[^\"]*\"", ""));
      assertEquals(
          TestCaseStatus.Failed, proposalOf(admin(), account, "age-range").getLatestResultStatus());
      assertEquals(
          1_700_000_000_000L, proposalOf(admin(), account, "age-range").getLatestResultTimestamp());

      assertEquals("{\"state\":\"proposed\"}", json(proposalOf(taskBlind, account, "l2")));
      assertEquals("{\"state\":\"rejected\"}", json(proposalOf(taskBlind, account, "l3")));
      assertNotNull(proposalOf(taskBlind, account, "l1").getTestCase());
      assertEquals(
          TestCaseStatus.Failed,
          proposalOf(taskBlind, account, "age-range").getLatestResultStatus());

      assertEquals("{\"state\":\"accepted\"}", json(proposalOf(testBlind, account, "l1")));
      assertEquals("{\"state\":\"accepted\"}", json(proposalOf(testBlind, account, "age-range")));
      assertNull(proposalOf(testBlind, account, "age-range").getLatestResultStatus());
      assertNull(proposalOf(testBlind, account, "age-range").getLatestResultTimestamp());
      assertNotNull(proposalOf(testBlind, account, "l2").getTask());
      assertNotNull(proposalOf(testBlind, account, "l3").getTask());
    }
  }

  private static String json(final Object proposal) {
    return JsonUtils.pojoToJson(proposal);
  }

  private static String taskOf(final OntologyConcept account, final String constraintId) {
    return proposalOf(admin(), account, constraintId).getTask().getId().toString();
  }

  private static org.openmetadata.schema.api.data.OntologyShapeCheckProposal proposalOf(
      final OpenMetadataClient reader, final OntologyConcept account, final String constraintId) {
    return checkOfConstraint(reader, account, constraintId).getProposal();
  }
}
