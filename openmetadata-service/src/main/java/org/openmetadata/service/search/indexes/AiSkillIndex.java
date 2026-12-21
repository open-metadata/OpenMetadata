package org.openmetadata.service.search.indexes;

import java.util.Map;
import java.util.Set;
import org.openmetadata.schema.entity.ai.AISkill;
import org.openmetadata.service.Entity;

public record AiSkillIndex(AISkill skill) implements TaggableIndex, LineageIndex {
  @Override
  public Object getEntity() {
    return skill;
  }

  @Override
  public String getEntityTypeName() {
    return Entity.AI_SKILL;
  }

  @Override
  public Set<String> getExcludedFields() {
    return Set.of("instructions", "files");
  }

  @Override
  public Set<String> getRetiredFields() {
    return Set.of("usedByAgents", "dataSources");
  }

  @Override
  public Map<String, Object> buildSearchIndexDocInternal(final Map<String, Object> doc) {
    return doc;
  }
}
