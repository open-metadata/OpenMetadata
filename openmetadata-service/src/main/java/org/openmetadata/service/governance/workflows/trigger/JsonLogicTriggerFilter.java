package org.openmetadata.service.governance.workflows.trigger;

import org.openmetadata.service.governance.workflows.elements.triggers.impl.TriggerEntityFilter;

/**
 * The trigger's JSON logic filter for one entity type, an exclusion: an entity it matches does not
 * start the workflow. No filter excludes nothing.
 */
public record JsonLogicTriggerFilter(String filterLogic) implements TriggerFilter {
  @Override
  public boolean passes(EntityAtEvent at) {
    return !TriggerEntityFilter.excludes(filterLogic, at.entity());
  }
}
