package org.openmetadata.service.alerting.matching;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.service.Entity.FIELD_DATA_PRODUCTS;
import static org.openmetadata.service.Entity.FIELD_DELETED;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Predicate;
import org.openmetadata.schema.exception.JsonParsingException;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Reads membership deltas and asset snapshots without re-reading the current state. */
final class DataProductMembershipChanges {
  private static final Logger LOG = LoggerFactory.getLogger(DataProductMembershipChanges.class);

  private DataProductMembershipChanges() {}

  static boolean matches(ChangeEvent event, Predicate<Set<String>> matchesIds) {
    return isAssetEvent(event)
        && event.getEventType() != null
        && switch (event.getEventType()) {
          case ENTITY_UPDATED -> event.getChangeDescription() != null
              && matchesIds.test(updatedProductIds(event));
            // A lifecycle event changes asset availability even without a relationship delta.
          case ENTITY_CREATED, ENTITY_SOFT_DELETED, ENTITY_DELETED, ENTITY_RESTORED -> matchesIds
              .test(snapshotProductIds(event, false));
          default -> false;
        };
  }

  static boolean matchesAssetUpdate(ChangeEvent event, Predicate<Set<String>> matchesIds) {
    return isAssetEvent(event)
        && event.getEventType() == EventType.ENTITY_UPDATED
        && matchesIds.test(snapshotProductIds(event, true));
  }

  private static boolean isAssetEvent(ChangeEvent event) {
    return event != null
        && event.getEntityType() != null
        && !Entity.DATA_PRODUCT.equals(event.getEntityType())
        && !Entity.THREAD.equals(event.getEntityType())
        && !Entity.CONVERSATION.equals(event.getEntityType());
  }

  // Read the event snapshot, not the current repository or search index: an asset may be
  // deleted or have moved to another product before the alert is evaluated.
  private static Set<String> snapshotProductIds(ChangeEvent event, boolean requireLiveAsset) {
    Set<String> ids = Set.of();
    try {
      JsonNode entity = JsonUtils.readOrConvertValue(event.getEntity(), JsonNode.class);
      if (entity != null
          && entity.isObject()
          && (!requireLiveAsset || !entity.path("deleted").asBoolean(false))) {
        ids = productIds(entity.get(FIELD_DATA_PRODUCTS));
      }
    } catch (IllegalArgumentException | JsonParsingException e) {
      LOG.warn("Skipping unreadable asset membership snapshot ({})", e.getClass().getSimpleName());
    }
    return ids;
  }

  private static Set<String> updatedProductIds(ChangeEvent event) {
    ChangeDescription change = event.getChangeDescription();
    Set<String> ids = changedIds(change);
    if (listOrEmpty(change.getFieldsUpdated()).stream()
        .anyMatch(DataProductMembershipChanges::isRestoration)) {
      // Ingestion can restore by PUT, which records an update instead of ENTITY_RESTORED.
      ids.addAll(snapshotProductIds(event, true));
    }
    return ids;
  }

  private static boolean isRestoration(FieldChange field) {
    return field != null
        && FIELD_DELETED.equals(field.getName())
        && Boolean.TRUE.equals(field.getOldValue())
        && Boolean.FALSE.equals(field.getNewValue());
  }

  private static Set<String> changedIds(ChangeDescription change) {
    Set<String> ids = new HashSet<>();
    listOrEmpty(change.getFieldsAdded()).forEach(field -> collect(ids, field, false, true));
    listOrEmpty(change.getFieldsDeleted()).forEach(field -> collect(ids, field, true, false));
    listOrEmpty(change.getFieldsUpdated()).forEach(field -> collect(ids, field, true, true));
    return ids;
  }

  private static void collect(
      Set<String> ids, FieldChange field, boolean readOld, boolean readNew) {
    if (field != null && FIELD_DATA_PRODUCTS.equals(field.getName())) {
      try {
        Set<String> before = readOld ? productIds(field.getOldValue()) : Set.of();
        Set<String> after = readNew ? productIds(field.getNewValue()) : Set.of();
        before.stream().filter(id -> !after.contains(id)).forEach(ids::add);
        after.stream().filter(id -> !before.contains(id)).forEach(ids::add);
      } catch (IllegalArgumentException | JsonParsingException e) {
        // Treating malformed data as empty would invent a departure. Avoid logging field values.
        LOG.warn(
            "Skipping unreadable '{}' membership change ({})",
            field.getName(),
            e.getClass().getSimpleName());
      }
    }
  }

  private static Set<String> productIds(Object value) {
    Set<String> ids = new HashSet<>();
    if (value != null) {
      JsonNode list = JsonUtils.readOrConvertValue(value, JsonNode.class);
      if (list != null && !list.isNull() && !list.isArray()) {
        throw new IllegalArgumentException("Expected a list of data product references");
      }
      if (list != null && list.isArray()) {
        for (JsonNode ref : list) {
          addProductId(ids, ref);
        }
      }
    }
    return ids;
  }

  private static void addProductId(Set<String> ids, JsonNode reference) {
    JsonNode id = reference.path("id");
    if (!reference.path("inherited").asBoolean(false)
        && id.isTextual()
        && !id.textValue().isBlank()) {
      ids.add(id.textValue());
    }
  }
}
