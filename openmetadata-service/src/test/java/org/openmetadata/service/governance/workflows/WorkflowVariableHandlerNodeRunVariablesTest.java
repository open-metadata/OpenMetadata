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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.flowable.engine.delegate.DelegateExecution;
import org.junit.jupiter.api.Test;

/** A node-run variable lives on the node's subprocess, so it ends when the node does. */
class WorkflowVariableHandlerNodeRunVariablesTest {

  @Test
  void aNodeRunVariableIsKeptLocallyOnTheNodesSubprocess() {
    DelegateExecution node = mock(DelegateExecution.class);
    DelegateExecution step = mock(DelegateExecution.class);
    when(step.getParent()).thenReturn(node);
    when(node.getCurrentActivityId()).thenReturn("Run-Metadata");
    when(node.getVariableLocal("Run-Metadata_waitDeadline")).thenReturn(42L);
    WorkflowVariableHandler variables = new WorkflowVariableHandler(step);

    variables.setNodeRunVariable("waiting", true);

    verify(node).setVariableLocal("Run-Metadata_waiting", true);
    verify(step, never()).setVariable(anyString(), any());
    assertEquals(42L, variables.getNodeRunVariable("waitDeadline"));
  }
}
