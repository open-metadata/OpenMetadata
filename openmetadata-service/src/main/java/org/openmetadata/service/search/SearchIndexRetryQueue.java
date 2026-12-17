package org.openmetadata.service.search;

import io.micrometer.core.instrument.Metrics;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.SearchReindexDAOs.SearchIndexRetryQueueDAO;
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

  // A row still to be replayed, or being replayed, whose change a new change of the same entity
  // joins. A FAILED row has used its attempts; a new failure replaces it, as before.
  private static final Set<String> WAITING_STATUSES =
      Set.of(STATUS_PENDING, STATUS_PENDING_RETRY_1, STATUS_PENDING_RETRY_2, STATUS_IN_PROGRESS);

  // Concurrent writes to one row are rare (two failures of one parent at once); past these
  // attempts the last merge is written with the plain upsert.
  private static final int MERGE_ATTEMPTS = 3;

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
    String normalizedEntityId = normalize(entityId);
    String normalizedEntityFqn = normalize(entityFqn);
    String normalizedEntityType = normalize(entityType);

    if (normalizedEntityId.isEmpty() && normalizedEntityFqn.isEmpty()) {
      return;
    }

    CollectionDAO collectionDAO = Entity.getCollectionDAO();
    if (collectionDAO == null) {
      LOG.debug("Skipping search retry queue insert because CollectionDAO is not initialized yet.");
      return;
    }

    try {
      write(
          collectionDAO.searchIndexRetryQueueDAO(),
          normalizedEntityId,
          normalizedEntityFqn,
          normalizedEntityType,
          truncate(failureReason));
      Metrics.counter("search.retry.enqueued").increment();
    } catch (Exception e) {
      LOG.warn(
          "Failed to record search retry queue row for entityId={} entityFqn={}: {}",
          normalizedEntityId,
          normalizedEntityFqn,
          e.getMessage());
    }
  }

  /**
   * Queues the reason on the entity's row. The row holds one propagation change per entity, so a
   * change queued while an earlier one still waits there joins it ({@link
   * #mergePropagationContext}) instead of replacing it: a change that names fewer fields, such as
   * the owners and domains a failed reconcile requeues, would otherwise drop the replay of the
   * other fields, such as a tag change whose update-by-query failed. The merge is written only
   * while the row still holds what was read.
   */
  private static void write(
      SearchIndexRetryQueueDAO queue,
      String entityId,
      String entityFqn,
      String entityType,
      String reason) {
    String toWrite = reason;
    boolean written = false;
    if (getPropagationContextOrNull(reason) != null) {
      for (int attempt = 0; attempt < MERGE_ATTEMPTS && !written; attempt++) {
        SearchIndexRetryRecord current = queue.findByEntity(entityId, entityFqn);
        if (current == null
            || !WAITING_STATUSES.contains(current.getStatus())
            || current.getFailureReason() == null) {
          toWrite = reason;
          break;
        }
        toWrite = mergePropagationContext(current.getFailureReason(), reason);
        written =
            queue.replaceFailureReasonIfCurrent(
                    entityId,
                    entityFqn,
                    current.getFailureReason(),
                    toWrite,
                    STATUS_PENDING,
                    entityType)
                == 1;
      }
    }
    if (!written) {
      queue.upsert(entityId, entityFqn, toWrite, STATUS_PENDING, entityType);
    }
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

  /**
   * The incoming reason, with its propagation change joined to the one the stored reason carries.
   * A field both changes name is taken from the incoming, newer change, except tags: each change
   * carries a tag delta, and the replay keeps of each delta only what still holds on the parent
   * (an added tag still there, a removed tag still gone), so both deltas are kept. The replay
   * likewise drops a queued value the parent no longer has, so joining an older change cannot put
   * an older value back. The previous version is the stored change's, where the joined change
   * starts. Without a readable stored change the incoming reason is returned as it is.
   */
  static String mergePropagationContext(String storedReason, String incomingReason) {
    ChangeDescription stored = getPropagationContextOrNull(storedReason);
    ChangeDescription incoming = getPropagationContextOrNull(incomingReason);
    String merged = incomingReason;
    if (stored != null && incoming != null) {
      Set<String> newer =
          Stream.of(
                  incoming.getFieldsAdded(),
                  incoming.getFieldsUpdated(),
                  incoming.getFieldsDeleted())
              .flatMap(SearchIndexRetryQueue::changesOf)
              .map(FieldChange::getName)
              .filter(name -> !Entity.FIELD_TAGS.equals(name))
              .collect(Collectors.toSet());
      Predicate<FieldChange> kept = change -> !newer.contains(change.getName());
      ChangeDescription joined =
          new ChangeDescription()
              .withPreviousVersion(
                  stored.getPreviousVersion() != null
                      ? stored.getPreviousVersion()
                      : incoming.getPreviousVersion())
              .withFieldsAdded(join(stored.getFieldsAdded(), incoming.getFieldsAdded(), kept))
              .withFieldsUpdated(join(stored.getFieldsUpdated(), incoming.getFieldsUpdated(), kept))
              .withFieldsDeleted(
                  join(stored.getFieldsDeleted(), incoming.getFieldsDeleted(), kept));
      merged = withPropagationContext(visibleFailureReason(incomingReason), joined);
    }
    return merged;
  }

  private static List<FieldChange> join(
      List<FieldChange> stored, List<FieldChange> incoming, Predicate<FieldChange> kept) {
    return Stream.concat(changesOf(stored).filter(kept), changesOf(incoming)).distinct().toList();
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
