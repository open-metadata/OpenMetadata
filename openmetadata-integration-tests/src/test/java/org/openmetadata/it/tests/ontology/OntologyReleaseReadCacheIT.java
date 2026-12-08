package org.openmetadata.it.tests.ontology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.openmetadata.it.tests.ontology.OntologyCaptureFixture.withCapture;

import jakarta.ws.rs.ForbiddenException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.it.util.TestTags;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.OntologyRelease;
import org.openmetadata.service.Entity;
import org.openmetadata.service.ontology.OntologyReleaseReader;

/**
 * A sealed release is read once and then served from the cache, and every cached read still
 * authorizes its members.
 *
 * <p>The cache is process-wide and bounded by weight, and every release read on the server goes
 * through it. A concurrent class reading large releases can evict this test's entry between its
 * cold and warm reads, and the cache cannot be scoped to one test, so the class runs alone.
 */
@Tag(TestTags.SERIAL)
@ExtendWith(TestNamespaceExtension.class)
class OntologyReleaseReadCacheIT {
  @Test
  void aSealedReleaseIsReadFromTheCacheAndStillAuthorizedOnEveryRead(TestNamespace ns) {
    withCapture(
        ns,
        fixture -> {
          fixture.addConcepts(250);
          final OntologyRelease release = fixture.capture(reference -> {});
          final OntologyReleaseReader reader = new OntologyReleaseReader(Entity.getCollectionDAO());
          final List<Integer> coldBatches = new ArrayList<>();
          final var cold = reader.read(release, definitions -> coldBatches.add(definitions.size()));
          assertEquals(251, cold.size());
          assertEquals(List.of(1, 1, 250), coldBatches);
          final List<Integer> warmBatches = new ArrayList<>();
          final var warm = reader.read(release, definitions -> warmBatches.add(definitions.size()));
          assertSame(cold, warm);
          assertEquals(List.of(1, 251), warmBatches);
          assertThrows(
              ForbiddenException.class,
              () ->
                  reader.read(
                      release,
                      definitions -> {
                        if (definitions.stream().anyMatch(OntologyConcept.class::isInstance)) {
                          throw new ForbiddenException("Restricted concept");
                        }
                      }));
          assertEquals(
              251,
              reader
                  .read(
                      fixture.releases.get(null, release.getId(), fixture.releases.getFields("")),
                      definitions -> {})
                  .size());
        });
  }
}
