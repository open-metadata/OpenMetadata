package org.openmetadata.service.governance.workflows.trigger;

import java.util.List;

/** Passes when every filter passes, judged in order; no filter passes everything. */
public record AllOf(List<TriggerFilter> filters) implements TriggerFilter {
  public AllOf {
    filters = List.copyOf(filters);
  }

  @Override
  public boolean passes(EntityAtEvent at) {
    return filters.stream().allMatch(filter -> filter.passes(at));
  }
}
