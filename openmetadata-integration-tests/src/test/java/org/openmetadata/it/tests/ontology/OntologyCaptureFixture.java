package org.openmetadata.it.tests.ontology;

import static org.openmetadata.it.tests.ontology.OntologyTestDatabase.migrate;
import static org.openmetadata.it.tests.ontology.OntologyTestDatabase.withDatabase;
import static org.openmetadata.it.tests.ontology.OntologyTestDatabase.withRepositories;

import java.net.URI;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.IntStream;
import org.jdbi.v3.core.Handle;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.schema.api.data.ActivateOntologyRelease;
import org.openmetadata.schema.api.data.CaptureOntologyRelease;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.OntologyRelease;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.OntologyConceptType;
import org.openmetadata.schema.type.OntologyReleaseMember.MemberKind;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.OntologyAxiomRepository;
import org.openmetadata.service.jdbi3.OntologyConceptRepository;
import org.openmetadata.service.jdbi3.OntologyPropertyRepository;
import org.openmetadata.service.jdbi3.OntologyReleaseRepository;
import org.openmetadata.service.jdbi3.OntologyRepository;
import org.openmetadata.service.jdbi3.TaskRepository;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.ontology.OntologyReleaseActivation;
import org.openmetadata.service.ontology.OntologyReleaseCapture;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class OntologyCaptureFixture {
  private static final Logger LOG = LoggerFactory.getLogger(OntologyCaptureFixture.class);

  private OntologyCaptureFixture() {}

  /**
   * An ontology of the test's own, on the server's database and through the server's repositories.
   * Every row a test reads or counts belongs to that ontology, so the test runs next to any other.
   */
  public static void withCapture(TestNamespace ns, Consumer<Fixture> assertion) {
    try (Handle handle = Entity.getJdbi().open()) {
      final Fixture fixture =
          new Fixture(
              handle,
              ns.prefix("capture_" + ns.uniqueShortId()),
              (OntologyRepository) Entity.getEntityRepository(Entity.ONTOLOGY),
              (OntologyConceptRepository) Entity.getEntityRepository(Entity.ONTOLOGY_CONCEPT),
              (OntologyReleaseRepository) Entity.getEntityRepository(Entity.ONTOLOGY_RELEASE),
              (OntologyPropertyRepository) Entity.getEntityRepository(Entity.ONTOLOGY_PROPERTY),
              (OntologyAxiomRepository) Entity.getEntityRepository(Entity.ONTOLOGY_AXIOM));
      try {
        assertion.accept(fixture);
      } finally {
        fixture.delete();
      }
    }
  }

  /**
   * The same fixture on an empty scratch database, with the static entity registry swapped to it.
   * While the swap is on, every server request reads the scratch database, so only a class that
   * runs alone may use it.
   */
  public static void withScratchCapture(ConnectionType dialect, Consumer<Fixture> assertion) {
    withDatabase(
        handle -> {
          migrate(handle, dialect);
          withRepositories(
              handle,
              () -> {
                new TaskRepository();
                assertion.accept(
                    new Fixture(
                        handle,
                        "Capture" + UUID.randomUUID(),
                        new OntologyRepository(),
                        new OntologyConceptRepository(),
                        new OntologyReleaseRepository(),
                        new OntologyPropertyRepository(),
                        new OntologyAxiomRepository()));
              });
        });
  }

  public static final class Fixture {
    public final Handle handle;
    public final OntologyRepository ontologies;
    public final OntologyConceptRepository concepts;
    public final OntologyReleaseRepository releases;
    public final OntologyPropertyRepository properties;
    public final OntologyAxiomRepository axioms;
    public final OntologyReleaseCapture capture;
    public final Ontology ontology;
    private UUID lastCaptureId;

    private Fixture(
        Handle handle,
        String name,
        OntologyRepository ontologies,
        OntologyConceptRepository concepts,
        OntologyReleaseRepository releases,
        OntologyPropertyRepository properties,
        OntologyAxiomRepository axioms) {
      this.handle = handle;
      this.ontologies = ontologies;
      this.concepts = concepts;
      this.releases = releases;
      this.properties = properties;
      this.axioms = axioms;
      capture =
          new OntologyReleaseCapture(
              releases,
              ontologies,
              Map.of(
                  MemberKind.CONCEPT, concepts,
                  MemberKind.PROPERTY, properties,
                  MemberKind.AXIOM, axioms),
              Clock.systemUTC());
      ontology =
          ontologies.create(
              null,
              new Ontology()
                  .withId(UUID.randomUUID())
                  .withName(name)
                  .withIri(URI.create("urn:ontology:" + name))
                  .withNamespace(URI.create("https://example.org/" + name + "/"))
                  .withVersion(0.1)
                  .withUpdatedAt(1L)
                  .withUpdatedBy("admin"));
    }

    public OntologyRelease capture(Consumer<EntityReference> authorize) {
      OntologyRelease release =
          capture.capture(
              ontology.getId(),
              new CaptureOntologyRelease()
                  .withExpectedWorkingRevision(
                      ontologies.getState(ontology.getId()).getWorkingRevision()),
              new OntologyReleaseCapture.Access(
                  "admin",
                  definitions ->
                      definitions.forEach(
                          definition -> authorize.accept(definition.getEntityReference()))));
      lastCaptureId = release.getId();
      return release;
    }

    public void addConcept(String name) {
      concepts.create(
          null,
          new OntologyConcept()
              .withId(UUID.randomUUID())
              .withName(name)
              .withOntology(ontology.getEntityReference())
              .withConceptType(OntologyConceptType.OWL_CLASS)
              .withVersion(0.1)
              .withUpdatedAt(1L)
              .withUpdatedBy("admin"));
    }

    public void addConcepts(int count) {
      List<OntologyConcept> members =
          IntStream.range(0, count)
              .mapToObj(
                  index ->
                      new OntologyConcept()
                          .withId(UUID.randomUUID())
                          .withName("Concept" + index)
                          .withOntology(ontology.getEntityReference())
                          .withConceptType(OntologyConceptType.OWL_CLASS)
                          .withVersion(0.1)
                          .withUpdatedAt(1L)
                          .withUpdatedBy("admin"))
              .toList();
      members.forEach(member -> concepts.create(null, member));
    }

    public void activate(OntologyRelease release, long expectedActivationRevision) {
      releases.getDao().update(release.withEntityStatus(EntityStatus.APPROVED));
      new OntologyReleaseActivation(ontologies, releases, Clock.systemUTC(), ignored -> {})
          .activate(
              ontology.getId(),
              new ActivateOntologyRelease()
                  .withReleaseId(release.getId())
                  .withExpectedActivationRevision(expectedActivationRevision),
              new OntologyReleaseActivation.Access("admin", ignored -> {}));
    }

    public int rowCount(String table) {
      boolean member = table.equals("ontology_release_member");
      UUID id = member ? lastCaptureId : ontology.getId();
      return handle
          .createQuery(
              "SELECT COUNT(*) FROM "
                  + table
                  + " WHERE "
                  + (member ? "releaseId" : "ontologyId")
                  + " = :id")
          .bind("id", id.toString())
          .mapTo(Integer.class)
          .one();
    }

    /**
     * Best effort, as the namespace cleanup is: an ontology a test left half deleted must neither
     * fail a green test nor hide the failure of a red one.
     */
    private void delete() {
      try {
        ontologies.delete("admin", ontology.getId(), true, true);
      } catch (RuntimeException e) {
        LOG.warn("Could not delete test ontology {}", ontology.getName(), e);
      }
    }
  }
}
