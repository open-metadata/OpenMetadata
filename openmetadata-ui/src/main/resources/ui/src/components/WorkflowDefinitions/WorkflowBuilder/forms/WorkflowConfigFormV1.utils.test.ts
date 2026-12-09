/*
 *  Copyright 2026 Collate.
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

import { WorkflowType } from '../../../../constants/WorkflowBuilder.constants';
import { ApprovalMode } from '../../../../generated/governance/workflows/elements/triggers/eventBasedEntityTrigger';
import { NodeConfig } from '../../../../interface/workflow-builder-components.interface';
import { getInheritedChangesToggleState } from './WorkflowConfigFormV1.utils';

const config = (overrides: Partial<NodeConfig>): NodeConfig => ({
  name: 'W',
  description: '',
  dataAssets: ['table'],
  triggerType: WorkflowType.EVENT_BASED,
  eventType: ['Updated'],
  dataAssetFilters: [],
  ...overrides,
});

describe('getInheritedChangesToggleState', () => {
  it('shows a Default-mode choice as saved and editable', () => {
    expect(
      getInheritedChangesToggleState(
        config({ startOnInheritedChanges: true }),
        false,
        false
      )
    ).toEqual({
      hintKey: 'message.start-on-inherited-changes-hint',
      isDisabled: false,
      isSelected: true,
    });
  });

  it('shows the option off and explains why for an Enforce workflow', () => {
    expect(
      getInheritedChangesToggleState(
        config({
          approvalMode: ApprovalMode.Enforce,
          startOnInheritedChanges: true,
        }),
        false,
        false
      )
    ).toEqual({
      hintKey: 'message.start-on-inherited-changes-enforce-hint',
      isDisabled: true,
      isSelected: false,
    });
  });

  it('locks the option while the form is read-only or its filters are locked', () => {
    expect(
      getInheritedChangesToggleState(config({}), true, false).isDisabled
    ).toBe(true);
    expect(
      getInheritedChangesToggleState(config({}), false, true).isDisabled
    ).toBe(true);
  });
});
