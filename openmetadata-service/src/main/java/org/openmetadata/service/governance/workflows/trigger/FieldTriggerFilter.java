package org.openmetadata.service.governance.workflows.trigger;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import java.util.ArrayList;
import java.util.List;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.service.governance.workflows.TriggeringChange;
import org.openmetadata.service.governance.workflows.elements.triggers.WorkflowTriggerFilters;

/**
 * The trigger's {@code include} and {@code exclude} fields, judged on the change the event's
 * version made: a version with no change passes only when the event may carry none (a create); a
 * change with no field passes; otherwise one changed field must be a trigger field of the entity
 * type that include and exclude let through.
 */
public record FieldTriggerFilter(String entityType, List<String> include, List<String> exclude)
    implements TriggerFilter {
  public FieldTriggerFilter {
    include = include == null ? null : List.copyOf(include);
    exclude = exclude == null ? null : List.copyOf(exclude);
  }

  @Override
  public boolean passes(EntityAtEvent at) {
    ChangeDescription change = at.change();
    return change == null
        ? TriggeringChange.mayCarryNoChange(at.eventType())
        : anyFieldTriggers(changedFields(change));
  }

  private boolean anyFieldTriggers(List<FieldChange> fields) {
    return fields.isEmpty()
        || fields.stream()
            .anyMatch(
                field ->
                    WorkflowTriggerFilters.fieldTriggers(
                        entityType, field.getName(), include, exclude));
  }

  private static List<FieldChange> changedFields(ChangeDescription change) {
    List<FieldChange> fields = new ArrayList<>(listOrEmpty(change.getFieldsAdded()));
    fields.addAll(listOrEmpty(change.getFieldsDeleted()));
    fields.addAll(listOrEmpty(change.getFieldsUpdated()));
    return fields;
  }
}
