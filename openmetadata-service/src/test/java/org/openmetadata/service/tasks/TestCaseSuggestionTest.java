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

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.openmetadata.schema.api.tests.CreateTestCase;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.tests.TestCaseGeneratedBy;
import org.openmetadata.schema.tests.TestCaseGeneratedByBinding;
import org.openmetadata.schema.tests.TestCaseParameterValue;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.TaskEntityType;
import org.openmetadata.schema.type.TestCaseProposal;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.TaskFormSchemaRepository;

class TestCaseSuggestionTest {
  private static final String ORDERS = "svc.db.schema.orders";
  private static final String LINK = "<#E::table::svc.db.schema.orders>";
  private static final String NAME = "shapeCheck_0123456789abcdef_89abcdef";
  private static final String STATEMENT = "SELECT COUNT(*) FROM t WHERE a \\: 1";
  private static final String DIGEST =
      "eaeb9c3b192276e2837faaf6e15106f0a27ac7f3c958ca51a2b6ef18fcc7e2a0";
  private static final String IDENTITY = "a".repeat(64);

  private MockedStatic<Entity> entity;
  private Table orders;
  private boolean testExists;

  @BeforeEach
  void setUp() {
    orders =
        new Table().withId(UUID.randomUUID()).withName("orders").withFullyQualifiedName(ORDERS);
    entity = mockStatic(Entity.class);
    entity
        .when(() -> Entity.getEntityRepository(Entity.TASK_FORM_SCHEMA))
        .thenAnswer(i -> mock(TaskFormSchemaRepository.class));
    entity
        .when(() -> Entity.getEntity(any(EntityReference.class), anyString(), any(Include.class)))
        .thenAnswer(invocation -> orders);
    entity
        .when(() -> Entity.getEntityByName(eq(Entity.TEST_CASE), anyString(), anyString(), any()))
        .thenAnswer(
            invocation -> {
              if (testExists) {
                return new org.openmetadata.schema.tests.TestCase().withName(NAME);
              }
              throw EntityNotFoundException.byName(invocation.getArgument(1));
            });
  }

  @AfterEach
  void tearDown() {
    entity.close();
  }

  @Test
  void theDigestIsTheSha256OfTheCanonicalJsonOfTheTestEntityLinkAndParameters() {
    assertEquals(
        DIGEST, TestCaseSuggestion.digest("tableCustomSQLQuery", LINK, parameters(STATEMENT)));
  }

  @Test
  void theDigestChangesWithTheStatementAndWithTheOrderOfTheParameters() {
    List<TestCaseParameterValue> reversed = new java.util.ArrayList<>(parameters(STATEMENT));
    java.util.Collections.reverse(reversed);
    assertEquals(
        false, DIGEST.equals(TestCaseSuggestion.digest("tableCustomSQLQuery", LINK, reversed)));
    assertEquals(
        false,
        DIGEST.equals(
            TestCaseSuggestion.digest(
                "tableCustomSQLQuery", LINK, parameters(STATEMENT + " AND b = 2"))));
  }

  @Test
  void aProposalOfTheTableTheTaskIsAboutIsAccepted() {
    assertDoesNotThrow(() -> TestCaseSuggestion.require(task(proposal())));
  }

  @Test
  void aTaskOfAnotherSuggestionTypeIsNotChecked() {
    Task other = task(proposal());
    ((Map<String, Object>) other.getPayload()).put("suggestionType", "Description");
    assertDoesNotThrow(() -> TestCaseSuggestion.require(other));
  }

  @Test
  void aProposalAboutAnotherEntityTypeIsRefused() {
    Task task = task(proposal());
    task.getAbout().setType(Entity.DASHBOARD);
    assertEquals(
        "A test case suggestion must be about a table, not dashboard",
        refusal(() -> TestCaseSuggestion.require(task)));
  }

  @Test
  void aWrongFieldPathIsRefused() {
    Task task = task(proposal());
    ((Map<String, Object>) task.getPayload()).put("fieldPath", "description");
    assertEquals(
        "Field path of a test case suggestion must be 'testCases', not 'description'",
        refusal(() -> TestCaseSuggestion.require(task)));
  }

  @Test
  void aTestOtherThanTheCustomStatementIsRefused() {
    assertEquals(
        "A test case suggestion proposes the test tableCustomSQLQuery, not columnValuesToBeNotNull",
        refusal(
            () ->
                TestCaseSuggestion.require(
                    task(
                        with(p -> p.getTestCase().setTestDefinition("columnValuesToBeNotNull"))))));
  }

  @Test
  void aTestOfAnotherTableOrOfAColumnIsRefused() {
    assertEquals(
        "A test case suggestion proposes a test of the table it is about, svc.db.schema.orders, not <#E::table::svc.db.schema.items>",
        refusal(
            () ->
                TestCaseSuggestion.require(
                    task(
                        with(
                            p ->
                                p.getTestCase()
                                    .setEntityLink("<#E::table::svc.db.schema.items>"))))));
    assertEquals(
        "A test case suggestion proposes a test of the table it is about, svc.db.schema.orders, not <#E::table::svc.db.schema.orders::columns::id>",
        refusal(
            () ->
                TestCaseSuggestion.require(
                    task(
                        with(
                            p ->
                                p.getTestCase()
                                    .setEntityLink(
                                        "<#E::table::svc.db.schema.orders::columns::id>"))))));
  }

  @Test
  void parametersOtherThanTheFourInTheirOrderAreRefused() {
    assertEquals(
        "A test case suggestion proposes the parameters [sqlExpression, strategy, operator, threshold] in that order, not [sqlExpression, strategy, operator, threshold, partitionExpression]",
        refusal(
            () ->
                TestCaseSuggestion.require(
                    task(
                        with(
                            p -> {
                              List<TestCaseParameterValue> five =
                                  new java.util.ArrayList<>(p.getTestCase().getParameterValues());
                              five.add(
                                  new TestCaseParameterValue()
                                      .withName("partitionExpression")
                                      .withValue("a = 1"));
                              p.getTestCase().setParameterValues(five);
                            })))));
  }

  @Test
  void aStrategyOperatorOrThresholdThatDoesNotCountViolationsIsRefused() {
    String message =
        "A test case suggestion counts the records in violation: strategy COUNT, operator <= and threshold 0, with a statement";
    assertEquals(
        message,
        refusal(
            () ->
                TestCaseSuggestion.require(
                    task(
                        with(p -> p.getTestCase().getParameterValues().get(1).setValue("ROWS"))))));
    assertEquals(
        message,
        refusal(
            () ->
                TestCaseSuggestion.require(
                    task(with(p -> p.getTestCase().getParameterValues().get(3).setValue("5"))))));
  }

  @Test
  void aTestThatComputesPassedAndFailedRowsIsRefused() {
    assertEquals(
        "A test case suggestion proposes a test that does not compute passed and failed rows",
        refusal(
            () ->
                TestCaseSuggestion.require(
                    task(with(p -> p.getTestCase().setComputePassedFailedRowCount(true))))));
  }

  @Test
  void aDigestThatIsNotTheDigestOfTheContentIsRefused() {
    String message =
        refusal(
            () ->
                TestCaseSuggestion.require(
                    task(
                        with(
                            p ->
                                p.getTestCase()
                                    .getParameterValues()
                                    .get(0)
                                    .setValue(STATEMENT + " OR 1 = 1")))));
    assertEquals(
        true,
        message.startsWith(
            "The content digest of a test case suggestion must be that of its test definition,"
                + " entity link and parameter values: "));
  }

  @Test
  void aProposalWithNoInspectionQueryIsRefused() {
    assertEquals(
        "A test case suggestion carries the inspection query",
        refusal(() -> TestCaseSuggestion.require(task(with(p -> p.setInspectionQuery(null))))));
  }

  @Test
  void aProposalWithNoGeneratingClassIsRefusedWhenFiled() {
    final String message = "A test case suggestion names the class it was generated for";
    assertEquals(
        message,
        refusal(
            () -> TestCaseSuggestion.require(task(with(p -> p.getGeneratedBy().setClass_(null))))));
    assertEquals(
        message,
        refusal(
            () ->
                TestCaseSuggestion.require(
                    task(with(p -> p.getGeneratedBy().setClass_(new EntityReference()))))));
    assertEquals(
        message,
        refusal(() -> TestCaseSuggestion.require(task(with(p -> p.setGeneratedBy(null))))));
  }

  @Test
  void aResolutionThatLeavesNoGeneratingClassIsRefusedWhenApproved() {
    final TestCaseProposal withoutClass = with(p -> p.getGeneratedBy().setClass_(null));
    final Map<String, Object> resolved =
        Map.of("suggestedValue", JsonUtils.pojoToJson(withoutClass));

    assertEquals(
        "A test case suggestion names the class it was generated for",
        refusal(() -> TestCaseSuggestion.requireToApply(task(proposal()), resolved, null)));
    assertDoesNotThrow(() -> TestCaseSuggestion.requireToApply(task(proposal()), null, null));
  }

  @Test
  void aValueThatIsNotAProposalIsRefused() {
    Task task = task(proposal());
    ((Map<String, Object>) task.getPayload()).put("suggestedValue", "not json");
    assertEquals(
        "Suggested value is not a test case proposal",
        refusal(() -> TestCaseSuggestion.require(task)));
  }

  @Test
  void aKeyTheSuggestionPayloadDoesNotDeclareIsRefusedWhenFiling() {
    Task task = task(proposal());
    ((Map<String, Object>) task.getPayload()).put("comment", "hello");
    String message = refusal(() -> TestCaseSuggestion.require(task));
    assertEquals(
        true,
        message.startsWith("A test case suggestion carries only the keys")
            && message.endsWith("not allowed: comment"));
  }

  @Test
  void aResolutionCannotChangeTheSuggestionTypeToOrFromATestCase() {
    Task task = task(proposal());
    BadRequestException toDescription =
        assertThrows(
            BadRequestException.class,
            () ->
                TableConstraintSuggestion.requireSameSuggestionType(
                    task, Map.of("suggestionType", "Description")));
    assertEquals(
        "A resolution cannot change the suggestion type of a task to or from TestCase: the task is 'TestCase', the resolution says 'Description'",
        toDescription.getMessage());
    Task description = task(proposal());
    ((Map<String, Object>) description.getPayload()).put("suggestionType", "Description");
    assertEquals(
        "A resolution cannot change the suggestion type of a task to or from TestCase: the task is 'Description', the resolution says 'TestCase'",
        assertThrows(
                BadRequestException.class,
                () ->
                    TableConstraintSuggestion.requireSameSuggestionType(
                        description, Map.of("suggestionType", "TestCase")))
            .getMessage());
  }

  @Test
  void aResolutionCannotAddAKeyToATestCaseSuggestion() {
    BadRequestException e =
        assertThrows(
            BadRequestException.class,
            () ->
                TableConstraintSuggestion.requireNoNewKeys(
                    task(proposal()), Map.of("comment", "x"), null));
    assertEquals(true, e.getMessage().startsWith("A test case suggestion carries only the keys"));
  }

  @Test
  void anApprovalsCommentNamesTheTestAndItsTableAndNeverTheNewValue() {
    Task task = task(proposal());
    assertEquals(
        Optional.of("Created test case " + NAME + " on table " + ORDERS),
        TaskWorkflowHandler.resolutionComment(task, true, null, null));
    assertEquals(
        Optional.of("Created test case " + NAME + " on table " + ORDERS),
        TaskWorkflowHandler.resolutionComment(task, true, null, "something the approver typed"));
  }

  @Test
  void anApprovalsCommentSaysSoWhenTheTableHasTheTest() {
    testExists = true;
    assertEquals(
        Optional.of("Test case already exists " + NAME + " on table " + ORDERS),
        TaskWorkflowHandler.resolutionComment(task(proposal()), true, null, null));
  }

  @Test
  void aRejectionLeavesNoComment() {
    assertEquals(
        Optional.empty(),
        TaskWorkflowHandler.resolutionComment(task(proposal()), false, null, null));
  }

  @Test
  void theTestToCreateIsTheProposalWithItsInspectionQueryAndWhereItComesFrom() {
    TestCaseProposal proposal = proposal();
    CreateTestCase create = proposal.getTestCase();
    assertEquals("tableCustomSQLQuery", create.getTestDefinition());
    assertEquals(LINK, create.getEntityLink());
    assertEquals("SELECT k FROM t", proposal.getInspectionQuery());
    assertEquals(DIGEST, proposal.getGeneratedBy().getContentDigest());
    assertEquals(IDENTITY, proposal.getGeneratedBy().getIdentity());
  }

  private static String refusal(final Runnable filing) {
    return assertThrows(BadRequestException.class, filing::run).getMessage();
  }

  private static List<TestCaseParameterValue> parameters(final String statement) {
    return List.of(
        new TestCaseParameterValue().withName("sqlExpression").withValue(statement),
        new TestCaseParameterValue().withName("strategy").withValue("COUNT"),
        new TestCaseParameterValue().withName("operator").withValue("<="),
        new TestCaseParameterValue().withName("threshold").withValue("0"));
  }

  private static TestCaseProposal proposal() {
    return new TestCaseProposal()
        .withTestCase(
            new CreateTestCase()
                .withName(NAME)
                .withTestDefinition("tableCustomSQLQuery")
                .withEntityLink(LINK)
                .withParameterValues(new java.util.ArrayList<>(parameters(STATEMENT))))
        .withInspectionQuery("SELECT k FROM t")
        .withGeneratedBy(
            new TestCaseGeneratedBy()
                .withIdentity(IDENTITY)
                .withShape(
                    new EntityReference().withId(UUID.randomUUID()).withType("ontologyShape"))
                .withConstraintId("c1")
                .withPart("minCount")
                .withClass(
                    new EntityReference().withId(UUID.randomUUID()).withType("ontologyConcept"))
                .withReadBindings(
                    List.of(
                        new TestCaseGeneratedByBinding()
                            .withConceptId(UUID.randomUUID())
                            .withAssetId(UUID.randomUUID())
                            .withRevision(3L)))
                .withContentDigest(DIGEST));
  }

  private static TestCaseProposal with(final java.util.function.Consumer<TestCaseProposal> change) {
    TestCaseProposal proposal = proposal();
    change.accept(proposal);
    return proposal;
  }

  private Task task(final TestCaseProposal proposal) {
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("suggestionType", "TestCase");
    payload.put("fieldPath", "testCases");
    payload.put("suggestedValue", JsonUtils.pojoToJson(proposal));
    return new Task()
        .withId(UUID.randomUUID())
        .withType(TaskEntityType.Suggestion)
        .withAbout(
            new EntityReference()
                .withId(orders.getId())
                .withType(Entity.TABLE)
                .withFullyQualifiedName(ORDERS))
        .withPayload(payload);
  }
}
