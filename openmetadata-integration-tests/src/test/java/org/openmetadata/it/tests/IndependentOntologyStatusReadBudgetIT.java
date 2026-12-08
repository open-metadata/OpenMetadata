package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.openmetadata.it.tests.IndependentOntologyStatusIT.approve;
import static org.openmetadata.it.tests.IndependentOntologyStatusIT.edit;
import static org.openmetadata.it.tests.IndependentOntologyStatusIT.iri;
import static org.openmetadata.it.tests.IndependentOntologyStatusIT.publication;

import java.util.Locale;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.util.OssTestServer;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.SqlQueryCounter;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.it.util.TestTags;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.OntologyRelease;
import org.openmetadata.sdk.models.ListParams;
import org.openmetadata.service.Entity;

/**
 * SQL read budget of the concept status and ontology publication status listings.
 *
 * <p>Runs alone: {@link SqlQueryCounter#forRequests} replaces the server's Jdbi SQL logger while it
 * is open and counts the statements of every request the server handles. The listed requests carry
 * no ontology id in their path, and the budgets include task and release event reads that must be
 * zero, so any concurrent class reading tasks or releases would break them.
 */
@Tag(TestTags.SERIAL)
@ExtendWith(TestNamespaceExtension.class)
class IndependentOntologyStatusReadBudgetIT extends BaseOntologyApprovalIT {
  @Test
  void listingStatusesCostsTheSameNumberOfReleaseReadsForAnyPageSize(TestNamespace ns) {
    assumeFalse(OssTestServer.isExternalMode(), "Counts the embedded server's SQL statements");
    final Ontology ontology = createOntology(ns);
    final OntologyConcept edited = declareClass(ontology, "Edited0", iri(ontology, "Edited0"));
    addConcepts(ontology, 1, 4);
    final OntologyRelease release = capture(ontology);
    approve(ns, release);
    edit(edited, "forces a payload comparison");
    listConceptStatuses(ontology, 4);
    final int narrow = releaseReads(() -> listConceptStatuses(ontology, 4));
    addConcepts(ontology, 4, 40);
    listConceptStatuses(ontology, 40);
    final int wide = releaseReads(() -> listConceptStatuses(ontology, 40));

    assertTrue(narrow > 0, "The SQL probe must observe the status reads");
    assertEquals(narrow, wide, "A longer page must not add release reads");
    assertTrue(wide <= 4, "Roles, member versions and member payloads only: " + wide);
  }

  @Test
  void listingPublicationStatusCostsTheSameNumberOfReleaseReadsForAnyNumberOfOntologies(
      TestNamespace ns) {
    assumeFalse(OssTestServer.isExternalMode(), "Counts the embedded server's SQL statements");
    final Ontology first = createOntology(ns, "one");
    declareClass(first, "A", iri(first, "A"));
    final OntologyRelease review = capture(first);
    submit(ns, Entity.ONTOLOGY_RELEASE, review.getFullyQualifiedName());
    for (int index = 0; index < 24; index++) {
      capture(first);
    }
    final int narrow = releaseReads(() -> listPublicationStatuses(first));
    for (int index = 0; index < 5; index++) {
      final Ontology other = createOntology(ns, "other" + index);
      declareClass(other, "A", iri(other, "A"));
      final OntologyRelease otherReview = capture(other);
      submit(ns, Entity.ONTOLOGY_RELEASE, otherReview.getFullyQualifiedName());
    }
    final int wide = releaseReads(() -> listPublicationStatuses(first));

    assertTrue(narrow > 0, "The SQL probe must observe the status reads");
    assertEquals(narrow, wide, "More ontologies on a page must not add release reads");
    assertEquals(review.getId(), publication(first).getReviewLock().getInReview().getReleaseId());
  }

  private static int releaseReads(Runnable request) {
    try (var tasks = SqlQueryCounter.forRequests(Entity.getJdbi(), "task_entity");
        var history = SqlQueryCounter.forRequests(Entity.getJdbi(), "from ontology_release_event");
        var queries =
            SqlQueryCounter.forRequests(
                Entity.getJdbi(),
                "select",
                statement -> {
                  final String sql = statement.getRenderedSql().toLowerCase(Locale.ROOT);
                  return sql.contains("ontology_release_") || sql.contains("ontology_state");
                })) {
      request.run();
      assertEquals(0, tasks.count(), "Projection reads must not load tasks");
      assertEquals(0, history.count(), "Projection reads must not load event history");
      return queries.count();
    }
  }

  private static void listConceptStatuses(Ontology ontology, int expected) {
    final var page =
        SdkClients.adminClient()
            .ontologyConcepts()
            .list(
                new ListParams()
                    .setLimit(100)
                    .setFields("lifecycleStatus")
                    .addFilter("ontology", ontology.getFullyQualifiedName()));
    assertEquals(expected, page.getData().size());
    page.getData().forEach(concept -> assertNotNull(concept.getLifecycleStatus()));
  }

  private static void listPublicationStatuses(Ontology ontology) {
    final var page =
        SdkClients.adminClient()
            .ontologies()
            .list(new ListParams().setLimit(100).setFields("publicationStatus"));
    assertTrue(page.getData().stream().allMatch(o -> o.getPublicationStatus() != null));
    assertTrue(
        page.getData().stream().allMatch(o -> o.getPublicationStatus().getReviewLock() != null));
    assertTrue(page.getData().stream().anyMatch(o -> o.getId().equals(ontology.getId())));
  }

  private static void addConcepts(Ontology ontology, int from, int to) {
    for (int index = from; index < to; index++) {
      declareClass(ontology, "Concept" + index, iri(ontology, "Concept" + index));
    }
  }
}
