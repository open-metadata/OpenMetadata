package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.openmetadata.it.tests.ChangeRequestITSupport.awaitWorkflowInstanceOf;
import static org.openmetadata.it.tests.GlossaryTermPropertyFixtures.op;
import static org.openmetadata.it.tests.GlossaryTermPropertyFixtures.patchDocument;
import static org.openmetadata.it.tests.GlossaryTermPropertyFixtures.property;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.bootstrap.SharedEntities;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateGlossary;
import org.openmetadata.schema.api.data.CreateGlossaryTerm;
import org.openmetadata.schema.api.tasks.ResolveTask;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.governance.workflows.WorkflowInstance;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.GlossaryTermPropertyDatatype;
import org.openmetadata.schema.type.TaskEntityStatus;
import org.openmetadata.schema.type.TaskResolutionType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.exceptions.ConflictException;
import org.openmetadata.sdk.exceptions.InvalidRequestException;
import org.openmetadata.service.Entity;

/**
 * A property that becomes required while a draft term waits for approval does not strand the
 * approval: the workflow writes the status as the governance bot and skips only the required-value
 * check, so the term ends Approved and the workflow instance finishes.
 */
@ExtendWith(TestNamespaceExtension.class)
@Execution(ExecutionMode.CONCURRENT)
class GlossaryTermRequiredPropertyApprovalIT {
  private static final Duration WORKFLOW_TIMEOUT = Duration.ofMinutes(3);
  private static final Duration POLL_INTERVAL = Duration.ofSeconds(2);

  @Test
  void approvingADraftTermThatLacksANewRequiredValueApprovesIt(TestNamespace ns) {
    Glossary glossary = reviewedGlossary(ns);
    GlossaryTerm draft = createDraft(glossary);
    Task task = awaitOpenApprovalTask(draft);
    requireDataClass(glossary);

    resolve(task);

    awaitStatus(draft, EntityStatus.APPROVED);
    WorkflowInstance instance =
        awaitWorkflowInstanceOf(task, WorkflowInstance.WorkflowStatus.FINISHED);
    assertEquals(WorkflowInstance.WorkflowStatus.FINISHED, instance.getStatus());
    assertNull(
        SdkClients.adminClient()
            .glossaryTerms()
            .get(draft.getId().toString(), "propertyValues")
            .getPropertyValues());
  }

  @Test
  void aPersonsEditOfTheSameTermsPropertiesStillNeedsTheRequiredValue(TestNamespace ns) {
    Glossary glossary = reviewedGlossary(ns);
    GlossaryTerm draft = createDraft(glossary);
    awaitOpenApprovalTask(draft);
    requireDataClass(glossary);

    assertThrows(
        InvalidRequestException.class,
        () ->
            SdkClients.adminClient()
                .glossaryTerms()
                .patch(
                    draft.getId().toString(),
                    patchDocument(
                        op(
                            "add",
                            "/propertyDefinitions",
                            "[{\"name\":\"note\",\"datatype\":\"string\"}]"))));
  }

  private static Glossary reviewedGlossary(TestNamespace ns) {
    CreateGlossary create =
        new CreateGlossary()
            .withName(ns.shortPrefix("reqapproval"))
            .withDescription("Glossary whose terms a reviewer approves")
            .withReviewers(List.of(SharedEntities.get().USER1_REF));
    return ns.trackRoot(Entity.GLOSSARY, SdkClients.adminClient().glossaries().create(create));
  }

  private static GlossaryTerm createDraft(Glossary glossary) {
    return SdkClients.adminClient()
        .glossaryTerms()
        .create(
            new CreateGlossaryTerm()
                .withName("Draft")
                .withGlossary(glossary.getFullyQualifiedName())
                .withDescription("A business concept waiting for its reviewer"));
  }

  private static void requireDataClass(Glossary glossary) {
    String definitions =
        JsonUtils.pojoToJson(
            List.of(property("dataClass", GlossaryTermPropertyDatatype.STRING).withRequired(true)));
    SdkClients.adminClient()
        .glossaries()
        .patch(
            glossary.getId().toString(),
            patchDocument(op("add", "/propertyDefinitions", definitions)));
  }

  private static Task awaitOpenApprovalTask(GlossaryTerm term) {
    Map<String, String> filters =
        Map.of(
            "limit",
            "100",
            "status",
            TaskEntityStatus.Open.value(),
            "aboutEntityIds",
            term.getId().toString());
    return Awaitility.await("open approval task for " + term.getFullyQualifiedName())
        .atMost(WORKFLOW_TIMEOUT)
        .pollInterval(POLL_INTERVAL)
        .ignoreExceptions()
        .until(
            () -> SdkClients.adminClient().tasks().listWithFilters(filters).getData(),
            tasks -> !tasks.isEmpty())
        .getFirst();
  }

  // The task row commits before the workflow creates its runtime task, so a resolution sent as soon
  // as the task lists can be told to retry.
  private static void resolve(Task task) {
    ResolveTask resolution =
        new ResolveTask()
            .withResolutionType(TaskResolutionType.Approved)
            .withComment("Approved while a required property was added");
    Awaitility.await("resolution of " + task.getId())
        .atMost(WORKFLOW_TIMEOUT)
        .pollInterval(POLL_INTERVAL)
        .ignoreException(ConflictException.class)
        .until(
            () -> {
              SdkClients.user1Client().tasks().resolve(task.getId().toString(), resolution);
              return true;
            });
  }

  private static void awaitStatus(GlossaryTerm term, EntityStatus status) {
    Awaitility.await(term.getName() + " reaches " + status)
        .atMost(WORKFLOW_TIMEOUT)
        .pollInterval(POLL_INTERVAL)
        .until(
            () ->
                SdkClients.adminClient()
                        .glossaryTerms()
                        .get(term.getId().toString())
                        .getEntityStatus()
                    == status);
  }
}
