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

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.tests.OntologyMappingFixtures.admin;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.PARTIES;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.bound;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.data;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.declare;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.declareKey;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.identityTable;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.integer;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.limit;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.literals;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.mapping;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.on;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.table;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.text;
import static org.openmetadata.schema.api.data.OntologyStatementVersion.RELEASE;
import static org.openmetadata.schema.type.OntologyRowFilterOperator.NOT_EQUALS;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.util.RdfAccessFixtures;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.ActivateOntologyRelease;
import org.openmetadata.schema.api.data.OntologyCheckedConstraint;
import org.openmetadata.schema.api.data.OntologyCheckedPart;
import org.openmetadata.schema.api.data.OntologyCheckedShape;
import org.openmetadata.schema.api.data.OntologyShapeCheck;
import org.openmetadata.schema.api.data.OntologyShapeCheckProposalState;
import org.openmetadata.schema.api.data.OntologyShapeChecks;
import org.openmetadata.schema.api.tasks.ResolveTask;
import org.openmetadata.schema.api.tests.CreateTestCaseResolutionStatus;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.OntologyRelease;
import org.openmetadata.schema.entity.data.OntologyShape;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.tests.type.TestCaseResolutionStatusTypes;
import org.openmetadata.schema.type.TaskEntityStatus;
import org.openmetadata.schema.type.TaskResolutionType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;
import org.openmetadata.service.ontology.OntologyCheckReconcileAccess;
import org.openmetadata.service.ontology.OntologyCheckReconcileQueue;
import org.openmetadata.service.ontology.OntologyCheckReconciler.Outcome;
import org.openmetadata.service.ontology.OntologyMappingShapes.BindingSpec;
import org.openmetadata.service.ontology.OntologyMappingShapes.FilterSpec;
import org.openmetadata.service.ontology.OntologyMappingShapes.Shape;

/**
 * A shape check reaches its table as a suggestion task that a person with the right accepts, and
 * the tests and the open suggestions follow the active release (ADR:2026-12-01-a-shape-check-reaches-its-table-as-a-proposed-test).
 */
@ExtendWith(TestNamespaceExtension.class)
class OntologyShapeCheckProposalIT extends BaseOntologyApprovalIT {
  private static final String XSD = "http://www.w3.org/2001/XMLSchema#";
  private static final long WAIT_SECONDS = 120;

  static final Shape ACCOUNTS =
      mapping(
          "accounts",
          List.of(table("accounts", List.of(integer("id"), text("email"), integer("age")))),
          List.of("Account"),
          List.of(
              data("accountNo", "Account"),
              data("accountEmail", "Account"),
              data("accountAge", "Account")),
          identityTable(
              "Account",
              "accounts",
              List.of("id"),
              null,
              bound("accountNo", "id"),
              bound("accountEmail", "email"),
              bound("accountAge", "age")));

  static org.openmetadata.schema.type.OntologyShapeConstraint listed(
      final OntologyShapeFixture fixture) {
    return on(fixture, "email-listed", "accountEmail").withIn(literals("a", "b"));
  }

  static org.openmetadata.schema.type.OntologyShapeConstraint ranged(
      final OntologyShapeFixture fixture, final String upper) {
    return on(fixture, "age-range", "accountAge")
        .withDatatypeIri(URI.create(XSD + "integer"))
        .withMinInclusive(limit("0"))
        .withMaxInclusive(limit(upper));
  }

  static void settle() {
    try {
      assertTrue(
          OntologyCheckReconcileQueue.instance().awaitIdle(WAIT_SECONDS, TimeUnit.SECONDS),
          "the reconcile did not finish");
    } catch (final InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(interrupted);
    }
  }

  /** Captures the working draft, approves the release and makes it the active one. */
  static OntologyRelease release(final TestNamespace ns, final Ontology ontology) {
    final OntologyRelease release = capture(ontology);
    final var task = submit(ns, Entity.ONTOLOGY_RELEASE, release.getFullyQualifiedName());
    SdkClients.user1Client()
        .tasks()
        .resolve(task.getId().toString(), decision(TaskResolutionType.Approved));
    activate(ontology, release);
    return release;
  }

  /** Makes an approved release the active one, an older one included, and waits for the reconcile. */
  static void activate(final Ontology ontology, final OntologyRelease release) {
    final long revision = admin().ontologies().state(ontology.getId()).getActivationRevision();
    admin()
        .ontologies()
        .activate(
            ontology.getId(),
            new ActivateOntologyRelease()
                .withReleaseId(release.getId())
                .withExpectedActivationRevision(revision));
    settle();
  }

  static List<OntologyShapeCheck> checks(final OntologyConcept account) {
    return checks(admin(), account);
  }

  static List<OntologyShapeCheck> checks(
      final OpenMetadataClient reader, final OntologyConcept account) {
    final List<OntologyShapeCheck> found = new ArrayList<>();
    for (final OntologyCheckedShape shape : answer(reader, account).getShapes()) {
      for (final OntologyCheckedConstraint constraint : shape.getConstraints()) {
        for (final OntologyCheckedPart part : constraint.getParts()) {
          if (part.getChecks() != null) {
            found.addAll(part.getChecks());
          }
        }
      }
    }
    return found;
  }

  /** The first check of the constraint with this id, as the reader is shown it. */
  static OntologyShapeCheck checkOfConstraint(
      final OpenMetadataClient reader, final OntologyConcept account, final String constraintId) {
    return answer(reader, account).getShapes().stream()
        .flatMap(shape -> shape.getConstraints().stream())
        .filter(constraint -> constraint.getId().equals(constraintId))
        .flatMap(constraint -> constraint.getParts().stream())
        .flatMap(
            part -> java.util.Optional.ofNullable(part.getChecks()).stream().flatMap(List::stream))
        .findFirst()
        .orElseThrow();
  }

  private static OntologyShapeChecks answer(
      final OpenMetadataClient reader, final OntologyConcept account) {
    return reader
        .getHttpClient()
        .execute(
            HttpMethod.GET,
            "/v1/ontologyConcepts/" + account.getId() + "/shapeChecks?version=" + RELEASE.value(),
            null,
            OntologyShapeChecks.class);
  }

  static void cancel(final String taskId) {
    OntologyCheckReconcileAccess.cancel(UUID.fromString(taskId));
  }

  static OntologyShapeCheck checkOf(final List<OntologyShapeCheck> checks, final String column) {
    return checks.stream()
        .filter(check -> check.getColumns().getFirst().getFirst().equals(column))
        .findFirst()
        .orElseThrow();
  }

  static JsonNode testsOf(final String tableFqn) {
    return testsOf(tableFqn, "non-deleted");
  }

  static JsonNode testsOf(final String tableFqn, final String include) {
    return JsonUtils.readTree(
        admin()
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/dataQuality/testCases?entityLink="
                    + java.net.URLEncoder.encode(
                        "<#E::table::" + tableFqn + ">", java.nio.charset.StandardCharsets.UTF_8)
                    + "&limit=100&include="
                    + include
                    + "&fields=testSuite,testDefinition,inspectionQuery,generatedBy",
                null));
  }

  static int generatedTests(final String tableFqn) {
    return generated(tableFqn, "non-deleted").size();
  }

  /** The tests generated from a shape, with the deleted ones when {@code include} is {@code all}. */
  static List<JsonNode> generated(final String tableFqn, final String include) {
    final List<JsonNode> found = new ArrayList<>();
    for (final JsonNode test : testsOf(tableFqn, include).path("data")) {
      if (test.has("generatedBy")) {
        found.add(test);
      }
    }
    return found;
  }

  static OntologyShapeCheckProposalState stateOf(
      final OntologyConcept account, final String column) {
    return checkOf(checks(account), column).getProposal().getState();
  }

  @Test
  void activationProposes(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "proposals");
    try (OntologyShapeFixture fixture =
        new OntologyShapeFixture(ns, ontology, ACCOUNTS).withRows()) {
      fixture.bindAll();
      declareKey(fixture, "accounts", List.of("id"), "email");
      declare(
          ontology, fixture, "AccountShape", "Account", listed(fixture), ranged(fixture, "120"));
      release(ns, ontology);

      final OntologyConcept account = fixture.type("Account");
      final List<OntologyShapeCheck> found = checks(account);
      assertEquals(2, found.size());
      for (final OntologyShapeCheck check : found) {
        assertEquals(OntologyShapeCheckProposalState.PROPOSED, check.getProposal().getState());
        final Task task = admin().tasks().get(check.getProposal().getTask().getId().toString());
        assertEquals(TaskEntityStatus.Open, task.getStatus());
      }
      assertEquals(0, generatedTests(fixture.table("accounts").getFullyQualifiedName()));
    }
  }

  @Test
  void acceptCreatesTest(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "accepted");
    try (OntologyShapeFixture fixture =
        new OntologyShapeFixture(ns, ontology, ACCOUNTS).withRows()) {
      fixture.bindAll();
      declareKey(fixture, "accounts", List.of("id"), "email");
      declare(
          ontology, fixture, "AccountShape", "Account", listed(fixture), ranged(fixture, "120"));
      release(ns, ontology);
      final OntologyConcept account = fixture.type("Account");
      final String tableFqn = fixture.table("accounts").getFullyQualifiedName();
      final OntologyShapeCheck proposed = checkOf(checks(account), "email");

      admin()
          .tasks()
          .resolve(
              proposed.getProposal().getTask().getId().toString(),
              new ResolveTask().withResolutionType(TaskResolutionType.Approved));

      final OntologyShapeCheck accepted = checkOf(checks(account), "email");
      assertEquals(OntologyShapeCheckProposalState.ACCEPTED, accepted.getProposal().getState());
      assertEquals(1, generatedTests(tableFqn));
      final JsonNode test = testsOf(tableFqn).path("data").get(0);
      assertEquals(proposed.getInspectionQuery(), test.path("inspectionQuery").asText());
      assertEquals("tableCustomSQLQuery", test.path("testDefinition").path("name").asText());
      assertEquals(4, test.path("parameterValues").size());
      assertEquals(
          proposed.getParameterValues().getFirst().getValue(),
          test.path("parameterValues").get(0).path("value").asText());
      assertEquals(proposed.getIdentity(), test.path("generatedBy").path("identity").asText());
      final String suiteId = test.path("testSuite").path("id").asText();
      final JsonNode suite =
          JsonUtils.readTree(
              admin()
                  .getHttpClient()
                  .executeForString(
                      HttpMethod.GET,
                      "/v1/dataQuality/testSuites/" + suiteId + "?fields=pipelines",
                      null));
      assertEquals(1, suite.path("pipelines").size());
      final JsonNode pipeline =
          JsonUtils.readTree(
              admin()
                  .getHttpClient()
                  .executeForString(
                      HttpMethod.GET,
                      "/v1/services/ingestionPipelines/"
                          + suite.path("pipelines").get(0).path("id").asText(),
                      null));
      assertEquals("0 0 * * *", pipeline.path("airflowConfig").path("scheduleInterval").asText());
    }
  }

  @Test
  void acceptNeedsRight(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "refused");
    try (OntologyShapeFixture fixture =
        new OntologyShapeFixture(ns, ontology, ACCOUNTS).withRows()) {
      fixture.bindAll();
      declareKey(fixture, "accounts", List.of("id"), "email");
      declare(ontology, fixture, "AccountShape", "Account", listed(fixture));
      release(ns, ontology);
      final OntologyConcept account = fixture.type("Account");
      final OntologyShapeCheck proposed = checkOf(checks(account), "email");
      final String taskId = proposed.getProposal().getTask().getId().toString();

      assertRefusedWithout(
          () ->
              SdkClients.dataConsumerClient()
                  .tasks()
                  .resolve(
                      taskId, new ResolveTask().withResolutionType(TaskResolutionType.Approved)));

      assertEquals(0, generatedTests(fixture.table("accounts").getFullyQualifiedName()));
      assertEquals(TaskEntityStatus.Open, admin().tasks().get(taskId).getStatus());
      assertFalse(hasTestSuite(fixture.table("accounts").getId().toString()));
    }
  }

  static boolean hasTestSuite(final String tableId) {
    return admin()
        .getHttpClient()
        .executeForString(HttpMethod.GET, "/v1/tables/" + tableId + "?fields=testSuite", null)
        .contains("\"testSuite\"");
  }

  @Test
  void rejectedStays(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "rejected");
    try (OntologyShapeFixture fixture =
        new OntologyShapeFixture(ns, ontology, ACCOUNTS).withRows()) {
      fixture.bindAll();
      declareKey(fixture, "accounts", List.of("id"), "email");
      declare(ontology, fixture, "AccountShape", "Account", listed(fixture));
      release(ns, ontology);
      final OntologyConcept account = fixture.type("Account");
      final String taskId =
          checkOf(checks(account), "email").getProposal().getTask().getId().toString();
      admin()
          .tasks()
          .resolve(taskId, new ResolveTask().withResolutionType(TaskResolutionType.Rejected));
      assertEquals(OntologyShapeCheckProposalState.REJECTED, stateOf(account, "email"));
      final int before = taskCount(account);

      release(ns, ontology);

      assertEquals(OntologyShapeCheckProposalState.REJECTED, stateOf(account, "email"));
      assertEquals(before, taskCount(account));
      assertEquals(0, generatedTests(fixture.table("accounts").getFullyQualifiedName()));
    }
  }

  private static void assertRefusedWithout(final Runnable resolve) {
    final int status =
        org.junit.jupiter.api.Assertions.assertThrows(
                org.openmetadata.sdk.exceptions.OpenMetadataException.class, resolve::run)
            .getStatusCode();
    assertTrue(status == 403 || status == 404, "status " + status);
  }

  private static int taskCount(final OntologyConcept account) {
    final JsonNode all =
        JsonUtils.readTree(
            admin()
                .getHttpClient()
                .executeForString(HttpMethod.GET, "/v1/tasks?limit=1000&fields=payload", null));
    int count = 0;
    for (final JsonNode task : all.path("data")) {
      if ("TestCase".equals(task.path("payload").path("suggestionType").asText())
          && task.path("payload")
              .path("suggestedValue")
              .asText()
              .contains(account.getId().toString())) {
        count++;
      }
    }
    return count;
  }

  @Test
  void boundChange(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "bound");
    try (OntologyShapeFixture fixture =
            new OntologyShapeFixture(ns, ontology, ACCOUNTS).withRows();
        RdfAccessFixtures access = new RdfAccessFixtures("bound")) {
      fixture.bindAll();
      // Unowned, the proposal goes to every platform admin, and a parallel test that hard-deletes
      // its own admin user removes that assignee, rewriting the task as admin. A sole owner of this
      // test's own keeps the task's last writer the governance bot.
      final OpenMetadataClient owner =
          OntologyBindingFixtures.client(access.userToken("owner", List.of()));
      fixture.ownedBy(owner, "accounts");
      declareKey(fixture, "accounts", List.of("id"), "email");
      final OntologyShape shape =
          declare(
              ontology,
              fixture,
              "AccountShape",
              "Account",
              listed(fixture),
              ranged(fixture, "120"));
      release(ns, ontology);
      final OntologyConcept account = fixture.type("Account");
      final String tableFqn = fixture.table("accounts").getFullyQualifiedName();
      final OntologyShapeCheck listed = checkOf(checks(account), "email");
      final OntologyShapeCheck ranged = checkOf(checks(account), "age");
      admin()
          .tasks()
          .resolve(
              ranged.getProposal().getTask().getId().toString(),
              new ResolveTask().withResolutionType(TaskResolutionType.Approved));
      final String testId =
          checkOf(checks(account), "age").getProposal().getTestCase().getId().toString();
      final String openTask = listed.getProposal().getTask().getId().toString();
      assertEquals(
          List.of(OntologyBindingFixtures.readerReference(owner).getName()),
          assigneeNames(openTask));

      admin()
          .ontologyShapes()
          .update(
              shape.getId(),
              admin()
                  .ontologyShapes()
                  .get(shape.getId().toString())
                  .withConstraints(
                      List.of(
                          on(fixture, "email-listed", "accountEmail")
                              .withIn(literals("a", "b", "c")),
                          ranged(fixture, "100"))));
      release(ns, ontology);

      final OntologyShapeCheck after = checkOf(checks(account), "age");
      assertEquals(testId, after.getProposal().getTestCase().getId().toString());
      assertEquals(1, generatedTests(tableFqn));
      final JsonNode test = testsOf(tableFqn).path("data").get(0);
      assertTrue(test.path("parameterValues").get(0).path("value").asText().contains("100"));
      assertEquals(
          after.getParameterValues().getFirst().getValue(),
          test.path("parameterValues").get(0).path("value").asText());
      final OntologyShapeCheck replaced = checkOf(checks(account), "email");
      assertEquals(openTask, replaced.getProposal().getTask().getId().toString());
      assertEquals(
          "governance-bot",
          JsonUtils.readTree(
                  admin()
                      .getHttpClient()
                      .executeForString(HttpMethod.GET, "/v1/tasks/" + openTask, null))
              .path("updatedBy")
              .asText());
      final JsonNode value =
          JsonUtils.readTree(
              JsonUtils.readTree(
                      admin()
                          .getHttpClient()
                          .executeForString(
                              HttpMethod.GET, "/v1/tasks/" + openTask + "?fields=payload", null))
                  .path("payload")
                  .path("suggestedValue")
                  .asText());
      assertTrue(
          value
              .path("testCase")
              .path("parameterValues")
              .get(0)
              .path("value")
              .asText()
              .contains("'c'"));
    }
  }

  @Test
  void constraintGone(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "removed");
    try (OntologyShapeFixture fixture =
        new OntologyShapeFixture(ns, ontology, ACCOUNTS).withRows()) {
      fixture.bindAll();
      declareKey(fixture, "accounts", List.of("id"), "email");
      final OntologyShape shape =
          declare(
              ontology,
              fixture,
              "AccountShape",
              "Account",
              listed(fixture),
              ranged(fixture, "120"));
      release(ns, ontology);
      final OntologyConcept account = fixture.type("Account");
      final String tableFqn = fixture.table("accounts").getFullyQualifiedName();
      admin()
          .tasks()
          .resolve(
              checkOf(checks(account), "age").getProposal().getTask().getId().toString(),
              new ResolveTask().withResolutionType(TaskResolutionType.Approved));
      final String open =
          checkOf(checks(account), "email").getProposal().getTask().getId().toString();
      assertEquals(1, generatedTests(tableFqn));

      admin()
          .ontologyShapes()
          .update(
              shape.getId(),
              admin().ontologyShapes().get(shape.getId().toString()).withConstraints(List.of()));
      release(ns, ontology);

      assertEquals(0, generatedTests(tableFqn));
      assertEquals(TaskEntityStatus.Cancelled, admin().tasks().get(open).getStatus());
      assertEquals(0, checks(account).size());
    }
  }

  @Test
  void readOnly(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "readonly");
    try (OntologyShapeFixture fixture =
            new OntologyShapeFixture(ns, ontology, ACCOUNTS).withRows();
        RdfAccessFixtures access = new RdfAccessFixtures("pro")) {
      fixture.bindAll();
      declareKey(fixture, "accounts", List.of("id"), "email");
      declare(ontology, fixture, "AccountShape", "Account", listed(fixture));
      final OpenMetadataClient owner =
          OntologyBindingFixtures.client(access.userToken("owner", List.of()));
      fixture.ownedBy(owner, "accounts");
      release(ns, ontology);
      final OntologyConcept account = fixture.type("Account");
      approve(checkOf(checks(account), "email").getProposal().getTask().getId().toString());
      final String testId =
          checkOf(checks(account), "email").getProposal().getTestCase().getId().toString();
      final String path = "/v1/dataQuality/testCases/" + testId;

      assertRepositoryRefusesAPutOfAChangedThreshold(testId);
      assertCsvImportRefusesWhatTheShapeFreezes(
          fixture.table("accounts").getFullyQualifiedName(), testId);

      final java.util.Map<String, OpenMetadataClient> callers = new java.util.LinkedHashMap<>();
      callers.put("admin", admin());
      callers.put("owner", owner);
      for (final var caller : callers.entrySet()) {
        final OpenMetadataClient who = caller.getValue();
        assertShapeRefusal(
            () ->
                who.getHttpClient()
                    .execute(
                        HttpMethod.PATCH,
                        path,
                        JsonUtils.readTree(
                            "[{\"op\":\"replace\",\"path\":\"/parameterValues/0/value\","
                                + "\"value\":\"SELECT 0\"}]"),
                        org.openmetadata.schema.tests.TestCase.class));
        assertShapeRefusal(() -> replaceDefinition(who, path));
        assertShapeRefusal(() -> put(who, testId, "threshold", "5"));
        assertShapeRefusal(() -> putDefinition(who, testId, "tableRowCountToEqual"));
        final String words = "looked at by " + caller.getKey();
        assertEquals(words, put(who, testId, null, words).getDescription());
        assertEquals(words, getTest(testId).getDescription());
        assertEquals("0", parameter(getTest(testId), "threshold"));
        assertEquals(
            "patched by " + words,
            who.getHttpClient()
                .execute(
                    HttpMethod.PATCH,
                    path,
                    JsonUtils.readTree(
                        "[{\"op\":\"add\",\"path\":\"/description\",\"value\":\"patched by "
                            + words
                            + "\"}]"),
                    org.openmetadata.schema.tests.TestCase.class)
                .getDescription());
      }
    }
  }

  /** A CSV dry run refuses the row that the real import refuses, and neither changes the test. */
  private static void assertCsvImportRefusesWhatTheShapeFreezes(
      final String tableFqn, final String testId) {
    final String exported = admin().testCases().exportCsv(tableFqn);
    final String threshold = exported.replaceFirst("(name\\W+threshold\\W+value\\W+)0", "$15");
    final String definition = exported.replace(",tableCustomSQLQuery,", ",tableRowCountToEqual,");
    assertNotEquals(exported, threshold);
    assertNotEquals(exported, definition);
    for (final String changed : List.of(threshold, definition)) {
      for (final boolean dryRun : new boolean[] {true, false}) {
        final JsonNode result =
            JsonUtils.readTree(admin().testCases().importCsv(tableFqn, changed, dryRun, "table"));
        assertEquals("failure", result.path("status").asText(), "dryRun=" + dryRun);
        assertEquals(1, result.path("numberOfRowsProcessed").asInt(), "dryRun=" + dryRun);
        assertEquals(0, result.path("numberOfRowsPassed").asInt(), "dryRun=" + dryRun);
        assertEquals(1, result.path("numberOfRowsFailed").asInt(), "dryRun=" + dryRun);
        assertTrue(
            result.path("importResultsCsv").asText().contains(FROM_A_SHAPE),
            result.path("importResultsCsv").asText());
        assertEquals("0", parameter(getTest(testId), "threshold"));
        assertEquals("tableCustomSQLQuery", getTest(testId).getTestDefinition().getName());
      }
    }
  }

  /** A write that reaches the repository without the resource's checks is refused as well. */
  private static void assertRepositoryRefusesAPutOfAChangedThreshold(final String testId) {
    final org.openmetadata.schema.tests.TestCase body =
        JsonUtils.deepCopy(getTest(testId), org.openmetadata.schema.tests.TestCase.class);
    body.setGeneratedBy(null);
    body.getParameterValues().stream()
        .filter(value -> "threshold".equals(value.getName()))
        .forEach(value -> value.setValue("5"));
    final org.openmetadata.service.exception.BadRequestException refused =
        assertThrows(
            org.openmetadata.service.exception.BadRequestException.class,
            () ->
                ((org.openmetadata.service.jdbi3.TestCaseRepository)
                        Entity.getEntityRepository(Entity.TEST_CASE))
                    .createOrUpdate(null, body, "admin"));
    assertEquals(FROM_A_SHAPE, refused.getMessage());
    assertEquals("0", parameter(getTest(testId), "threshold"));
  }

  static final String FROM_A_SHAPE =
      "This test comes from a shape: its test definition, entity link and parameter values change"
          + " only when the shape or the table bindings change. Its description, owners and tags"
          + " can be edited, and it can be deleted";

  /** The request is a 400 that says the test comes from a shape. */
  private static void assertShapeRefusal(final Runnable request) {
    final OpenMetadataException refused = assertThrows(OpenMetadataException.class, request::run);
    assertEquals(400, refused.getStatusCode());
    assertTrue(refused.getMessage().contains(FROM_A_SHAPE), refused.getMessage());
  }

  private static void replaceDefinition(final OpenMetadataClient who, final String path) {
    final String other =
        JsonUtils.readTree(
                admin()
                    .getHttpClient()
                    .executeForString(
                        HttpMethod.GET,
                        "/v1/dataQuality/testDefinitions/name/tableRowCountToEqual",
                        null))
            .path("id")
            .asText();
    who.getHttpClient()
        .execute(
            HttpMethod.PATCH,
            path,
            JsonUtils.readTree(
                "[{\"op\":\"replace\",\"path\":\"/testDefinition\",\"value\":{\"id\":\""
                    + other
                    + "\",\"type\":\"testDefinition\"}}]"),
            org.openmetadata.schema.tests.TestCase.class);
  }

  private static org.openmetadata.schema.tests.TestCase getTest(final String id) {
    return admin()
        .getHttpClient()
        .execute(
            HttpMethod.GET,
            "/v1/dataQuality/testCases/" + id + "?fields=*",
            null,
            org.openmetadata.schema.tests.TestCase.class);
  }

  private static String parameter(
      final org.openmetadata.schema.tests.TestCase test, final String name) {
    return test.getParameterValues().stream()
        .filter(value -> name.equals(value.getName()))
        .findFirst()
        .orElseThrow()
        .getValue();
  }

  /**
   * A PUT of the test as a person would send it: the stored name, link, definition and
   * parameters, with {@code changed} given another value, or the description when it is null.
   */
  private static org.openmetadata.schema.tests.TestCase put(
      final OpenMetadataClient who, final String id, final String changed, final String value) {
    return put(who, id, changed, value, null);
  }

  /** A PUT that names another test definition and sends the stored parameters. */
  private static org.openmetadata.schema.tests.TestCase putDefinition(
      final OpenMetadataClient who, final String id, final String definition) {
    return put(who, id, null, "same words", definition);
  }

  private static org.openmetadata.schema.tests.TestCase put(
      final OpenMetadataClient who,
      final String id,
      final String changed,
      final String value,
      final String definition) {
    final org.openmetadata.schema.tests.TestCase stored = getTest(id);
    final List<java.util.Map<String, String>> parameters = new ArrayList<>();
    for (final var parameter : stored.getParameterValues()) {
      parameters.add(
          java.util.Map.of(
              "name",
              parameter.getName(),
              "value",
              parameter.getName().equals(changed) ? value : parameter.getValue()));
    }
    final java.util.Map<String, Object> body = new java.util.LinkedHashMap<>();
    body.put("name", stored.getName());
    body.put("entityLink", stored.getEntityLink());
    body.put(
        "testDefinition",
        definition == null ? stored.getTestDefinition().getFullyQualifiedName() : definition);
    body.put("parameterValues", parameters);
    body.put("description", changed == null ? value : stored.getDescription());
    return who.getHttpClient()
        .execute(
            HttpMethod.PUT,
            "/v1/dataQuality/testCases",
            body,
            org.openmetadata.schema.tests.TestCase.class);
  }

  static void approve(final String taskId) {
    admin()
        .tasks()
        .resolve(taskId, new ResolveTask().withResolutionType(TaskResolutionType.Approved));
  }

  @Test
  void secondRunIdle(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "idempotent");
    try (OntologyShapeFixture fixture =
        new OntologyShapeFixture(ns, ontology, ACCOUNTS).withRows()) {
      fixture.bindAll();
      declareKey(fixture, "accounts", List.of("id"), "email");
      declare(
          ontology, fixture, "AccountShape", "Account", listed(fixture), ranged(fixture, "120"));
      release(ns, ontology);
      final OntologyConcept account = fixture.type("Account");
      admin()
          .tasks()
          .resolve(
              checkOf(checks(account), "age").getProposal().getTask().getId().toString(),
              new ResolveTask().withResolutionType(TaskResolutionType.Approved));
      final OntologyCheckReconcileQueue queue = OntologyCheckReconcileQueue.instance();
      queue.afterActivation(ontology.getId(), "admin");
      settle();
      final int written = queue.writesMade(ontology.getId());
      final String before = JsonUtils.pojoToJson(checks(account));

      queue.afterActivation(ontology.getId(), "admin");
      settle();

      assertEquals(written, queue.writesMade(ontology.getId()));
      assertEquals(before, JsonUtils.pojoToJson(checks(account)));
      assertNotNull(checkOf(checks(account), "age").getProposal().getTestCase());
      assertNull(checkOf(checks(account), "age").getProposal().getTask());
      assertEquals(OntologyShapeCheckProposalState.PROPOSED, stateOf(account, "email"));
    }
  }

  @Test
  void filterChange(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "filter");
    try (OntologyShapeFixture fixture =
        new OntologyShapeFixture(ns, ontology, ACCOUNTS).withRows()) {
      fixture.bindAll();
      declareKey(fixture, "accounts", List.of("id"), "email");
      declare(ontology, fixture, "AccountShape", "Account", listed(fixture));
      release(ns, ontology);
      final OntologyConcept account = fixture.type("Account");
      admin()
          .tasks()
          .resolve(
              checkOf(checks(account), "email").getProposal().getTask().getId().toString(),
              new ResolveTask().withResolutionType(TaskResolutionType.Approved));
      final OntologyShapeCheck before = checkOf(checks(account), "email");

      final BindingSpec spec = fixture.shape().bindings().getFirst();
      fixture.bind(
          new BindingSpec(
              spec.type(),
              spec.table(),
              spec.role(),
              spec.key(),
              new FilterSpec("email", NOT_EQUALS, "zz"),
              spec.columns()));
      settle();

      final OntologyShapeCheck after = checkOf(checks(account), "email");
      assertEquals(
          before.getProposal().getTestCase().getId(), after.getProposal().getTestCase().getId());
      assertNotEquals(
          before.getParameterValues().getFirst().getValue(),
          after.getParameterValues().getFirst().getValue());
      final JsonNode test =
          testsOf(fixture.table("accounts").getFullyQualifiedName()).path("data").get(0);
      assertEquals(
          after.getParameterValues().getFirst().getValue(),
          test.path("parameterValues").get(0).path("value").asText());
    }
  }

  static final String NO_PROPOSAL = "{\"state\":\"none\"}";

  /** The open tasks that propose a check of the class. */
  private static List<String> assigneeNames(final String taskId) {
    final List<String> names = new ArrayList<>();
    JsonUtils.readTree(
            admin()
                .getHttpClient()
                .executeForString(
                    HttpMethod.GET, "/v1/tasks/%s?fields=assignees".formatted(taskId), null))
        .path("assignees")
        .forEach(assignee -> names.add(assignee.path("name").asText()));
    return names;
  }

  static List<JsonNode> openTasks(final OntologyConcept account) {
    final JsonNode all =
        JsonUtils.readTree(
            admin()
                .getHttpClient()
                .executeForString(
                    HttpMethod.GET, "/v1/tasks?limit=1000&fields=payload,assignees", null));
    final List<JsonNode> open = new ArrayList<>();
    for (final JsonNode task : all.path("data")) {
      final String status = task.path("status").asText();
      if (("Open".equals(status) || "InProgress".equals(status) || "Pending".equals(status))
          && "TestCase".equals(task.path("payload").path("suggestionType").asText())
          && task.path("payload")
              .path("suggestedValue")
              .asText()
              .contains(account.getId().toString())) {
        open.add(task);
      }
    }
    return open;
  }

  private static String proposalOf(final OntologyConcept account, final String column) {
    return JsonUtils.pojoToJson(checkOf(checks(account), column).getProposal());
  }

  private static void setConstraints(
      final OntologyShape shape,
      final List<org.openmetadata.schema.type.OntologyShapeConstraint> constraints) {
    admin()
        .ontologyShapes()
        .update(
            shape.getId(),
            admin().ontologyShapes().get(shape.getId().toString()).withConstraints(constraints));
  }

  private static void deleteTest(final String id, final String query) {
    admin()
        .getHttpClient()
        .executeForString(HttpMethod.DELETE, "/v1/dataQuality/testCases/" + id + query, null);
  }

  /** The incidents of a test as "stateId type", one for each incident, at their latest state. */
  private static List<String> incidents(final String testFqn) {
    final JsonNode data =
        JsonUtils.readTree(
            admin()
                .getHttpClient()
                .executeForString(
                    HttpMethod.GET,
                    "/v1/dataQuality/testCases/testCaseIncidentStatus?testCaseFQN="
                        + java.net.URLEncoder.encode(
                            testFqn, java.nio.charset.StandardCharsets.UTF_8)
                        + "&latest=true&limit=10",
                    null));
    final List<String> found = new ArrayList<>();
    data.path("data")
        .forEach(
            one ->
                found.add(
                    one.path("stateId").asText()
                        + " "
                        + one.path("testCaseResolutionStatusType").asText()));
    return found;
  }

  @Test
  void olderComesBack(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "older");
    try (OntologyShapeFixture fixture =
        new OntologyShapeFixture(ns, ontology, ACCOUNTS).withRows()) {
      fixture.bindAll();
      declareKey(fixture, "accounts", List.of("id"), "email");
      final OntologyShape shape =
          declare(ontology, fixture, "AccountShape", "Account", listed(fixture));
      final OntologyRelease first = release(ns, ontology);
      final OntologyConcept account = fixture.type("Account");
      final String tableFqn = fixture.table("accounts").getFullyQualifiedName();
      approve(checkOf(checks(account), "email").getProposal().getTask().getId().toString());
      final OntologyShapeCheck accepted = checkOf(checks(account), "email");
      final String testId = accepted.getProposal().getTestCase().getId().toString();
      admin()
          .getHttpClient()
          .executeForString(
              HttpMethod.POST,
              "/v1/dataQuality/testCases/testCaseResults/"
                  + java.net.URLEncoder.encode(
                      accepted.getProposal().getTestCase().getFullyQualifiedName(),
                      java.nio.charset.StandardCharsets.UTF_8),
              java.util.Map.of(
                  "timestamp",
                  System.currentTimeMillis(),
                  "testCaseStatus",
                  "Failed",
                  "result",
                  "3 violations"));
      final String testFqn = accepted.getProposal().getTestCase().getFullyQualifiedName();
      await().atMost(30, TimeUnit.SECONDS).until(() -> incidents(testFqn).size() == 1);
      admin()
          .testCaseResolutionStatuses()
          .create(
              new CreateTestCaseResolutionStatus()
                  .withTestCaseResolutionStatusType(TestCaseResolutionStatusTypes.Ack)
                  .withTestCaseReference(testFqn));
      final List<String> incidentBefore = incidents(testFqn);
      assertEquals(1, incidentBefore.size());
      assertTrue(incidentBefore.getFirst().endsWith(" Ack"), incidentBefore.toString());
      setConstraints(shape, List.of());
      final OntologyRelease second = release(ns, ontology);
      assertEquals(0, generatedTests(tableFqn));
      assertEquals(1, generated(tableFqn, "all").size());
      assertEquals(
          "governance-bot", generated(tableFqn, "all").getFirst().path("updatedBy").asText());

      activate(ontology, first);

      final List<JsonNode> live = generated(tableFqn, "non-deleted");
      assertEquals(1, live.size());
      assertEquals(testId, live.getFirst().path("id").asText());
      assertEquals(0, openTasks(account).size());
      final OntologyShapeCheck back = checkOf(checks(account), "email");
      assertEquals(OntologyShapeCheckProposalState.ACCEPTED, back.getProposal().getState());
      assertEquals(testId, back.getProposal().getTestCase().getId().toString());
      assertEquals(
          org.openmetadata.schema.tests.type.TestCaseStatus.Failed,
          back.getProposal().getLatestResultStatus());
      assertEquals(incidentBefore, incidents(testFqn));
      final Outcome restored =
          OntologyCheckReconcileQueue.instance().outcomeSoFar(ontology.getId());
      assertEquals(1, restored.deleted());
      assertEquals(1, restored.restored());
      assertEquals(0, restored.updated());
      assertEquals(0, restored.refused());

      deleteTest(testId, "?recursive=true");
      assertEquals(0, generatedTests(tableFqn));
      assertEquals("admin", generated(tableFqn, "all").getFirst().path("updatedBy").asText());
      activate(ontology, second);
      activate(ontology, first);

      assertEquals(NO_PROPOSAL, proposalOf(account, "email"));
      assertEquals(0, openTasks(account).size());
      assertEquals(0, generatedTests(tableFqn));
      assertEquals(1, generated(tableFqn, "all").size());
    }
  }

  @Test
  void hardDeleted(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "harddelete");
    try (OntologyShapeFixture fixture =
        new OntologyShapeFixture(ns, ontology, ACCOUNTS).withRows()) {
      fixture.bindAll();
      declareKey(fixture, "accounts", List.of("id"), "email");
      final OntologyShape shape =
          declare(ontology, fixture, "AccountShape", "Account", listed(fixture));
      release(ns, ontology);
      final OntologyConcept account = fixture.type("Account");
      final String tableFqn = fixture.table("accounts").getFullyQualifiedName();
      approve(checkOf(checks(account), "email").getProposal().getTask().getId().toString());
      final String testId =
          checkOf(checks(account), "email").getProposal().getTestCase().getId().toString();

      deleteTest(testId, "?hardDelete=true");
      OntologyCheckReconcileQueue.instance().afterActivation(ontology.getId(), "admin");
      settle();

      assertEquals(0, openTasks(account).size());
      assertEquals(0, generated(tableFqn, "all").size());
      assertEquals(NO_PROPOSAL, proposalOf(account, "email"));

      setConstraints(
          shape,
          List.of(on(fixture, "email-listed", "accountEmail").withIn(literals("a", "b", "c"))));
      release(ns, ontology);

      assertEquals(1, openTasks(account).size());
      assertEquals(OntologyShapeCheckProposalState.PROPOSED, stateOf(account, "email"));
    }
  }

  @Test
  void twoServers(final TestNamespace ns) throws Exception {
    final Ontology ontology = createOntology(ns, "twoservers");
    try (OntologyShapeFixture fixture =
        new OntologyShapeFixture(ns, ontology, ACCOUNTS).withRows()) {
      fixture.bindAll();
      declareKey(fixture, "accounts", List.of("id"), "email");
      final OntologyShape shape =
          declare(ontology, fixture, "AccountShape", "Account", listed(fixture));
      release(ns, ontology);
      final OntologyConcept account = fixture.type("Account");
      final String tableFqn = fixture.table("accounts").getFullyQualifiedName();

      for (int attempt = 0; attempt < 8 && openTasks(account).size() < 2; attempt++) {
        openTasks(account)
            .forEach(
                task ->
                    OntologyCheckReconcileAccess.cancel(UUID.fromString(task.path("id").asText())));
        runTwoServersAtOnce(ontology.getId());
      }
      final List<JsonNode> open = openTasks(account);
      assertEquals(2, open.size());
      for (final JsonNode task : open) {
        approve(task.path("id").asText());
      }
      assertEquals(2, generatedTests(tableFqn));
      final String lowest =
          generated(tableFqn, "non-deleted").stream()
              .map(test -> test.path("id").asText())
              .sorted()
              .findFirst()
              .orElseThrow();

      OntologyCheckReconcileQueue.instance().afterActivation(ontology.getId(), "admin");
      settle();

      final List<JsonNode> kept = generated(tableFqn, "non-deleted");
      assertEquals(1, kept.size());
      assertEquals(lowest, kept.getFirst().path("id").asText());
      assertEquals(2, generated(tableFqn, "all").size());

      setConstraints(
          shape,
          List.of(on(fixture, "email-listed", "accountEmail").withIn(literals("a", "b", "c"))));
      release(ns, ontology);

      final List<JsonNode> after = generated(tableFqn, "non-deleted");
      assertEquals(1, after.size());
      assertEquals(lowest, after.getFirst().path("id").asText());
      assertTrue(
          after.getFirst().path("parameterValues").get(0).path("value").asText().contains("'c'"));
    }
  }

  private static void runTwoServersAtOnce(final UUID ontologyId) throws InterruptedException {
    final CyclicBarrier together = new CyclicBarrier(2);
    final List<Throwable> failures = java.util.Collections.synchronizedList(new ArrayList<>());
    final Runnable server =
        () -> {
          try {
            together.await(60, TimeUnit.SECONDS);
            OntologyCheckReconcileAccess.runAsAnotherServer(ontologyId);
          } catch (final Exception failed) {
            failures.add(failed);
          }
        };
    final Thread one = new Thread(server);
    final Thread other = new Thread(server);
    one.start();
    other.start();
    one.join();
    other.join();
    assertEquals(List.of(), failures);
  }

  @Test
  void otherClass(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "otherclass");
    try (OntologyShapeFixture fixture =
        new OntologyShapeFixture(ns, ontology, PARTIES).withRows()) {
      fixture.bindAll();
      declare(
          ontology,
          fixture,
          "OrderShape",
          "Order",
          on(fixture, "placed-by", "placedBy").withClassIri(fixture.type("Person").getIri()));
      release(ns, ontology);
      final OntologyConcept orders = fixture.type("Order");
      final String tableFqn = fixture.table("orders").getFullyQualifiedName();
      approve(checkOf(checks(orders), "party_id").getProposal().getTask().getId().toString());
      final String before =
          generated(tableFqn, "non-deleted")
              .getFirst()
              .path("parameterValues")
              .get(0)
              .path("value")
              .asText();
      final String testId = generated(tableFqn, "non-deleted").getFirst().path("id").asText();

      final BindingSpec person =
          fixture.shape().bindings().stream()
              .filter(spec -> spec.type().equals("Person"))
              .findFirst()
              .orElseThrow();
      fixture.bind(
          new BindingSpec(
              person.type(),
              person.table(),
              person.role(),
              person.key(),
              new FilterSpec(
                  "kind", org.openmetadata.schema.type.OntologyRowFilterOperator.EQUALS, "human"),
              person.columns()));
      settle();

      final List<JsonNode> after = generated(tableFqn, "non-deleted");
      assertEquals(1, after.size());
      assertEquals(testId, after.getFirst().path("id").asText());
      final String now = after.getFirst().path("parameterValues").get(0).path("value").asText();
      assertNotEquals(before, now);
      assertTrue(now.contains("human"), now);
      assertEquals(
          checkOf(checks(orders), "party_id").getParameterValues().getFirst().getValue(), now);
    }
  }

  @Test
  void inARow(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "inarow");
    try (OntologyShapeFixture fixture =
        new OntologyShapeFixture(ns, ontology, ACCOUNTS).withRows()) {
      fixture.bindAll();
      declareKey(fixture, "accounts", List.of("id"), "email");
      declare(
          ontology, fixture, "AccountShape", "Account", listed(fixture), ranged(fixture, "120"));
      release(ns, ontology);
      final OntologyConcept account = fixture.type("Account");
      final String tableFqn = fixture.table("accounts").getFullyQualifiedName();
      approve(checkOf(checks(account), "email").getProposal().getTask().getId().toString());
      final OntologyCheckReconcileQueue queue = OntologyCheckReconcileQueue.instance();

      queue.afterActivation(ontology.getId(), "admin");
      queue.afterActivation(ontology.getId(), "admin");
      final BindingSpec spec = fixture.shape().bindings().getFirst();
      fixture.bind(
          new BindingSpec(
              spec.type(),
              spec.table(),
              spec.role(),
              spec.key(),
              new FilterSpec("email", NOT_EQUALS, "zz"),
              spec.columns()));
      settle();

      final OntologyShapeCheck email = checkOf(checks(account), "email");
      final List<JsonNode> tests = generated(tableFqn, "non-deleted");
      assertEquals(1, tests.size());
      assertEquals(
          email.getParameterValues().getFirst().getValue(),
          tests.getFirst().path("parameterValues").get(0).path("value").asText());
      assertTrue(email.getParameterValues().getFirst().getValue().contains("'zz'"));
      assertEquals(OntologyShapeCheckProposalState.ACCEPTED, email.getProposal().getState());
      final OntologyShapeCheck age = checkOf(checks(account), "age");
      assertEquals(OntologyShapeCheckProposalState.PROPOSED, age.getProposal().getState());
      assertEquals(1, openTasks(account).size());
      final int written = queue.writesMade(ontology.getId());
      queue.afterActivation(ontology.getId(), "admin");
      settle();
      assertEquals(written, queue.writesMade(ontology.getId()));
    }
  }
}
