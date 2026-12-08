package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.InstallNativeOntologyPack;
import org.openmetadata.schema.api.data.OntologyPackInstallJob;
import org.openmetadata.schema.api.data.OntologyPackInstallJobStatus;
import org.openmetadata.schema.api.data.OntologyPackManifest;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.type.OntologyPackModule;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.network.HttpMethod;

/**
 * Every bundled pack's content stores on this database and round-trips: installed through the
 * library job into a fresh ontology, it stores every member it applies, and installing it again
 * applies nothing. Only a real MySQL or Postgres shows the column lengths, collations and stored
 * forms this depends on. {@code BundledOntologyPackImportTest} pins each pack's planned operations
 * in memory on every PR.
 *
 * <p>A {@code PACK_INSTALL} JSON line per pack records sizes and timings, and is appended to
 * {@code -Dontology.packs.report} when set; {@code -Dontology.packs.only=a,b} limits the packs.
 */
@ExtendWith(TestNamespaceExtension.class)
public class BundledPacksRoundTripIT extends BaseOntologyApprovalIT {
  private static final String REPORT_PATH = System.getProperty("ontology.packs.report");
  private static final Duration INSTALL_TIMEOUT = Duration.ofMinutes(20);
  private static final Set<OntologyPackInstallJobStatus> TERMINAL =
      Set.of(
          OntologyPackInstallJobStatus.COMPLETED,
          OntologyPackInstallJobStatus.FAILED,
          OntologyPackInstallJobStatus.CANCELLED);

  /**
   * FIBO plans about 97,000 members, an install of 20 minutes or more on its own, so the lane runs
   * it only when {@code -Dontology.packs.only} names it.
   */
  private static final Set<String> ON_DEMAND_PACKS = Set.of("fibo");

  static Stream<String> packIds() {
    final Set<String> only =
        Stream.of(System.getProperty("ontology.packs.only", "").split(","))
            .filter(id -> !id.isBlank())
            .collect(Collectors.toSet());
    return SdkClients.adminClient().ontologyPacks().list().getPacks().stream()
        .map(OntologyPackManifest::getId)
        .filter(id -> only.isEmpty() ? !ON_DEMAND_PACKS.contains(id) : only.contains(id));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("packIds")
  void aBundledPackStoresEveryMemberAndInstallingAgainChangesNothing(
      final String packId, final TestNamespace ns) {
    final Set<String> moduleIds = moduleIds(packId);
    final Ontology ontology = createLibraryOntology(ns, packId);
    final Map<String, Object> report = new LinkedHashMap<>();
    report.put("pack", packId);
    report.put("db", System.getProperty("databaseType", "unknown"));

    final long started = System.nanoTime();
    final OntologyPackInstallJob done =
        awaitTerminal(ontology, start(ontology, packId, moduleIds).getId());
    report.put("installMs", Duration.ofNanos(System.nanoTime() - started).toMillis());
    report.put("members", done.getMemberCount());
    report.put("slices", done.getTotal());
    assertEquals(OntologyPackInstallJobStatus.COMPLETED, done.getStatus(), done.getError());
    assertEquals(done.getMemberCount(), done.getMembersApplied(), packId + " applied");
    assertEquals(done.getMemberCount(), storedMembers(ontology), packId + " stored members");

    final OntologyPackInstallJob again =
        awaitTerminal(ontology, start(ontology, packId, moduleIds).getId());
    assertEquals(OntologyPackInstallJobStatus.COMPLETED, again.getStatus(), again.getError());
    assertEquals(0, again.getTotal(), packId + " slices on a repeat");
    assertEquals(0, again.getMemberCount(), packId + " members on a repeat");
    assertEquals(
        done.getMemberCount(), storedMembers(ontology), packId + " members after a repeat");
    publish(report);
  }

  private static Set<String> moduleIds(final String packId) {
    return SdkClients.adminClient().ontologyPacks().get(packId).getModules().stream()
        .map(OntologyPackModule::getId)
        .collect(Collectors.toSet());
  }

  private static Ontology createLibraryOntology(final TestNamespace ns, final String packId) {
    return ns.trackRoot(
        "ontology",
        SdkClients.adminClient()
            .ontologies()
            .create(request(ns).withName(ns.prefix(packId)).withReviewers(null)));
  }

  private static int storedMembers(final Ontology ontology) {
    return count("/v1/ontologyConcepts?ontology=" + ontology.getFullyQualifiedName())
        + count("/v1/ontologyProperties?ontology=" + ontology.getFullyQualifiedName())
        + count("/v1/ontologyAxioms?ontologyId=" + ontology.getId());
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
    return Awaitility.await()
        .atMost(INSTALL_TIMEOUT)
        .pollInterval(Duration.ofSeconds(1))
        .until(() -> get(ontology, jobId), job -> TERMINAL.contains(job.getStatus()));
  }

  private static int count(final String path) {
    final String body =
        SdkClients.adminClient()
            .getHttpClient()
            .executeForString(HttpMethod.GET, path + "&limit=1", null);
    return JsonUtils.readTree(body).path("paging").path("total").asInt();
  }

  private static void publish(final Map<String, Object> report) {
    final String line = "PACK_INSTALL " + JsonUtils.pojoToJson(report);
    System.out.println(line);
    if (REPORT_PATH != null) {
      try {
        Files.writeString(
            Path.of(REPORT_PATH),
            line + System.lineSeparator(),
            StandardOpenOption.CREATE,
            StandardOpenOption.APPEND);
      } catch (IOException exception) {
        throw new UncheckedIOException(exception);
      }
    }
  }
}
