package org.openmetadata.service.resources.businessprocesses;

import org.openmetadata.schema.api.data.CreateBusinessProcess;
import org.openmetadata.schema.entity.data.BusinessProcess;
import org.openmetadata.service.mapper.EntityMapper;

public class BusinessProcessMapper implements EntityMapper<BusinessProcess, CreateBusinessProcess> {
  @Override
  public BusinessProcess createToEntity(CreateBusinessProcess create, String user) {
    return copy(new BusinessProcess(), create, user)
        .withProcessCategory(create.getProcessCategory());
  }
}
