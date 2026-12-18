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

import org.flowable.engine.impl.delegate.invocation.DelegateInvocation;
import org.flowable.engine.impl.delegate.invocation.JavaDelegateInvocation;
import org.flowable.engine.impl.delegate.invocation.TaskListenerInvocation;
import org.flowable.engine.impl.interceptor.DelegateInterceptor;
import org.openmetadata.service.jdbi3.WorkflowTransaction;

/**
 * Runs each workflow step, a service task's delegate or a user task's listener, in a savepoint of
 * the OpenMetadata transaction. A step that fails with a BPMN error takes its node's error path in
 * the same transaction, so its savepoint undoes the writes it made first: a failed step leaves none
 * of them (ADR:2026-12-16-workflow-commands-commit-in-the-om-transaction). Any other failure fails
 * the whole command, which rolls back anyway. Execution listeners take no error path and run as
 * they are.
 */
final class StepSavepoints implements DelegateInterceptor {
  @Override
  public void handleInvocation(DelegateInvocation invocation) {
    if (invocation instanceof JavaDelegateInvocation
        || invocation instanceof TaskListenerInvocation) {
      WorkflowTransaction.inSavepoint(
          () -> {
            invocation.proceed();
            return null;
          });
    } else {
      invocation.proceed();
    }
  }
}
