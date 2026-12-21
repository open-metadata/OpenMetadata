package org.openmetadata.it.tests.ontology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.openmetadata.it.tests.ontology.OntologyCaptureFixture.withScratchCapture;

import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.openmetadata.it.util.ScratchDatabase;
import org.openmetadata.it.util.TestLane;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.OntologyPropertyKind;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.jdbi3.OntologyPropertyRepository;
import org.openmetadata.service.jdbi3.locator.ConnectionType;

/**
 * A deletion the repository rejects after clearing the inverse partner rolls the partner back.
 *
 * <p>The rejection comes from a repository subclass, and constructing any repository registers it
 * in the server's static entity registry in place of the server's own. On the live database every
 * concurrent property deletion would then run the rejecting subclass, so the test runs on a
 * scratch database with the registry swapped to it, alone.
 */
@Tag(TestLane.SERIAL)
class OntologyPropertyRejectedDeletionIT {
  @Test
  void rejectedDeletionRollsBackThePartnerUpdate() {
    ConnectionType dialect = ScratchDatabase.dialect();
    withScratchCapture(
        dialect,
        fixture -> {
          final var properties = fixture.properties;
          final var hasPart = properties.create(null, property(fixture, "hasPart"));
          final var partOf =
              properties.create(null, property(fixture, "partOf").withInverse(hasPart.getIri()));
          final long revision =
              fixture.ontologies.getState(fixture.ontology.getId()).getWorkingRevision();
          final var rejected =
              new OntologyPropertyRepository() {
                @Override
                protected void preDelete(
                    final OntologyProperty property,
                    final String deletedBy,
                    final boolean hardDelete) {
                  super.preDelete(property, deletedBy, hardDelete);
                  throw new BadRequestException("Rejected delete");
                }
              };

          assertThrows(
              BadRequestException.class,
              () -> rejected.delete("admin", partOf.getId(), false, true));

          assertEquals(hasPart.getIri(), properties.find(partOf.getId(), Include.ALL).getInverse());
          final var partner = properties.find(hasPart.getId(), Include.NON_DELETED);
          assertEquals(partOf.getIri(), partner.getInverse());
          assertEquals("admin", partner.getUpdatedBy());
          assertEquals(
              revision, fixture.ontologies.getState(fixture.ontology.getId()).getWorkingRevision());
        });
  }

  private static OntologyProperty property(OntologyCaptureFixture.Fixture fixture, String name) {
    return new OntologyProperty()
        .withId(UUID.randomUUID())
        .withName(name)
        .withOntology(fixture.ontology.getEntityReference())
        .withKind(OntologyPropertyKind.OBJECT)
        .withVersion(0.1)
        .withUpdatedAt(1L)
        .withUpdatedBy("admin");
  }
}
