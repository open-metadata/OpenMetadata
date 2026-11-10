package org.openmetadata.service.search.indexes;

import java.util.Map;
import java.util.Set;
import org.openmetadata.schema.entity.data.ProcessModel;
import org.openmetadata.service.Entity;

public record ProcessModelIndex(ProcessModel processModel) implements TaggableIndex {
  private static final Set<String> EXCLUDED_FIELDS = Set.of("document");

  @Override
  public Object getEntity() {
    return processModel;
  }

  @Override
  public String getEntityTypeName() {
    return Entity.PROCESS_MODEL;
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
