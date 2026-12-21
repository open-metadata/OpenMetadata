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

import org.flowable.common.engine.impl.interceptor.CommandContext;
import org.flowable.job.service.JobHandler;
import org.flowable.job.service.impl.persistence.entity.JobEntity;
import org.flowable.variable.api.delegate.VariableScope;
import org.openmetadata.schema.utils.JsonUtils;

/**
 * Runs a {@link FollowUps} job. The async executor runs it on an engine thread, in the job's own
 * command, which the transaction bridge runs in a unit on the engine pool; a failure fails that
 * unit, and Flowable retries the job.
 */
final class WorkflowFollowUp implements JobHandler {
  static final String TYPE = "omFollowUp";

  @Override
  public String getType() {
    return TYPE;
  }

  @Override
  public void execute(
      JobEntity job, String configuration, VariableScope scope, CommandContext context) {
    FollowUps.FollowUp followUp = JsonUtils.readValue(configuration, FollowUps.FollowUp.class);
    FollowUps.kind(followUp.type()).accept(followUp.configuration());
  }
}
