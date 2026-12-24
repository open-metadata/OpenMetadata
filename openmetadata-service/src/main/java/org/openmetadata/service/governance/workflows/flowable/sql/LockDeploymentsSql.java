package org.openmetadata.service.governance.workflows.flowable.sql;

import org.flowable.common.engine.impl.cmd.CustomSqlExecution;

/** Makes the changes of deployed workflows wait for each other until their transaction ends. */
public class LockDeploymentsSql implements CustomSqlExecution<SqlMapper, String> {

  @Override
  public Class<SqlMapper> getMapperClass() {
    return SqlMapper.class;
  }

  @Override
  public String execute(SqlMapper mapper) {
    return mapper.lockDeployments();
  }
}
