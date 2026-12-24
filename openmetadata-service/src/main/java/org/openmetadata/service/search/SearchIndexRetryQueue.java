package org.openmetadata.service.search;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.ChangeSummaryMap;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.type.change.ChangeSummary;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.DeadlockRetry;
import org.openmetadata.service.jdbi3.SearchReindexDAOs.SearchIndexRetryQueueDAO.SearchIndexRetryRecord;

@Slf4j
public final class SearchIndexRetryQueue {

  public static final String STATUS_PENDING = "PENDING";
  public static final String STATUS_PENDING_RETRY_1 = "PENDING_RETRY_1";
  public static final String STATUS_PENDING_RETRY_2 = "PENDING_RETRY_2";
  public static final String STATUS_IN_PROGRESS = "IN_PROGRESS";
  public static final String STATUS_COMPLETED = "COMPLETED";
  public static final String STATUS_FAILED = "FAILED";

  private static final int MAX_REASON_LENGTH = 8192;
  private static final String RETRY_FIELD_VERSION = "searchRetryPreviousVersion";

  // The retry table is already deployed without a payload column. Keep the durable context in its
  // TEXT failureReason while hiding this suffix from the queue API.
  private static final String PROPAGATION_CONTEXT_MARKER =
      "\n" + CollectionDAO.SearchIndexRetryQueueDAO.PROPAGATION_CONTEXT_TOKEN;

  private SearchIndexRetryQueue() {}

  public static void enqueue(EntityInterface<?> entity, String operation, Throwable failure) {
    if (entity == null) {
      return;
    }
    String entityType =
        entity.getEntityReference() != null ? entity.getEntityReference().getType() : "";
    enqueue(
        entity.getId() != null ? entity.getId().toString() : null,
        entity.getFullyQualifiedName(),
        entityType,
        failureReason(operation, failure));
  }

  public static void enqueueWithPropagation(
      EntityInterface<?> entity,
      ChangeDescription propagationChangeDescription,
      String failureReason) {
    if (entity == null) {
      return;
    }
    String entityType =
        entity.getEntityReference() != null ? entity.getEntityReference().getType() : "";
    enqueue(
        entity.getId() != null ? entity.getId().toString() : null,
        entity.getFullyQualifiedName(),
        entityType,
        withPropagationContext(failureReason, propagationChangeDescription));
  }

  /** As above, for an entity known only by its reference. */
  public static void enqueueWithPropagation(
      EntityReference entity, ChangeDescription propagationChangeDescription, String reason) {
    enqueue(
        String.valueOf(entity.getId()),
        entity.getFullyQualifiedName(),
        entity.getType() == null ? "" : entity.getType(),
        withPropagationContext(reason, propagationChangeDescription));
  }

  public static void enqueueWithPropagation(
      EntityInterface<?> entity,
      ChangeDescription propagationChangeDescription,
      String operation,
      Throwable failure) {
    enqueueWithPropagation(entity, propagationChangeDescription, failureReason(operation, failure));
  }

  public static void enqueue(String entityId, String entityFqn, String failureReason) {
    enqueue(entityId, entityFqn, "", failureReason);
  }

  public static void enqueue(
      String entityId, String entityFqn, String entityType, String failureReason) {
    enqueue(
        Entity.getCollectionDAO(),
        Metrics.globalRegistry,
        entityId,
        entityFqn,
        entityType,
        failureReason);
  }

  static void enqueue(
      final CollectionDAO collectionDAO,
      final MeterRegistry registry,
      final String entityId,
      final String entityFqn,
      final String entityType,
      final String failureReason) {
    final String normalizedEntityId = normalize(entityId);
    final String normalizedEntityFqn = normalize(entityFqn);
    final String normalizedEntityType = normalize(entityType);

    if (!normalizedEntityId.isEmpty() || !normalizedEntityFqn.isEmpty()) {
      if (collectionDAO == null) {
        LOG.debug(
            "Skipping search retry queue insert because CollectionDAO is not initialized yet.");
      } else {
        insertRow(
            collectionDAO,
            registry,
            normalizedEntityId,
            normalizedEntityFqn,
            normalizedEntityType,
            failureReason);
      }
    }
  }

  private static void insertRow(
      final CollectionDAO collectionDAO,
      final MeterRegistry registry,
      final String entityId,
      final String entityFqn,
      final String entityType,
      final String failureReason) {
    try {
      final String reason = truncate(failureReason);
      DeadlockRetry.run(
          () ->
              collectionDAO
                  .searchIndexRetryQueueDAO()
                  .enqueue(
                      entityId, entityFqn, entityType, current -> reasonForRow(current, reason)));
      registry.counter("search.retry.enqueued").increment();
    } catch (RuntimeException e) {
      reportEnqueueFailure(registry, entityId, entityFqn, e);
    }
  }

  /** A failed chunk refresh reported after its replay ended retains the attempt it came from. */
  static boolean enqueueRetry(
      CollectionDAO collectionDAO,
      SearchIndexRetryRecord record,
      String status,
      String failureReason) {
    boolean exhausted = false;
    try {
      String reason = preservePropagationContext(record.getFailureReason(), failureReason);
      String savedStatus =
          DeadlockRetry.execute(
              () ->
                  collectionDAO
                      .searchIndexRetryQueueDAO()
                      .enqueueRetry(
                          record,
                          status,
                          current -> mergePropagationContext(current.getFailureReason(), reason)));
      Metrics.counter("search.retry.enqueued").increment();
      exhausted = STATUS_FAILED.equals(savedStatus);
    } catch (RuntimeException e) {
      reportEnqueueFailure(Metrics.globalRegistry, record.getEntityId(), record.getEntityFqn(), e);
    }
    return exhausted;
  }

  static void enqueueDeferred(
      final CollectionDAO collectionDAO, final SearchIndexRetryRecord record, final String status) {
    try {
      DeadlockRetry.run(
          () ->
              collectionDAO
                  .searchIndexRetryQueueDAO()
                  .enqueueDeferred(record, status, current -> deferredReason(record, current)));
      Metrics.counter("search.retry.enqueued").increment();
    } catch (RuntimeException e) {
      reportEnqueueFailure(Metrics.globalRegistry, record.getEntityId(), record.getEntityFqn(), e);
    }
  }

  private static String deferredReason(
      final SearchIndexRetryRecord record, final SearchIndexRetryRecord current) {
    final String reason = record.getFailureReason();
    final String stored = current.getFailureReason();
    return stored == null || stored.equals(reason)
        ? reason
        : mergePropagationContext(stored, reason);
  }

  private static void reportEnqueueFailure(
      MeterRegistry registry, String entityId, String entityFqn, RuntimeException e) {
    registry.counter("search.retry.enqueue_failed").increment();
    LOG.warn(
        "Failed to record search retry queue row for entityId={} entityFqn={}: {}",
        entityId,
        entityFqn,
        e.getMessage());
  }

  private static String reasonForRow(SearchIndexRetryRecord current, String reason) {
    String stored = current.getFailureReason();
    String toWrite = reason;
    if (getPropagationContextOrNull(reason) == null) {
      toWrite = preservePropagationContext(stored, reason);
    } else if (!STATUS_FAILED.equals(current.getStatus())) {
      toWrite = mergePropagationContext(stored, reason);
    }
    return toWrite;
  }

  public static String failureReason(String operation, Throwable failure) {
    String safeOperation = normalize(operation);
    String message =
        failure != null && failure.getMessage() != null && !failure.getMessage().isEmpty()
            ? failure.getMessage()
            : failure != null ? failure.getClass().getSimpleName() : "Unknown failure";
    if (safeOperation.isEmpty()) {
      return truncate(message);
    }
    return truncate(safeOperation + ": " + message);
  }

  static String withPropagationContext(
      String failureReason, ChangeDescription propagationChangeDescription) {
    if (propagationChangeDescription == null) {
      return truncate(failureReason);
    }
    String encodedContext =
        Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(
                JsonUtils.pojoToJson(propagationChangeDescription)
                    .getBytes(StandardCharsets.UTF_8));
    String visibleReason = truncate(failureReason);
    return (visibleReason == null ? "" : visibleReason)
        + PROPAGATION_CONTEXT_MARKER
        + encodedContext;
  }

  static ChangeDescription getPropagationContext(String failureReason) {
    if (failureReason == null) {
      return null;
    }
    int markerIndex = failureReason.lastIndexOf(PROPAGATION_CONTEXT_MARKER);
    if (markerIndex < 0) {
      return null;
    }
    String encodedContext =
        failureReason.substring(markerIndex + PROPAGATION_CONTEXT_MARKER.length());
    try {
      String json =
          new String(Base64.getUrlDecoder().decode(encodedContext), StandardCharsets.UTF_8);
      return JsonUtils.readValue(json, ChangeDescription.class);
    } catch (Exception e) {
      throw new IllegalArgumentException("Invalid search propagation retry context", e);
    }
  }

  public static String visibleFailureReason(String failureReason) {
    if (failureReason == null) {
      return null;
    }
    int markerIndex = failureReason.lastIndexOf(PROPAGATION_CONTEXT_MARKER);
    return markerIndex < 0 ? failureReason : failureReason.substring(0, markerIndex);
  }

  /** Joins queued field changes in catalog version order, retaining every tag delta for replay. */
  static String mergePropagationContext(String storedReason, String incomingReason) {
    ChangeDescription stored = getPropagationContextOrNull(storedReason);
    ChangeDescription incoming = getPropagationContextOrNull(incomingReason);
    String merged = incomingReason;
    if (stored != null && incoming != null) {
      merged =
          withPropagationContext(
              visibleFailureReason(incomingReason), joinContexts(stored, incoming));
    }
    return merged;
  }

  private static ChangeDescription joinContexts(
      ChangeDescription stored, ChangeDescription incoming) {
    Set<String> storedNames = fieldNames(stored);
    Set<String> incomingNames = fieldNames(incoming);
    Predicate<String> incomingWins =
        name ->
            incomingNames.contains(name)
                && (!storedNames.contains(name)
                    || versionOf(incoming, name) >= versionOf(stored, name));
    Predicate<FieldChange> keepStored =
        field -> Entity.FIELD_TAGS.equals(field.getName()) || !incomingWins.test(field.getName());
    Predicate<FieldChange> keepIncoming =
        field -> Entity.FIELD_TAGS.equals(field.getName()) || incomingWins.test(field.getName());
    ChangeDescription joined =
        new ChangeDescription()
            .withPreviousVersion(
                stored.getPreviousVersion() != null
                    ? stored.getPreviousVersion()
                    : incoming.getPreviousVersion())
            .withFieldsAdded(
                join(stored.getFieldsAdded(), incoming.getFieldsAdded(), keepStored, keepIncoming))
            .withFieldsUpdated(
                join(
                    stored.getFieldsUpdated(),
                    incoming.getFieldsUpdated(),
                    keepStored,
                    keepIncoming))
            .withFieldsDeleted(
                join(
                    stored.getFieldsDeleted(),
                    incoming.getFieldsDeleted(),
                    keepStored,
                    keepIncoming));
    // Change summaries allow per-field metadata, keeping the durable payload readable by older
    // workers and preserving the selected versions through later replay copies.
    ChangeSummaryMap summary = new ChangeSummaryMap();
    fieldNames(joined)
        .forEach(
            name ->
                summary.withAdditionalProperty(
                    name,
                    new ChangeSummary()
                        .withAdditionalProperty(
                            RETRY_FIELD_VERSION,
                            incomingWins.test(name)
                                ? versionOf(incoming, name)
                                : versionOf(stored, name))));
    return joined.withChangeSummary(summary);
  }

  private static double versionOf(ChangeDescription change, String name) {
    Object fieldVersion =
        Optional.ofNullable(change.getChangeSummary())
            .map(ChangeSummaryMap::getAdditionalProperties)
            .map(summaries -> summaries.get(name))
            .map(ChangeSummary::getAdditionalProperties)
            .map(properties -> properties.get(RETRY_FIELD_VERSION))
            .orElse(null);
    Double previousVersion = change.getPreviousVersion();
    return fieldVersion instanceof Number number
        ? number.doubleValue()
        : previousVersion == null ? 0.0 : previousVersion;
  }

  private static Set<String> fieldNames(ChangeDescription change) {
    return Stream.of(change.getFieldsAdded(), change.getFieldsUpdated(), change.getFieldsDeleted())
        .flatMap(SearchIndexRetryQueue::changesOf)
        .map(FieldChange::getName)
        .collect(Collectors.toSet());
  }

  private static List<FieldChange> join(
      List<FieldChange> stored,
      List<FieldChange> incoming,
      Predicate<FieldChange> keepStored,
      Predicate<FieldChange> keepIncoming) {
    return Stream.concat(
            changesOf(stored).filter(keepStored), changesOf(incoming).filter(keepIncoming))
        .distinct()
        .toList();
  }

  private static Stream<FieldChange> changesOf(List<FieldChange> changes) {
    return changes == null ? Stream.empty() : changes.stream();
  }

  private static ChangeDescription getPropagationContextOrNull(String reason) {
    ChangeDescription context;
    try {
      context = getPropagationContext(reason);
    } catch (IllegalArgumentException e) {
      LOG.debug("Ignoring an unreadable search propagation retry context: {}", e.getMessage());
      context = null;
    }
    return context;
  }

  static String preservePropagationContext(String existingReason, String newReason) {
    if (existingReason == null) {
      return truncate(newReason);
    }
    int markerIndex = existingReason.lastIndexOf(PROPAGATION_CONTEXT_MARKER);
    if (markerIndex < 0) {
      return truncate(newReason);
    }
    String visibleReason = truncate(newReason);
    return (visibleReason == null ? "" : visibleReason) + existingReason.substring(markerIndex);
  }

  public static String normalize(String value) {
    if (value == null) {
      return "";
    }
    return value.trim();
  }

  public static boolean isUuid(String value) {
    try {
      UUID.fromString(value);
      return true;
    } catch (Exception e) {
      return false;
    }
  }

  public static boolean isRetryableStatusCode(int status) {
    if (status == 429 || status >= 500) {
      return true;
    }
    return status < 400;
  }

  private static String truncate(String value) {
    if (value == null) {
      return null;
    }
    int markerIndex = value.lastIndexOf(PROPAGATION_CONTEXT_MARKER);
    if (markerIndex >= 0) {
      return truncate(value.substring(0, markerIndex)) + value.substring(markerIndex);
    }
    if (value.length() <= MAX_REASON_LENGTH) {
      return value;
    }
    return value.substring(0, MAX_REASON_LENGTH);
  }
}
