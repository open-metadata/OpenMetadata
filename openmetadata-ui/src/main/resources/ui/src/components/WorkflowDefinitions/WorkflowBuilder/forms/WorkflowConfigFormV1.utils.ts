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

import { ApprovalMode } from '../../../../generated/governance/workflows/elements/triggers/eventBasedEntityTrigger';
import { NodeConfig } from '../../../../interface/workflow-builder-components.interface';

export interface InheritedChangesToggleState {
  hintKey: string;
  isDisabled: boolean;
  isSelected: boolean;
}

/**
 * The start-on-inherited-changes switch as the start node shows it. Only a Default-mode workflow
 * starts from changes, so an Enforce workflow shows it off and says why.
 */
export const getInheritedChangesToggleState = (
  config: NodeConfig,
  isFormDisabled: boolean,
  isLocked: boolean
): InheritedChangesToggleState => {
  const isEnforced = config.approvalMode === ApprovalMode.Enforce;

  return {
    hintKey: isEnforced
      ? 'message.start-on-inherited-changes-enforce-hint'
      : 'message.start-on-inherited-changes-hint',
    isDisabled: isFormDisabled || isLocked || isEnforced,
    isSelected: !isEnforced && config.startOnInheritedChanges === true,
  };
};
