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

package org.openmetadata.service.tasks;

import org.openmetadata.schema.jobs.BackgroundJob;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.workflows.WorkflowEventConsumer;
import org.openmetadata.service.governance.workflows.inheritance.ParentChange;
import org.openmetadata.service.jobs.BackgroundJobTypes;
import org.openmetadata.service.jobs.JobHandler;

/**
 * Runs the assignee refresh a parent's change starts as a durable background job, off the
 * change-event consumer: walking every open task under a large parent would otherwise hold up the
 * workflows of every later event. A refresh writes only what differs, so a job a lost or stopped
 * server left behind is safely run again.
 * ADR:2026-12-09-derived-task-assignees-follow-the-entity
 */
public class DerivedAssigneeRefreshJob implements JobHandler {

  /** Queues the refresh of the open tasks under the changed entity. */
  public static void enqueue(final ParentChange change) {
    Entity.getJobDAO()
        .insertJob(
            BackgroundJobTypes.DERIVED_ASSIGNEE_REFRESH,
            new DerivedAssigneeRefreshJob(),
            JsonUtils.pojoToJson(change),
            change.updatedBy() != null ? change.updatedBy() : WorkflowEventConsumer.GOVERNANCE_BOT,
            null);
  }

  @Override
  public void runJob(final BackgroundJob job) {
    DerivedAssigneeRefresh.refreshAfter(argsOf(job));
  }

  static ParentChange argsOf(final BackgroundJob job) {
    return JsonUtils.convertValue(job.getJobArgs(), ParentChange.class);
  }

  @Override
  public boolean sendStatusToWebSocket() {
    return false;
  }
}
