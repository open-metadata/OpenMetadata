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

package org.openmetadata.service.apps.bundles.dataRetention;

import java.util.List;
import org.openmetadata.service.governance.workflows.trigger.StartRecords;
import org.openmetadata.service.jdbi3.WorkflowDocStoreDAOs.WorkflowInstanceStateTimeSeriesDAO;
import org.openmetadata.service.jdbi3.WorkflowDocStoreDAOs.WorkflowInstanceTimeSeriesDAO;
import org.openmetadata.service.jdbi3.WorkflowDocStoreDAOs.WorkflowInstanceTimeSeriesDAO.ExpiredRun;
import org.openmetadata.service.jdbi3.WorkflowDocStoreDAOs.WorkflowInstanceTimeSeriesDAO.ExpiredRunPage;

/** {@link WorkflowRunStore} in the run and state time series and the start records. */
record JdbiWorkflowRunStore(
    WorkflowInstanceTimeSeriesDAO runs,
    WorkflowInstanceStateTimeSeriesDAO states,
    StartRecords starts)
    implements WorkflowRunStore {

  @Override
  public List<ExpiredRun> expiredRuns(ExpiredRunPage page, List<String> endedStatuses) {
    return runs.listExpiredRuns(page, endedStatuses);
  }

  @Override
  public int deleteStates(List<String> runIds) {
    return states.deleteByWorkflowInstanceIds(runIds);
  }

  @Override
  public int deleteRuns(List<String> runIds) {
    return runs.deleteByIds(runIds);
  }

  @Override
  public int deleteStarts(List<String> runIds) {
    return starts.deleteRuns(runIds);
  }
}
