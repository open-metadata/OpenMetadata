package org.openmetadata.service.resources.processmodels;

import org.openmetadata.schema.api.data.CreateProcessModel;
import org.openmetadata.schema.entity.data.ProcessModel;
import org.openmetadata.service.mapper.EntityMapper;

public class ProcessModelMapper implements EntityMapper<ProcessModel, CreateProcessModel> {
  @Override
  public ProcessModel createToEntity(CreateProcessModel create, String user) {
    return copy(new ProcessModel(), create, user);
  }
}
