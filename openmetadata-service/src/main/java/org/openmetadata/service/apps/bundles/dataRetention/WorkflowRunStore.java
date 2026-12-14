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
import org.openmetadata.service.jdbi3.WorkflowDocStoreDAOs.WorkflowInstanceTimeSeriesDAO.ExpiredRun;
import org.openmetadata.service.jdbi3.WorkflowDocStoreDAOs.WorkflowInstanceTimeSeriesDAO.ExpiredRunPage;

/** The rows a pass of workflow-run retention reads and deletes: runs, their states and starts. */
interface WorkflowRunStore {
  /** The page of ended runs past the cutoff that retention may delete. */
  List<ExpiredRun> expiredRuns(ExpiredRunPage page, List<String> endedStatuses);

  /** Deletes the stage states of the runs and returns how many went. */
  int deleteStates(List<String> runIds);

  /** Deletes the runs and returns how many went. */
  int deleteRuns(List<String> runIds);

  /** Deletes the start records of the runs and returns how many went. */
  int deleteStarts(List<String> runIds);
}
