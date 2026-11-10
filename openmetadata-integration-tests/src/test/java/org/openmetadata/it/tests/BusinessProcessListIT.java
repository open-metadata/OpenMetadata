package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.tests.BusinessProcessFixtures.ORDER;
import static org.openmetadata.it.tests.BusinessProcessFixtures.ORDER_WITH_SHIPPING;
import static org.openmetadata.it.tests.BusinessProcessFixtures.bytes;
import static org.openmetadata.it.tests.BusinessProcessFixtures.create;
import static org.openmetadata.it.tests.BusinessProcessFixtures.drafted;
import static org.openmetadata.it.tests.BusinessProcessFixtures.processes;
import static org.openmetadata.it.tests.BusinessProcessFixtures.published;
import static org.openmetadata.it.tests.BusinessProcessFixtures.sha256;
import static org.openmetadata.schema.type.BusinessProcessPublicationStatus.DRAFT;
import static org.openmetadata.schema.type.BusinessProcessPublicationStatus.UNPUBLISHED_CHANGES;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.Isolated;
import org.openmetadata.it.util.SqlQueryCounter;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.entity.data.BusinessProcess;
import org.openmetadata.schema.type.BusinessProcessPublicationStatus;
import org.openmetadata.sdk.models.ListParams;
import org.openmetadata.sdk.models.ListResponse;
import org.openmetadata.service.Entity;

/**
 * The list of business processes: what the published filter lists and counts, and what a page
 * costs. The list has no filter that keeps to one test's rows, so the class runs while no other
 * test creates a business process.
 */
@Execution(ExecutionMode.SAME_THREAD)
@ExtendWith(TestNamespaceExtension.class)
@Isolated("Counts every business process and temporarily decorates the application's SQL logger")
class BusinessProcessListIT {
  private static final String PUBLISHED = "published";
  private static final String DOCUMENT_STATE = "document,draft,publicationStatus";
  private static final int PAGE = 25;

  /** One filtered list read to its last page: its total, and the status of each row. */
  private record Listing(int total, Map<UUID, BusinessProcessPublicationStatus> statuses) {
    Map<UUID, BusinessProcessPublicationStatus> of(UUID... ids) {
      Map<UUID, BusinessProcessPublicationStatus> listed = new HashMap<>(statuses);
      listed.keySet().retainAll(Set.of(ids));
      return listed;
    }
  }

  @Test
  void thePublishedFilter_listsAndCountsWhatHasAPublishedDocument(TestNamespace ns) {
    Listing publishedBefore = listing(true);
    Listing unpublishedBefore = listing(false);
    UUID empty = create(ns, "empty").getId();
    UUID drafted = drafted(ns, "drafted", ORDER).getId();
    UUID published = published(ns, "published", ORDER).getId();
    UUID changed = published(ns, "changed", ORDER).getId();
    processes().saveDraft(changed, bytes(ORDER_WITH_SHIPPING), sha256(ORDER));

    Listing publishedNow = listing(true);
    Listing unpublishedNow = listing(false);

    assertEquals(
        Map.of(published, BusinessProcessPublicationStatus.PUBLISHED, changed, UNPUBLISHED_CHANGES),
        publishedNow.of(empty, drafted, published, changed));
    assertEquals(
        Map.of(empty, DRAFT, drafted, DRAFT),
        unpublishedNow.of(empty, drafted, published, changed));
    assertEquals(publishedBefore.total() + 2, publishedNow.total());
    assertEquals(unpublishedBefore.total() + 2, unpublishedNow.total());
    assertEquals(publishedNow.statuses().size(), publishedNow.total());
    assertEquals(unpublishedNow.statuses().size(), unpublishedNow.total());
    assertEquals(publishedNow.total() + unpublishedNow.total(), listing(null).total());
  }

  @Test
  void aPage_readsItsDocumentsAndDraftsInTwoStatements(TestNamespace ns) {
    create(ns, "empty");
    drafted(ns, "drafted", ORDER);
    published(ns, "published", ORDER);
    ListParams firstPage = new ListParams().setLimit(PAGE).setFields(DOCUMENT_STATE);

    try (SqlQueryCounter extensionReads =
        SqlQueryCounter.forRequests(Entity.getJdbi(), "from entity_extension")) {
      ListResponse<BusinessProcess> page = processes().list(firstPage);

      assertTrue(page.getData().size() >= 3, "the page has the three rows of this test or more");
      assertEquals(2, extensionReads.count());
    }
  }

  private static Listing listing(Boolean published) {
    ListParams params = new ListParams().setLimit(PAGE).setFields("publicationStatus");
    if (published != null) {
      params.addQueryParam(PUBLISHED, published.toString());
    }
    ListResponse<BusinessProcess> page = processes().list(params);
    int total = page.getTotal();
    Map<UUID, BusinessProcessPublicationStatus> statuses = new HashMap<>(statusesOf(page));
    while (page.hasNextPage()) {
      page = processes().list(params.copy().setAfter(page.getPaging().getAfter()));
      statuses.putAll(statusesOf(page));
    }
    return new Listing(total, statuses);
  }

  private static Map<UUID, BusinessProcessPublicationStatus> statusesOf(
      ListResponse<BusinessProcess> page) {
    Map<UUID, BusinessProcessPublicationStatus> statuses = new HashMap<>();
    page.getData().forEach(row -> statuses.put(row.getId(), row.getPublicationStatus()));
    return statuses;
  }
}
