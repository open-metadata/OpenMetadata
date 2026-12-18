package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.jena.rdf.model.Model;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.SharedResourceLocks;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.InstallNativeOntologyPack;
import org.openmetadata.schema.api.data.OntologyPackInstallJob;
import org.openmetadata.schema.api.data.OntologyPackInstallJobArguments;
import org.openmetadata.schema.api.data.OntologyPackInstallJobStatus;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.jobs.BackgroundJob;
import org.openmetadata.schema.type.OntologyPackModuleInstallation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jobs.BackgroundJobException;
import org.openmetadata.service.jobs.BackgroundJobTypes;
import org.openmetadata.service.ontology.OntologyPackCatalog;
import org.openmetadata.service.ontology.OntologyPackContentLoader;
import org.openmetadata.service.ontology.OntologyPackInstallJobHandler;
import org.openmetadata.service.ontology.OntologyPackInstallJobManager;
import org.openmetadata.service.ontology.OntologyPackInstallations;
import org.openmetadata.service.ontology.OntologyPackModels;
import org.openmetadata.service.rdf.RdfSerializationFormat;
import org.openmetadata.service.rdf.SafeRdfModelParser;

@Execution(ExecutionMode.SAME_THREAD)
@ResourceLock(SharedResourceLocks.NATIVE_ONTOLOGY_IMPORTS)
@ExtendWith(TestNamespaceExtension.class)
public class NativeOntologyPackInstallJobIT extends BaseOntologyApprovalIT {
  /**
   * Deleting an ontology that holds thousands of members while another test deletes its own can
   * make the database pick one delete as a deadlock victim, which rolls it back whole.
   */
  @Override
  @AfterEach
  void cleanup(TestNamespace ns) {
    for (int attempt = 1; ; attempt++) {
      try {
        super.cleanup(ns);
        return;
      } catch (RuntimeException exception) {
        if (attempt == 3) {
          throw exception;
        }
      }
    }
  }

  @Test
  void theWorkerInstallsABundledPackAndInstallingAgainChangesNothing(TestNamespace ns) {
    final Ontology ontology = createOntology(ns);

    final OntologyPackInstallJob first = start(ontology, "sosa-ssn", Set.of("ssn"));
    assertEquals(OntologyPackInstallJobStatus.QUEUED, first.getStatus());
    final OntologyPackInstallJob done = awaitTerminal(ontology, first.getId());

    assertEquals(OntologyPackInstallJobStatus.COMPLETED, done.getStatus());
    assertEquals(done.getTotal(), done.getProgress());
    assertEquals(325, done.getMemberCount());
    assertEquals(325, done.getMembersApplied());
    assertEquals(22, count("/v1/ontologyConcepts?ontology=" + ontology.getFullyQualifiedName()));
    assertEquals(49, count("/v1/ontologyProperties?ontology=" + ontology.getFullyQualifiedName()));
    assertEquals(254, count("/v1/ontologyAxioms?ontologyId=" + ontology.getId()));
    final var installed =
        SdkClients.adminClient().ontologies().get(ontology.getId()).getInstalledPacks();
    assertEquals(1, installed.size());
    assertEquals("sosa-ssn", installed.getFirst().getPackId());
    assertEquals(List.of("sosa", "ssn"), moduleIds(installed.getFirst().getModules()));

    final OntologyPackInstallJob again =
        awaitTerminal(ontology, start(ontology, "sosa-ssn", Set.of("ssn")).getId());
    assertEquals(OntologyPackInstallJobStatus.COMPLETED, again.getStatus());
    assertEquals(0, again.getTotal());
    assertEquals(0, again.getMemberCount());
    assertEquals(22, count("/v1/ontologyConcepts?ontology=" + ontology.getFullyQualifiedName()));
    assertEquals(
        installed.getFirst().getInstalledAt(),
        SdkClients.adminClient()
            .ontologies()
            .get(ontology.getId())
            .getInstalledPacks()
            .getFirst()
            .getInstalledAt());
  }

  @Test
  void aJobIsReadableOnlyThroughItsOwnOntology(TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "jobOwner");
    final Ontology other = createOntology(ns, "jobStranger");
    final OntologyPackInstallJob job = start(ontology, "sosa-ssn", Set.of("sosa"));

    assertThrows(OpenMetadataException.class, () -> get(other, job.getId()));
    assertEquals(job.getId(), get(ontology, job.getId()).getId());
    awaitTerminal(ontology, job.getId());
  }

  @Test
  void startingTheSameInstallWhileOneIsActiveJoinsItAndADifferentOneIsRefused(TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "joinOwner");
    final long held = queuedJob(ontology, "sosa-ssn", Set.of("ssn"));

    assertEquals(held, start(ontology, "sosa-ssn", Set.of("ssn")).getId());
    assertThrows(OpenMetadataException.class, () -> start(ontology, "sosa-ssn", Set.of("sosa")));
  }

  @Test
  void installingAgainResumesFromWhatALostJobAlreadyApplied(TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "resumed");
    final AtomicInteger applied = new AtomicInteger();
    final var failingHandler =
        OntologyPackInstallJobHandler.create(
            realModels(),
            50,
            real ->
                request -> {
                  if (applied.get() == 2) {
                    throw new IllegalStateException("simulated failure before slice 3");
                  }
                  real.apply(request);
                  applied.incrementAndGet();
                });

    final long lost = queuedJob(ontology, "sosa-ssn", Set.of("ssn"));
    assertThrows(BackgroundJobException.class, () -> failingHandler.runJob(job(lost)));

    assertEquals(
        BackgroundJob.Status.FAILED,
        Entity.getJobDAO().fetchJobById(lost).orElseThrow().getStatus());
    assertEquals(2, applied.get());
    assertEquals(22, count("/v1/ontologyConcepts?ontology=" + ontology.getFullyQualifiedName()));
    assertEquals(29, count("/v1/ontologyAxioms?ontologyId=" + ontology.getId()));
    assertEquals(
        0, SdkClients.adminClient().ontologies().get(ontology.getId()).getInstalledPacks().size());

    final long resumed = queuedJob(ontology, "sosa-ssn", Set.of("ssn"));
    OntologyPackInstallJobHandler.create(realModels(), 50, real -> real).runJob(job(resumed));

    final OntologyPackInstallJob job = manager().get(resumed);
    assertEquals(OntologyPackInstallJobStatus.COMPLETED, job.getStatus());
    assertEquals(225, job.getMemberCount());
    assertEquals(22, count("/v1/ontologyConcepts?ontology=" + ontology.getFullyQualifiedName()));
    assertEquals(254, count("/v1/ontologyAxioms?ontologyId=" + ontology.getId()));
    assertEquals(
        1, SdkClients.adminClient().ontologies().get(ontology.getId()).getInstalledPacks().size());

    final long rerun = queuedJob(ontology, "sosa-ssn", Set.of("ssn"));
    OntologyPackInstallJobHandler.create(realModels(), 50, real -> real).runJob(job(rerun));
    assertEquals(0, manager().get(rerun).getMemberCount());
  }

  @Test
  void definitionsThatNameEachOtherInstallAcrossSliceBoundaries(TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "references");
    final Model model =
        new SafeRdfModelParser()
            .parse(
                """
                @prefix ex: <https://example.org/refs/> .
                @prefix owl: <http://www.w3.org/2002/07/owl#> .
                @prefix dct: <http://purl.org/dc/terms/> .
                @prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
                ex:K1 a owl:Class ; rdfs:label "K1" ; dct:isReplacedBy ex:K2 .
                ex:K2 a owl:Class ; rdfs:label "K2" ; dct:isReplacedBy ex:K3 .
                ex:K3 a owl:Class ; rdfs:label "K3" ; dct:isReplacedBy ex:K4 .
                ex:K4 a owl:Class ; rdfs:label "K4" ; dct:isReplacedBy ex:K5 .
                ex:K5 a owl:Class ; rdfs:label "K5" .
                ex:pA a owl:ObjectProperty ; rdfs:label "pA" ; dct:isReplacedBy ex:pE .
                ex:pB a owl:ObjectProperty ; rdfs:label "pB" ; owl:inverseOf ex:pC .
                ex:pC a owl:ObjectProperty ; rdfs:label "pC" ; owl:inverseOf ex:pB .
                ex:pD a owl:ObjectProperty ; rdfs:label "pD" ; dct:isReplacedBy ex:pE .
                ex:pE a owl:ObjectProperty ; rdfs:label "pE" .
                """,
                RdfSerializationFormat.TURTLE);
    final var handler = OntologyPackInstallJobHandler.create(modules -> model, 2, real -> real);

    final long id = queuedJob(ontology, "sosa-ssn", Set.of("sosa"));
    handler.runJob(job(id));

    final OntologyPackInstallJob done = manager().get(id);
    assertEquals(OntologyPackInstallJobStatus.COMPLETED, done.getStatus());
    assertEquals(10, done.getMemberCount());
    assertEquals(6, done.getTotal());
    assertEquals(5, count("/v1/ontologyConcepts?ontology=" + ontology.getFullyQualifiedName()));
    assertEquals(5, count("/v1/ontologyProperties?ontology=" + ontology.getFullyQualifiedName()));
  }

  @Test
  void concurrentStartsOfOneInstallQueueExactlyOneJob(TestNamespace ns) throws Exception {
    final Ontology ontology = createOntology(ns, "racing");
    final int starters = 8;
    final CountDownLatch go = new CountDownLatch(1);
    final ExecutorService pool = Executors.newFixedThreadPool(starters);
    try {
      final List<Future<Long>> started = new ArrayList<>();
      for (int i = 0; i < starters; i++) {
        started.add(
            pool.submit(
                () -> {
                  go.await();
                  return manager()
                      .start(
                          OntologyPackCatalog.bundled(),
                          ontology.getId(),
                          "sosa-ssn",
                          Set.of("sosa"),
                          "admin")
                      .getId();
                }));
      }
      go.countDown();
      final Set<Long> ids = new HashSet<>();
      for (final Future<Long> future : started) {
        ids.add(future.get(60, TimeUnit.SECONDS));
      }
      assertEquals(1, ids.size());
      awaitTerminal(ontology, ids.iterator().next());
    } finally {
      pool.shutdownNow();
    }
  }

  private static OntologyPackInstallJobHandler.ModelSource realModels() {
    return new OntologyPackModels(
        new OntologyPackContentLoader(OntologyPackCatalog.class.getClassLoader()));
  }

  private static OntologyPackInstallJobManager manager() {
    return new OntologyPackInstallJobManager(Entity.getJobDAO(), Clock.systemUTC());
  }

  /** Queued an hour ahead so the server's own worker leaves it for the test to run. */
  private static long queuedJob(
      final Ontology ontology, final String packId, final Set<String> moduleIds) {
    return queuedJob(OntologyPackCatalog.bundled(), ontology, packId, moduleIds);
  }

  private static long queuedJob(
      final OntologyPackCatalog catalog,
      final Ontology ontology,
      final String packId,
      final Set<String> moduleIds) {
    final var manifest = catalog.require(packId);
    final var modules = catalog.select(manifest, moduleIds);
    final var source = OntologyPackInstallations.sourcePack(manifest, modules);
    final var arguments =
        new OntologyPackInstallJobArguments()
            .withOntologyId(ontology.getId())
            .withPackId(source.getPackId())
            .withVersion(source.getVersion())
            .withModuleIds(source.getModuleIds())
            .withPackDigest(OntologyPackInstallations.packDigest(source, modules));
    return Entity.getJobDAO()
        .insertTrackedJobInternal(
            BackgroundJobTypes.ONTOLOGY_PACK_INSTALL,
            OntologyPackInstallJobManager.HANDLER_NAME,
            JsonUtils.pojoToJson(arguments),
            "admin",
            System.currentTimeMillis() + Duration.ofHours(1).toMillis(),
            0,
            0,
            "queued by test");
  }

  private static BackgroundJob job(final long id) {
    return Entity.getJobDAO().fetchJobById(id).orElseThrow();
  }

  private static OntologyPackInstallJob start(
      final Ontology ontology, final String packId, final Set<String> moduleIds) {
    return SdkClients.adminClient()
        .getHttpClient()
        .execute(
            HttpMethod.POST,
            "/v1/ontologies/" + ontology.getId() + "/library/" + packId + "/install",
            new InstallNativeOntologyPack().withModuleIds(moduleIds),
            OntologyPackInstallJob.class);
  }

  private static OntologyPackInstallJob get(final Ontology ontology, final long jobId) {
    return SdkClients.adminClient()
        .getHttpClient()
        .execute(
            HttpMethod.GET,
            "/v1/ontologies/" + ontology.getId() + "/library/jobs/" + jobId,
            null,
            OntologyPackInstallJob.class);
  }

  private static OntologyPackInstallJob awaitTerminal(final Ontology ontology, final long jobId) {
    Awaitility.await()
        .atMost(Duration.ofSeconds(90))
        .pollInterval(Duration.ofMillis(500))
        .until(() -> isTerminal(get(ontology, jobId)));
    return get(ontology, jobId);
  }

  private static boolean isTerminal(final OntologyPackInstallJob job) {
    return Set.of(
            OntologyPackInstallJobStatus.COMPLETED,
            OntologyPackInstallJobStatus.FAILED,
            OntologyPackInstallJobStatus.CANCELLED)
        .contains(job.getStatus());
  }

  private static int count(final String path) {
    final String body =
        SdkClients.adminClient()
            .getHttpClient()
            .executeForString(HttpMethod.GET, path + "&limit=1", null);
    final JsonNode total = JsonUtils.readTree(body).path("paging").path("total");
    assertNotNull(total);
    return total.asInt();
  }

  private static List<String> moduleIds(final List<OntologyPackModuleInstallation> modules) {
    return modules.stream().map(module -> module.getModuleId()).toList();
  }
}
