package org.openmetadata.service.governance.workflows.flowable.sql;

import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

public interface SqlMapper {
  @Update(
      "UPDATE ACT_RU_EXECUTION SET LOCK_OWNER_ = NULL, LOCK_TIME_ = NULL WHERE ID_ = #{executionId}")
  void unlockExecution(@Param("executionId") String executionId);

  @Update("UPDATE ACT_RU_JOB SET LOCK_OWNER_ = NULL, LOCK_EXP_TIME_ = NULL WHERE ID_ = #{jobId}")
  void unlockJob(@Param("jobId") String jobId);

  /** The engine writes this row only when it upgrades its schema, so nothing else waits on it. */
  @Select("SELECT VALUE_ FROM ACT_GE_PROPERTY WHERE NAME_ = 'schema.version' FOR UPDATE")
  String lockDeployments();
}
