package org.openmetadata.sdk.services.ai;

import org.openmetadata.schema.api.ai.CreateAISkill;
import org.openmetadata.schema.entity.ai.AISkill;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpClient;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.services.EntityServiceBase;

public class AISkillService extends EntityServiceBase<AISkill> {
  public AISkillService(HttpClient httpClient) {
    super(httpClient, "/v1/aiSkills");
  }

  @Override
  protected Class<AISkill> getEntityClass() {
    return AISkill.class;
  }

  public AISkill create(CreateAISkill request) throws OpenMetadataException {
    return httpClient.execute(HttpMethod.POST, basePath, request, AISkill.class);
  }
}
