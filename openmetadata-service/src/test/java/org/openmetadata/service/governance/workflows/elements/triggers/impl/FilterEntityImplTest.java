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

package org.openmetadata.service.governance.workflows.elements.triggers.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.flowable.common.engine.api.delegate.Expression;
import org.flowable.engine.delegate.DelegateExecution;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.EffectiveGlossaryTermProperty;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.type.GlossaryTermProperty;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.approval.GovernanceApprovalRegistry;
import org.openmetadata.service.governance.workflows.WorkflowInstanceListener;
import org.openmetadata.service.governance.workflows.elements.triggers.EventBasedEntityTrigger;
import org.openmetadata.service.governance.workflows.elements.triggers.WorkflowTriggerFilters;
import org.openmetadata.service.governance.workflows.read.DeclaredFields;
import org.openmetadata.service.governance.workflows.read.WorkflowReadContext;
import org.openmetadata.service.governance.workflows.trigger.EntityAtEvent;
import org.openmetadata.service.governance.workflows.trigger.FieldTriggerFilter;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.resources.feeds.MessageParser;

/**
 * Covers the {@code eventBasedEntity} trigger's decision to fire a workflow, focused on the
 * approval-gated pending-change path.
 *
 * <p>The trigger evaluates exactly one edit: the held change carried on the signal the gate raises
 * (the fields this edit held off the entity), or - for a normal change event - the entity's
 * persisted change description. The requester's accumulated hold (prior edits still awaiting
 * approval) must never be folded in, so an edit that touches only an excluded field does not
 * re-fire while an unrelated hold is open. The exclusion JsonLogic runs against the proposed entity
 * (the held change applied), matching the gate, which evaluates the filter before reverting.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class FilterEntityImplTest {

  private static final String ENTITY_LINK = "<#E::glossary::DiagGlossary>";
  private static final String TERM_LINK = "<#E::glossaryTerm::DiagGlossary.T>";

  @Mock private DelegateExecution execution;
  @Mock private Expression excludedFieldsExpr;
  @Mock private Expression includeFieldsExpr;
  @Mock private Expression filterExpr;

  private FilterEntityImpl delegate;
  private Map<String, Object> capturedVars;

  @BeforeEach
  void setUp() throws Exception {
    delegate = new FilterEntityImpl();
    injectField(delegate, "excludedFieldsExpr", excludedFieldsExpr);
    injectField(delegate, "includeFieldsExpr", includeFieldsExpr);
    injectField(delegate, "filterExpr", filterExpr);

    when(execution.getProcessDefinitionId()).thenReturn("PendingChangeApprovalWorkflow:1:1");
    when(execution.getVariable("global_relatedEntity")).thenReturn(ENTITY_LINK);

    capturedVars = new HashMap<>();
    doAnswer(
            invocation -> {
              capturedVars.put(invocation.getArgument(0), invocation.getArgument(1));
              return null;
            })
        .when(execution)
        .setVariable(anyString(), any());
  }

  // ---- Event path: no held change on the signal, evaluate the persisted change description ----

  @Test
  void eventPath_excludedFieldOnly_doesNotFire() {
    givenEntity(glossary().withChangeDescription(changeOf("description")));
    exclude("description");

    delegate.execute(execution);

    assertFalse(passesFilter(), "A change to only an excluded field must not fire");
  }

  @Test
  void eventPath_nonExcludedField_fires() {
    givenEntity(glossary().withChangeDescription(changeOf("tags")));
    exclude("description");

    delegate.execute(execution);

    assertTrue(passesFilter(), "A change to a non-excluded field must fire");
  }

  @Test
  void eventPath_runThatStartedWhileItsWorkflowWasSuspended_doesNotFireAfterAResume() {
    givenEntity(glossary().withChangeDescription(changeOf("tags")));
    exclude("description");
    when(execution.getVariable(WorkflowInstanceListener.SUSPENDED_START_VARIABLE)).thenReturn(true);

    delegate.execute(execution);

    assertFalse(passesFilter(), "A suspended start stays stopped even if the workflow resumed");
  }

  // The history read of an earlier version goes through the static Entity lookups;
  // mockStatic(Entity)
  // stays here until they have an interface a test can fake.
  // TODO(issue): an interface for the static Entity lookups, so governance step tests fake it
  @Test
  void eventPath_judgesTheChangeOfTheVersionTheEventProduced() {
    UUID id = UUID.randomUUID();
    givenEntity(glossary().withId(id).withVersion(0.3).withChangeDescription(changeOf("tags")));
    when(execution.getVariable("global_triggeringVersion")).thenReturn(0.2);
    exclude("description");

    try (MockedStatic<Entity> entities = mockStatic(Entity.class)) {
      givenHistory(
          entities,
          id,
          "0.2",
          glossary().withId(id).withChangeDescription(changeOf("description")));
      delegate.execute(execution);
    }

    assertFalse(
        passesFilter(),
        "The event's own description-only change must not fire, whatever came next");
  }

  @Test
  void eventPath_atTheEventsVersion_judgesTheEntitysChange() {
    givenEntity(glossary().withVersion(0.2).withChangeDescription(changeOf("tags")));
    when(execution.getVariable("global_triggeringVersion")).thenReturn(0.2);
    exclude("description");

    delegate.execute(execution);

    assertTrue(passesFilter(), "At the event's version the entity's own change is the event's");
  }

  // ---- No change to judge: only a create may carry none ----

  @Test
  void eventPath_createWithNoChange_fires() {
    givenEntity(glossary().withChangeDescription(null));
    triggeredBy(EventType.ENTITY_CREATED);
    exclude("description");

    delegate.execute(execution);

    assertTrue(passesFilter(), "A create carries no change and fires");
  }

  @Test
  void eventPath_updateThatLeftNoChange_doesNotFire() {
    // An edit undone within its session reverts the entity to a version with no change, and a
    // follow never stores one: the update has nothing for include/exclude to judge.
    givenEntity(glossary().withChangeDescription(null));
    triggeredBy(EventType.ENTITY_UPDATED);
    exclude("description");

    delegate.execute(execution);

    assertFalse(passesFilter(), "An update with no change to judge must not fire");
  }

  @Test
  void eventPath_runWithoutEventType_keepsPassingWithNoChange() {
    givenEntity(glossary().withChangeDescription(null));
    exclude("description");

    delegate.execute(execution);

    assertTrue(passesFilter(), "A run started before the event type was recorded keeps passing");
  }

  // ---- Change-request path: admitted at submission, routed only to the reviewing workflow ----

  @Test
  void changeRequestRun_passesInTheReviewingWorkflowWithoutRefiltering() {
    // The entity is not written while the request is pending, so there is no persisted change; the
    // run still passes because admission already applied this workflow's include/exclude/filter.
    givenEntity(glossary().withChangeDescription(null));
    exclude("description");
    changeRequestFor("PendingChangeApprovalWorkflow");

    delegate.execute(execution);

    assertTrue(passesFilter(), "The reviewing workflow runs its change request");
  }

  @Test
  void changeRequestRun_isIgnoredByOtherHookWorkflows() {
    givenEntity(glossary().withChangeDescription(changeOf("tags")));
    changeRequestFor("SomeOtherApprovalWorkflow");

    delegate.execute(execution);

    assertFalse(passesFilter(), "Only the workflow that reviews the request runs it");
  }

  @Test
  void botChange_runsInAWorkflowWhoseListContainsTheBot() {
    givenEntity(glossary().withChangeDescription(changeOf("tags")));
    when(execution.getVariable("global_changedByBot")).thenReturn("scraperbot");
    try (MockedStatic<GovernanceApprovalRegistry> registry =
        mockStatic(GovernanceApprovalRegistry.class)) {
      registry
          .when(
              () ->
                  GovernanceApprovalRegistry.isTriggeringBotOfWorkflow(
                      "PendingChangeApprovalWorkflow", "scraperbot"))
          .thenReturn(true);

      delegate.execute(execution);
    }

    assertTrue(passesFilter(), "A workflow that lists the bot runs its change");
  }

  @Test
  void botChange_isSkippedByAWorkflowThatDoesNotListTheBot() {
    givenEntity(glossary().withChangeDescription(changeOf("tags")));
    when(execution.getVariable("global_changedByBot")).thenReturn("scraperbot");
    try (MockedStatic<GovernanceApprovalRegistry> registry =
        mockStatic(GovernanceApprovalRegistry.class)) {
      registry
          .when(
              () -> GovernanceApprovalRegistry.isTriggeringBotOfWorkflow(anyString(), anyString()))
          .thenReturn(false);

      delegate.execute(execution);
    }

    assertFalse(passesFilter(), "A workflow that does not list the bot skips its change");
  }

  @Test
  void personsChange_neverConsultsTheBotLists() {
    givenEntity(glossary().withChangeDescription(changeOf("tags")));
    try (MockedStatic<GovernanceApprovalRegistry> registry =
        mockStatic(GovernanceApprovalRegistry.class)) {
      delegate.execute(execution);

      registry.verifyNoInteractions();
    }

    assertTrue(passesFilter(), "A person's change is filtered as before");
  }

  @Test
  void jsonLogicFilter_eventPath_evaluatesPersistedEntity() {
    givenEntity(glossary().withDescription("kept").withChangeDescription(changeOf("tags")));
    filter(Map.of("glossary", "{\"==\":[{\"var\":\"description\"},\"SKIP\"]}"));

    delegate.execute(execution);

    assertTrue(passesFilter(), "With no held change the persisted entity is not excluded");
  }

  @Test
  void jsonLogicFilter_eventPath_excludesAMatchingEntity() {
    givenEntity(glossary().withDescription("SKIP").withChangeDescription(changeOf("tags")));
    filter(Map.of("glossary", "{\"==\":[{\"var\":\"description\"},\"SKIP\"]}"));

    delegate.execute(execution);

    assertFalse(passesFilter(), "An entity the type's JSON logic filter matches must not fire");
  }

  // The trigger's own check judges a term's lost value as the dispatcher does: a removal of values
  // of properties the term no longer declares starts nothing, a person's removal of a value of a
  // property the term still declares does.
  @ParameterizedTest(name = "a value removal of a property the term {0}")
  @MethodSource("valueRemovals")
  void eventPath_valueRemoval_firesOnlyWhileTheTermStillDeclaresTheProperty(
      String declaration, List<String> declared, boolean fires) {
    givenTerm(termThatLostItsScope(declared));
    triggeredBy(EventType.ENTITY_UPDATED);

    delegate.execute(execution);

    assertEquals(fires, passesFilter(), "the run passes the trigger's filter");
  }

  static Stream<Arguments> valueRemovals() {
    return Stream.of(
        Arguments.of("no longer declares", List.of(), false),
        Arguments.of("still declares", List.of("regulatoryScope"), true));
  }

  // ---- helpers ----

  private void givenTerm(GlossaryTerm term) {
    when(execution.getVariable("global_relatedEntity")).thenReturn(TERM_LINK);
    WorkflowReadContext context =
        new WorkflowReadContext(MessageParser.EntityLink.parse(TERM_LINK), null);
    context.seed(term, DeclaredFields.every());
    when(execution.getTransientVariable(WorkflowReadContext.VARIABLE)).thenReturn(context);
  }

  // A term whose stored change only deletes its regulatoryScope value, with these properties.
  private static GlossaryTerm termThatLostItsScope(List<String> declared) {
    return new GlossaryTerm()
        .withId(UUID.randomUUID())
        .withName("T")
        .withFullyQualifiedName("DiagGlossary.T")
        .withVersion(0.2)
        .withChangeDescription(
            new ChangeDescription()
                .withFieldsDeleted(
                    List.of(
                        new FieldChange()
                            .withName("propertyValues.regulatoryScope")
                            .withOldValue("[\"GDPR\"]"))))
        .withEffectiveProperties(
            declared.stream()
                .map(
                    name ->
                        new EffectiveGlossaryTermProperty()
                            .withProperty(new GlossaryTermProperty().withName(name)))
                .toList());
  }

  // The run's read context, seeded as the dispatcher seeds it with the read it judged on.
  private void givenEntity(Glossary glossary) {
    WorkflowReadContext context =
        new WorkflowReadContext(MessageParser.EntityLink.parse(ENTITY_LINK), null);
    context.seed(glossary, DeclaredFields.every());
    when(execution.getTransientVariable(WorkflowReadContext.VARIABLE)).thenReturn(context);
  }

  @SuppressWarnings("unchecked")
  private static void givenHistory(
      MockedStatic<Entity> entities, UUID id, String version, Glossary atVersion) {
    EntityRepository<Glossary> repository = mock(EntityRepository.class);
    when(repository.getVersion(id, version)).thenReturn(atVersion);
    entities.when(() -> Entity.getEntityTypeFromObject(any())).thenReturn("glossary");
    entities.when(() -> Entity.getEntityRepository("glossary")).thenReturn(repository);
  }

  private void changeRequestFor(String workflowName) {
    when(execution.getVariable("global_changeRequestId")).thenReturn(UUID.randomUUID().toString());
    when(execution.getVariable("global_changeRequestRevision")).thenReturn(1);
    when(execution.getVariable("global_changeRequestWorkflow")).thenReturn(workflowName);
  }

  private void triggeredBy(EventType eventType) {
    when(execution.getVariable("global_triggeringEventType")).thenReturn(eventType.value());
  }

  private void exclude(String... fields) {
    when(excludedFieldsExpr.getValue(execution)).thenReturn(List.of(fields));
  }

  @Test
  void testExistingFieldsAreRecognizedAsTriggerFields() throws Exception {
    List<String> commonFields =
        List.of(
            "name",
            "displayName",
            "fullyQualifiedName",
            "description",
            "owners",
            "reviewers",
            "tags",
            "certification",
            "domains",
            "dataProducts",
            "extension",
            "deleted");
    for (String field : commonFields) {
      assertTrue(
          invokeFilter(List.of(fieldChange(field)), null, null),
          "Common field should trigger workflow: %s".formatted(field));
    }

    List<String> glossaryTermFields =
        List.of("synonyms", "relatedTerms", "references", "glossary", "parent");
    for (String field : glossaryTermFields) {
      assertTrue(
          invokeFilterFor("glossaryTerm", List.of(fieldChange(field)), null, null),
          "Glossary term field should trigger workflow: %s".formatted(field));
    }
    assertTrue(invokeFilterFor("domain", List.of(fieldChange("experts")), null, null));
    assertTrue(invokeFilterFor("domain", List.of(fieldChange("children")), null, null));
    assertFalse(invokeFilterFor("glossaryTerm", List.of(fieldChange("children")), null, null));
  }

  @Test
  void testNewCommonFieldsAreRecognizedAsTriggerFields() throws Exception {
    assertTrue(invokeFilterFor("glossaryTerm", List.of(fieldChange("style")), null, null));
    assertTrue(invokeFilter(List.of(fieldChange("lifeCycle")), null, null));
  }

  @Test
  void testNewDataContractFieldsAreRecognizedAsTriggerFields() throws Exception {
    for (String field :
        List.of("schema", "semantics", "qualityExpectations", "termsOfUse", "security", "sla")) {
      assertTrue(
          invokeFilterFor("dataContract", List.of(fieldChange(field)), null, null),
          "Data contract field should trigger workflow: %s".formatted(field));
    }
    // Written by contract validation, not by users: never a trigger field.
    assertFalse(invokeFilterFor("dataContract", List.of(fieldChange("latestResult")), null, null));
    assertFalse(invokeFilterFor("dataContract", List.of(fieldChange("testSuite")), null, null));
  }

  @Test
  void testServerComputedFieldsDoNotTriggerWorkflow() throws Exception {
    // Recorded on every test-result post; a trigger here would fire a workflow per DQ run.
    for (String field : List.of("testCaseResult", "testCaseStatus")) {
      assertFalse(invokeFilterFor("testCase", List.of(fieldChange(field)), null, null));
    }
    assertTrue(invokeFilterFor("testCase", List.of(fieldChange("parameterValues")), null, null));
    assertFalse(
        invokeFilterFor("testSuite", List.of(fieldChange("testCaseResultSummary")), null, null));
    assertFalse(invokeFilterFor("query", List.of(fieldChange("checksum")), null, null));
    assertFalse(invokeFilterFor("user", List.of(fieldChange("allowImpersonation")), null, null));
    assertFalse(
        invokeFilterFor("mcpServer", List.of(fieldChange("usedByApplications")), null, null));
  }

  @Test
  void testNewDataProductFieldsAreRecognizedAsTriggerFields() throws Exception {
    for (String field : List.of("dataProductType", "visibility", "portfolioPriority", "assets")) {
      assertTrue(
          invokeFilterFor("dataProduct", List.of(fieldChange(field)), null, null),
          "Data product field should trigger workflow: %s".formatted(field));
    }
  }

  @Test
  void testInputOutputPortsAndGlossaryTermsAreRecognizedAsTriggerFields() throws Exception {
    assertTrue(invokeFilterFor("dataProduct", List.of(fieldChange("inputPorts")), null, null));
    assertTrue(invokeFilterFor("dataProduct", List.of(fieldChange("outputPorts")), null, null));
    assertTrue(invokeFilter(List.of(fieldChange("glossaryTerms")), null, null));
  }

  @Test
  void testInputOutputPortsCanBeIncludedOrExcluded() throws Exception {
    List<String> includePortFields = List.of("inputPorts", "outputPorts");
    assertTrue(
        invokeFilterFor(
            "dataProduct", List.of(fieldChange("inputPorts")), includePortFields, null));
    assertTrue(
        invokeFilterFor(
            "dataProduct", List.of(fieldChange("outputPorts")), includePortFields, null));
    assertFalse(
        invokeFilterFor(
            "dataProduct", List.of(fieldChange("description")), includePortFields, null));

    List<String> excludePortFields = List.of("inputPorts", "outputPorts");
    assertFalse(
        invokeFilterFor(
            "dataProduct", List.of(fieldChange("inputPorts")), null, excludePortFields));
    assertFalse(
        invokeFilterFor(
            "dataProduct", List.of(fieldChange("outputPorts")), null, excludePortFields));
    assertTrue(
        invokeFilterFor(
            "dataProduct", List.of(fieldChange("description")), null, excludePortFields));
  }

  private void filter(Map<String, String> perEntityFilter) {
    when(filterExpr.getValue(execution)).thenReturn(perEntityFilter);
  }

  private Glossary glossary() {
    return new Glossary()
        .withName("DiagGlossary")
        .withFullyQualifiedName("DiagGlossary")
        .withDescription("desc");
  }

  private ChangeDescription changeOf(String... fieldNames) {
    List<FieldChange> updated =
        List.of(fieldNames).stream().map(name -> new FieldChange().withName(name)).toList();
    return new ChangeDescription().withFieldsUpdated(updated);
  }

  private boolean passesFilter() {
    return Boolean.TRUE.equals(capturedVars.get(EventBasedEntityTrigger.PASSES_FILTER_VARIABLE));
  }

  private static void injectField(Object target, String fieldName, Object value) throws Exception {
    Field field = target.getClass().getDeclaredField(fieldName);
    field.setAccessible(true);
    field.set(target, value);
  }

  @Test
  void testIncludeFilterAllowsOnlySpecifiedFields() throws Exception {
    List<String> includeFields = List.of("sla", "schema");

    assertTrue(invokeFilterFor("dataContract", List.of(fieldChange("sla")), includeFields, null));
    assertTrue(
        invokeFilterFor("dataContract", List.of(fieldChange("schema")), includeFields, null));
    assertFalse(
        invokeFilterFor("dataContract", List.of(fieldChange("semantics")), includeFields, null));
    assertFalse(invokeFilterFor("dataContract", List.of(fieldChange("tags")), includeFields, null));
  }

  @Test
  void testExcludeFilterBlocksSpecifiedFields() throws Exception {
    List<String> excludeFields = List.of("sla", "latestResult");

    assertFalse(invokeFilterFor("dataContract", List.of(fieldChange("sla")), null, excludeFields));
    assertFalse(
        invokeFilterFor("dataContract", List.of(fieldChange("latestResult")), null, excludeFields));
    assertTrue(
        invokeFilterFor("dataContract", List.of(fieldChange("schema")), null, excludeFields));
    assertTrue(
        invokeFilterFor("dataContract", List.of(fieldChange("semantics")), null, excludeFields));
  }

  @Test
  void testIncludeFilterTakesPriorityOverExcludeFilter() throws Exception {
    List<String> includeFields = List.of("sla");
    List<String> excludeFields = List.of("sla");

    assertTrue(
        invokeFilterFor("dataContract", List.of(fieldChange("sla")), includeFields, excludeFields));
  }

  @Test
  void testEntitySpecificFieldsDoNotTriggerForOtherEntityTypes() throws Exception {
    // Glossary, data product and data contract fields are trigger fields only for the entity types
    // that have them; a same-named change on a table does not fire a table workflow.
    for (String field :
        List.of("synonyms", "style", "inputPorts", "consumesFrom", "sla", "schema")) {
      assertFalse(
          invokeFilter(List.of(fieldChange(field)), null, null),
          "Field should not trigger a table workflow: %s".formatted(field));
    }
  }

  @Test
  void testMetricFieldsTriggerOnlyForMetrics() throws Exception {
    // Every metric attribute a user or a semantic-layer sync can change fires a metric workflow,
    // including the formula; the same field names are not trigger fields for other entity types.
    for (String field :
        List.of(
            "metricExpression",
            "metricType",
            "unitOfMeasurement",
            "customUnitOfMeasurement",
            "granularity",
            "dimensions",
            "measures",
            "filters",
            "relatedMetrics",
            "metricGroup",
            "assets")) {
      assertTrue(
          invokeFilterFor("metric", List.of(fieldChange(field)), null, null),
          "metric field '%s' should trigger a metric workflow".formatted(field));
    }
    assertTrue(
        invokeFilterFor("metric", List.of(fieldChange("metricExpression.code")), null, null));
    assertFalse(invokeFilterFor("table", List.of(fieldChange("metricExpression")), null, null));
    assertFalse(
        invokeFilterFor(
            "metric", List.of(fieldChange("metricExpression")), null, List.of("metricExpression")));
  }

  @Test
  void testEntitySpecificColumnFieldTriggersByDefault() throws Exception {
    // `columns` is a table-specific trigger field. It is not opt-in: with no include/exclude it
    // fires like any other trigger field, so a column change (including a column custom-property /
    // extension change, recorded as `columns.<name>.extension`) triggers the workflow.
    assertTrue(invokeFilter(List.of(fieldChange("columns")), null, null));
    assertTrue(invokeFilter(List.of(fieldChange("columns.campaign_id.extension")), null, null));

    // include set -> only the listed fields fire.
    assertTrue(
        invokeFilter(
            List.of(fieldChange("columns.campaign_id.extension")), List.of("columns"), null));
    assertFalse(invokeFilter(List.of(fieldChange("description")), List.of("columns"), null));

    // exclude set -> everything but the listed fields fires.
    assertFalse(
        invokeFilter(
            List.of(fieldChange("columns.campaign_id.extension")), null, List.of("columns")));
    assertTrue(invokeFilter(List.of(fieldChange("description")), null, List.of("columns")));
  }

  @Test
  void testMultipleChangedFieldsPassIfAnyMatchesTriggerFields() throws Exception {
    List<FieldChange> changes = List.of(fieldChange("updatedAt"), fieldChange("schema"));

    assertTrue(invokeFilterFor("dataContract", changes, null, null));
  }

  @Test
  void testAllChangedFieldsNonTriggerReturnsFalse() throws Exception {
    List<FieldChange> changes = List.of(fieldChange("updatedAt"), fieldChange("version"));

    assertFalse(invokeFilter(changes, null, null));
  }

  @Test
  void testNestedFieldMatchesParentTriggerField() throws Exception {
    assertTrue(
        invokeFilterFor("dataContract", List.of(fieldChange("sla.refreshFrequency")), null, null));
    assertTrue(invokeFilterFor("dataContract", List.of(fieldChange("sla.maxLatency")), null, null));
    assertTrue(
        invokeFilterFor("dataContract", List.of(fieldChange("semantics.0.ruleName")), null, null));
    assertTrue(
        invokeFilterFor("dataContract", List.of(fieldChange("schema.0.dataType")), null, null));
    assertTrue(
        invokeFilterFor(
            "dataContract", List.of(fieldChange("security.dataClassification")), null, null));
  }

  @Test
  void testNestedFieldDoesNotMatchSimilarPrefix() throws Exception {
    assertFalse(invokeFilterFor("dataContract", List.of(fieldChange("slaSpecial")), null, null));
    assertFalse(invokeFilterFor("dataContract", List.of(fieldChange("schemaVersion")), null, null));
    assertFalse(invokeFilterFor("dataContract", List.of(fieldChange("tagsExtra")), null, null));
  }

  @Test
  void testNestedFieldIncludeFilter() throws Exception {
    List<String> includeFields = List.of("sla");

    assertTrue(
        invokeFilterFor(
            "dataContract", List.of(fieldChange("sla.refreshFrequency")), includeFields, null));
    assertTrue(invokeFilterFor("dataContract", List.of(fieldChange("sla")), includeFields, null));
    assertFalse(
        invokeFilterFor("dataContract", List.of(fieldChange("schema")), includeFields, null));
  }

  @Test
  void testNestedFieldExcludeFilter() throws Exception {
    List<String> excludeFields = List.of("sla");

    assertFalse(
        invokeFilterFor(
            "dataContract", List.of(fieldChange("sla.refreshFrequency")), null, excludeFields));
    assertFalse(invokeFilterFor("dataContract", List.of(fieldChange("sla")), null, excludeFields));
    assertTrue(
        invokeFilterFor("dataContract", List.of(fieldChange("schema")), null, excludeFields));
  }

  private boolean invokeFilter(
      List<FieldChange> changedFields, List<String> includeFields, List<String> excludeFields) {
    // Common trigger fields are recognized for every entity type; "table" is a representative one.
    return invokeFilterFor("table", changedFields, includeFields, excludeFields);
  }

  // The field filter the task judges an update's changed fields with.
  private boolean invokeFilterFor(
      String entityType,
      List<FieldChange> changedFields,
      List<String> includeFields,
      List<String> excludeFields) {
    return new FieldTriggerFilter(entityType, includeFields, excludeFields)
        .passes(
            new EntityAtEvent(
                null,
                new ChangeDescription().withFieldsUpdated(changedFields),
                EventType.ENTITY_UPDATED.value(),
                null));
  }

  private String invokeSanitize(String filter) throws Exception {
    return WorkflowTriggerFilters.sanitizeFilterValue(filter);
  }

  private String invokeExtract(Map<String, String> map, String entityType) throws Exception {
    return WorkflowTriggerFilters.extractEntitySpecificFilter(map, entityType);
  }

  private FieldChange fieldChange(String name) {
    FieldChange fc = new FieldChange();
    fc.setName(name);
    return fc;
  }
}
