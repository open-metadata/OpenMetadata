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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.util.OntologyChangeSetTestSupport.applyOntologyChangeSet;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.util.BackgroundJobRows;
import org.openmetadata.it.util.NamespaceCleanup;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateGlossary;
import org.openmetadata.schema.api.data.OntologyBulkExecutionMode;
import org.openmetadata.schema.api.data.OntologyBulkJob;
import org.openmetadata.schema.api.data.OntologyBulkJobArguments;
import org.openmetadata.schema.api.data.OntologyBulkJobList;
import org.openmetadata.schema.api.data.OntologyBulkJobStatus;
import org.openmetadata.schema.api.data.OntologyBulkOperation;
import org.openmetadata.schema.api.data.OntologyBulkRequest;
import org.openmetadata.schema.api.data.OntologyBulkResultArtifact;
import org.openmetadata.schema.api.data.OntologyBulkSubmission;
import org.openmetadata.schema.api.data.OntologyBulkTemplate;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.data.OntologyChangeSet;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.jobs.BackgroundJob;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.OntologyChangeSetState;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.ForbiddenException;
import org.openmetadata.sdk.exceptions.RateLimitException;
import org.openmetadata.service.Entity;
import org.openmetadata.service.csv.CsvAsyncJobManager;
import org.openmetadata.service.jobs.BackgroundJobTypes;
import org.openmetadata.service.jobs.JobDAO;
import org.openmetadata.service.ontology.OntologyBulkJobManager;

@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
public class OntologyBulkIT {
  private static final int BACKGROUND_ROW_COUNT = 501;
  private static final int MAXIMUM_JOB_LIST_SIZE = 100;

  @AfterEach
  void cleanup(final TestNamespace namespace) {
    NamespaceCleanup.deleteRoots(namespace.drainTrackedRoots());
  }

  @Test
  void validatesAppliesAndQueuesTypedBulkAuthoring(final TestNamespace namespace) {
    final OpenMetadataClient client = SdkClients.adminClient();
    final Glossary glossary = createGlossary(client, namespace);
    assertTemplate(client.ontologyBulk().template());
    assertSynchronousDryRun(client, glossary, namespace);
    assertDraftApplication(client, glossary, namespace);
    assertBackgroundDryRun(client, glossary, namespace);
  }

  private static void assertTemplate(final OntologyBulkTemplate template) {
    assertEquals(OntologyBulkTemplate.MediaType.TEXT_CSV, template.getMediaType());
    assertEquals(500, template.getMaximumSynchronousRows());
    assertEquals(
        List.of("action", "termId", "name", "displayName", "description", "parentId", "iri"),
        template.getHeaders());
  }

  private static void assertSynchronousDryRun(
      final OpenMetadataClient client, final Glossary glossary, final TestNamespace namespace) {
    final UUID termId = stableId(namespace, "dry-run-term");
    final OntologyBulkSubmission submission =
        client
            .ontologyBulk()
            .submit(
                request(glossary, namespace, csv(termId, namespace.prefix("DryRunTerm")), true));

    assertEquals(OntologyBulkExecutionMode.SYNCHRONOUS, submission.getExecutionMode());
    assertEquals(1, submission.getResult().getValidRows());
    assertEquals(1, submission.getResult().getCreateCount());
    assertNull(submission.getResult().getChangeSet());
  }

  private static void assertDraftApplication(
      final OpenMetadataClient client, final Glossary glossary, final TestNamespace namespace) {
    final UUID termId = stableId(namespace, "applied-term");
    final String termName = namespace.prefix("BulkCreatedTerm");
    final OntologyBulkSubmission submission =
        client.ontologyBulk().submit(request(glossary, namespace, csv(termId, termName), false));
    final OntologyChangeSet draft =
        client
            .ontologyChangeSets()
            .get(submission.getResult().getChangeSet().getId().toString(), "operations");
    namespace.trackRoot(Entity.ONTOLOGY_CHANGE_SET, draft);
    final OntologyChangeSet applied =
        applyOntologyChangeSet(client, draft, namespace, "bulkEditor");
    final GlossaryTerm persisted = client.glossaryTerms().get(termId.toString(), "");

    assertEquals(OntologyBulkExecutionMode.SYNCHRONOUS, submission.getExecutionMode());
    assertEquals(OntologyChangeSetState.APPLIED, applied.getState());
    assertEquals(termName, persisted.getName());
    assertEquals(glossary.getId(), persisted.getGlossary().getId());
  }

  private static void assertBackgroundDryRun(
      final OpenMetadataClient client, final Glossary glossary, final TestNamespace namespace) {
    final OntologyBulkRequest request = request(glossary, namespace, largeCsv(namespace), true);
    final OntologyBulkSubmission submission = client.ontologyBulk().submit(request);
    final AtomicReference<OntologyBulkJob> completed = new AtomicReference<>();

    assertEquals(OntologyBulkExecutionMode.BACKGROUND, submission.getExecutionMode());
    await("ontology bulk background dry-run completion")
        .atMost(Duration.ofSeconds(90))
        .pollInterval(Duration.ofMillis(250))
        .untilAsserted(
            () -> {
              final OntologyBulkJob job = client.ontologyBulk().getJob(submission.getJob().getId());
              assertEquals(OntologyBulkJobStatus.COMPLETED, job.getStatus());
              completed.set(job);
            });
    final OntologyBulkResultArtifact artifact =
        client.ontologyBulk().artifact(completed.get().getId());

    assertEquals(BACKGROUND_ROW_COUNT, artifact.getTotalRows());
    assertEquals(BACKGROUND_ROW_COUNT, artifact.getCreateCount());
    assertEquals(0, artifact.getInvalidRows());
    assertNull(artifact.getChangeSet());
    assertTrue(
        client.ontologyBulk().listJobs(20).getJobs().stream()
            .anyMatch(job -> completed.get().getId().equals(job.getId())));
  }

  @Test
  void deniesCrossUserJobAccess(final TestNamespace namespace) {
    final JobOwner jobOwner = jobOwner(namespace, "denies");
    final OpenMetadataClient owner = jobOwner.client();
    final OpenMetadataClient intruder = SdkClients.user1Client();
    final Glossary glossary = ownedGlossary(namespace, "BulkOntology", jobOwner);
    final long jobId = createBackgroundJob(owner, glossary, namespace).getId();

    assertForbidden(() -> intruder.ontologyBulk().getJob(jobId));
    assertForbidden(() -> intruder.ontologyBulk().cancelJob(jobId));
    assertForbidden(() -> intruder.ontologyBulk().artifact(jobId));
  }

  @Test
  void cancelJobRequestsCancellation(final TestNamespace namespace) {
    final JobOwner jobOwner = jobOwner(namespace, "cancel");
    final OpenMetadataClient client = jobOwner.client();
    final Glossary glossary = ownedGlossary(namespace, "BulkOntology", jobOwner);
    // Seed a PENDING job with a future runAt so immediate worker wake-up cannot complete a fast
    // dry-run before cancelJob arrives.
    final OntologyBulkJobArguments arguments =
        new OntologyBulkJobArguments()
            .withRequest(request(glossary, namespace, largeCsv(namespace), true))
            .withGlossary(glossary.getEntityReference());
    final long jobId =
        Entity.getJobDAO()
            .insertTrackedJobInternal(
                BackgroundJobTypes.ONTOLOGY_BULK,
                OntologyBulkJobManager.HANDLER_NAME,
                JsonUtils.pojoToJson(arguments),
                jobOwner.user().getName(),
                System.currentTimeMillis() + Duration.ofHours(1).toMillis(),
                0,
                BACKGROUND_ROW_COUNT,
                "Queued for cancel test");
    try {
      final OntologyBulkJob submitted = client.ontologyBulk().getJob(jobId);
      assertFalse(Boolean.TRUE.equals(submitted.getCancelRequested()));

      final OntologyBulkJob cancelled = client.ontologyBulk().cancelJob(jobId);

      assertEquals(jobId, cancelled.getId());
      assertTrue(Boolean.TRUE.equals(cancelled.getCancelRequested()));
      assertEquals(OntologyBulkJobStatus.CANCELLED, cancelled.getStatus());
    } finally {
      BackgroundJobRows.delete(jobId);
    }
  }

  @Test
  void finishedBackgroundJobDropsItsUploadedCsv(final TestNamespace namespace) {
    final JobOwner jobOwner = jobOwner(namespace, "finished");
    final OpenMetadataClient client = jobOwner.client();
    final Glossary glossary = ownedGlossary(namespace, "BulkOntology", jobOwner);
    final OntologyBulkJob submitted = createBackgroundJob(client, glossary, namespace);
    await("ontology bulk background job completion")
        .atMost(Duration.ofSeconds(90))
        .pollInterval(Duration.ofMillis(250))
        .untilAsserted(
            () ->
                assertEquals(
                    OntologyBulkJobStatus.COMPLETED,
                    client.ontologyBulk().getJob(submitted.getId()).getStatus()));

    assertFalse(
        BackgroundJobRows.storedJobArgs(submitted.getId()).path("request").has("csv"),
        "A finished ontology bulk job must not keep its uploaded CSV in the job row");
    final OntologyBulkJob finished = client.ontologyBulk().getJob(submitted.getId());
    assertEquals(OntologyBulkOperation.CSV_UPSERT, finished.getOperation());
    assertTrue(finished.getDryRun());
    assertEquals(glossary.getId(), finished.getGlossary().getId());
  }

  @Test
  void jobReadsLeaveTheStoredCsvOut(final TestNamespace namespace) {
    final String user = namespace.prefix("ontology-reader");
    final OntologyBulkJobArguments arguments =
        new OntologyBulkJobArguments()
            .withRequest(
                new OntologyBulkRequest()
                    .withGlossaryId(UUID.randomUUID())
                    .withOperation(OntologyBulkOperation.CSV_UPSERT)
                    .withDryRun(true)
                    .withCsv(header()))
            .withGlossary(
                new EntityReference().withId(UUID.randomUUID()).withType(Entity.GLOSSARY));
    final long id =
        BackgroundJobRows.insertRunning(
            BackgroundJobTypes.ONTOLOGY_BULK,
            JsonUtils.pojoToJson(arguments),
            user,
            System.currentTimeMillis());
    try {
      final JobDAO dao = Entity.getJobDAO();
      assertRequestWithoutCsv(dao.listOntologyBulkJobsByUser(user, null, 10).getFirst());
      assertRequestWithoutCsv(dao.findOntologyBulkJobById(id));
      assertTrue(
          BackgroundJobRows.storedJobArgs(id).path("request").has("csv"),
          "Reads must leave the running job's CSV in its row for the worker");
    } finally {
      BackgroundJobRows.delete(id);
    }
  }

  @Test
  void refusesBackgroundJobsPastTheUserLimit(final TestNamespace namespace) {
    final JobOwner jobOwner = jobOwner(namespace, "cap");
    final Glossary glossary = ownedGlossary(namespace, "CappedOntology", jobOwner);
    final int limit = CsvAsyncJobManager.maxActiveJobsPerUser();
    final List<Long> inFlight = new ArrayList<>();
    try {
      for (int i = 0; i < limit; i++) {
        inFlight.add(
            BackgroundJobRows.insertRunning(
                BackgroundJobTypes.ONTOLOGY_BULK,
                "{}",
                jobOwner.user().getName(),
                System.currentTimeMillis()));
      }

      final RateLimitException refused =
          assertThrows(
              RateLimitException.class,
              () ->
                  jobOwner
                      .client()
                      .ontologyBulk()
                      .submit(request(glossary, namespace, largeCsv(namespace), true)));

      assertEquals(429, refused.getStatusCode());
      assertTrue(refused.getMessage().contains("already have " + limit + " ontology bulk jobs"));
    } finally {
      inFlight.forEach(BackgroundJobRows::delete);
    }
  }

  private static void assertRequestWithoutCsv(final BackgroundJob job) {
    final JsonNode request = JsonUtils.valueToTree(job.getJobArgs()).path("request");
    assertFalse(request.has("csv"), "Job reads must not load the stored CSV: " + request);
    assertEquals(OntologyBulkOperation.CSV_UPSERT.value(), request.path("operation").asText());
    assertTrue(request.path("dryRun").asBoolean());
  }

  @Test
  void listJobsIsCallerScopedAndBounded(final TestNamespace namespace) {
    final JobOwner jobOwner = jobOwner(namespace, "callerlist");
    final OpenMetadataClient owner = jobOwner.client();
    final OpenMetadataClient other = SdkClients.user1Client();
    final Glossary glossary = ownedGlossary(namespace, "BulkOntology", jobOwner);
    final long ownedJobId = createBackgroundJob(owner, glossary, namespace).getId();

    assertTrue(containsJob(owner.ontologyBulk().listJobs(100), ownedJobId));
    assertFalse(containsJob(other.ontologyBulk().listJobs(100), ownedJobId));
    assertTrue(owner.ontologyBulk().listJobs(1000).getJobs().size() <= MAXIMUM_JOB_LIST_SIZE);
  }

  @Test
  void listJobsIsGlossaryScoped(final TestNamespace namespace) {
    final JobOwner jobOwner = jobOwner(namespace, "glossarylist");
    final OpenMetadataClient client = jobOwner.client();
    final Glossary glossaryA = ownedGlossary(namespace, "BulkOntologyA", jobOwner);
    final Glossary glossaryB = ownedGlossary(namespace, "BulkOntologyB", jobOwner);
    final long jobA = createBackgroundJob(client, glossaryA, namespace).getId();
    final long jobB = createBackgroundJob(client, glossaryB, namespace).getId();

    final UUID glossaryAId = glossaryA.getId();
    final UUID glossaryBId = glossaryB.getId();

    // Filter by glossary A: only job A is visible
    assertTrue(containsJob(client.ontologyBulk().listJobs(glossaryAId, 100), jobA));
    assertFalse(containsJob(client.ontologyBulk().listJobs(glossaryAId, 100), jobB));

    // Filter by glossary B: only job B is visible
    assertTrue(containsJob(client.ontologyBulk().listJobs(glossaryBId, 100), jobB));
    assertFalse(containsJob(client.ontologyBulk().listJobs(glossaryBId, 100), jobA));

    // No glossary filter: both jobs visible (caller scoped)
    assertTrue(containsJob(client.ontologyBulk().listJobs(100), jobA));
    assertTrue(containsJob(client.ontologyBulk().listJobs(100), jobB));
  }

  private static OntologyBulkJob createBackgroundJob(
      final OpenMetadataClient client, final Glossary glossary, final TestNamespace namespace) {
    final OntologyBulkRequest request = request(glossary, namespace, largeCsv(namespace), true);
    final OntologyBulkSubmission submission = client.ontologyBulk().submit(request);
    assertEquals(OntologyBulkExecutionMode.BACKGROUND, submission.getExecutionMode());
    return submission.getJob();
  }

  private static boolean containsJob(final OntologyBulkJobList jobs, final long jobId) {
    return jobs.getJobs().stream().anyMatch(job -> job.getId() == jobId);
  }

  private static void assertForbidden(final Executable action) {
    final ForbiddenException exception = assertThrows(ForbiddenException.class, action);
    assertEquals(403, exception.getStatusCode());
  }

  // Jobs count against a per-user limit, so tests that leave background jobs queued submit as their
  // own user rather than the shared admin.
  private record JobOwner(User user, OpenMetadataClient client) {}

  private static JobOwner jobOwner(final TestNamespace namespace, final String label) {
    final String userName = ("ontology_" + label + "_" + namespace.shortPrefix()).toLowerCase();
    final String userEmail = userName + "@test.openmetadata.org";
    final User user =
        SdkClients.adminClient()
            .users()
            .create(
                new CreateUser()
                    .withName(userName)
                    .withEmail(userEmail)
                    .withDescription("Ontology bulk job owner"));
    return new JobOwner(
        user, SdkClients.createClient(userName, userEmail, new String[] {"DataConsumer"}));
  }

  private static Glossary ownedGlossary(
      final TestNamespace namespace, final String baseName, final JobOwner owner) {
    final Glossary glossary =
        SdkClients.adminClient()
            .glossaries()
            .create(
                new CreateGlossary()
                    .withName(namespace.prefix(baseName))
                    .withDescription("Typed ontology bulk integration model")
                    .withOwners(List.of(owner.user().getEntityReference())));
    return namespace.trackRoot(Entity.GLOSSARY, glossary);
  }

  private static Glossary createGlossary(
      final OpenMetadataClient client, final TestNamespace namespace) {
    return createGlossary(client, namespace, "BulkOntology");
  }

  private static Glossary createGlossary(
      final OpenMetadataClient client, final TestNamespace namespace, final String baseName) {
    final String name = namespace.prefix(baseName);
    final Glossary glossary =
        client
            .glossaries()
            .create(
                new CreateGlossary()
                    .withName(name)
                    .withDescription("Typed ontology bulk integration model"));
    return namespace.trackRoot(Entity.GLOSSARY, glossary);
  }

  private static OntologyBulkRequest request(
      final Glossary glossary,
      final TestNamespace namespace,
      final String csv,
      final boolean dryRun) {
    return new OntologyBulkRequest()
        .withGlossaryId(glossary.getId())
        .withOperation(OntologyBulkOperation.CSV_UPSERT)
        .withDryRun(dryRun)
        .withCsv(csv)
        .withChangeSetName(namespace.prefix("BulkDraft") + UUID.randomUUID())
        .withChangeSetDisplayName("Ontology bulk draft")
        .withChangeSetDescription("Review typed ontology bulk changes");
  }

  private static String largeCsv(final TestNamespace namespace) {
    final StringBuilder csv = new StringBuilder(header()).append('\n');
    for (int index = 0; index < BACKGROUND_ROW_COUNT; index++) {
      csv.append(row(stableId(namespace, "background-" + index), namespace.prefix("Term" + index)));
    }
    return csv.toString();
  }

  private static String csv(final UUID termId, final String termName) {
    return header() + '\n' + row(termId, termName);
  }

  private static String row(final UUID termId, final String termName) {
    return "CREATE," + termId + ',' + termName + ',' + termName + ",Bulk-created concept,,\n";
  }

  private static String header() {
    return "action,termId,name,displayName,description,parentId,iri";
  }

  private static UUID stableId(final TestNamespace namespace, final String suffix) {
    return UUID.nameUUIDFromBytes(namespace.prefix(suffix).getBytes(StandardCharsets.UTF_8));
  }
}
