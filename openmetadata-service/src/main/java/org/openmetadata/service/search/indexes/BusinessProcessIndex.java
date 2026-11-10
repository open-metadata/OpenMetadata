package org.openmetadata.service.search.indexes;

import java.util.Map;
import java.util.Set;
import org.openmetadata.schema.entity.data.BusinessProcess;
import org.openmetadata.service.Entity;

public record BusinessProcessIndex(BusinessProcess businessProcess) implements TaggableIndex {
  private static final Set<String> EXCLUDED_FIELDS = Set.of("document");

  @Override
  public Object getEntity() {
    return businessProcess;
  }

  @Override
  public String getEntityTypeName() {
    return Entity.BUSINESS_PROCESS;
  }

  @Override
  public Set<String> getExcludedFields() {
    return EXCLUDED_FIELDS;
  }

  @Override
  public Map<String, Object> buildSearchIndexDocInternal(Map<String, Object> doc) {
    return doc;
  }
}
