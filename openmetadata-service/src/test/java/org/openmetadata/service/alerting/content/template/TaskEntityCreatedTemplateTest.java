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
import static org.mockito.Mockito.mockStatic;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;
import org.openmetadata.schema.entity.data.DataContract;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.Entity;
import org.openmetadata.service.alerting.content.template.handlebars.HandlebarsHelper;
import org.openmetadata.service.alerting.content.template.handlebars.helpers.BuildEntityUrlHelper;
import org.openmetadata.service.alerting.content.template.sandbox.TemplateSandbox;

/**
 * Renders {@code system-notification-task-entity-created} through the production helpers. Without
 * it a new task fell back to the generic entity-created template, which linked to {@code
 * /task/TASK-xxxxx}, a page the UI does not have, and said nothing about the asset or the change.
 */
class TaskEntityCreatedTemplateTest {

  private static final String BASE_URL = "http://localhost:8585";
  private static final String INCOMPLETE_WARNING =
      "The proposed changes may be incomplete because part of the approval history could not be read.";
  private static final String TEMPLATE =
      "/json/data/notifications/templates/system-notification-task-entity-created.json";

  private TemplateSandbox sandbox;
  private String templateBody;
  private String templateSubject;

  @BeforeEach
  void setUp() throws Exception {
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
      assertNotNull(in, "task created template must be on the classpath: " + TEMPLATE);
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

  private Map<String, Object> approvalTask() {
    return Map.of(
        "taskId", "TASK-00761",
        "fullyQualifiedName", "TASK-00761",
        "name", "Approval required for ClaimEventFeature",
        "description", "Approval required for ClaimEventFeature",
        "category", "Approval",
        "type", "RequestApproval",
        "createdBy", Map.of("name", "jeff", "displayName", "Jeff R"),
        "about",
            Map.of(
                "type", "table",
                "name", "ClaimEventFeature",
                "fullyQualifiedName", "svc.db.sch.ClaimEventFeature"),
        "payload",
            Map.of(
                "proposedChanges",
                Map.of(
                    "tags",
                    Map.of(
                        "added", List.of("ifbi_sensitivity.Internal Use Only"),
                        "removed", List.of("ifbi_sensitivity.Confidential Critical")))),
        "assignees", List.of(Map.of("name", "steward", "displayName", "Data Steward")));
  }

  private String render(String template, Map<String, Object> task) throws Exception {
    Map<String, Object> ctx =
        Map.of(
            "event",
            Map.of("entityType", Entity.TASK, "userName", "ingestion-bot"),
            "entity",
            task,
            "publisherName",
            "Workflow Approval");
    return unescape(sandbox.render(template, ctx));
  }

  @Test
  void approvalTask_linksTheTaskAndTheAssetAndListsTheChange() throws Exception {
    String out = render(templateBody, approvalTask());

    assertTrue(out.contains("@Jeff R</strong> created the"), out);
    assertTrue(out.contains("Request Approval"), out);
    assertTrue(out.contains("href=\"" + BASE_URL + "/tasks/TASK-00761\">TASK-00761</a>"), out);
    assertTrue(
        out.contains("href=\"" + BASE_URL + "/table/svc.db.sch.ClaimEventFeature\""),
        () -> "the asset link must open the table: " + out);
    assertTrue(out.contains("added ifbi_sensitivity.Internal Use Only"), out);
    assertTrue(out.contains("removed ifbi_sensitivity.Confidential Critical"), out);
    assertFalse(out.contains(INCOMPLETE_WARNING), out);
    assertTrue(out.contains("@Data Steward"), out);
    assertFalse(out.contains("/task/TASK-00761"), () -> "the broken singular route: " + out);
  }

  @Test
  @SuppressWarnings("unchecked")
  void approvalTask_saysWhatIsNeededAndWhatIsBeingApproved() throws Exception {
    Map<String, Object> task = new LinkedHashMap<>(approvalTask());
    Map<String, Object> about = new LinkedHashMap<>((Map<String, Object>) task.get("about"));
    about.put(
        "description",
        "One row per claim event. " + "x".repeat(470) + " <a href=\"/wiki\">wiki</a>");
    task.put("about", about);

    String out = render(templateBody, task);

    assertTrue(out.contains("waiting for an assignee to approve or reject it"), out);
    assertTrue(out.contains("Table description:</strong><blockquote>One row per claim"), out);
    // Cutting it could cut through its markup, which hides everything that comes after.
    assertTrue(out.contains("<a href=\"/wiki\">wiki</a></blockquote>"), out);
    assertFalse(
        out.contains("Approval required for"), () -> "the generated text adds nothing: " + out);
  }

  @Test
  void approvalWithNobodyAssigned_doesNotSayItWaitsForAnAssignee() throws Exception {
    Map<String, Object> task = new LinkedHashMap<>(approvalTask());
    task.put("assignees", List.of());

    String out = render(templateBody, task);

    assertFalse(out.contains("Action needed"), out);
  }

  @Test
  void dataAccessTask_saysItNeedsAnAnswer() throws Exception {
    Map<String, Object> task = new LinkedHashMap<>(approvalTask());
    task.put("category", "DataAccess");

    String out = render(templateBody, task);

    assertTrue(out.contains("waiting for an assignee to approve or reject it"), out);
  }

  @Test
  void incidentTask_keepsItsOwnDescriptionAndAsksForNoApproval() throws Exception {
    Map<String, Object> task = new LinkedHashMap<>(approvalTask());
    task.put("category", "Incident");
    task.put("description", "Row count dropped to zero");
    task.put(
        "about", Map.of("type", "table", "name", "Claims", "description", "One row per claim"));

    String out = render(templateBody, task);

    assertTrue(out.contains("<blockquote>Row count dropped to zero</blockquote>"), out);
    assertFalse(out.contains("One row per claim"), out);
    assertFalse(out.contains("Action needed"), out);
  }

  record People(int assignees, String shown, String hidden) {}

  private static Stream<People> peopleListedOrCounted() {
    return Stream.of(
        new People(5, "@reviewer4", "5 people"), new People(6, "6 people", "@reviewer0"));
  }

  @ParameterizedTest
  @MethodSource("peopleListedOrCounted")
  void moreThanFiveAssignees_areCountedNotListed(People people) throws Exception {
    Map<String, Object> task = new LinkedHashMap<>(approvalTask());
    task.put(
        "assignees",
        IntStream.range(0, people.assignees())
            .mapToObj(i -> Map.of("name", "reviewer" + i))
            .toList());

    String out = render(templateBody, task);

    assertTrue(out.contains(people.shown()), out);
    assertFalse(out.contains(people.hidden()), out);
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void incompletePreview_warnsWhetherOrNotChangesAreAvailable(boolean hasChanges) throws Exception {
    Map<String, Object> task = new LinkedHashMap<>(approvalTask());
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("proposedChangesIncomplete", true);
    if (hasChanges) {
      payload.put("proposedChanges", ((Map<?, ?>) task.get("payload")).get("proposedChanges"));
    }
    task.put("payload", payload);

    String out = render(templateBody, task);

    assertTrue(out.contains(INCOMPLETE_WARNING), out);
    assertEquals(hasChanges, out.contains("added ifbi_sensitivity.Internal Use Only"), out);
  }

  @Test
  void dataContractApprovalTask_linksTheContractTabOfItsTable() throws Exception {
    String tableFqn = "svc.db.sch.customers";
    String contractFqn = tableFqn + ".dataContract_Customers Contract";
    Map<String, Object> task =
        Map.of(
            "taskId", "TASK-00433",
            "fullyQualifiedName", "TASK-00433",
            "type", "RequestApproval",
            "about",
                Map.of(
                    "type",
                    Entity.DATA_CONTRACT,
                    "name",
                    "Customers Contract",
                    "fullyQualifiedName",
                    contractFqn));
    EntityReference storedRef = new EntityReference().withId(UUID.randomUUID()).withType("table");
    DataContract contract =
        new DataContract().withFullyQualifiedName(contractFqn).withEntity(storedRef);

    try (MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      entity
          .when(() -> Entity.getEntityByName(Entity.DATA_CONTRACT, contractFqn, "", Include.ALL))
          .thenReturn(contract);
      entity
          .when(() -> Entity.getEntityReference(storedRef, Include.ALL))
          .thenReturn(
              new EntityReference()
                  .withId(storedRef.getId())
                  .withType("table")
                  .withFullyQualifiedName(tableFqn));
      String out = render(templateBody, task);

      assertTrue(out.contains("href=\"" + BASE_URL + "/tasks/TASK-00433\">TASK-00433</a>"), out);
      assertTrue(
          out.contains("href=\"" + BASE_URL + "/table/" + tableFqn + "/contract\""),
          () -> "the contract link must open its table's Contract tab: " + out);
      assertFalse(out.contains("href=\"\""), () -> "no empty links: " + out);
    }
  }

  @Test
  void subject_namesTheCategoryAndTheAsset() throws Exception {
    String subject = render(templateSubject, approvalTask());

    assertTrue(subject.contains("[Workflow Approval] - New Approval task for"), subject);
    assertTrue(subject.contains("ClaimEventFeature"), subject);
  }

  @Test
  void bareTask_fallsBackToTheEventUserAndSkipsEmptySections() throws Exception {
    Map<String, Object> task =
        Map.of("taskId", "TASK-00042", "fullyQualifiedName", "TASK-00042", "name", "t");

    String out = render(templateBody, task);

    assertTrue(out.contains("@ingestion-bot</strong> created the"), out);
    assertTrue(out.contains("href=\"" + BASE_URL + "/tasks/TASK-00042\""), out);
    assertFalse(out.contains("Proposed changes"), out);
    assertFalse(out.contains("Assignees"), out);
    assertFalse(out.contains(" for <strong>"), out);
    assertFalse(out.contains("Approving moves"), out);
  }

  @Test
  void lifecycleApproval_namesTheStageMoveInsteadOfChanges() throws Exception {
    Map<String, Object> task =
        Map.of(
            "taskId", "TASK-00900",
            "fullyQualifiedName", "TASK-00900",
            "type", "RequestApproval",
            "payload",
                Map.of("lifecycleMove", Map.of("stage", "In Review", "targetStage", "Approved")));

    String out = render(templateBody, task);

    assertTrue(
        out.contains("Approving moves this asset from <strong>In Review</strong> to "),
        () -> "the stage move the approval gates: " + out);
    assertTrue(out.contains("<strong>Approved</strong>."), out);
    assertFalse(out.contains("Proposed changes"), out);
  }

  @Test
  void proposedChanges_skipsAFieldWithNothingAddedOrRemoved() throws Exception {
    Map<String, Object> task =
        Map.of(
            "taskId", "TASK-00901",
            "fullyQualifiedName", "TASK-00901",
            "payload",
                Map.of(
                    "proposedChanges",
                    Map.of(
                        "description", Map.of("added", List.of(), "removed", List.of()),
                        "tags", Map.of("added", List.of("PII.Sensitive"), "removed", List.of()))));

    String out = render(templateBody, task);

    assertTrue(out.contains("<strong>Tags</strong>: added PII.Sensitive"), out);
    assertFalse(out.contains("<strong>Description</strong>"), out);
  }
}
