package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.awaitility.Awaitility;
import org.flowable.common.engine.api.FlowableException;
import org.flowable.engine.RuntimeService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.openmetadata.it.util.GovernanceWorkflowActions;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateGlossary;
import org.openmetadata.schema.api.data.CreateGlossaryTerm;
import org.openmetadata.schema.api.data.TermReference;
import org.openmetadata.schema.api.tasks.CreateTask;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.entity.type.Style;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.type.TaskCategory;
import org.openmetadata.schema.type.TaskEntityStatus;
import org.openmetadata.schema.type.TaskEntityType;
import org.openmetadata.schema.type.TermRelation;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.models.ListResponse;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.workflows.WorkflowHandler;

/**
 * Glossary term ITs: A term's own fields: owners, reviewers, synonyms, references, language,
 * style, approval tasks, and how edits to them are versioned.
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
public class GlossaryTermFieldsIT extends GlossaryTermITSupport {
  @Test
  void test_glossaryTermWithOwner(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_with_owner"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term with owner")
            .withOwners(List.of(testUser1().getEntityReference()));

    GlossaryTerm term = createEntity(request);
    assertNotNull(term.getOwners());
    assertFalse(term.getOwners().isEmpty());
    assertEquals(testUser1().getId(), term.getOwners().get(0).getId());
  }

  enum StatusWrite {
    DIRECT,
    WORKFLOW_COMMIT,
    WORKFLOW_ROLLBACK
  }

  @ParameterizedTest
  @EnumSource(StatusWrite.class)
  void approvingATermClosesItsWorkflowApprovalTask(StatusWrite writer, TestNamespace ns) {
    Glossary glossary =
        SdkClients.adminClient()
            .glossaries()
            .create(
                new CreateGlossary()
                    .withName(ns.prefix("stage_" + writer))
                    .withDescription("Glossary for a status review"));
    GlossaryTerm term =
        createEntity(
            new CreateGlossaryTerm()
                .withName("reviewed_term")
                .withGlossary(glossary.getFullyQualifiedName())
                .withDescription("Term with a pending status review")
                .withReviewers(List.of(testUser1().getEntityReference())));
    Task review = ChangeRequestITSupport.awaitOpenApprovalTask(term.getFullyQualifiedName());
    assertNotNull(review.getWorkflowInstanceId());
    String runId = review.getWorkflowInstanceId().toString();
    WorkflowHandler workflow = WorkflowHandler.getInstance();
    RuntimeService runtime = workflow.getRuntimeService();
    Awaitility.await()
        .atMost(Duration.ofSeconds(30))
        .until(() -> workflow.hasActiveRuntimeTask(review.getId()));
    assertTrue(runtime.createProcessInstanceQuery().processInstanceBusinessKey(runId).count() > 0);
    assertEquals(EntityStatus.IN_REVIEW, getEntity(term.getId().toString()).getEntityStatus());

    // The deployed glossary workflow owns the stage. Write it outside the task resolution.
    Runnable approve =
        () ->
            GovernanceWorkflowActions.moveToStage(
                Entity.GLOSSARY_TERM, term.getId(), EntityStatus.APPROVED);
    runStatusWrite(writer, workflow, approve);

    Task closed = SdkClients.adminClient().tasks().get(review.getId().toString());
    assertEquals(TaskEntityStatus.Cancelled, closed.getStatus());
    assertEquals("Approved the glossary term", closed.getResolution().getComment());
    assertEquals(EntityStatus.APPROVED, getEntity(term.getId().toString()).getEntityStatus());
    Awaitility.await()
        .atMost(Duration.ofSeconds(10))
        .untilAsserted(
            () ->
                assertEquals(
                    0,
                    runtime
                        .createProcessInstanceQuery()
                        .processInstanceBusinessKey(runId)
                        .count()));
  }

  private static void runStatusWrite(
      StatusWrite writer, WorkflowHandler workflow, Runnable approve) {
    Runnable writeInEngine =
        () ->
            workflow
                .getManagementService()
                .executeCommand(
                    ignored -> {
                      approve.run();
                      if (writer == StatusWrite.WORKFLOW_ROLLBACK) {
                        throw new FlowableException(
                            "Roll back the engine command after the catalog write");
                      }
                      return null;
                    });
    switch (writer) {
      case DIRECT -> approve.run();
      case WORKFLOW_COMMIT -> writeInEngine.run();
      case WORKFLOW_ROLLBACK -> assertThrows(FlowableException.class, writeInEngine::run);
    }
  }

  @Test
  void test_glossaryApprovalTaskRemainsVisibleInGlossaryFeed(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    CreateGlossary glossaryRequest =
        new CreateGlossary()
            .withName(ns.prefix("glossary_task_visibility"))
            .withDescription("Glossary to validate approval task feed consistency")
            .withReviewers(List.of(testUser1().getEntityReference()));
    Glossary glossary = client.glossaries().create(glossaryRequest);

    GlossaryTerm term = null;
    Task approvalTask = null;
    try {
      CreateGlossaryTerm termRequest =
          new CreateGlossaryTerm()
              .withName(ns.prefix("term_task_visibility"))
              .withGlossary(glossary.getFullyQualifiedName())
              .withDescription("Term that should keep an open approval task visible in feed");
      term = client.glossaryTerms().create(termRequest);
      final String termName = term.getName();
      assertEquals(EntityStatus.DRAFT, term.getEntityStatus());

      User assigneeUser = client.users().getByName(testUser1().getName());
      CreateTask createTask =
          new CreateTask()
              .withName(ns.prefix("glossary-approval-task"))
              .withDescription("Please approve glossary term")
              .withAbout(String.format("<#E::glossaryTerm::%s>", term.getFullyQualifiedName()))
              .withCategory(TaskCategory.Approval)
              .withType(TaskEntityType.GlossaryApproval)
              .withAssignees(List.of(assigneeUser.getFullyQualifiedName()));
      approvalTask = client.tasks().create(createTask);
      assertNotNull(approvalTask);

      Awaitility.await("wait for open approval task to appear in glossary feed")
          .atMost(Duration.ofSeconds(60))
          .pollInterval(Duration.ofMillis(250))
          .untilAsserted(
              () ->
                  assertTrue(
                      getOpenGlossaryTaskEntityNames(glossary.getFullyQualifiedName())
                          .contains(termName),
                      "Expected open approval task for created glossary term"));

      Awaitility.await("open approval task should not disappear before reviewer action")
          .during(Duration.ofSeconds(5))
          .atMost(Duration.ofSeconds(20))
          .pollInterval(Duration.ofMillis(500))
          .untilAsserted(
              () ->
                  assertTrue(
                      getOpenGlossaryTaskEntityNames(glossary.getFullyQualifiedName())
                          .contains(termName),
                      "Open approval task disappeared from glossary feed before resolution"));
    } finally {
      if (approvalTask != null) {
        client.tasks().delete(approvalTask.getId().toString(), Map.of("hardDelete", "true"));
      }
      if (term != null) {
        client.glossaryTerms().delete(term.getId().toString(), Map.of("hardDelete", "true"));
      }
      client.glossaries().delete(glossary.getId().toString(), Map.of("hardDelete", "true"));
    }
  }

  private List<String> getOpenGlossaryTaskEntityNames(String glossaryFqn) throws Exception {
    ListResponse<Task> tasks =
        SdkClients.adminClient()
            .tasks()
            .listWithFilters(
                Map.of(
                    "type", TaskEntityType.GlossaryApproval.value(),
                    "statusGroup", "open",
                    "fields", "about",
                    // Tasks about the glossary or any term below it
                    "aboutEntity", glossaryFqn,
                    "limit", "100"));

    return tasks.getData().stream().map(Task::getAbout).map(EntityReference::getName).toList();
  }

  @Test
  void test_glossaryTermWithMultipleSynonyms(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_multi_synonyms"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term with multiple synonyms")
            .withSynonyms(List.of("syn1", "syn2", "syn3", "syn4", "syn5"));

    GlossaryTerm term = createEntity(request);
    assertNotNull(term.getSynonyms());
    assertEquals(5, term.getSynonyms().size());
    assertTrue(term.getSynonyms().containsAll(List.of("syn1", "syn2", "syn3", "syn4", "syn5")));
  }

  @Test
  void test_createGlossaryTermWithReferences(TestNamespace ns) {
    Glossary glossary = getOrCreateGlossary(ns);
    List<TermReference> references =
        List.of(
            new TermReference().withName("Ref1").withEndpoint(URI.create("https://example.com/1")),
            new TermReference().withName("Ref2").withEndpoint(URI.create("https://example.com/2")));

    GlossaryTerm created =
        createEntity(
            new CreateGlossaryTerm()
                .withName(ns.prefix("term_create_refs"))
                .withGlossary(glossary.getFullyQualifiedName())
                .withDescription("Term created with references")
                .withReferences(references));

    assertEquals(references, created.getReferences());
    assertEquals(references, getEntity(created.getId().toString()).getReferences());
  }

  @Test
  void patch_addDeleteReviewers(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    // Create term without reviewers
    CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_reviewers"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term for reviewer patch test");
    GlossaryTerm term = createEntity(request);
    assertTrue(term.getReviewers() == null || term.getReviewers().isEmpty());

    // Add reviewer
    term.setReviewers(List.of(testUser1().getEntityReference()));
    GlossaryTerm updated = patchEntity(term.getId().toString(), term);
    assertNotNull(updated.getReviewers());
    assertEquals(1, updated.getReviewers().size());

    // Add another reviewer: re-fetch first so the patch diff contains only the
    // reviewer change. Adding the first reviewer triggers the async approval
    // workflow which flips entityStatus to IN_REVIEW; patching the stale
    // `updated` object (still APPROVED) would otherwise produce an IN_REVIEW ->
    // APPROVED status diff that checkUpdatedByReviewer rejects because admin is
    // not a reviewer.
    GlossaryTerm fresh1 = SdkClients.adminClient().glossaryTerms().get(updated.getId().toString());
    fresh1.setReviewers(
        List.of(testUser1().getEntityReference(), testUser2().getEntityReference()));
    GlossaryTerm updated2 = patchEntity(fresh1.getId().toString(), fresh1);
    assertNotNull(updated2.getReviewers());
    assertTrue(updated2.getReviewers().size() >= 2);

    // Remove a reviewer: re-fetch to pick up any async entityStatus change from the approval
    // workflow so the patch diff contains only the reviewer removal, not an unintended status
    // change
    GlossaryTerm fresh2 = SdkClients.adminClient().glossaryTerms().get(updated2.getId().toString());
    fresh2.setReviewers(List.of(testUser2().getEntityReference()));
    GlossaryTerm updated3 = patchEntity(fresh2.getId().toString(), fresh2);
    assertNotNull(updated3.getReviewers());
    assertEquals(1, updated3.getReviewers().size());
  }

  @Test
  void patch_addDeleteReferences(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    // Create term without references
    CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_references"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term for reference patch test");
    GlossaryTerm term = createEntity(request);

    // Add reference
    TermReference ref1 =
        new TermReference()
            .withName("reference1")
            .withEndpoint(URI.create("http://reference1.example.com"));
    term.setReferences(List.of(ref1));
    GlossaryTerm updated = patchEntity(term.getId().toString(), term);
    assertNotNull(updated.getReferences());
    assertEquals(1, updated.getReferences().size());

    // Add another reference
    TermReference ref2 =
        new TermReference()
            .withName("reference2")
            .withEndpoint(URI.create("http://reference2.example.com"));
    updated.setReferences(List.of(ref1, ref2));
    GlossaryTerm updated2 = patchEntity(updated.getId().toString(), updated);
    assertNotNull(updated2.getReferences());
    assertEquals(2, updated2.getReferences().size());

    // Remove a reference
    updated2.setReferences(List.of(ref2));
    GlossaryTerm updated3 = patchEntity(updated2.getId().toString(), updated2);
    assertNotNull(updated3.getReferences());
    assertEquals(1, updated3.getReferences().size());
  }

  @Test
  void test_glossaryTermWithLanguage(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    // Create term with unicode characters (e.g., Japanese)
    CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_日本語"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term with Japanese characters");

    GlossaryTerm term = createEntity(request);
    assertNotNull(term);
    assertTrue(term.getName().contains("日本語"));
  }

  @Test
  void test_glossaryTermWithMultipleOwners(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    // Create term with multiple owners
    CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_multi_owners"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term with multiple owners")
            .withOwners(
                List.of(testUser1().getEntityReference(), testUser2().getEntityReference()));

    GlossaryTerm term = createEntity(request);
    assertNotNull(term.getOwners());
    assertEquals(2, term.getOwners().size());
  }

  @Test
  void test_updateGlossaryTermSynonyms(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    // Create term with synonyms
    CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_update_syn"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term for synonym update")
            .withSynonyms(List.of("initial1", "initial2"));

    GlossaryTerm term = createEntity(request);
    assertEquals(2, term.getSynonyms().size());

    // Update synonyms
    term.setSynonyms(List.of("updated1", "updated2", "updated3"));
    GlossaryTerm updated = patchEntity(term.getId().toString(), term);
    assertEquals(3, updated.getSynonyms().size());
    assertTrue(updated.getSynonyms().contains("updated1"));
    assertFalse(updated.getSynonyms().contains("initial1"));
  }

  @Test
  void test_glossaryTermWithEmptyFields(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    // Create minimal term with only required fields (description is required)
    CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_minimal"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Minimal term for testing");

    GlossaryTerm term = createEntity(request);
    assertNotNull(term);
    assertEquals(ns.prefix("term_minimal"), term.getName());
    assertTrue(term.getSynonyms() == null || term.getSynonyms().isEmpty());
    assertTrue(term.getRelatedTerms() == null || term.getRelatedTerms().isEmpty());
  }

  @Test
  void test_glossaryTermReferencesUpdate(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    // Create term
    CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_ref_update"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term for reference update");

    GlossaryTerm term = createEntity(request);

    // Add references
    TermReference ref1 =
        new TermReference().withName("Ref1").withEndpoint(URI.create("https://example1.com"));
    TermReference ref2 =
        new TermReference().withName("Ref2").withEndpoint(URI.create("https://example2.com"));

    term.setReferences(List.of(ref1, ref2));
    GlossaryTerm updated = patchEntity(term.getId().toString(), term);
    assertEquals(2, updated.getReferences().size());

    // Update references - replace with new ones
    TermReference ref3 =
        new TermReference().withName("Ref3").withEndpoint(URI.create("https://example3.com"));
    updated.setReferences(List.of(ref3));
    GlossaryTerm updated2 = patchEntity(updated.getId().toString(), updated);
    assertEquals(1, updated2.getReferences().size());
    assertEquals("Ref3", updated2.getReferences().get(0).getName());
  }

  @Test
  void test_glossaryTermUpdatePreservesRelationships(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    // Create parent and child
    CreateGlossaryTerm parentRequest =
        new CreateGlossaryTerm()
            .withName(ns.prefix("parent_preserve"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Parent");
    GlossaryTerm parent = createEntity(parentRequest);

    CreateGlossaryTerm childRequest =
        new CreateGlossaryTerm()
            .withName(ns.prefix("child_preserve"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withParent(parent.getFullyQualifiedName())
            .withDescription("Child");
    GlossaryTerm child = createEntity(childRequest);

    // Update child's description
    child.setDescription("Updated child description");
    GlossaryTerm updated = patchEntity(child.getId().toString(), child);

    // Verify parent relationship is preserved
    assertNotNull(updated.getParent());
    assertEquals(parent.getId(), updated.getParent().getId());
    assertEquals("Updated child description", updated.getDescription());
  }

  @Test
  void patch_addDeleteStyle(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_style_patch"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term for style patching");
    GlossaryTerm term = createEntity(request);

    Style style = new Style().withColor("#00FF00").withIconURL("http://example.com/icon.png");

    term.setStyle(style);
    GlossaryTerm updated = patchEntity(term.getId().toString(), term);
    assertNotNull(updated.getStyle());
    assertEquals("#00FF00", updated.getStyle().getColor());

    updated.setStyle(null);
    GlossaryTerm updated2 = patchEntity(updated.getId().toString(), updated);
    assertNull(updated2.getStyle());
  }

  @Test
  void get_entityWithDifferentFields_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_fields"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term for fields test")
            .withOwners(List.of(testUser1().getEntityReference()))
            .withReviewers(List.of(testUser2().getEntityReference()));
    GlossaryTerm term = createEntity(request);

    GlossaryTerm withOwners = client.glossaryTerms().get(term.getId().toString(), "owners");
    assertNotNull(withOwners);
    assertNotNull(withOwners.getOwners());

    GlossaryTerm withReviewers = client.glossaryTerms().get(term.getId().toString(), "reviewers");
    assertNotNull(withReviewers);
    assertNotNull(withReviewers.getReviewers());

    GlossaryTerm withTags = client.glossaryTerms().get(term.getId().toString(), "tags");
    assertNotNull(withTags);

    GlossaryTerm withAll =
        client.glossaryTerms().get(term.getId().toString(), "owners,reviewers,tags");
    assertNotNull(withAll);
  }

  /** HTML entities, quotes and non-ASCII text are stored and read back exactly as sent. */
  @Test
  void create_specialAndUnicodeCharactersRoundTrip(TestNamespace ns) {
    Glossary glossary = getOrCreateGlossary(ns);
    String description = "Special chars: &amp; \"quotes\" & apostrophe's, unicode: café naïve 日本語";
    List<String> synonyms = List.of("synonym-1", "synonym_2", "同義語");

    GlossaryTerm created =
        createEntity(
            new CreateGlossaryTerm()
                .withName(ns.prefix("term_special_unicode"))
                .withDisplayName("Special-Term_日本語")
                .withGlossary(glossary.getFullyQualifiedName())
                .withDescription(description)
                .withSynonyms(synonyms));
    GlossaryTerm read = getEntity(created.getId().toString());

    assertEquals(description, read.getDescription());
    assertEquals("Special-Term_日本語", read.getDisplayName());
    assertEquals(synonyms, read.getSynonyms());
  }

  @Test
  void test_glossaryTermSynonymsPreservedOnUpdate(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_syn_preserve"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term with synonyms")
            .withSynonyms(List.of("syn1", "syn2", "syn3"));
    GlossaryTerm term = createEntity(request);
    assertEquals(3, term.getSynonyms().size());

    term.setDescription("Updated description");
    GlossaryTerm updated = patchEntity(term.getId().toString(), term);
    assertNotNull(updated.getSynonyms());
    assertEquals(3, updated.getSynonyms().size());
    assertTrue(updated.getSynonyms().containsAll(List.of("syn1", "syn2", "syn3")));
  }

  @Test
  void patch_synonymsReferencesRelatedTerms_recordedInVersionChangeDescription(TestNamespace ns) {
    Glossary glossary = getOrCreateGlossary(ns);
    GlossaryTerm related =
        createEntity(
            new CreateGlossaryTerm()
                .withName(ns.prefix("version_diff_related"))
                .withGlossary(glossary.getFullyQualifiedName())
                .withDescription("Term the other relates to"));
    GlossaryTerm term =
        createEntity(
            new CreateGlossaryTerm()
                .withName(ns.prefix("version_diff_term"))
                .withGlossary(glossary.getFullyQualifiedName())
                .withDescription("Term whose version records the additions"));

    term.setSynonyms(List.of("s1"));
    term.setReferences(
        List.of(
            new TermReference()
                .withName("reference1")
                .withEndpoint(URI.create("https://example.com"))));
    term.setRelatedTerms(
        List.of(
            new TermRelation()
                .withTerm(related.getEntityReference())
                .withRelationType("relatedTo")));
    GlossaryTerm patched = patchEntity(term.getId().toString(), term);
    GlossaryTerm version = getVersion(term.getId(), patched.getVersion());

    assertEquals(term.getVersion(), version.getChangeDescription().getPreviousVersion());
    Map<String, String> added =
        version.getChangeDescription().getFieldsAdded().stream()
            .collect(
                Collectors.toMap(
                    FieldChange::getName, f -> String.valueOf(f.getNewValue()), (a, b) -> a + b));
    assertTrue(added.get("synonyms").contains("s1"), added.toString());
    assertTrue(added.get("references").contains("reference1"), added.toString());
    assertTrue(added.get("relatedTerms").contains(related.getId().toString()), added.toString());
  }
}
