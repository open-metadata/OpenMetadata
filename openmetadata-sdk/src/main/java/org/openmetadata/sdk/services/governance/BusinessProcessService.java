package org.openmetadata.sdk.services.governance;

import org.openmetadata.schema.api.data.CreateBusinessProcess;
import org.openmetadata.schema.entity.data.BusinessProcess;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpClient;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.services.EntityServiceBase;

public class BusinessProcessService extends EntityServiceBase<BusinessProcess> {
  public BusinessProcessService(HttpClient httpClient) {
    super(httpClient, "/v1/businessProcesses");
  }

  @Override
  protected Class<BusinessProcess> getEntityClass() {
    return BusinessProcess.class;
  }

  public BusinessProcess create(CreateBusinessProcess request) throws OpenMetadataException {
    return httpClient.execute(HttpMethod.POST, basePath, request, BusinessProcess.class);
  }
}
