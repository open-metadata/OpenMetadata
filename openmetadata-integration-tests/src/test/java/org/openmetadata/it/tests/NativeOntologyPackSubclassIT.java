package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.openmetadata.it.util.OntologyChangeSetTestSupport;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.SharedResourceLocks;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateOntologyChangeSet;
import org.openmetadata.schema.api.data.InstallNativeOntologyPack;
import org.openmetadata.schema.api.data.OntologyPackInstallJob;
import org.openmetadata.schema.api.data.OntologyPackInstallJobStatus;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyAxiom;
import org.openmetadata.schema.entity.data.OntologyChangeSet;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.type.OntologyAxiomType;
import org.openmetadata.schema.type.OntologyChangeOperation;
import org.openmetadata.schema.type.OntologyChangeOperationState;
import org.openmetadata.schema.type.OntologyChangeOperationType;
import org.openmetadata.schema.type.OntologyChangeSetState;
import org.openmetadata.schema.type.OntologyConceptType;
import org.openmetadata.schema.type.OntologyExpression;
import org.openmetadata.schema.type.OntologyExpressionKind;
import org.openmetadata.schema.type.RelationProvenance;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.models.ListParams;
import org.openmetadata.sdk.network.HttpMethod;

/**
 * A person's class may be a kind of a class a library pack installed into the same ontology, and
 * may not be a kind of a class that only another ontology declares. The pack installs through the
 * library install job, as the Library does, and its classes are named after the pack.
 *
 * <p>It installs the small {@code sosa-ssn} pack, which is enough to show both rules. Pack installs
 * and the hard deletes that clean them up deadlock one another on MySQL when they overlap, so it
 * takes the lock the other native-ontology import classes take.
 */
@ResourceLock(SharedResourceLocks.NATIVE_ONTOLOGY_IMPORTS)
@ExtendWith(TestNamespaceExtension.class)
public class NativeOntologyPackSubclassIT extends BaseOntologyApprovalIT {
  private static final URI SOSA_SENSOR = URI.create("http://www.w3.org/ns/sosa/Sensor");

  @Test
  void aClassMayBeAKindOfAClassThePackInstalledInTheSameOntology(TestNamespace ns) {
    final Ontology ontology = createOntology(ns);
    final OntologyConcept own = declareClass(ontology, "Sensor", iri(ns, "Sensor"));
    installSosaSsn(ontology);
    final OntologyConcept item = concept(ontology, ns.prefix("Item"), iri(ns, "Item"));

    final OntologyChangeSet applied =
        applyDraft(
            ns,
            ontology,
            List.of(upsert(item), upsert(subclassOf(ontology, item, SOSA_SENSOR))),
            "subclass");

    assertEquals(OntologyChangeSetState.APPLIED, applied.getState());
    final var concepts = SdkClients.adminClient().ontologyConcepts();
    final OntologyConcept stored =
        concepts
            .list(
                new ListParams()
                    .setLimit(1000)
                    .setFields("superClasses")
                    .addFilter("ontology", ontology.getFullyQualifiedName()))
            .getData()
            .stream()
            .filter(candidate -> item.getIri().equals(candidate.getIri()))
            .findFirst()
            .orElseThrow();
    assertEquals(List.of(SOSA_SENSOR), stored.getSuperClasses());
    assertEquals(own.getName(), concepts.get(own.getId().toString()).getName());
  }

  @Test
  void aLibraryClassTakesThePackNameSoAPersonsClassKeepsThePlainOne(TestNamespace ns) {
    final Ontology ontology = createOntology(ns);
    final OntologyConcept own = declareClass(ontology, "Sensor", iri(ns, "Sensor"));
    installSosaSsn(ontology);

    final List<OntologyConcept> concepts =
        SdkClients.adminClient()
            .ontologyConcepts()
            .list(
                new ListParams()
                    .setLimit(1000)
                    .addFilter("ontology", ontology.getFullyQualifiedName()))
            .getData();

    final OntologyConcept library =
        concepts.stream()
            .filter(candidate -> SOSA_SENSOR.equals(candidate.getIri()))
            .findFirst()
            .orElseThrow();
    assertEquals("sosa-ssn-Sensor", library.getName());
    assertEquals("Sensor", library.getDisplayName());
    assertEquals(
        "Sensor",
        concepts.stream()
            .filter(candidate -> own.getId().equals(candidate.getId()))
            .findFirst()
            .orElseThrow()
            .getName());
    assertFalse(concepts.stream().anyMatch(candidate -> "Sensor-2".equals(candidate.getName())));
  }

  @Test
  void aClassOfAnotherOntologyIsRefusedAsAParent(TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "own");
    final Ontology other = createOntology(ns, "other");
    final OntologyConcept foreign = declareClass(other, ns.prefix("Party"), iri(ns, "Party"));
    final OntologyConcept item = concept(ontology, ns.prefix("Item"), iri(ns, "Item"));
    final long revision =
        SdkClients.adminClient().ontologies().state(ontology.getId()).getWorkingRevision();

    final OpenMetadataException refused =
        assertThrows(
            OpenMetadataException.class,
            () ->
                applyDraft(
                    ns,
                    ontology,
                    List.of(upsert(item), upsert(subclassOf(ontology, item, foreign.getIri()))),
                    "foreign"));

    assertEquals(400, refused.getStatusCode());
    assertTrue(refused.getMessage().contains(foreign.getIri().toString()), refused.getMessage());
    assertEquals(
        revision,
        SdkClients.adminClient().ontologies().state(ontology.getId()).getWorkingRevision());
    assertTrue(
        SdkClients.adminClient()
            .ontologyAxioms()
            .list(new ListParams().addFilter("ontologyId", ontology.getId().toString()))
            .getData()
            .isEmpty());
  }

  private static URI iri(final TestNamespace ns, final String local) {
    return URI.create("https://example.org/model/" + ns.shortPrefix() + "/" + local);
  }

  private static void installSosaSsn(final Ontology ontology) {
    final OntologyPackInstallJob started =
        SdkClients.adminClient()
            .getHttpClient()
            .execute(
                HttpMethod.POST,
                "/v1/ontologies/" + ontology.getId() + "/library/sosa-ssn/install",
                new InstallNativeOntologyPack().withModuleIds(Set.of("sosa")),
                OntologyPackInstallJob.class);
    Awaitility.await()
        .atMost(Duration.ofMinutes(3))
        .pollInterval(Duration.ofMillis(500))
        .until(() -> isTerminal(job(ontology, started.getId())));
    final OntologyPackInstallJob done = job(ontology, started.getId());
    assertEquals(OntologyPackInstallJobStatus.COMPLETED, done.getStatus(), done.getError());
  }

  private static OntologyPackInstallJob job(final Ontology ontology, final long jobId) {
    return SdkClients.adminClient()
        .getHttpClient()
        .execute(
            HttpMethod.GET,
            "/v1/ontologies/" + ontology.getId() + "/library/jobs/" + jobId,
            null,
            OntologyPackInstallJob.class);
  }

  private static boolean isTerminal(final OntologyPackInstallJob job) {
    return Set.of(
            OntologyPackInstallJobStatus.COMPLETED,
            OntologyPackInstallJobStatus.FAILED,
            OntologyPackInstallJobStatus.CANCELLED)
        .contains(job.getStatus());
  }

  private static OntologyChangeSet applyDraft(
      final TestNamespace ns,
      final Ontology ontology,
      final List<OntologyChangeOperation> operations,
      final String session) {
    final var client = SdkClients.adminClient();
    final OntologyChangeSet draft =
        ns.trackRoot(
            "ontologyChangeSet",
            client
                .ontologyChangeSets()
                .create(
                    new CreateOntologyChangeSet()
                        .withName(ns.prefix("draft") + UUID.randomUUID())
                        .withDisplayName("A class under a library class")
                        .withDescription("A class of the ontology and its parent")
                        .withOntology(ontology.getFullyQualifiedName())
                        .withBaseWorkingRevision(
                            client.ontologies().state(ontology.getId()).getWorkingRevision())
                        .withOperations(operations)
                        .withUndoCursor(operations.size())));
    return OntologyChangeSetTestSupport.applyOntologyChangeSet(client, draft, ns, session);
  }

  private static OntologyConcept concept(
      final Ontology ontology, final String name, final URI iri) {
    return new OntologyConcept()
        .withId(UUID.randomUUID())
        .withName(name)
        .withFullyQualifiedName(ontology.getFullyQualifiedName() + "." + name)
        .withOntology(ontology.getEntityReference())
        .withIri(iri)
        .withConceptType(OntologyConceptType.OWL_CLASS)
        .withVersion(0.1);
  }

  private static OntologyAxiom subclassOf(
      final Ontology ontology, final OntologyConcept child, final URI parent) {
    final String name = "subclass-" + child.getName();
    return new OntologyAxiom()
        .withId(UUID.randomUUID())
        .withName(name)
        .withFullyQualifiedName(ontology.getFullyQualifiedName() + "." + name)
        .withDisplayName(child.getName() + " is a kind of " + parent)
        .withDescription("A class of the ontology under a class of the same ontology")
        .withOntology(ontology.getEntityReference())
        .withAxiomType(OntologyAxiomType.SUBCLASS_OF)
        .withSubjectIri(child.getIri())
        .withProvenance(RelationProvenance.MANUAL)
        .withExpressions(
            List.of(
                new OntologyExpression()
                    .withKind(OntologyExpressionKind.NAMED_CLASS)
                    .withClassIri(parent)))
        .withVersion(0.1);
  }

  private static OntologyChangeOperation upsert(final OntologyConcept concept) {
    return operation(OntologyChangeOperationType.UPSERT_CONCEPT).withConcept(concept);
  }

  private static OntologyChangeOperation upsert(final OntologyAxiom axiom) {
    return operation(OntologyChangeOperationType.UPSERT_AXIOM).withAxiom(axiom);
  }

  private static OntologyChangeOperation operation(final OntologyChangeOperationType type) {
    return new OntologyChangeOperation()
        .withId(UUID.randomUUID())
        .withOperationType(type)
        .withState(OntologyChangeOperationState.ACTIVE);
  }
}
