/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
package org.openmetadata.service.governance.workflows;

import java.util.HashSet;
import java.util.Set;
import org.flowable.common.engine.impl.db.DbSqlSessionFactory;
import org.flowable.engine.impl.cfg.ProcessEngineConfigurationImpl;

/**
 * On MySQL, the deletes that end a workflow run read only their own rows. Each removes a run's
 * rows by a non-unique column, such as {@code ACT_RU_ACTINST} by process instance. MySQL plans it
 * from table statistics, which lag behind the small, fast-changing engine tables: when a run owns
 * more rows than the table's row estimate, the delete scans the whole table. A scanning delete
 * waits on every row another transaction inserted and has not committed, so two runs ending at
 * the same time deadlock. The copies in {@link #MAPPER} carry an {@code INDEX} hint, which keeps
 * each delete on the index for its column. See
 * ADR:2026-12-21-workflow-steps-lock-a-guard-row-per-entity-first.
 */
final class RunDeletesUseTheirIndex extends DbSqlSessionFactory {
  static final String MAPPER =
      "org/openmetadata/service/governance/workflows/RunDeletesUseTheirIndex.xml";
  static final String SUFFIX = "UsingItsIndex";
  static final Set<String> STATEMENTS =
      Set.of(
          "deleteActivityInstancesByProcessInstanceId",
          "deleteTasksByExecutionId",
          "deleteVariableInstancesByExecutionId",
          "deleteVariableInstancesByTaskId",
          "deleteIdentityLinksByTaskId",
          "deleteIdentityLinksByProcessInstanceId",
          "deleteEventSubscriptionsByExecutionId");

  RunDeletesUseTheirIndex(boolean usePrefixId) {
    super(usePrefixId);
  }

  static void install(ProcessEngineConfigurationImpl configuration) {
    configuration.setDbSqlSessionFactory(
        new RunDeletesUseTheirIndex(configuration.isUsePrefixId()));
    // Flowable's service configurators add their own mappers to this set later.
    configuration.setCustomMybatisXMLMappers(new HashSet<>(Set.of(MAPPER)));
  }

  @Override
  public String mapStatement(String statement) {
    String mapped = super.mapStatement(statement);
    return STATEMENTS.contains(mapped) ? mapped + SUFFIX : mapped;
  }
}
