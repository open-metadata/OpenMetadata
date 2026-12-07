package org.openmetadata.service.search;

import io.micrometer.core.instrument.Metrics;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.CollectionDAO;

@Slf4j
public final class SearchIndexRetryQueue {

  public static final String STATUS_PENDING = "PENDING";
  public static final String STATUS_PENDING_RETRY_1 = "PENDING_RETRY_1";
  public static final String STATUS_PENDING_RETRY_2 = "PENDING_RETRY_2";
  public static final String STATUS_IN_PROGRESS = "IN_PROGRESS";
  public static final String STATUS_COMPLETED = "COMPLETED";
  public static final String STATUS_FAILED = "FAILED";

  private static final int MAX_REASON_LENGTH = 8192;
  public static final String RESTORE_REASON = "restoreSearchPending";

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
      collectionDAO
          .searchIndexRetryQueueDAO()
          .upsert(
              normalizedEntityId,
              normalizedEntityFqn,
              truncate(failureReason),
              SearchIndexRetryQueue.STATUS_PENDING,
              normalizedEntityType);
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
   * Claims a row for an entity being restored, as the last write of the restore's transaction, so
   * a server that dies after the commit but before the search update leaves a row the worker
   * reclaims once it is stale
   * (ADR:2026-12-08-a-restore-claims-a-search-retry-row-until-search-is-updated). The row is keyed
   * by id alone, so no name can make the insert fail and other failures keep their own rows. An
   * existing claim for the entity is left as it is. Returns the claim token.
   */
  public static String claimForRestore(EntityInterface<?> entity) {
    String claimToken = UUID.randomUUID().toString();
    Entity.getCollectionDAO()
        .searchIndexRetryQueueDAO()
        .insertClaimedIfAbsent(
            entity.getId().toString(),
            "",
            RESTORE_REASON,
            entity.getEntityReference().getType(),
            claimToken);
    return claimToken;
  }

  /** Removes the row {@link #claimForRestore} wrote, unless the worker has reclaimed it since. */
  public static void releaseRestoreClaim(EntityInterface<?> entity, String claimToken) {
    Entity.getCollectionDAO()
        .searchIndexRetryQueueDAO()
        .deleteClaimed(entity.getId().toString(), "", claimToken);
  }

  /** Hands a restore whose search update failed to the worker right away. */
  public static void requeueRestore(EntityInterface<?> entity, Throwable failure) {
    enqueue(
        entity.getId().toString(),
        "",
        entity.getEntityReference().getType(),
        failureReason(RESTORE_REASON, failure));
  }

  /** True for a row written by a restore, whose replay must also restore the descendants. */
  public static boolean isRestoreReplay(String failureReason) {
    return normalize(visibleFailureReason(failureReason)).startsWith(RESTORE_REASON);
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

  static String preservePropagationContext(String existingReason, String failureReason) {
    String newReason =
        isRestoreReplay(existingReason) && !isRestoreReplay(failureReason)
            ? RESTORE_REASON + ": " + failureReason
            : failureReason;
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
