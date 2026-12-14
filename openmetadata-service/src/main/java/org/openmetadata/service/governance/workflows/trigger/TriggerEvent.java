package org.openmetadata.service.governance.workflows.trigger;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.utils.JsonUtils;

/**
 * The parts of a change event the trigger index decides on, all read from the event itself: its
 * entity and event types, who made it, the fields its change names, and the provider of the entity
 * it carries.
 */
public record TriggerEvent(
    String entityType,
    String eventType,
    String userName,
    String impersonatedBy,
    List<String> changedFields,
    String provider) {
  private static final String PROVIDER_FIELD = "provider";

  public TriggerEvent {
    changedFields = List.copyOf(changedFields);
  }

  public static TriggerEvent of(ChangeEvent event) {
    return new TriggerEvent(
        event.getEntityType(),
        event.getEventType() == null ? null : event.getEventType().value(),
        event.getUserName(),
        event.getImpersonatedBy(),
        fieldsOf(event.getChangeDescription()),
        providerOf(event.getEntity()));
  }

  private static List<String> fieldsOf(ChangeDescription change) {
    List<FieldChange> fields = new ArrayList<>();
    if (change != null) {
      fields.addAll(listOrEmpty(change.getFieldsAdded()));
      fields.addAll(listOrEmpty(change.getFieldsUpdated()));
      fields.addAll(listOrEmpty(change.getFieldsDeleted()));
    }
    return fields.stream().map(FieldChange::getName).toList();
  }

  private static String providerOf(Object entity) {
    return entity == null
        ? null
        : JsonUtils.readOrConvertValue(entity, JsonNode.class).path(PROVIDER_FIELD).asText(null);
  }
}
