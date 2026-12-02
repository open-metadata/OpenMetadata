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
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.tests.OntologyBindingFixtures.assertStatus;
import static org.openmetadata.it.tests.OntologyMappingFixtures.admin;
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
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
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
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.OntologyRelease;
import org.openmetadata.schema.entity.data.OntologyShape;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.type.TaskEntityStatus;
import org.openmetadata.schema.type.TaskResolutionType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;
import org.openmetadata.service.ontology.OntologyCheckReconcileQueue;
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

  private static final Shape ACCOUNTS =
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

  private static org.openmetadata.schema.type.OntologyShapeConstraint listed(
      final OntologyShapeFixture fixture) {
    return on(fixture, "email-listed", "accountEmail").withIn(literals("a", "b"));
  }

  private static org.openmetadata.schema.type.OntologyShapeConstraint ranged(
      final OntologyShapeFixture fixture, final String upper) {
    return on(fixture, "age-range", "accountAge")
        .withDatatypeIri(URI.create(XSD + "integer"))
        .withMinInclusive(limit("0"))
        .withMaxInclusive(limit(upper));
  }

  private static void settle() {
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
  private static void release(final TestNamespace ns, final Ontology ontology) {
    final OntologyRelease release = capture(ontology);
    final var task = submit(ns, Entity.ONTOLOGY_RELEASE, release.getFullyQualifiedName());
    SdkClients.user1Client()
        .tasks()
        .resolve(task.getId().toString(), decision(TaskResolutionType.Approved));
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

  private static List<OntologyShapeCheck> checks(final OntologyConcept account) {
    final OntologyShapeChecks answer =
        admin()
            .getHttpClient()
            .execute(
                HttpMethod.GET,
                "/v1/ontologyConcepts/"
                    + account.getId()
                    + "/shapeChecks?version="
                    + RELEASE.value(),
                null,
                OntologyShapeChecks.class);
    final List<OntologyShapeCheck> found = new ArrayList<>();
    for (final OntologyCheckedShape shape : answer.getShapes()) {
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

  private static OntologyShapeCheck checkOf(
      final List<OntologyShapeCheck> checks, final String column) {
    return checks.stream()
        .filter(check -> check.getColumns().getFirst().getFirst().equals(column))
        .findFirst()
        .orElseThrow();
  }

  private static JsonNode testsOf(final String tableFqn) {
    return JsonUtils.readTree(
        admin()
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/dataQuality/testCases?entityLink="
                    + java.net.URLEncoder.encode(
                        "<#E::table::" + tableFqn + ">", java.nio.charset.StandardCharsets.UTF_8)
                    + "&limit=100&fields=testSuite,testDefinition,inspectionQuery,generatedBy",
                null));
  }

  private static int generatedTests(final String tableFqn) {
    int count = 0;
    for (final JsonNode test : testsOf(tableFqn).path("data")) {
      if (test.has("generatedBy")) {
        count++;
      }
    }
    return count;
  }

  private static OntologyShapeCheckProposalState stateOf(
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
    }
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
      final String testId =
          checkOf(checks(account), "email").getProposal().getTestCase().getId().toString();
      final String path = "/v1/dataQuality/testCases/" + testId;

      assertStatus(
          400,
          () ->
              admin()
                  .getHttpClient()
                  .execute(
                      HttpMethod.PATCH,
                      path,
                      JsonUtils.readTree(
                          "[{\"op\":\"replace\",\"path\":\"/parameterValues/0/value\","
                              + "\"value\":\"SELECT 0\"}]"),
                      org.openmetadata.schema.tests.TestCase.class));

      final org.openmetadata.schema.tests.TestCase described =
          admin()
              .getHttpClient()
              .execute(
                  HttpMethod.PATCH,
                  path,
                  JsonUtils.readTree(
                      "[{\"op\":\"add\",\"path\":\"/description\",\"value\":\"looked at\"}]"),
                  org.openmetadata.schema.tests.TestCase.class);
      assertEquals("looked at", described.getDescription());
    }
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
}
