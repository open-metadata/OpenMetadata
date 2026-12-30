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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.it.tests.ChangeRequestITSupport.generateBotToken;
import static org.openmetadata.service.Entity.FIELD_DATA_PRODUCTS;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.flowable.engine.RuntimeService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.openmetadata.it.bootstrap.SharedEntities;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.TableTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.CreateBot;
import org.openmetadata.schema.api.data.CreateGlossary;
import org.openmetadata.schema.api.data.CreateGlossaryTerm;
import org.openmetadata.schema.api.data.CreateMetric;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.domains.CreateDataProduct;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.governance.CreateWorkflowDefinition;
import org.openmetadata.schema.api.tasks.ResolveTask;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.auth.JWTAuthMechanism;
import org.openmetadata.schema.auth.JWTTokenExpiry;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.data.Metric;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.domains.DataProduct;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.entity.teams.AuthenticationMechanism;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.TaskCategory;
import org.openmetadata.schema.type.TaskEntityStatus;
import org.openmetadata.schema.type.TaskResolutionType;
import org.openmetadata.schema.type.csv.CsvImportResult;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.config.OpenMetadataConfig;
import org.openmetadata.sdk.exceptions.ConflictException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.workflows.WorkflowHandler;
import org.openmetadata.service.governance.workflows.util.ApprovalCycle;
import org.openmetadata.service.governance.workflows.util.ChangePreviewUtils;
import org.openmetadata.service.jdbi3.CoreRelationshipDAOs.EntityExtensionDAO;
import org.openmetadata.service.util.EntityUtil;

/**
 * The Proposed Changes card of an approval task lists what the entity changed since its approval
 * cycle began, through the edit under review. Rejection undoes the same governed changes.
 */
@ExtendWith(TestNamespaceExtension.class)
@Execution(ExecutionMode.CONCURRENT)
public class ApprovalTaskPreviewIT {

  private static final String GLOSSARY_WORKFLOW = "GlossaryTermApprovalWorkflow";
  private static final String CUSTOM_WORKFLOW_LOCK = "APPROVAL_CUSTOM_WORKFLOW";
  private static final String DESCRIPTION = "description";
  private static final String DISPLAY_NAME = "displayName";
  private static final String SYNONYMS = "synonyms";
  private static final String FINISHED = "FINISHED";
  private static final String ROLLBACK_NODE =
      """
      {"type":"automatedTask","subType":"rollbackEntityTask","name":"undo",
        "displayName":"Undo","config":{},
        "inputNamespaceMap":{"relatedEntity":"global","updatedBy":"review"}}
      """;
  private static final Duration TIMEOUT = Duration.ofMinutes(3);
  private static final Duration POLL_INTERVAL = Duration.ofSeconds(1);
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final TypeReference<Map<String, Map<String, List<String>>>> PREVIEW_TYPE =
      new TypeReference<>() {};

  // The issue's first report: each new cycle shows only its own edit, never the earlier cycle's.
  @Test
  void aSecondApprovalCycleOnAGlossaryTermPreviewsOnlyItsOwnEdit(TestNamespace ns)
      throws Exception {
    GlossaryTerm term = approvedTerm(ns, "second_cycle", "Original definition");
    String first = "Edited definition";
    String second = first + " This is a test";
    String third = second + " This is a test";

    editDescription(SdkClients.adminClient(), term, first);
    approve(awaitPreview(term, Map.of(DESCRIPTION, replaced(first, "Original definition"))), term);
    editDescription(SdkClients.adminClient(), term, second);
    approve(awaitPreview(term, Map.of(DESCRIPTION, replaced(second, first))), term);
    editDescription(SdkClients.adminClient(), term, third);

    awaitPreview(term, Map.of(DESCRIPTION, replaced(third, second)));
  }

  // The issue's second report: the workflow's own move to In Review is not the edit under review.
  @Test
  void anApprovedMetricEditedByANonReviewerPreviewsTheEditedDescription(TestNamespace ns)
      throws Exception {
    Metric metric = approvedMetric(ns, "Revenue booked in the month");
    String edited = "Revenue recognized in the month";

    SdkClients.adminClient().metrics().patch(metric.getId().toString(), descriptionPatch(edited));

    awaitPreview(
        metric.getFullyQualifiedName(),
        Map.of(DESCRIPTION, replaced(edited, "Revenue booked in the month")));
  }

  @Test
  void rejectingAMetricCsvImportRestoresItsDescriptionAndDataProduct(TestNamespace ns) {
    Domain domain = createMetricImportDomain(ns);
    DataProduct original = metricImportProduct(ns, domain, "original");
    DataProduct replacement = metricImportProduct(ns, domain, "replacement");
    Metric metric = approvedMetricInProduct(ns, domain, original);
    String description = "Imported revenue definition";
    importMetricChanges(metric, original, replacement, description);
    Task task = awaitMetricImportApproval(metric);
    var preview = proposedChanges(task);
    reject(task);

    Metric restored = awaitRestoredMetric(metric);
    assertEquals(metric.getDescription(), restored.getDescription());
    assertEquals(
        List.of(original.getId()),
        restored.getDataProducts().stream().map(EntityReference::getId).toList());
    assertEquals(replaced(description, metric.getDescription()), preview.get(DESCRIPTION));
    assertTrue(preview.containsKey(FIELD_DATA_PRODUCTS));
  }

  private static Domain createMetricImportDomain(TestNamespace ns) {
    var request =
        new CreateDomain()
            .withName(ns.prefix("metric_import"))
            .withDescription("Domain for the CSV approval test")
            .withDomainType(CreateDomain.DomainType.AGGREGATE);
    return ns.trackRoot(Entity.DOMAIN, SdkClients.adminClient().domains().create(request));
  }

  private static DataProduct metricImportProduct(TestNamespace ns, Domain domain, String name) {
    var request =
        new CreateDataProduct()
            .withName(ns.prefix(name))
            .withDescription("Data product for the CSV approval test")
            .withDomains(List.of(domain.getFullyQualifiedName()));
    return ns.trackRoot(
        Entity.DATA_PRODUCT, SdkClients.adminClient().dataProducts().create(request));
  }

  private static Metric approvedMetricInProduct(
      TestNamespace ns, Domain domain, DataProduct product) {
    var request =
        new CreateMetric()
            .withName(ns.prefix("csv_preview_metric"))
            .withDescription("Original revenue definition")
            .withReviewers(List.of(SharedEntities.get().USER1_REF))
            .withDomains(List.of(domain.getFullyQualifiedName()))
            .withDataProducts(List.of(product.getFullyQualifiedName()));
    return approveCreatedMetric(
        ns.trackRoot(Entity.METRIC, SdkClients.adminClient().metrics().create(request)));
  }

  private static void importMetricChanges(
      Metric metric, DataProduct original, DataProduct replacement, String description) {
    var metrics = SdkClients.adminClient().metrics();
    String csv =
        metrics
            .exportCsv(metric.getFullyQualifiedName())
            .replace(metric.getDescription(), description)
            .replace(original.getFullyQualifiedName(), replacement.getFullyQualifiedName());
    CsvImportResult result =
        JsonUtils.readValue(metrics.importCsv("*", csv, false), CsvImportResult.class);
    assertEquals(1, result.getNumberOfRowsPassed(), result.getImportResultsCsv());
  }

  private static Task awaitMetricImportApproval(Metric metric) {
    return await("approval of the imported metric " + metric.getFullyQualifiedName())
        .atMost(TIMEOUT)
        .pollInterval(POLL_INTERVAL)
        .until(() -> openApprovals(metric.getFullyQualifiedName()), tasks -> tasks.size() == 1)
        .getFirst();
  }

  private static Metric awaitRestoredMetric(Metric metric) {
    return await("rejection of the imported metric " + metric.getFullyQualifiedName())
        .atMost(TIMEOUT)
        .pollInterval(POLL_INTERVAL)
        .until(
            () ->
                SdkClients.adminClient()
                    .metrics()
                    .get(metric.getId().toString(), FIELD_DATA_PRODUCTS),
            restored ->
                restored.getEntityStatus() == EntityStatus.APPROVED
                    && openApprovals(metric.getFullyQualifiedName()).isEmpty());
  }

  @Test
  void anEditWhileTheTaskIsOpenSupersedesItWithTheWholeCycle(TestNamespace ns) throws Exception {
    GlossaryTerm term = approvedTerm(ns, "superseded", "Original definition");

    editDescription(SdkClients.adminClient(), term, "Edited definition");
    Task opened =
        awaitPreview(
            term, Map.of(DESCRIPTION, replaced("Edited definition", "Original definition")));
    addSynonym(SdkClients.adminClient(), term, "Alias");
    Task superseding =
        awaitPreview(
            term,
            Map.of(
                DESCRIPTION,
                replaced("Edited definition", "Original definition"),
                SYNONYMS,
                added("Alias")));
    editDescription(stewardClient(ns), term, "Stewarded definition");

    Task last =
        awaitPreview(
            term,
            Map.of(
                DESCRIPTION,
                replaced("Stewarded definition", "Original definition"),
                SYNONYMS,
                added("Alias")));
    assertNotEquals(opened.getId(), superseding.getId());
    assertNotEquals(superseding.getId(), last.getId());
  }

  // A task opened by a server that recorded no reviewed range keeps its edit in the next task's
  // cycle: the cycle starts before the old run's triggering edit, read from its runtime state.
  @Test
  void aPriorTaskWithoutARecordedRangeStillCarriesItsEditIntoTheNextTask(TestNamespace ns)
      throws Exception {
    GlossaryTerm term = approvedTerm(ns, "norange", "Original definition");

    editDescription(SdkClients.adminClient(), term, "Edited definition");
    Task opened =
        awaitPreview(
            term, Map.of(DESCRIPTION, replaced("Edited definition", "Original definition")));
    forgetReviewedRange(opened);
    addSynonym(SdkClients.adminClient(), term, "Alias");

    Task superseding =
        awaitPreview(
            term,
            Map.of(
                DESCRIPTION,
                replaced("Edited definition", "Original definition"),
                SYNONYMS,
                added("Alias")));
    assertNotEquals(opened.getId(), superseding.getId());
  }

  // A task opened on 1.13 recorded neither a reviewed range nor its triggering edit, so the next
  // task cannot see where the earlier cycle began and marks its preview incomplete.
  @Test
  void aPriorTaskWithoutARangeOrTriggeringEditMarksTheNextPreviewIncomplete(TestNamespace ns)
      throws Exception {
    GlossaryTerm term = approvedTerm(ns, "norun", "Original definition");

    editDescription(SdkClients.adminClient(), term, "Edited definition");
    Task opened =
        awaitPreview(
            term, Map.of(DESCRIPTION, replaced("Edited definition", "Original definition")));
    forgetRunVariables(opened, ApprovalCycle.REVIEWED_RANGE_VARIABLE, "triggeringVersion");
    addSynonym(SdkClients.adminClient(), term, "Alias");

    Task superseding = awaitPreview(term, Map.of(SYNONYMS, added("Alias")));
    assertNotEquals(opened.getId(), superseding.getId());
    assertEquals(
        Boolean.TRUE,
        JsonUtils.getMap(superseding.getPayload())
            .get(ChangePreviewUtils.PROPOSED_CHANGES_INCOMPLETE_KEY));
  }

  // Task payloads can carry stale display data, including a start from an earlier approval cycle.
  @Test
  void aStalePreviewOnTheOpenTaskIsNotCarriedIntoTheNextTask(TestNamespace ns) throws Exception {
    GlossaryTerm term = approvedTerm(ns, "stale_preview", "Original definition");
    editDescription(SdkClients.adminClient(), term, "Accepted definition");
    Task previous =
        awaitPreview(
            term, Map.of(DESCRIPTION, replaced("Accepted definition", "Original definition")));
    approve(previous, term);
    editDescription(SdkClients.adminClient(), term, "Edited definition");
    Task opened =
        awaitPreview(
            term, Map.of(DESCRIPTION, replaced("Edited definition", "Accepted definition")));
    SdkClients.adminClient()
        .tasks()
        .patch(
            opened.getId().toString(),
            MAPPER.readTree(
                """
                [{"op":"replace","path":"/payload/%s",
                  "value":{"entityStatus":{"added":["In Review"],"removed":["Approved"]}}},
                 {"op":"replace","path":"/payload/%s","value":%s}]
                """
                    .formatted(
                        ChangePreviewUtils.PROPOSED_CHANGES_KEY,
                        ChangePreviewUtils.PROPOSED_CHANGES_BASE_VERSION_KEY,
                        baseOf(previous))));

    addSynonym(SdkClients.adminClient(), term, "Alias");

    Task next =
        awaitPreview(
            term,
            Map.of(
                DESCRIPTION,
                replaced("Edited definition", "Accepted definition"),
                SYNONYMS,
                added("Alias")));
    assertNotEquals(opened.getId(), next.getId());

    reject(next);

    awaitRestoredTerm(term, EntityStatus.APPROVED, "Accepted definition", List.of());
  }

  @Test
  void aBotEditDuringTheCycleIsExcludedFromTheNextPreviewAndRollback(TestNamespace ns)
      throws Exception {
    GlossaryTerm term = approvedTerm(ns, "bot_edit", "Original definition");
    editDescription(SdkClients.adminClient(), term, "Edited definition");
    awaitPreview(term, Map.of(DESCRIPTION, replaced("Edited definition", "Original definition")));
    addSynonym(SdkClients.ingestionBotClient(), term, "Ingested alias");
    editDescription(SdkClients.adminClient(), term, "Revised definition");

    Task task =
        awaitPreview(
            term, Map.of(DESCRIPTION, replaced("Revised definition", "Original definition")));
    reject(task);

    awaitRestoredTerm(
        term, EntityStatus.APPROVED, "Original definition", List.of("Ingested alias"));
  }

  @Test
  void aBotEditBeforeTheCycleSurvivesRejection(TestNamespace ns) throws Exception {
    GlossaryTerm term = approvedTerm(ns, "bot_edit_before_cycle", "Original definition");
    editDescription(SdkClients.ingestionBotClient(), term, "Ingested definition");
    addSynonym(SdkClients.adminClient(), term, "Alias");

    Task task = awaitPreview(term, Map.of(SYNONYMS, added("Alias")));
    assertFalse(isMarkedIncomplete(task));
    reject(task);

    awaitRestoredTerm(term, EntityStatus.APPROVED, "Ingested definition", List.of());
  }

  @Test
  void rejectingAnEditRestoresTheEarlierBotValueOfTheSameField(TestNamespace ns) throws Exception {
    GlossaryTerm term = approvedTerm(ns, "earlier_bot_value", "Original definition");
    editDescription(SdkClients.ingestionBotClient(), term, "Ingested definition");
    editDescription(SdkClients.adminClient(), term, "Edited definition");

    reject(
        awaitPreview(
            term, Map.of(DESCRIPTION, replaced("Edited definition", "Ingested definition"))));

    awaitRestoredTerm(term, EntityStatus.APPROVED, "Ingested definition", List.of());
  }

  @Test
  void rejectionPreservesABotWriteThatSupersedesAnEditToTheSameField(TestNamespace ns)
      throws Exception {
    GlossaryTerm term = approvedTerm(ns, "later_bot_value", "Original definition");
    editDescription(SdkClients.adminClient(), term, "Edited definition");
    awaitPreview(term, Map.of(DESCRIPTION, replaced("Edited definition", "Original definition")));
    editDescription(SdkClients.ingestionBotClient(), term, "Ingested definition");
    addSynonym(SdkClients.adminClient(), term, "Alias");

    reject(awaitPreview(term, Map.of(SYNONYMS, added("Alias"))));

    awaitRestoredTerm(term, EntityStatus.APPROVED, "Ingested definition", List.of());
  }

  @Test
  void rejectingAnEditToARejectedTermRestoresItsLastRejectedContent(TestNamespace ns)
      throws Exception {
    GlossaryTerm term = createTerm(ns, "rejected_twice", "Original definition");
    reject(awaitPreview(term, Map.of()));
    awaitRestoredTerm(term, EntityStatus.REJECTED, "Original definition", List.of());
    editDescription(SdkClients.adminClient(), term, "Edited definition");

    reject(
        awaitPreview(
            term, Map.of(DESCRIPTION, replaced("Edited definition", "Original definition"))));

    awaitRestoredTerm(term, EntityStatus.REJECTED, "Original definition", List.of());
  }

  @Test
  @ResourceLock(CUSTOM_WORKFLOW_LOCK)
  void aWorkflowThatKeepsRejectedContentPreviewsOnlyTheNextEdit(TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    Glossary glossary =
        ns.trackRoot(
            Entity.GLOSSARY,
            admin
                .glossaries()
                .create(
                    new CreateGlossary()
                        .withName(ns.shortPrefix("keep_rejected"))
                        .withDescription("Original definition")
                        .withDisplayName("Original label")));
    String fqn = glossary.getFullyQualifiedName();
    String id = glossary.getId().toString();
    WorkflowDefinition workflow =
        createApprovalWorkflow(ns, Entity.GLOSSARY, fqn, statusNode("undo", "Rejected", "review"));
    try {
      awaitWorkflowDeployment(workflow);
      admin.glossaries().patch(id, descriptionPatch("Approved definition"));
      approve(
          awaitPreview(
              fqn, Map.of(DESCRIPTION, replaced("Approved definition", "Original definition"))),
          fqn,
          () -> admin.glossaries().get(id).getEntityStatus());
      admin.glossaries().patch(id, descriptionPatch("Rejected definition"));
      reject(
          awaitPreview(
              fqn, Map.of(DESCRIPTION, replaced("Rejected definition", "Approved definition"))));
      await("reject sets status and keeps the proposed content")
          .atMost(TIMEOUT)
          .untilAsserted(
              () -> {
                Glossary rejected = admin.glossaries().get(id);
                assertEquals(EntityStatus.REJECTED, rejected.getEntityStatus());
                assertEquals("Rejected definition", rejected.getDescription());
              });

      admin.glossaries().patch(id, replaceTextPatch(DISPLAY_NAME, "New label"));

      awaitPreview(fqn, Map.of(DISPLAY_NAME, replaced("New label", "Original label")));
    } finally {
      deleteWorkflow(workflow);
    }
  }

  @Test
  @ResourceLock(CUSTOM_WORKFLOW_LOCK)
  void rejectionRevertsATableEditEvenWithoutEntityReviewers(TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    var service = DatabaseServiceTestFactory.createPostgres(ns);
    var schema = DatabaseSchemaTestFactory.createSimple(ns, service);
    Table table =
        TableTestFactory.createWithDescription(
            ns, schema.getFullyQualifiedName(), "Original definition");
    String fqn = table.getFullyQualifiedName();
    String id = table.getId().toString();
    WorkflowDefinition workflow = createApprovalWorkflow(ns, Entity.TABLE, fqn, ROLLBACK_NODE);
    try {
      awaitWorkflowDeployment(workflow);
      admin.tables().patch(id, descriptionPatch("Approved definition"));
      approve(
          awaitPreview(
              fqn, Map.of(DESCRIPTION, replaced("Approved definition", "Original definition"))),
          fqn,
          () -> admin.tables().get(id).getEntityStatus());
      admin.tables().patch(id, descriptionPatch("Unreviewed definition"));
      reject(
          awaitPreview(
              fqn, Map.of(DESCRIPTION, replaced("Unreviewed definition", "Approved definition"))));

      await("table rejection restores its approved description")
          .atMost(TIMEOUT)
          .untilAsserted(
              () -> {
                Table restored = admin.tables().get(id);
                assertEquals(EntityStatus.APPROVED, restored.getEntityStatus());
                assertEquals("Approved definition", restored.getDescription());
                assertTrue(openApprovals(fqn).isEmpty());
              });
    } finally {
      deleteWorkflow(workflow);
    }
  }

  // A reviewer's own edit is approved as it is made, so the next cycle starts from it.
  @Test
  void aReviewerEditBetweenCyclesBecomesTheNextBase(TestNamespace ns) throws Exception {
    GlossaryTerm term = approvedTerm(ns, "reviewer_base", "Original definition");
    editDescription(SdkClients.user1Client(), term, "Reviewed definition");
    awaitFinishedRuns(term, 2);
    assertEquals(EntityStatus.APPROVED, termStatus(term));

    editDescription(SdkClients.adminClient(), term, "Edited definition");

    awaitPreview(term, Map.of(DESCRIPTION, replaced("Edited definition", "Reviewed definition")));
  }

  // A missing version has no author, so the edit it held cannot be attributed. The base is still
  // readable, so the preview lists the edit and rejecting the cycle restores the approved value.
  @Test
  void aMissingVersionPreviewsTheGapAndRejectionRestoresTheApprovedContent(TestNamespace ns)
      throws Exception {
    GlossaryTerm term = approvedTerm(ns, "missing_version", "Original definition");
    editDescription(SdkClients.adminClient(), term, "Edited definition");
    Task opened =
        awaitPreview(
            term, Map.of(DESCRIPTION, replaced("Edited definition", "Original definition")));
    dropVersion(term, firstEditOf(term, baseOf(opened)));

    addSynonym(SdkClients.adminClient(), term, "Alias");

    Task next =
        awaitPreview(
            term,
            Map.of(
                DESCRIPTION,
                replaced("Edited definition", "Original definition"),
                SYNONYMS,
                added("Alias")));
    assertTrue(isMarkedIncomplete(next));

    reject(next);

    awaitRestoredTerm(term, EntityStatus.APPROVED, "Original definition", List.of());
  }

  // A predecessor pointer alone cannot supply the missing values of the cycle's base version.
  @Test
  void aCycleWhoseBaseIsMissingFromTheHistoryIsMarkedIncomplete(TestNamespace ns) throws Exception {
    GlossaryTerm term = approvedTerm(ns, "missing_base", "Original definition");
    editDescription(SdkClients.adminClient(), term, "Edited definition");
    Task opened =
        awaitPreview(
            term, Map.of(DESCRIPTION, replaced("Edited definition", "Original definition")));
    dropVersion(term, baseOf(opened));

    addSynonym(SdkClients.adminClient(), term, "Alias");

    Task next = awaitPreview(term, Map.of(SYNONYMS, added("Alias")));
    assertTrue(isMarkedIncomplete(next));

    reject(next);

    awaitRestoredTerm(term, EntityStatus.REJECTED, "Edited definition", List.of());
  }

  @Test
  @ResourceLock(CUSTOM_WORKFLOW_LOCK)
  void aListedTriggeringBotEditIsPreviewedAndUndoneOnReject(TestNamespace ns) throws Exception {
    GlossaryTerm term = approvedTerm(ns, "listed_bot", "Original definition");
    TriggeringBot bot = TriggeringBot.create(ns, "term");
    WorkflowDefinition workflow =
        createApprovalWorkflow(
            ns,
            Entity.GLOSSARY_TERM,
            term.getFullyQualifiedName(),
            ROLLBACK_NODE,
            List.of(bot.name()));
    try {
      awaitWorkflowDeployment(workflow);
      editDescription(bot.client(), term, "Bot definition");

      Task task =
          awaitPreview(
              term, Map.of(DESCRIPTION, replaced("Bot definition", "Original definition")));
      addSynonym(SdkClients.ingestionBotClient(), term, "Ingested alias");
      reject(task);

      awaitRestoredTerm(
          term, EntityStatus.APPROVED, "Original definition", List.of("Ingested alias"));
    } finally {
      deleteWorkflow(workflow);
    }
  }

  @Test
  @ResourceLock(CUSTOM_WORKFLOW_LOCK)
  void aListedBotCycleCoversHumanSupersedeAndTriggeringBotRemoval(TestNamespace ns)
      throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    Glossary glossary =
        createGlossary(ns, "bot_then_human", "Original definition", "Original label");
    String fqn = glossary.getFullyQualifiedName();
    String id = glossary.getId().toString();
    TriggeringBot bot = TriggeringBot.create(ns, "sup");
    WorkflowDefinition workflow =
        createApprovalWorkflow(ns, Entity.GLOSSARY, fqn, ROLLBACK_NODE, List.of(bot.name()));
    try {
      awaitWorkflowDeployment(workflow);
      admin.glossaries().patch(id, descriptionPatch("Approved definition"));
      approve(
          awaitPreview(
              fqn, Map.of(DESCRIPTION, replaced("Approved definition", "Original definition"))),
          fqn,
          () -> admin.glossaries().get(id).getEntityStatus());

      bot.client().glossaries().patch(id, descriptionPatch("Bot definition"));
      awaitPreview(fqn, Map.of(DESCRIPTION, replaced("Bot definition", "Approved definition")));
      admin.glossaries().patch(id, replaceTextPatch(DISPLAY_NAME, "Human label"));
      Task superseded =
          awaitPreview(
              fqn,
              Map.of(
                  DESCRIPTION,
                  replaced("Bot definition", "Approved definition"),
                  DISPLAY_NAME,
                  replaced("Human label", "Original label")));
      reject(superseded);
      awaitRestoredGlossary(
          id, fqn, EntityStatus.APPROVED, "Approved definition", "Original label");

      bot.client().glossaries().patch(id, descriptionPatch("Second bot definition"));
      Task removedBotTask =
          awaitPreview(
              fqn, Map.of(DESCRIPTION, replaced("Second bot definition", "Approved definition")));
      admin
          .workflowDefinitions()
          .patch(
              workflow.getId(),
              JsonUtils.readTree(
                  "[{\"op\":\"remove\",\"path\":\"/trigger/config/triggeringBots\"}]"));
      reject(removedBotTask);
      awaitRestoredGlossary(
          id, fqn, EntityStatus.APPROVED, "Approved definition", "Original label");
    } finally {
      deleteWorkflow(workflow);
    }
  }

  private static Glossary createGlossary(
      TestNamespace ns, String name, String description, String displayName) {
    return ns.trackRoot(
        Entity.GLOSSARY,
        SdkClients.adminClient()
            .glossaries()
            .create(
                new CreateGlossary()
                    .withName(ns.shortPrefix(name))
                    .withDescription(description)
                    .withDisplayName(displayName)));
  }

  private static void awaitRestoredGlossary(
      String id, String fqn, EntityStatus status, String description, String displayName) {
    await("rejection of " + fqn)
        .atMost(TIMEOUT)
        .pollInterval(POLL_INTERVAL)
        .untilAsserted(
            () -> {
              Glossary restored = SdkClients.adminClient().glossaries().get(id);
              assertEquals(status, restored.getEntityStatus());
              assertEquals(description, restored.getDescription());
              assertEquals(displayName, restored.getDisplayName());
              assertTrue(openApprovals(fqn).isEmpty());
            });
  }

  private static GlossaryTerm approvedTerm(TestNamespace ns, String name, String description)
      throws Exception {
    GlossaryTerm term = createTerm(ns, name, description);
    approve(awaitPreview(term, Map.of()), term);
    return term;
  }

  private static GlossaryTerm createTerm(TestNamespace ns, String name, String description) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Glossary glossary =
        ns.trackRoot(
            Entity.GLOSSARY,
            admin
                .glossaries()
                .create(
                    new CreateGlossary()
                        .withName(ns.shortPrefix("preview_" + name))
                        .withDescription("Glossary for the approval preview tests")));
    return admin
        .glossaryTerms()
        .create(
            new CreateGlossaryTerm()
                .withName(name)
                .withGlossary(glossary.getFullyQualifiedName())
                .withDescription(description)
                .withReviewers(List.of(SharedEntities.get().USER1_REF)));
  }

  private static Metric approvedMetric(TestNamespace ns, String description) throws Exception {
    Metric metric =
        SdkClients.adminClient()
            .metrics()
            .create(
                new CreateMetric()
                    .withName(ns.prefix("preview_metric"))
                    .withDescription(description)
                    .withReviewers(List.of(SharedEntities.get().USER1_REF)));
    return approveCreatedMetric(metric);
  }

  private static Metric approveCreatedMetric(Metric metric) {
    Task created = awaitPreview(metric.getFullyQualifiedName(), Map.of());
    approve(
        created,
        metric.getFullyQualifiedName(),
        () -> SdkClients.adminClient().metrics().get(metric.getId().toString()).getEntityStatus());
    return metric;
  }

  private static void approve(Task task, GlossaryTerm term) {
    approve(task, term.getFullyQualifiedName(), () -> termStatus(term));
  }

  private static void approve(Task task, String aboutFqn, Supplier<EntityStatus> status) {
    resolve(task, TaskResolutionType.Approved);
    await("approval of " + aboutFqn)
        .atMost(TIMEOUT)
        .pollInterval(POLL_INTERVAL)
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              assertEquals(EntityStatus.APPROVED, status.get());
              assertTrue(openApprovals(aboutFqn).isEmpty());
            });
  }

  private static EntityStatus termStatus(GlossaryTerm term) {
    return SdkClients.adminClient().glossaryTerms().get(term.getId().toString()).getEntityStatus();
  }

  private static void reject(Task task) {
    resolve(task, TaskResolutionType.Rejected);
  }

  // The task row commits before Flowable finishes creating its runtime task, so a resolution sent
  // right as the task appears can transiently receive 409 Conflict asking the client to retry.
  private static void resolve(Task task, TaskResolutionType resolutionType) {
    ResolveTask resolution = new ResolveTask().withResolutionType(resolutionType);
    await("resolution of " + task.getId())
        .atMost(TIMEOUT)
        .pollInterval(POLL_INTERVAL)
        .ignoreException(ConflictException.class)
        .until(
            () -> {
              SdkClients.user1Client().tasks().resolve(task.getId().toString(), resolution);
              return true;
            });
  }

  private static void awaitRestoredTerm(
      GlossaryTerm term, EntityStatus status, String description, List<String> synonyms) {
    await("rejection of " + term.getFullyQualifiedName())
        .atMost(TIMEOUT)
        .pollInterval(POLL_INTERVAL)
        .untilAsserted(
            () -> {
              GlossaryTerm restored =
                  SdkClients.adminClient().glossaryTerms().get(term.getId().toString(), SYNONYMS);
              assertEquals(status, restored.getEntityStatus());
              assertEquals(
                  synonyms,
                  nullOrEmpty(restored.getSynonyms()) ? List.of() : restored.getSynonyms());
              assertEquals(description, restored.getDescription());
              assertTrue(openApprovals(term.getFullyQualifiedName()).isEmpty());
            });
  }

  private static Task awaitPreview(
      GlossaryTerm term, Map<String, Map<String, List<String>>> expected) {
    return awaitPreview(term.getFullyQualifiedName(), expected);
  }

  // Each edit is awaited before the next, as a user editing in the UI waits for the page.
  private static Task awaitPreview(
      String aboutFqn, Map<String, Map<String, List<String>>> expected) {
    AtomicReference<Task> shown = new AtomicReference<>();
    await("approval preview of " + aboutFqn + " to be " + expected)
        .atMost(TIMEOUT)
        .pollInterval(POLL_INTERVAL)
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              List<Task> open = openApprovals(aboutFqn);
              assertEquals(1, open.size());
              assertEquals(expected, proposedChanges(open.getFirst()));
              shown.set(open.getFirst());
            });
    return shown.get();
  }

  // Earlier servers recorded no reviewed range on the run, so this removes it from every execution.
  private static void forgetReviewedRange(Task task) {
    forgetRunVariables(task, ApprovalCycle.REVIEWED_RANGE_VARIABLE);
  }

  // Removes every variable of the task's run whose name ends with one of the given names.
  private static void forgetRunVariables(Task task, String... names) {
    RuntimeService runtime = WorkflowHandler.getInstance().getRuntimeService();
    // The task row commits before the Flowable transaction that sets customTaskId, so the API can
    // show the task before its run is queryable by it.
    String root =
        await("run of task " + task.getId())
            .atMost(TIMEOUT)
            .pollInterval(POLL_INTERVAL)
            .until(
                () ->
                    runtime
                        .createProcessInstanceQuery()
                        .variableValueEquals("customTaskId", task.getId().toString())
                        .singleResult(),
                Objects::nonNull)
            .getRootProcessInstanceId();
    for (org.flowable.engine.runtime.Execution execution :
        runtime.createExecutionQuery().rootProcessInstanceId(root).list()) {
      runtime.getVariablesLocal(execution.getId()).keySet().stream()
          .filter(name -> Arrays.stream(names).anyMatch(name::endsWith))
          .forEach(name -> runtime.removeVariableLocal(execution.getId(), name));
    }
  }

  private static List<Task> openApprovals(String aboutFqn) {
    List<Task> tasks =
        SdkClients.adminClient()
            .tasks()
            .listWithFilters(
                Map.of(
                    "limit",
                    "100",
                    "status",
                    TaskEntityStatus.Open.value(),
                    "category",
                    TaskCategory.Approval.value(),
                    "aboutEntity",
                    aboutFqn))
            .getData();
    return tasks == null ? List.of() : tasks;
  }

  private static Map<String, Map<String, List<String>>> proposedChanges(Task task) {
    Object preview =
        task.getPayload() == null
            ? null
            : JsonUtils.getMap(task.getPayload()).get(ChangePreviewUtils.PROPOSED_CHANGES_KEY);
    return preview == null ? Map.of() : JsonUtils.convertValue(preview, PREVIEW_TYPE);
  }

  private static double baseOf(Task task) {
    return ChangePreviewUtils.cycleBaseOf(task.getPayload()).orElseThrow();
  }

  // The cycle's first edit is the oldest version after the one the cycle began from.
  private static double firstEditOf(GlossaryTerm term, double base) throws Exception {
    return SdkClients.adminClient()
        .glossaryTerms()
        .getVersionList(term.getId())
        .getVersions()
        .stream()
        .map(
            stored ->
                JsonUtils.readTree(
                    stored instanceof String json ? json : JsonUtils.pojoToJson(stored)))
        .mapToDouble(stored -> stored.path("version").asDouble())
        .filter(version -> version > base)
        .min()
        .orElseThrow();
  }

  // The row must be there to drop, or the test would pass without a gap in the history.
  private static void dropVersion(GlossaryTerm term, double version) {
    String extension = EntityUtil.getVersionExtension(Entity.GLOSSARY_TERM, version);
    EntityExtensionDAO versions = Entity.getCollectionDAO().entityExtensionDAO();
    assertNotNull(versions.getExtension(term.getId(), extension));
    versions.delete(term.getId(), extension);
  }

  private static boolean isMarkedIncomplete(Task task) {
    return Boolean.TRUE.equals(
        JsonUtils.getMap(task.getPayload())
            .get(ChangePreviewUtils.PROPOSED_CHANGES_INCOMPLETE_KEY));
  }

  private static Map<String, List<String>> replaced(String newValue, String oldValue) {
    return Map.of("added", List.of(newValue), "removed", List.of(oldValue));
  }

  private static Map<String, List<String>> added(String value) {
    return Map.of("added", List.of(value), "removed", List.of());
  }

  private static void editDescription(OpenMetadataClient client, GlossaryTerm term, String value)
      throws Exception {
    client.glossaryTerms().patch(term.getId().toString(), descriptionPatch(value));
  }

  private static JsonNode descriptionPatch(String value) {
    return replaceTextPatch(DESCRIPTION, value);
  }

  private static JsonNode replaceTextPatch(String field, String value) {
    return MAPPER
        .createArrayNode()
        .add(
            MAPPER
                .createObjectNode()
                .put("op", "replace")
                .put("path", "/" + field)
                .put("value", value));
  }

  private static WorkflowDefinition createApprovalWorkflow(
      TestNamespace ns, String entityType, String fqn, String rejectNode) {
    return createApprovalWorkflow(ns, entityType, fqn, rejectNode, List.of());
  }

  private static WorkflowDefinition createApprovalWorkflow(
      TestNamespace ns,
      String entityType,
      String fqn,
      String rejectNode,
      List<String> triggeringBots) {
    String scope =
        JsonUtils.pojoToJson(Map.of("!=", List.of(Map.of("var", "fullyQualifiedName"), fqn)));
    String definition =
        """
        {"name":"%s","displayName":"Test Approval", "description":"Approval preview regression",
          "trigger":{"type":"eventBasedEntity","config":{"entityTypes":["%s"],
            "events":["Updated"],"include":["description","displayName"],"filter":%s,
            "triggeringBots":%s},
            "output":["relatedEntity","updatedBy"]},
          "nodes":[
            {"type":"startEvent","subType":"startEvent","name":"start","displayName":"Start"},
            %s,
            {"type":"userTask","subType":"userApprovalTask","name":"review","displayName":"Review",
              "config":{"assignees":{"candidates":[%s]},"approvalThreshold":1,"rejectionThreshold":1},
              "inputNamespaceMap":{"relatedEntity":"global"},"output":["updatedBy"]},
            %s,
            %s,
            {"type":"endEvent","subType":"endEvent","name":"end","displayName":"End"}],
          "edges":[{"from":"start","to":"inReview"},{"from":"inReview","to":"review"},
            {"from":"review","to":"accept","condition":"approve"},
            {"from":"review","to":"undo","condition":"reject"},
            {"from":"accept","to":"end"},{"from":"undo","to":"end"}],
          "config":{"storeStageStatus":false}}
        """
            .formatted(
                "preview_workflow_" + ns.shortPrefix(),
                entityType,
                JsonUtils.pojoToJson(Map.of(entityType, scope)),
                JsonUtils.pojoToJson(triggeringBots),
                statusNode("inReview", "In Review", "global"),
                JsonUtils.pojoToJson(SharedEntities.get().USER1_REF),
                statusNode("accept", "Approved", "review"),
                rejectNode);
    return SdkClients.adminClient()
        .workflowDefinitions()
        .create(JsonUtils.readValue(definition, CreateWorkflowDefinition.class));
  }

  private record TriggeringBot(String name, OpenMetadataClient client) {
    static TriggeringBot create(TestNamespace ns, String suffix) {
      String userName = "prevbot%s%s".formatted(suffix, ns.shortPrefix());
      User user =
          SdkClients.adminClient()
              .users()
              .create(
                  new CreateUser()
                      .withName(userName)
                      .withEmail("%s@test.com".formatted(userName))
                      .withDescription("Admin-created bot for approval preview tests")
                      .withIsBot(true)
                      .withIsAdmin(true)
                      .withAuthenticationMechanism(
                          new AuthenticationMechanism()
                              .withAuthType(AuthenticationMechanism.AuthType.JWT)
                              .withConfig(
                                  new JWTAuthMechanism()
                                      .withJWTTokenExpiry(JWTTokenExpiry.Unlimited))));
      String botName = ns.prefix("prevbot_" + suffix);
      ns.trackRoot(
          Entity.BOT,
          SdkClients.adminClient()
              .bots()
              .create(
                  new CreateBot()
                      .withName(botName)
                      .withDescription("Admin-created bot listed in triggeringBots")
                      .withBotUser(user.getName())));
      ns.trackRoot(Entity.USER, user);
      OpenMetadataConfig config =
          OpenMetadataConfig.builder()
              .serverUrl(SdkClients.baseUrl())
              .accessToken(generateBotToken(user))
              .build();
      return new TriggeringBot(botName, new OpenMetadataClient(config));
    }
  }

  private static String statusNode(String name, String status, String actorNamespace) {
    return """
        {"type":"automatedTask","subType":"setEntityAttributeTask","name":"%s","displayName":"%s",
          "config":{"fieldName":"status","fieldValue":"%s"},
          "inputNamespaceMap":{"relatedEntity":"global","updatedBy":"%s"}}
        """
        .formatted(name, status, status, actorNamespace);
  }

  private static void awaitWorkflowDeployment(WorkflowDefinition workflow) {
    await("deployment of " + workflow.getName())
        .atMost(TIMEOUT)
        .until(
            () ->
                Boolean.TRUE.equals(
                    SdkClients.adminClient()
                        .workflowDefinitions()
                        .get(workflow.getId().toString(), "deployed")
                        .getDeployed()));
  }

  private static void deleteWorkflow(WorkflowDefinition workflow) {
    SdkClients.adminClient()
        .workflowDefinitions()
        .delete(workflow.getId().toString(), Map.of("hardDelete", "true", "recursive", "true"));
  }

  private static void addSynonym(OpenMetadataClient client, GlossaryTerm term, String synonym)
      throws Exception {
    client
        .glossaryTerms()
        .patch(
            term.getId().toString(),
            MAPPER.readTree(
                "[{\"op\":\"add\",\"path\":\"/%s\",\"value\":[\"%s\"]}]"
                    .formatted(SYNONYMS, synonym)));
  }

  // The shared steward client only mints a token, so the account is created here.
  private static OpenMetadataClient stewardClient(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    String name = "preview_steward_" + UUID.randomUUID().toString().substring(0, 8);
    CreateUser createUser =
        new CreateUser()
            .withName(name)
            .withEmail(name + "@test.om.org")
            .withRoles(List.of(admin.roles().getByName("DataSteward").getId()));
    User steward = ns.trackRoot(Entity.USER, admin.users().create(createUser));
    return SdkClients.createClient(
        steward.getName(), steward.getEmail(), new String[] {"DataSteward"});
  }

  private static void awaitFinishedRuns(GlossaryTerm term, int runs) {
    await(runs + " finished approval runs on " + term.getFullyQualifiedName())
        .atMost(TIMEOUT)
        .pollInterval(POLL_INTERVAL)
        .ignoreExceptions()
        .untilAsserted(() -> assertEquals(Collections.nCopies(runs, FINISHED), runStatuses(term)));
  }

  private static List<String> runStatuses(GlossaryTerm term) throws Exception {
    long now = System.currentTimeMillis();
    RequestOptions options =
        RequestOptions.builder()
            .queryParam(
                "entityLink",
                "<#E::%s::%s>".formatted(Entity.GLOSSARY_TERM, term.getFullyQualifiedName()))
            .queryParam("workflowDefinitionName", GLOSSARY_WORKFLOW)
            .queryParam("startTs", String.valueOf(now - Duration.ofHours(1).toMillis()))
            .queryParam("endTs", String.valueOf(now + Duration.ofHours(1).toMillis()))
            .queryParam("limit", "50")
            .build();
    String response =
        SdkClients.adminClient()
            .getHttpClient()
            .executeForString(HttpMethod.GET, "/v1/governance/workflowInstances", null, options);
    List<String> statuses = new ArrayList<>();
    for (JsonNode instance : MAPPER.readTree(response).path("data")) {
      statuses.add(instance.path("status").asText());
    }
    return statuses;
  }

  // The workflow sets the status to In Review before the approval task exists. The task still shows
  // the edit that started it, and each later edit joins the same preview.
  @Test
  @ResourceLock(CUSTOM_WORKFLOW_LOCK)
  void test_approvalPreviewShowsTheChainOfEditsNotTheWorkflowsStatusWrite(TestNamespace ns)
      throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    Table table = untouchedTable(ns, "chain");
    WorkflowDefinition workflow = deployInReviewThenApproveWorkflow(ns, table);
    try {
      admin.tables().patch(table.getId(), MAPPER.readTree(tagAddPatch("PersonalData.Personal")));
      awaitTablePreview(workflow, table, Set.of("tags"));

      admin
          .tables()
          .patch(
              table.getId(),
              MAPPER.readTree(
                  "[{\"op\":\"add\",\"path\":\"/description\",\"value\":\"edited description\"}]"));
      awaitTablePreview(workflow, table, Set.of("tags", "description"));
    } finally {
      deleteWorkflow(workflow);
    }
  }

  // Edits taken back within the cycle cancel out of the preview: an added tag removed again leaves
  // no chip, and only the net change from the start of the cycle remains.
  @Test
  @ResourceLock(CUSTOM_WORKFLOW_LOCK)
  void test_approvalPreviewShowsTheNetOfEditsTakenBackWithinTheCycle(TestNamespace ns)
      throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    Table table = untouchedTable(ns, "net");
    WorkflowDefinition workflow = deployInReviewThenApproveWorkflow(ns, table);
    try {
      admin.tables().patch(table.getId(), MAPPER.readTree(tagAddPatch("PersonalData.Personal")));
      awaitTagsPreview(workflow, table, List.of("PersonalData.Personal"), List.of());
      removeTag(admin, table, "PII.Sensitive");
      awaitTagsPreview(workflow, table, List.of("PersonalData.Personal"), List.of("PII.Sensitive"));
      removeTag(admin, table, "PersonalData.Personal");
      awaitTagsPreview(workflow, table, List.of(), List.of("PII.Sensitive"));
    } finally {
      deleteWorkflow(workflow);
    }
  }

  // A table created with one tag and never edited since, so it carries no change description.
  private static Table untouchedTable(TestNamespace ns, String name) {
    OpenMetadataClient admin = SdkClients.adminClient();
    var service = DatabaseServiceTestFactory.createPostgres(ns);
    var schema = DatabaseSchemaTestFactory.createSimple(ns, service);
    return admin
        .tables()
        .create(
            new CreateTable()
                .withName(name + "_table")
                .withDatabaseSchema(schema.getFullyQualifiedName())
                .withOwners(List.of(SharedEntities.get().USER2_REF))
                .withTags(
                    List.of(
                        new TagLabel()
                            .withTagFQN("PII.Sensitive")
                            .withSource(TagLabel.TagSource.CLASSIFICATION)
                            .withLabelType(TagLabel.LabelType.MANUAL)
                            .withState(TagLabel.State.CONFIRMED)))
                .withColumns(
                    List.of(new Column().withName("id").withDataType(ColumnDataType.INT))));
  }

  // Updated tables whose tags or description change go to their reviewers and owners for
  // approval, after the workflow sets their status to In Review; the filter leaves every other
  // table out.
  private static WorkflowDefinition deployInReviewThenApproveWorkflow(
      TestNamespace ns, Table table) {
    String definition =
        """
        {
          "name": "inReviewChain%s",
          "displayName": "In Review Then Approve",
          "description": "Sets In Review, then asks for approval of tag and description edits",
          "config": {"storeStageStatus": true},
          "trigger": {
            "type": "eventBasedEntity",
            "config": {
              "entityTypes": ["table"],
              "events": ["Updated"],
              "include": ["tags", "description"],
              "exclude": [],
              "filter": %s
            },
            "output": ["relatedEntity", "updatedBy"]
          },
          "nodes": [
            {"type": "startEvent", "subType": "startEvent", "name": "Start"},
            {"type": "userTask", "subType": "userApprovalTask", "name": "Approve",
             "config": {"assignees": {"addReviewers": true, "addOwners": true, "candidates": []},
                        "approvalThreshold": 1, "rejectionThreshold": 1},
             "inputNamespaceMap": {"relatedEntity": "global"}},
            {"type": "endEvent", "subType": "endEvent", "name": "ApprovedEnd"},
            {"type": "endEvent", "subType": "endEvent", "name": "RejectedEnd"},
            {"type": "automatedTask", "subType": "setEntityAttributeTask", "name": "SetInReview",
             "config": {"fieldName": "entityStatus", "fieldValue": "In Review"},
             "inputNamespaceMap": {"relatedEntity": "global", "updatedBy": "global"}}
          ],
          "edges": [
            {"from": "Start", "to": "SetInReview"},
            {"from": "SetInReview", "to": "Approve"},
            {"from": "Approve", "to": "ApprovedEnd", "condition": "approve"},
            {"from": "Approve", "to": "RejectedEnd", "condition": "reject"}
          ]
        }
        """
            .formatted(
                ns.shortPrefix(),
                JsonUtils.pojoToJson(
                    Map.of(
                        Entity.TABLE,
                        "{\"!=\":[{\"var\":\"fullyQualifiedName\"},\"%s\"]}"
                            .formatted(table.getFullyQualifiedName()))));
    WorkflowDefinition workflow =
        SdkClients.adminClient()
            .workflowDefinitions()
            .create(JsonUtils.readValue(definition, CreateWorkflowDefinition.class));
    awaitWorkflowDeployment(workflow);
    return workflow;
  }

  private static String tagAddPatch(String tagFqn) {
    return """
        [{"op":"add","path":"/tags/0","value":{"tagFQN":"%s","source":"Classification",
          "labelType":"Manual","state":"Confirmed"}}]
        """
        .formatted(tagFqn);
  }

  // Only this test's workflow: another workflow may open approvals on the same table.
  private static List<Task> workflowTasks(WorkflowDefinition workflow, Table table) {
    return openApprovals(table.getFullyQualifiedName()).stream()
        .filter(task -> workflow.getId().equals(task.getWorkflowDefinitionId()))
        .toList();
  }

  private static void awaitTablePreview(
      WorkflowDefinition workflow, Table table, Set<String> fields) {
    await("approval preview of " + table.getName() + " to list " + fields)
        .atMost(TIMEOUT)
        .pollInterval(POLL_INTERVAL)
        .untilAsserted(
            () -> {
              List<Task> open = workflowTasks(workflow, table);
              assertEquals(1, open.size());
              assertEquals(fields, previewedFields(open.getFirst()));
            });
  }

  // Each edit is awaited before the next, as a user editing in the UI waits for the page.
  private static void awaitTagsPreview(
      WorkflowDefinition workflow, Table table, List<String> added, List<String> removed) {
    await("tags preview of " + table.getName() + " to add " + added + " and remove " + removed)
        .atMost(TIMEOUT)
        .pollInterval(POLL_INTERVAL)
        .untilAsserted(
            () -> {
              List<Task> open = workflowTasks(workflow, table);
              assertEquals(1, open.size());
              Map<String, Object> tags = previewOf(open.getFirst(), "tags");
              assertEquals(added, tags.get("added"));
              assertEquals(removed, tags.get("removed"));
            });
  }

  private static void removeTag(OpenMetadataClient admin, Table table, String tagFqn)
      throws Exception {
    List<String> tags =
        listOrEmpty(admin.tables().get(table.getId().toString(), "tags").getTags()).stream()
            .map(TagLabel::getTagFQN)
            .toList();
    admin
        .tables()
        .patch(
            table.getId(),
            MAPPER.readTree(
                "[{\"op\":\"remove\",\"path\":\"/tags/%d\"}]".formatted(tags.indexOf(tagFqn))));
  }

  private static Map<String, Object> previewOf(Task task, String field) {
    Object preview =
        JsonUtils.getMap(task.getPayload()).get(ChangePreviewUtils.PROPOSED_CHANGES_KEY);
    return JsonUtils.getMap(JsonUtils.getMap(preview).get(field));
  }

  private static Set<String> previewedFields(Task task) {
    Object preview =
        task.getPayload() == null
            ? null
            : JsonUtils.getMap(task.getPayload()).get(ChangePreviewUtils.PROPOSED_CHANGES_KEY);
    return preview == null ? Set.of() : JsonUtils.getMap(preview).keySet();
  }
}
