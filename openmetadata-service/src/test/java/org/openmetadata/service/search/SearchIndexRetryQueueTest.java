package org.openmetadata.service.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.SearchReindexDAOs.SearchIndexRetryQueueDAO;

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
  void lateFailureCannotReplaceNewerDisplayNameAfterJoiningAnUnrelatedField() {
    final String first =
        SearchIndexRetryQueue.withPropagationContext(
            "first", change(1.0, added(Entity.FIELD_DOMAINS, "domain")));
    final String newer =
        SearchIndexRetryQueue.withPropagationContext(
            "newer", change(1.2, added(Entity.FIELD_DISPLAY_NAME, "C")));
    final String late =
        SearchIndexRetryQueue.withPropagationContext(
            "late", change(1.1, added(Entity.FIELD_DISPLAY_NAME, "B")));
    final ChangeDescription merged =
        SearchIndexRetryQueue.getPropagationContext(
            SearchIndexRetryQueue.mergePropagationContext(
                SearchIndexRetryQueue.mergePropagationContext(first, newer), late));
    assertEquals(
        "C",
        merged.getFieldsAdded().stream()
            .filter(field -> Entity.FIELD_DISPLAY_NAME.equals(field.getName()))
            .findFirst()
            .orElseThrow()
            .getNewValue());
  }

  @Test
  void aDeferredReplayPreservesTheVersionsOfItsIndividualFields() {
    final String first =
        SearchIndexRetryQueue.withPropagationContext(
            "first", change(1.0, added(Entity.FIELD_DOMAINS, "domain")));
    final String newer =
        SearchIndexRetryQueue.withPropagationContext(
            "newer", displayNameChange().withPreviousVersion(1.2));
    final ChangeDescription replayed =
        JsonUtils.deepCopy(
            SearchIndexRetryQueue.getPropagationContext(
                SearchIndexRetryQueue.mergePropagationContext(first, newer)),
            ChangeDescription.class);
    replayed.setFieldsAdded(List.of());
    final String deferred = SearchIndexRetryQueue.withPropagationContext("deferred", replayed);
    final String intermediate =
        SearchIndexRetryQueue.withPropagationContext(
            "intermediate",
            displayNameChange()
                .withPreviousVersion(1.1)
                .withFieldsUpdated(
                    List.of(
                        new FieldChange()
                            .withName(Entity.FIELD_DISPLAY_NAME)
                            .withOldValue("A")
                            .withNewValue("B"))));
    final ChangeDescription merged =
        SearchIndexRetryQueue.getPropagationContext(
            SearchIndexRetryQueue.mergePropagationContext(intermediate, deferred));
    assertEquals("New Service", merged.getFieldsUpdated().getFirst().getNewValue());
    assertTrue(merged.getFieldsAdded().isEmpty());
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
  void enqueueRetriesDeadlocksAndCountsOnlyFinalDrops() {
    final CollectionDAO collectionDAO = mock(CollectionDAO.class);
    final SearchIndexRetryQueueDAO queue = mock(SearchIndexRetryQueueDAO.class);
    when(collectionDAO.searchIndexRetryQueueDAO()).thenReturn(queue);
    final RuntimeException deadlock = new RuntimeException(new SQLException("deadlock", "40001"));
    doThrow(deadlock).doNothing().when(queue).enqueue(eq("id"), eq("fqn"), eq("table"), any());
    final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    Metrics.addRegistry(registry);
    final double drops = registry.counter("search.retry.enqueue_failed").count();
    try (var entities = mockStatic(Entity.class)) {
      entities.when(Entity::getCollectionDAO).thenReturn(collectionDAO);
      SearchIndexRetryQueue.enqueue("id", "fqn", "table", "reason");
      verify(queue, times(2)).enqueue(eq("id"), eq("fqn"), eq("table"), any());
      assertEquals(drops, registry.counter("search.retry.enqueue_failed").count());
      doThrow(deadlock).when(queue).enqueue(eq("id"), eq("fqn"), eq("table"), any());
      SearchIndexRetryQueue.enqueue("id", "fqn", "table", "reason");
      verify(queue, times(6)).enqueue(eq("id"), eq("fqn"), eq("table"), any());
      assertEquals(drops + 1, registry.counter("search.retry.enqueue_failed").count());
    } finally {
      Metrics.removeRegistry(registry);
      registry.close();
    }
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
