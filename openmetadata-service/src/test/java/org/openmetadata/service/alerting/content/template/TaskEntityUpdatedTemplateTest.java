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

package org.openmetadata.service.alerting.content.template;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.InputStream;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.service.alerting.content.template.handlebars.HandlebarsHelper;
import org.openmetadata.service.alerting.content.template.handlebars.helpers.BuildEntityUrlHelper;
import org.openmetadata.service.alerting.content.template.sandbox.TemplateSandbox;

/**
 * Renders the dedicated {@code system-notification-task-entity-updated} template through the real
 * Handlebars engine (all production helpers, {@code buildEntityUrl} base URL overridden so no DB is
 * needed) to prove each kind of task update says what happened:
 *
 * <ul>
 *   <li>the status changed → the outcome, its reason, and that a closed task needs no action,
 *   <li>a comment was added → "commented on …" with the latest reply (the @-mention payload),
 *   <li>an assignee changed → "updated the assignees of …" with the assignee list and no reply.
 * </ul>
 */
class TaskEntityUpdatedTemplateTest {

  private static final String BASE_URL = "http://localhost:8585";
  private static final String TEMPLATE =
      "/json/data/notifications/templates/system-notification-task-entity-updated.json";

  private TemplateSandbox sandbox;
  private String templateBody;
  private String templateSubject;

  @BeforeEach
  void setUp() throws Exception {
    // Override buildEntityUrl so the test does not depend on EmailUtil / DB-backed settings.
    HandlebarsHelper localBuildEntityUrl =
        new BuildEntityUrlHelper() {
          @Override
          protected String getBaseUrl() {
            return BASE_URL;
          }
        };
    sandbox =
        new TemplateSandbox(
            Stream.concat(
                    HandlebarsProvider.getAllHelperInstances().stream(),
                    Stream.of(localBuildEntityUrl))
                .toList());

    try (InputStream in = getClass().getResourceAsStream(TEMPLATE)) {
      assertNotNull(in, "dedicated task template must be on the classpath: " + TEMPLATE);
      JsonNode node = new ObjectMapper().readTree(in);
      templateBody = node.get("templateBody").asText();
      templateSubject = node.get("templateSubject").asText();
    }
  }

  private String unescape(String s) {
    return s.replace("&amp;", "&")
        .replace("&#x3D;", "=")
        .replace("&#x2F;", "/")
        .replace("&#x27;", "'")
        .replace("&quot;", "\"");
  }

  private Map<String, Object> incidentTask(String latestComment) {
    return Map.of(
        "updatedBy", "admin",
        "category", "Incident",
        "about",
            Map.of(
                "type", "testCase",
                "fullyQualifiedName", "svc.db.sch.tc1",
                "displayName", "tc1"),
        "comments", List.of(Map.of("author", Map.of("name", "admin"), "message", latestComment)),
        "assignees", List.of(Map.of("name", "adria", "displayName", "Adria Estivill")));
  }

  @Test
  void commentEvent_rendersReplyWithAboutLink() throws Exception {
    // A comment-add stamps a 'comments' change → the "commented on" branch + the reply.
    ChangeDescription cd =
        new ChangeDescription()
            .withFieldsAdded(
                List.of(
                    new FieldChange()
                        .withName("comments")
                        .withNewValue("please look at this incident")));
    Map<String, Object> ctx =
        Map.of(
            "event", Map.of("changeDescription", cd),
            "entity", incidentTask("please look at this incident"));

    String out = unescape(sandbox.render(templateBody, ctx));

    assertTrue(out.contains("commented on"), out);
    assertTrue(out.contains("Incident"), out);
    assertTrue(out.contains("tc1"), out);
    assertTrue(out.contains("Reply:"), out);
    assertTrue(out.contains("please look at this incident"), out);
    // With the buildEntityUrl view arg integrated, a testCase 'tasks' link resolves to the
    // incident (issues) tab rather than overflowing the flat test-case route.
    assertTrue(out.contains("/test-case/svc.db.sch.tc1/issues"), out);
    assertTrue(out.contains("Adria Estivill"), out);
    assertFalse(out.contains("updated the assignees"), out);
  }

  private Map<String, Object> glossaryApproval(String status, int assignees) {
    List<Map<String, String>> people =
        IntStream.range(0, assignees).mapToObj(i -> Map.of("name", "reviewer" + i)).toList();
    Map<String, Object> task = new HashMap<>();
    task.put("taskId", "TASK-00042");
    task.put("fullyQualifiedName", "TASK-00042");
    task.put("updatedBy", "dana");
    task.put("category", "Approval");
    task.put("status", status);
    task.put(
        "about",
        Map.of(
            "type",
            "glossaryTerm",
            "name",
            "Churn",
            "fullyQualifiedName",
            "Sales.Churn",
            "displayName",
            "Churn Rate"));
    task.put("assignees", people);
    return task;
  }

  private String render(String template, Map<String, Object> task, String... changedFields)
      throws Exception {
    List<FieldChange> changes =
        Stream.of(changedFields)
            .map(field -> new FieldChange().withName(field).withNewValue("new"))
            .toList();
    ChangeDescription change = new ChangeDescription().withFieldsUpdated(changes);
    Map<String, Object> ctx =
        Map.of(
            "event",
            Map.of("changeDescription", change),
            "entity",
            task,
            "publisherName",
            "Governance Tasks");
    return unescape(sandbox.render(template, ctx));
  }

  record Outcome(String status, String subject, String sentence) {}

  private static Stream<Outcome> outcomes() {
    return Stream.of(
        new Outcome("Approved", "Approved: Glossary Term Churn Rate", "approved the"),
        new Outcome("Rejected", "Rejected: Glossary Term Churn Rate", "rejected the"),
        new Outcome("Completed", "Completed: Glossary Term Churn Rate", "completed the"),
        new Outcome("Cancelled", "Cancelled: Glossary Term Churn Rate", "cancelled the"),
        new Outcome(
            "Expired",
            "Expired: Glossary Term Churn Rate",
            "changed the status to <strong>Expired</strong> on the"));
  }

  @ParameterizedTest
  @MethodSource("outcomes")
  void closedTask_namesTheOutcomeInTheSubjectAndTheBody(Outcome outcome) throws Exception {
    Map<String, Object> task = glossaryApproval(outcome.status(), 1);
    task.put("resolution", Map.of("type", "Approved"));

    String subject = render(templateSubject, task, "status", "resolution");
    String body = render(templateBody, task, "status", "resolution");

    assertEquals("[Governance Tasks] - " + outcome.subject(), subject);
    assertTrue(body.contains("@dana</strong> " + outcome.sentence()), body);
    assertTrue(body.contains("href=\"" + BASE_URL + "/tasks/TASK-00042\">TASK-00042</a>"), body);
    assertTrue(body.contains("No action needed: this task is closed."), body);
    // The asset's list of open tasks would be empty, so a closed task links its main page.
    assertTrue(body.contains("href=\"" + BASE_URL + "/glossary/Sales.Churn\">"), body);
    assertFalse(body.contains("Assignees:"), body);
    assertFalse(body.contains("Reason:"), body);
  }

  @Test
  void rejectionWithAComment_showsItAsTheReason() throws Exception {
    Map<String, Object> task = glossaryApproval("Rejected", 1);
    task.put("resolution", Map.of("type", "Rejected", "comment", "Duplicate of Attrition"));
    task.put("comments", List.of(Map.of("message", "Duplicate of Attrition")));

    String body = render(templateBody, task, "status", "resolution");

    assertTrue(body.contains("rejected the"), body);
    assertTrue(body.contains("<strong>Reason:</strong> Duplicate of Attrition"), body);
    assertFalse(body.contains("commented on"), body);
    assertFalse(body.contains("Reply:"), body);
  }

  @Test
  void statusChangeOfATaskStillOpen_keepsItsAssigneesAndDoesNotCallItClosed() throws Exception {
    String body = render(templateBody, glossaryApproval("InProgress", 1), "status");

    assertTrue(body.contains("changed the status to <strong>In Progress</strong> on the"), body);
    assertTrue(body.contains("/glossary/Sales.Churn/activity_feed/tasks\">"), body);
    assertTrue(body.contains("@reviewer0"), body);
    assertFalse(body.contains("No action needed"), body);
  }

  record Change(String field, String subject) {}

  private static Stream<Change> changesOfAnOpenTask() {
    return Stream.of(
        new Change("comments", "[Governance Tasks] - New comment: Glossary Term Churn Rate"),
        new Change("assignees", "[Governance Tasks] - Assignees changed: Glossary Term Churn Rate"),
        new Change("priority", "[Governance Tasks] - Task updated: Glossary Term Churn Rate"));
  }

  @ParameterizedTest
  @MethodSource("changesOfAnOpenTask")
  void openTask_namesTheChangeInTheSubject(Change change) throws Exception {
    assertEquals(
        change.subject(), render(templateSubject, glossaryApproval("Open", 1), change.field()));
  }

  @Test
  void assetWithoutDisplayName_isNamedInTheSubjectByItsName() throws Exception {
    Map<String, Object> task = glossaryApproval("Open", 1);
    task.put("about", Map.of("type", "glossaryTerm", "name", "Churn"));

    assertEquals(
        "[Governance Tasks] - New comment: Glossary Term Churn",
        render(templateSubject, task, "comments"));
  }

  @Test
  void taskAboutNothing_isNamedInTheSubjectByItsId() throws Exception {
    Map<String, Object> task = glossaryApproval("Open", 1);
    task.remove("about");

    assertEquals(
        "[Governance Tasks] - New comment: TASK-00042", render(templateSubject, task, "comments"));
  }

  @Test
  void vote_saysSo() throws Exception {
    String body = render(templateBody, glossaryApproval("Open", 1), "reviewVotes");

    assertTrue(body.contains("@dana</strong> voted on the"), body);
  }

  record People(int assignees, String shown, String hidden) {}

  private static Stream<People> peopleListedOrCounted() {
    return Stream.of(
        new People(5, "@reviewer4", "5 people"), new People(6, "6 people", "@reviewer0"));
  }

  @ParameterizedTest
  @MethodSource("peopleListedOrCounted")
  void moreThanFiveAssignees_areCountedNotListed(People people) throws Exception {
    String body = render(templateBody, glossaryApproval("Open", people.assignees()), "assignees");

    assertTrue(body.contains(people.shown()), body);
    assertFalse(body.contains(people.hidden()), body);
  }

  @Test
  void otherUpdate_rendersPlainUpdateWithoutReply() throws Exception {
    // Neither a 'status', a 'comments' nor an 'assignees' delta, so the template must not claim one
    // nor re-surface a pre-existing comment as a new reply.
    ChangeDescription cd =
        new ChangeDescription()
            .withFieldsUpdated(
                List.of(new FieldChange().withName("priority").withNewValue("High")));
    Map<String, Object> ctx =
        Map.of(
            "event", Map.of("changeDescription", cd),
            "entity", incidentTask("an older comment"));

    String out = unescape(sandbox.render(templateBody, ctx));

    assertTrue(out.contains("updated the"), out);
    assertTrue(out.contains("Incident"), out);
    assertFalse(out.contains("commented on"), out);
    assertFalse(out.contains("updated the assignees"), out);
    assertFalse(out.contains("Reply:"), out);
    assertFalse(out.contains("an older comment"), out);
  }

  @Test
  void assigneeChange_rendersAssigneesWithoutReply() throws Exception {
    ChangeDescription cd =
        new ChangeDescription()
            .withFieldsUpdated(List.of(new FieldChange().withName("assignees").withNewValue("x")));
    Map<String, Object> ctx =
        Map.of(
            "event", Map.of("changeDescription", cd),
            "entity", incidentTask("an older comment"));

    String out = unescape(sandbox.render(templateBody, ctx));

    assertTrue(out.contains("updated the assignees of"), out);
    assertTrue(out.contains("Assignees:"), out);
    assertTrue(out.contains("Adria Estivill"), out);
    assertFalse(out.contains("Reply:"), out);
    assertFalse(out.contains("an older comment"), out);
  }
}
