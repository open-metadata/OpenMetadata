package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.tests.GlossaryTermPropertyFixtures.op;
import static org.openmetadata.it.tests.GlossaryTermPropertyFixtures.patchDocument;
import static org.openmetadata.it.tests.GlossaryTermPropertyFixtures.regulatoryScope;
import static org.openmetadata.it.tests.GlossaryTermPropertyFixtures.removeOp;
import static org.openmetadata.it.tests.GlossaryTermPropertyFixtures.stored;
import static org.openmetadata.it.tests.GlossaryTermPropertyFixtures.term;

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
import org.openmetadata.schema.api.tasks.ResolveTask;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.TaskEntityStatus;
import org.openmetadata.schema.type.TaskResolutionType;
import org.openmetadata.sdk.exceptions.ConflictException;
import org.openmetadata.service.Entity;

/**
 * A term that loses a value because its property was deleted was not edited, so the default
 * approval workflow leaves it approved. The workflow reviews edits of the term itself.
 */
@ExtendWith(TestNamespaceExtension.class)
@Execution(ExecutionMode.CONCURRENT)
class GlossaryTermPropertyPurgeWorkflowIT {
  private static final Duration WORKFLOW_TIMEOUT = Duration.ofMinutes(3);
  private static final Duration POLL_INTERVAL = Duration.ofSeconds(2);
  private static final String SCOPE = "regulatoryScope";

  @Test
  void deletingAPropertyLeavesAnApprovedTermThatHeldAValueApproved(TestNamespace ns) {
    Glossary glossary = reviewedGlossaryDeclaringScope(ns);
    GlossaryTerm holder = approved(term(glossary, null, "Customer", null, scopeGdpr()));
    GlossaryTerm witness = approved(term(glossary, null, "Supplier", null, null));

    SdkClients.adminClient()
        .glossaries()
        .patch(glossary.getId().toString(), patchDocument(removeOp("/propertyDefinitions/0")));
    assertNull(stored(holder.getId()).getPropertyValues());
    // The consumer reads events in order, so the witness's task proves the removal was read first.
    SdkClients.adminClient()
        .glossaryTerms()
        .patch(
            witness.getId().toString(),
            patchDocument(op("replace", "/description", "\"A sharper definition\"")));
    awaitOpenTask(witness);

    assertEquals(EntityStatus.APPROVED, status(holder));
    assertTrue(openTasks(holder).isEmpty(), "no approval was opened for the removal");
  }

  private static Glossary reviewedGlossaryDeclaringScope(TestNamespace ns) {
    CreateGlossary create =
        new CreateGlossary()
            .withName(ns.shortPrefix("purgeflow"))
            .withDescription("Glossary whose terms a reviewer approves")
            .withReviewers(List.of(SharedEntities.get().USER1_REF))
            .withPropertyDefinitions(List.of(regulatoryScope().withInheritable(null)));
    return ns.trackRoot(Entity.GLOSSARY, SdkClients.adminClient().glossaries().create(create));
  }

  private static Map<String, List<String>> scopeGdpr() {
    return Map.of(SCOPE, List.of("GDPR"));
  }

  private static GlossaryTerm approved(GlossaryTerm created) {
    Task task = awaitOpenTask(created);
    ResolveTask resolution =
        new ResolveTask()
            .withResolutionType(TaskResolutionType.Approved)
            .withComment("Approved before its property is deleted");
    // The task row commits before the workflow creates its runtime task, so an early resolution
    // can be told to retry.
    Awaitility.await("resolution of " + task.getId())
        .atMost(WORKFLOW_TIMEOUT)
        .pollInterval(POLL_INTERVAL)
        .ignoreException(ConflictException.class)
        .until(
            () -> {
              SdkClients.user1Client().tasks().resolve(task.getId().toString(), resolution);
              return true;
            });
    Awaitility.await(created.getName() + " is approved")
        .atMost(WORKFLOW_TIMEOUT)
        .pollInterval(POLL_INTERVAL)
        .until(() -> status(created) == EntityStatus.APPROVED && openTasks(created).isEmpty());
    return created;
  }

  private static Task awaitOpenTask(GlossaryTerm term) {
    return Awaitility.await("open approval task for " + term.getFullyQualifiedName())
        .atMost(WORKFLOW_TIMEOUT)
        .pollInterval(POLL_INTERVAL)
        .ignoreExceptions()
        .until(() -> openTasks(term), tasks -> !tasks.isEmpty())
        .getFirst();
  }

  private static List<Task> openTasks(GlossaryTerm term) {
    Map<String, String> filters =
        Map.of(
            "limit",
            "100",
            "status",
            TaskEntityStatus.Open.value(),
            "aboutEntityIds",
            term.getId().toString());
    return SdkClients.adminClient().tasks().listWithFilters(filters).getData();
  }

  private static EntityStatus status(GlossaryTerm term) {
    return SdkClients.adminClient().glossaryTerms().get(term.getId().toString()).getEntityStatus();
  }
}
