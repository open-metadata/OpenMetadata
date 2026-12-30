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

package org.openmetadata.service.tasks;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.apache.commons.codec.digest.DigestUtils;
import org.openmetadata.schema.api.tests.CreateTestCase;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.tests.TestCaseGeneratedBy;
import org.openmetadata.schema.tests.TestCaseParameterValue;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.TaskEntityType;
import org.openmetadata.schema.type.TestCaseProposal;
import org.openmetadata.schema.utils.EntityInterfaceUtil;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.resources.feeds.MessageParser.EntityLink;
import org.openmetadata.service.util.FullyQualifiedName;

/**
 * A suggestion task of type {@code TestCase} proposes one test case for the table it is about. Its
 * {@code suggestedValue} is a {@link TestCaseProposal} written as JSON, and its field path is
 * {@code testCases}. Approving it creates the test case, and rejecting it creates nothing
 * (ADR:2026-12-01-a-shape-check-reaches-its-table-as-a-proposed-test).
 *
 * <p>A proposal is refused when it is filed, and again when it is approved with the resolver's
 * payload laid over it, unless it is the test {@code tableCustomSQLQuery} on the table the task is
 * about, with the four parameters a shape check has and a content digest that matches them. Like a
 * table constraint suggestion, its payload holds only the keys that the suggestion payload
 * declares.
 */
public final class TestCaseSuggestion {
  public static final String TYPE = "TestCase";
  public static final String FIELD_PATH = "testCases";
  public static final String DAILY_AT_MIDNIGHT = "0 0 * * *";
  public static final String CUSTOM_SQL = "tableCustomSQLQuery";
  public static final String SQL_EXPRESSION = "sqlExpression";
  public static final String STRATEGY = "strategy";
  public static final String OPERATOR = "operator";
  public static final String THRESHOLD = "threshold";
  private static final List<String> PARAMETERS =
      List.of(SQL_EXPRESSION, STRATEGY, OPERATOR, THRESHOLD);
  private static final String SUGGESTION_TYPE = "suggestionType";
  private static final ObjectMapper CANONICAL =
      new ObjectMapper().configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true);

  private TestCaseSuggestion() {}

  public static boolean isTestCase(Task task) {
    return task != null
        && task.getType() == TaskEntityType.Suggestion
        && TYPE.equals(
            task.getPayload() == null
                ? ""
                : JsonUtils.valueToTree(task.getPayload()).path(SUGGESTION_TYPE).asText(""));
  }

  /**
   * Lowercase hex SHA-256 of the canonical JSON of the test definition, the entity link and the
   * parameter values. The keys are sorted and the parameters keep their order.
   */
  public static String digest(
      String testDefinition, String entityLink, List<TestCaseParameterValue> parameters) {
    Map<String, Object> content = new TreeMap<>();
    content.put("testDefinition", testDefinition);
    content.put("entityLink", entityLink);
    List<Map<String, Object>> values = new ArrayList<>();
    for (TestCaseParameterValue parameter : listOrEmpty(parameters)) {
      Map<String, Object> value = new TreeMap<>();
      value.put("name", parameter.getName());
      value.put("value", parameter.getValue());
      values.add(value);
    }
    content.put("parameterValues", values);
    try {
      return DigestUtils.sha256Hex(CANONICAL.writeValueAsString(content));
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("A test case digest is always serializable", e);
    }
  }

  /** The proposal a task's {@code suggestedValue} carries. */
  public static TestCaseProposal proposalOf(JsonNode payload) {
    String suggestedValue = payload.path("suggestedValue").asText("");
    try {
      TestCaseProposal proposal = JsonUtils.readValue(suggestedValue, TestCaseProposal.class);
      if (proposal == null || proposal.getTestCase() == null) {
        throw BadRequestException.of("Suggested value is not a test case proposal: no testCase");
      }
      return proposal;
    } catch (BadRequestException e) {
      throw e;
    } catch (RuntimeException e) {
      throw BadRequestException.of("Suggested value is not a test case proposal");
    }
  }

  /** Refuses filing a test case suggestion that is not a valid proposal for its table. */
  public static void require(Task task) {
    if (isTestCase(task)) {
      TableConstraintSuggestion.requireDeclaredKeys(task);
      validate(task, JsonUtils.valueToTree(task.getPayload()));
    }
  }

  /** Refuses approving a suggestion that, with the resolver's payload laid over it, is not valid. */
  public static void requireToApply(Task task, Object requestPayload, String newValue) {
    if (isTestCase(task)) {
      JsonNode merged =
          JsonUtils.valueToTree(
              TaskWorkflowHandler.mergeResolutionPayload(task, requestPayload, newValue));
      TableConstraintSuggestion.requireDeclaredKeys(merged, "A test case suggestion");
      validate(task, merged);
    }
  }

  /**
   * The comment an approval leaves: the test case it creates and its table, or the test case the
   * table already has. A new value is not named, because it never changes the test.
   */
  public static String resolutionComment(Task task, Object requestPayload, String newValue) {
    JsonNode merged =
        JsonUtils.valueToTree(
            TaskWorkflowHandler.mergeResolutionPayload(task, requestPayload, newValue));
    CreateTestCase create = proposalOf(merged).getTestCase();
    Table table = loadTable(task);
    String prefix = exists(table, create) ? "Test case already exists" : "Created test case";
    return "%s %s on table %s".formatted(prefix, create.getName(), table.getFullyQualifiedName());
  }

  /** True when a test case of that name is on the table already, deleted or not. */
  public static boolean exists(Table table, CreateTestCase create) {
    String fqn =
        FullyQualifiedName.add(
            table.getFullyQualifiedName(), EntityInterfaceUtil.quoteName(create.getName()));
    try {
      Entity.getEntityByName(Entity.TEST_CASE, fqn, "", Include.ALL);
      return true;
    } catch (EntityNotFoundException e) {
      return false;
    }
  }

  /** The table a task is about, which a test case suggestion must name. */
  public static Table loadTable(Task task) {
    if (task.getAbout() == null || !Entity.TABLE.equals(task.getAbout().getType())) {
      throw BadRequestException.of(
          "A test case suggestion must be about a table, not %s"
              .formatted(task.getAbout() == null ? "nothing" : task.getAbout().getType()));
    }
    return Entity.getEntity(task.getAbout(), "", Include.NON_DELETED);
  }

  private static void validate(Task task, JsonNode payload) {
    String fieldPath = payload.path("fieldPath").asText(null);
    if (!FIELD_PATH.equals(fieldPath)) {
      throw BadRequestException.of(
          "Field path of a test case suggestion must be '%s', not '%s'"
              .formatted(FIELD_PATH, fieldPath));
    }
    Table table = loadTable(task);
    TestCaseProposal proposal = proposalOf(payload);
    CreateTestCase create = proposal.getTestCase();
    requireTableTest(table, create);
    requireParameters(create);
    requireGenerated(proposal);
  }

  private static void requireTableTest(Table table, CreateTestCase create) {
    if (!CUSTOM_SQL.equals(create.getTestDefinition())) {
      throw BadRequestException.of(
          "A test case suggestion proposes the test %s, not %s"
              .formatted(CUSTOM_SQL, create.getTestDefinition()));
    }
    EntityLink link = EntityLink.parse(create.getEntityLink());
    if (!Entity.TABLE.equals(link.getEntityType())
        || link.getFieldName() != null
        || !table.getFullyQualifiedName().equals(link.getEntityFQN())) {
      throw BadRequestException.of(
          "A test case suggestion proposes a test of the table it is about, %s, not %s"
              .formatted(table.getFullyQualifiedName(), create.getEntityLink()));
    }
    if (nullOrEmpty(create.getName())) {
      throw BadRequestException.of("A test case suggestion proposes a test with a name");
    }
    if (Boolean.TRUE.equals(create.getComputePassedFailedRowCount())) {
      throw BadRequestException.of(
          "A test case suggestion proposes a test that does not compute passed and failed rows");
    }
  }

  private static void requireParameters(CreateTestCase create) {
    List<TestCaseParameterValue> values = listOrEmpty(create.getParameterValues());
    List<String> names = values.stream().map(TestCaseParameterValue::getName).toList();
    if (!PARAMETERS.equals(names)) {
      throw BadRequestException.of(
          "A test case suggestion proposes the parameters %s in that order, not %s"
              .formatted(PARAMETERS, names));
    }
    if (nullOrEmpty(values.get(0).getValue())
        || !"COUNT".equals(values.get(1).getValue())
        || !"<=".equals(values.get(2).getValue())
        || !"0".equals(values.get(3).getValue())) {
      throw BadRequestException.of(
          "A test case suggestion counts the records in violation: strategy COUNT, operator <= and"
              + " threshold 0, with a statement");
    }
  }

  private static void requireGenerated(TestCaseProposal proposal) {
    TestCaseGeneratedBy generatedBy = proposal.getGeneratedBy();
    CreateTestCase create = proposal.getTestCase();
    if (nullOrEmpty(proposal.getInspectionQuery())) {
      throw BadRequestException.of("A test case suggestion carries the inspection query");
    }
    String digest =
        digest(create.getTestDefinition(), create.getEntityLink(), create.getParameterValues());
    if (generatedBy == null
        || generatedBy.getClass_() == null
        || generatedBy.getClass_().getId() == null) {
      throw BadRequestException.of("A test case suggestion names the class it was generated for");
    }
    if (!digest.equals(generatedBy.getContentDigest())) {
      throw BadRequestException.of(
          "The content digest of a test case suggestion must be that of its test definition, entity"
              + " link and parameter values: %s".formatted(digest));
    }
  }

  /** The test case to create: the proposal's values with the approver as its creator. */
  public static TestCase testCaseOf(TestCaseProposal proposal, String approver) {
    CreateTestCase create = proposal.getTestCase();
    return new org.openmetadata.service.resources.dqtests.TestCaseMapper()
        .createToEntity(create, approver)
        .withInspectionQuery(proposal.getInspectionQuery())
        .withGeneratedBy(proposal.getGeneratedBy());
  }
}
