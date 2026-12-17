package org.openmetadata.service.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.SearchReindexDAOs.SearchIndexRetryQueueDAO;
import org.openmetadata.service.jdbi3.SearchReindexDAOs.SearchIndexRetryQueueDAO.SearchIndexRetryRecord;

class SearchIndexRetryQueueTest {

  @Test
  void propagationContextRoundTripsWithoutHidingTheFailureReason() {
    ChangeDescription changeDescription = displayNameChange();

    String reason =
        SearchIndexRetryQueue.withPropagationContext("bulk flush timed out", changeDescription);
    ChangeDescription restored = SearchIndexRetryQueue.getPropagationContext(reason);

    assertTrue(reason.startsWith("bulk flush timed out"));
    assertEquals("bulk flush timed out", SearchIndexRetryQueue.visibleFailureReason(reason));
    assertEquals(Entity.FIELD_DISPLAY_NAME, restored.getFieldsUpdated().getFirst().getName());
    assertEquals("Old Service", restored.getFieldsUpdated().getFirst().getOldValue());
    assertEquals("New Service", restored.getFieldsUpdated().getFirst().getNewValue());
  }

  @Test
  void retryFailuresRetainTheOriginalPropagationContext() {
    String originalReason =
        SearchIndexRetryQueue.withPropagationContext("bulk flush timed out", displayNameChange());

    String retryReason =
        SearchIndexRetryQueue.preservePropagationContext(
            originalReason, "retryFailed: connection reset");

    assertTrue(retryReason.startsWith("retryFailed: connection reset"));
    assertEquals(
        Entity.FIELD_DISPLAY_NAME,
        SearchIndexRetryQueue.getPropagationContext(retryReason)
            .getFieldsUpdated()
            .getFirst()
            .getName());
  }

  @Test
  void diagnosticTruncationDoesNotTruncatePropagationContext() {
    String longValue = "x".repeat(12_000);
    ChangeDescription changeDescription =
        displayNameChange()
            .withFieldsUpdated(
                List.of(
                    new FieldChange()
                        .withName(Entity.FIELD_DISPLAY_NAME)
                        .withOldValue("Old Service")
                        .withNewValue(longValue)));

    String reason =
        SearchIndexRetryQueue.withPropagationContext("failure".repeat(2_000), changeDescription);

    assertEquals(8_192, SearchIndexRetryQueue.visibleFailureReason(reason).length());
    assertEquals(
        longValue,
        SearchIndexRetryQueue.getPropagationContext(reason)
            .getFieldsUpdated()
            .getFirst()
            .getNewValue());
  }

  @Test
  void plainAndMalformedReasonsAreDistinguished() {
    assertNull(SearchIndexRetryQueue.getPropagationContext("plain failure"));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            SearchIndexRetryQueue.getPropagationContext(
                "failure\n__OPENMETADATA_SEARCH_PROPAGATION_V1__:not-base64"));
  }

  @Test
  void aNarrowerChangeQueuedOverAWaitingOneKeepsTheFieldsOnlyTheWaitingOneNames() {
    final String waiting =
        SearchIndexRetryQueue.withPropagationContext(
            "propagation incomplete",
            change(
                2.0, added(Entity.FIELD_TAGS, "PII.Sensitive"), added(Entity.FIELD_OWNERS, "a")));
    final String ownersOnly =
        SearchIndexRetryQueue.withPropagationContext(
            "reconcile failed", change(2.0, added(Entity.FIELD_OWNERS, "a")));

    final String merged = SearchIndexRetryQueue.mergePropagationContext(waiting, ownersOnly);

    assertEquals("reconcile failed", SearchIndexRetryQueue.visibleFailureReason(merged));
    assertEquals(
        Map.of(Entity.FIELD_TAGS, 1L, Entity.FIELD_OWNERS, 1L),
        countByName(SearchIndexRetryQueue.getPropagationContext(merged)));
  }

  @Test
  void aFieldBothChangesNameIsTakenFromTheNewerChangeExceptTagDeltasWhichAreBothKept() {
    final String waiting =
        SearchIndexRetryQueue.withPropagationContext(
            "first",
            change(
                1.0,
                added(Entity.FIELD_TAGS, "PII.Sensitive"),
                added(Entity.FIELD_DESCRIPTION, "older")));
    final String newer =
        SearchIndexRetryQueue.withPropagationContext(
            "second",
            change(
                1.1,
                added(Entity.FIELD_TAGS, "Tier.Tier1"),
                added(Entity.FIELD_DESCRIPTION, "newer")));

    final ChangeDescription merged =
        SearchIndexRetryQueue.getPropagationContext(
            SearchIndexRetryQueue.mergePropagationContext(waiting, newer));

    assertEquals(Map.of(Entity.FIELD_TAGS, 2L, Entity.FIELD_DESCRIPTION, 1L), countByName(merged));
    assertEquals(
        "newer",
        merged.getFieldsAdded().stream()
            .filter(field -> Entity.FIELD_DESCRIPTION.equals(field.getName()))
            .findFirst()
            .orElseThrow()
            .getNewValue());
    assertEquals(1.0, merged.getPreviousVersion());
  }

  @Test
  void aReasonIsQueuedUnmergedWhenTheStoredRowCarriesNoReadableChange() {
    final String incoming =
        SearchIndexRetryQueue.withPropagationContext(
            "reconcile failed", change(2.0, added(Entity.FIELD_OWNERS, "a")));

    assertEquals(incoming, SearchIndexRetryQueue.mergePropagationContext("plain", incoming));
    assertEquals(
        incoming,
        SearchIndexRetryQueue.mergePropagationContext(
            "failure\n__OPENMETADATA_SEARCH_PROPAGATION_V1__:not-base64", incoming));
  }

  @Test
  void enqueueMergesItsChangeIntoTheChangeAWaitingRowCarries() {
    final SearchIndexRetryQueueDAO queue = queueDao();
    final EntityReference parent = parent();
    final String waiting =
        SearchIndexRetryQueue.withPropagationContext(
            "propagation incomplete",
            change(
                2.0, added(Entity.FIELD_TAGS, "PII.Sensitive"), added(Entity.FIELD_OWNERS, "a")));
    when(queue.findByEntity(parent.getId().toString(), parent.getFullyQualifiedName()))
        .thenReturn(row(parent, waiting, SearchIndexRetryQueue.STATUS_PENDING_RETRY_1));
    final ChangeDescription ownersOnly = change(2.0, added(Entity.FIELD_OWNERS, "a"));
    final String expected =
        SearchIndexRetryQueue.mergePropagationContext(
            waiting, SearchIndexRetryQueue.withPropagationContext("reconcile failed", ownersOnly));
    when(queue.replaceFailureReasonIfCurrent(
            parent.getId().toString(),
            parent.getFullyQualifiedName(),
            waiting,
            expected,
            SearchIndexRetryQueue.STATUS_PENDING,
            Entity.DATABASE))
        .thenReturn(1);

    withQueue(
        queue,
        () -> SearchIndexRetryQueue.enqueueWithPropagation(parent, ownersOnly, "reconcile failed"));

    verify(queue, never()).upsert(anyString(), anyString(), anyString(), anyString(), anyString());
  }

  @Test
  void enqueueReplacesAFailedRowAndUpsertsTheMergeWhenTheRowKeepsChanging() {
    final SearchIndexRetryQueueDAO queue = queueDao();
    final EntityReference parent = parent();
    final String reason =
        SearchIndexRetryQueue.withPropagationContext(
            "reconcile failed", change(2.0, added(Entity.FIELD_OWNERS, "a")));
    final String waiting =
        SearchIndexRetryQueue.withPropagationContext(
            "propagation incomplete", change(2.0, added(Entity.FIELD_TAGS, "PII.Sensitive")));
    final String id = parent.getId().toString();
    final String fqn = parent.getFullyQualifiedName();
    when(queue.findByEntity(id, fqn))
        .thenReturn(row(parent, waiting, SearchIndexRetryQueue.STATUS_FAILED));

    withQueue(queue, () -> SearchIndexRetryQueue.enqueue(id, fqn, Entity.DATABASE, reason));

    verify(queue).upsert(id, fqn, reason, SearchIndexRetryQueue.STATUS_PENDING, Entity.DATABASE);

    final SearchIndexRetryQueueDAO busy = queueDao();
    when(busy.findByEntity(id, fqn))
        .thenReturn(row(parent, waiting, SearchIndexRetryQueue.STATUS_PENDING));
    when(busy.replaceFailureReasonIfCurrent(
            anyString(), anyString(), anyString(), anyString(), anyString(), anyString()))
        .thenReturn(0);

    withQueue(busy, () -> SearchIndexRetryQueue.enqueue(id, fqn, Entity.DATABASE, reason));

    verify(busy, times(3))
        .replaceFailureReasonIfCurrent(
            anyString(), anyString(), anyString(), anyString(), anyString(), anyString());
    verify(busy)
        .upsert(
            id,
            fqn,
            SearchIndexRetryQueue.mergePropagationContext(waiting, reason),
            SearchIndexRetryQueue.STATUS_PENDING,
            Entity.DATABASE);
  }

  private static SearchIndexRetryQueueDAO queueDao() {
    return mock(SearchIndexRetryQueueDAO.class);
  }

  private static void withQueue(final SearchIndexRetryQueueDAO queue, final Runnable action) {
    final CollectionDAO previous = Entity.getCollectionDAO();
    final CollectionDAO collectionDAO = mock(CollectionDAO.class);
    when(collectionDAO.searchIndexRetryQueueDAO()).thenReturn(queue);
    Entity.setCollectionDAO(collectionDAO);
    try {
      action.run();
    } finally {
      Entity.setCollectionDAO(previous);
    }
  }

  private static EntityReference parent() {
    return new EntityReference()
        .withId(UUID.randomUUID())
        .withType(Entity.DATABASE)
        .withFullyQualifiedName("service.db");
  }

  private static SearchIndexRetryRecord row(
      final EntityReference parent, final String reason, final String status) {
    return new SearchIndexRetryRecord(
        parent.getId().toString(),
        parent.getFullyQualifiedName(),
        reason,
        status,
        Entity.DATABASE,
        0,
        null);
  }

  private static ChangeDescription change(
      final double previousVersion, final FieldChange... added) {
    return new ChangeDescription()
        .withPreviousVersion(previousVersion)
        .withFieldsAdded(List.of(added))
        .withFieldsUpdated(List.of())
        .withFieldsDeleted(List.of());
  }

  private static FieldChange added(final String name, final String value) {
    return new FieldChange().withName(name).withNewValue(value);
  }

  private static Map<String, Long> countByName(final ChangeDescription change) {
    return Stream.of(change.getFieldsAdded(), change.getFieldsUpdated(), change.getFieldsDeleted())
        .flatMap(List::stream)
        .collect(Collectors.groupingBy(FieldChange::getName, Collectors.counting()));
  }

  private static ChangeDescription displayNameChange() {
    return new ChangeDescription()
        .withPreviousVersion(1.0)
        .withFieldsAdded(List.of())
        .withFieldsUpdated(
            List.of(
                new FieldChange()
                    .withName(Entity.FIELD_DISPLAY_NAME)
                    .withOldValue("Old Service")
                    .withNewValue("New Service")))
        .withFieldsDeleted(List.of());
  }
}
