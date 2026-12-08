package org.openmetadata.it.tests.ontology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.tests.ontology.OntologyCaptureFixture.withScratchCapture;
import static org.openmetadata.it.tests.ontology.OntologyTestDatabase.withDatabase;
import static org.openmetadata.it.tests.ontology.OntologyTestDatabase.withRepositories;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.openmetadata.it.util.ScratchDatabase;
import org.openmetadata.it.util.TestTags;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.util.AsyncService;

/**
 * The scratch-database fixture puts back the static entity registry and the async service it swaps,
 * and reports failures from the background work it ran.
 *
 * <p>The fixture swaps the server's static entity registry and its async service to a scratch
 * database for the length of the test, and one test stores a null repository in the server's
 * registry. While either is in place every server request is affected, so the class runs alone.
 */
@Tag(TestTags.SERIAL)
class OntologyScratchFixtureIT {
  @Test
  void fixtureRestoresNullRepositoryRegistration() {
    withDatabase(
        handle -> {
          var repositories = EntityRegistrySnapshot.registeredRepositories();
          String entityType = Entity.WORKFLOW_DEFINITION;
          boolean wasRegistered = repositories.containsKey(entityType);
          var previous = repositories.put(entityType, null);
          try {
            withRepositories(handle, () -> assertNotNull(repositories.get(entityType)));
            assertTrue(repositories.containsKey(entityType));
            assertNull(repositories.get(entityType));
          } finally {
            if (wasRegistered) {
              repositories.put(entityType, previous);
            } else {
              repositories.remove(entityType);
            }
          }
        });
  }

  @Test
  void reportsFailureFromNestedFixtureWorkBeforeClosingTheDatabase() {
    ConnectionType dialect = ScratchDatabase.dialect();
    var expected = new IllegalStateException("Expected background test failure");
    AssertionError failure =
        assertThrows(
            AssertionError.class,
            () ->
                withScratchCapture(
                    dialect,
                    fixture ->
                        AsyncService.getInstance()
                            .execute(
                                () ->
                                    AsyncService.getInstance()
                                        .execute(
                                            () -> {
                                              assertSame(
                                                  fixture.ontologies,
                                                  Entity.getEntityRepository(Entity.ONTOLOGY));
                                              assertEquals(
                                                  fixture.ontology.getId(),
                                                  fixture
                                                      .ontologies
                                                      .getDao()
                                                      .findEntityById(fixture.ontology.getId())
                                                      .getId());
                                              throw expected;
                                            }))));
    assertSame(expected, failure.getCause());
  }
}
