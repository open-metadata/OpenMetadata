package org.openmetadata.service.resources.ai;

import org.openmetadata.schema.api.ai.CreateAISkill;
import org.openmetadata.schema.entity.ai.AISkill;
import org.openmetadata.service.mapper.EntityMapper;

public class AISkillMapper implements EntityMapper<AISkill, CreateAISkill> {
  @Override
  public AISkill createToEntity(CreateAISkill request, String user) {
    RegistryWriteContract.SKILL.validateCreate(request);
    return copy(new AISkill(), request, user)
        .withInstructions(request.getInstructions())
        .withTrigger(request.getTrigger())
        .withAllowedTools(request.getAllowedTools())
        .withRuntime(request.getRuntime())
        .withFiles(request.getFiles())
        .withUsedByAgents(request.getUsedByAgents())
        .withDataSources(request.getDataSources())
        .withSource(request.getSource());
  }
}
