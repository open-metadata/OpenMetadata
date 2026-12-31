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

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.slack.api.model.block.SectionBlock;
import java.io.InputStream;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.service.alerting.channel.slack.SlackBlockKitRenderer;
import org.openmetadata.service.alerting.channel.slack.SlackMessage;
import org.openmetadata.service.alerting.content.template.handlebars.HandlebarsHelper;
import org.openmetadata.service.alerting.content.template.handlebars.helpers.BuildEntityUrlHelper;
import org.openmetadata.service.alerting.content.template.sandbox.TemplateSandbox;

/**
 * Slack refuses a whole message when one section is over 3,000 characters, so each text of a task
 * notification that has no maximum length is cut in the template.
 */
class TaskTemplateSlackLimitTest {

  private static final int SLACK_SECTION_LIMIT = 3000;
  private static final String TEMPLATES =
      "/json/data/notifications/templates/system-notification-task-entity-";
  // A link every 60 characters or so, so that the cut falls inside one.
  private static final String LONG_TEXT =
      "Owned by <a href=\"https://example.com/finance\">Finance</a>. ".repeat(500);
  private static final Map<String, Object> ASSET =
      Map.of("type", "table", "name", "claims", "fullyQualifiedName", "svc.db.sch.claims");
  private static final List<Map<String, String>> ASSIGNEES = List.of(Map.of("name", "dana"));

  record LongText(
      String name, String template, String changedField, Map<String, Object> task, String shown) {
    @Override
    public String toString() {
      return name;
    }
  }

  private static Stream<LongText> textsWithoutAMaximumLength() {
    return Stream.of(
        new LongText("comment", "updated", "comments", commentedTask(), "...\n*Assignees:* @dana"),
        new LongText(
            "rejection reason",
            "updated",
            "status",
            rejectedTask(),
            "...\nNo action needed: this task is closed."),
        new LongText("task description", "created", "", describedTask(), "...\n*Assignees:* @dana"),
        new LongText(
            "asset description", "created", "", approvalOf(LONG_TEXT), "...\n*Assignees:* @dana"),
        new LongText(
            "changed description", "created", "", descriptionChange(), "...\n*Assignees:* @dana"),
        new LongText(
            "many added columns",
            "created",
            "",
            manyAddedColumns(),
            " and 190 more\n*Assignees:* @dana"));
  }

  @ParameterizedTest
  @MethodSource("textsWithoutAMaximumLength")
  void aLongTextFitsInASlackSectionAndKeepsWhatFollowsIt(LongText text) throws Exception {
    List<String> sections = slackSections(text);

    int longest = sections.stream().mapToInt(String::length).max().orElseThrow();
    assertTrue(longest <= SLACK_SECTION_LIMIT, () -> "longest section: " + longest);
    String message = String.join("\n", sections);
    assertTrue(message.contains(text.shown()), message);
  }

  private static Map<String, Object> commentedTask() {
    return Map.of(
        "updatedBy",
        "dana",
        "about",
        ASSET,
        "comments",
        List.of(Map.of("message", LONG_TEXT)),
        "assignees",
        ASSIGNEES);
  }

  private static Map<String, Object> rejectedTask() {
    return Map.of(
        "updatedBy",
        "dana",
        "about",
        ASSET,
        "status",
        "Rejected",
        "resolution",
        Map.of("comment", LONG_TEXT));
  }

  private static Map<String, Object> describedTask() {
    return Map.of(
        "taskId",
        "TASK-00001",
        "category",
        "Incident",
        "description",
        LONG_TEXT,
        "assignees",
        ASSIGNEES);
  }

  private static Map<String, Object> approvalOf(String description) {
    return Map.of(
        "taskId",
        "TASK-00001",
        "category",
        "Approval",
        "about",
        Map.of(
            "type",
            "table",
            "name",
            "claims",
            "fullyQualifiedName",
            "svc.db.sch.claims",
            "description",
            description),
        "assignees",
        ASSIGNEES);
  }

  private static Map<String, Object> descriptionChange() {
    return proposedChange(
        "description",
        Map.of("added", List.of(LONG_TEXT), "removed", List.of(LONG_TEXT.toUpperCase())));
  }

  private static Map<String, Object> manyAddedColumns() {
    return proposedChange(
        "columns", Map.of("added", Collections.nCopies(200, "svc.db.sch.claims.column")));
  }

  private static Map<String, Object> proposedChange(String field, Map<String, Object> diff) {
    return Map.of(
        "taskId",
        "TASK-00001",
        "about",
        ASSET,
        "payload",
        Map.of("proposedChanges", Map.of(field, diff)),
        "assignees",
        ASSIGNEES);
  }

  private static List<String> slackSections(LongText text) throws Exception {
    ChangeDescription change =
        new ChangeDescription()
            .withFieldsUpdated(List.of(new FieldChange().withName(text.changedField())));
    Map<String, Object> context =
        Map.of(
            "event", Map.of("entityType", "task", "changeDescription", change),
            "entity", text.task());
    String html = sandbox().render(templateBody(text.template()), context);
    SlackMessage message = (SlackMessage) SlackBlockKitRenderer.create().render(html, null);
    return message.getBlocks().stream()
        .filter(SectionBlock.class::isInstance)
        .map(block -> ((SectionBlock) block).getText().getText())
        .toList();
  }

  private static String templateBody(String template) throws Exception {
    try (InputStream in =
        TaskTemplateSlackLimitTest.class.getResourceAsStream(TEMPLATES + template + ".json")) {
      assertNotNull(in, template);
      return new ObjectMapper().readTree(in).get("templateBody").asText();
    }
  }

  private static TemplateSandbox sandbox() {
    HandlebarsHelper localUrls =
        new BuildEntityUrlHelper() {
          @Override
          protected String getBaseUrl() {
            return "http://localhost:8585";
          }
        };
    return new TemplateSandbox(
        Stream.concat(HandlebarsProvider.getAllHelperInstances().stream(), Stream.of(localUrls))
            .toList());
  }
}
