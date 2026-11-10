package org.openmetadata.sdk.services.governance;

import org.openmetadata.schema.api.data.CreateProcessModel;
import org.openmetadata.schema.entity.data.ProcessModel;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpClient;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.services.EntityServiceBase;

public class ProcessModelService extends EntityServiceBase<ProcessModel> {
  public ProcessModelService(HttpClient httpClient) {
    super(httpClient, "/v1/processModels");
  }

  @Override
  protected Class<ProcessModel> getEntityClass() {
    return ProcessModel.class;
  }

  public ProcessModel create(CreateProcessModel request) throws OpenMetadataException {
    return httpClient.execute(HttpMethod.POST, basePath, request, ProcessModel.class);
  }
}
