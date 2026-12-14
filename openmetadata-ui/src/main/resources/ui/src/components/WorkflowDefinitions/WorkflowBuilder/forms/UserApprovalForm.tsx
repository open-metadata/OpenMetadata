/*
 *  Copyright 2025 Collate.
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

import {
  Button,
  Checkbox,
  Input,
  Select,
  Toggle,
  Tooltip,
  TooltipTrigger,
  Typography,
} from '@openmetadata/ui-core-components';
import { InfoCircle } from '@openmetadata/ui-core-components/icons';
import React, { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Node } from 'reactflow';
import { useWorkflowModeContext } from '../../../../contexts/WorkflowModeContext';
import { EntityReference } from '../../../../generated/entity/teams/user';
import { EmptyAssigneeStrategy } from '../../../../generated/governance/workflows/elements/nodes/userTask/userApprovalTask';
import { NodeSubType } from '../../../../generated/governance/workflows/elements/nodeSubType';
import { NodeType } from '../../../../generated/governance/workflows/elements/nodeType';
import { AssigneeCandidate } from '../../../../interface/WorkflowTypes.interface';
import {
  createNodeConfig,
  isValidString,
} from '../../../../utils/WorkflowBuilderUtils';
import { UserTeamSelectableList } from '../../../common/UserTeamSelectableList/UserTeamSelectableList.component';
import { FormField } from '../common/FormField';
import { ModeAwareFormField } from '../ModeAwareFormField';
import { FormActionButtons } from './FormActionButtons';
import { MetadataFormSection } from './MetadataFormSection';
import {
  EMPTY_ASSIGNEE_STRATEGY_OPTIONS,
  NONE_IN_TASK_WORKFLOW_OPTION,
  SELECTABLE_EMPTY_ASSIGNEE_STRATEGIES,
} from './UserApprovalForm.constants';

interface UserApprovalFormProps {
  node: Node;
  onSave: (nodeId: string, config: Record<string, unknown>) => void;
  onClose: () => void;
  onDelete?: (nodeId: string) => void;
  isEnforceMode?: boolean;
}

const DEFAULT_USER_APPROVAL_TRANSITIONS = [
  {
    id: 'approve',
    label: 'Approve',
    targetStageId: 'approved',
    targetTaskStatus: 'Approved',
    resolutionType: 'Approved',
    requiresComment: false,
  },
  {
    id: 'reject',
    label: 'Reject',
    targetStageId: 'rejected',
    targetTaskStatus: 'Rejected',
    resolutionType: 'Rejected',
    requiresComment: false,
  },
];

interface AssigneesConfigSlice {
  addReviewers?: boolean;
  addOwners?: boolean;
  cascadeOwners?: boolean;
  emptyAssigneeStrategy?: EmptyAssigneeStrategy;
  candidates?: AssigneeCandidate[];
}

interface UserApprovalInitialState {
  displayName: string;
  description: string;
  approvalThreshold: number;
  rejectionThreshold: number;
  addReviewers: boolean;
  addOwners: boolean;
  cascadeOwners: boolean;
  emptyAssigneeStrategy: EmptyAssigneeStrategy;
  candidates: EntityReference[];
  allowPartialDecisions: boolean;
}

const buildAssigneesState = (assignees: AssigneesConfigSlice) => ({
  addReviewers: assignees.addReviewers ?? true,
  addOwners: assignees.addOwners ?? false,
  cascadeOwners: assignees.cascadeOwners ?? false,
  emptyAssigneeStrategy:
    assignees.emptyAssigneeStrategy ?? EmptyAssigneeStrategy.None,
  candidates: Array.isArray(assignees.candidates) ? assignees.candidates : [],
});

const buildInitialState = (
  node: Node | undefined
): UserApprovalInitialState => {
  const nodeConfig = (node?.data?.config ?? {}) as {
    approvalThreshold?: number;
    rejectionThreshold?: number;
    assignees?: AssigneesConfigSlice;
    allowPartialDecisions?: boolean;
  };
  const displayName = node?.data?.displayName ?? node?.data?.label ?? '';

  return {
    displayName,
    description: node?.data?.description ?? '',
    approvalThreshold: nodeConfig.approvalThreshold ?? 1,
    rejectionThreshold: nodeConfig.rejectionThreshold ?? 1,
    ...buildAssigneesState(nodeConfig.assignees ?? {}),
    allowPartialDecisions: nodeConfig.allowPartialDecisions ?? false,
  };
};

export const UserApprovalForm: React.FC<UserApprovalFormProps> = ({
  node,
  onSave,
  onClose,
  onDelete,
  isEnforceMode = false,
}) => {
  const [displayName, setDisplayName] = useState('');
  const [description, setDescription] = useState('');
  const [approvalThreshold, setApprovalThreshold] = useState(1);
  const [rejectionThreshold, setRejectionThreshold] = useState(1);
  const [addReviewers, setAddReviewers] = useState(true);
  const [addOwners, setAddOwners] = useState(false);
  const [cascadeOwners, setCascadeOwners] = useState(false);
  const [emptyAssigneeStrategy, setEmptyAssigneeStrategy] = useState(
    EmptyAssigneeStrategy.None
  );
  const [candidates, setCandidates] = useState<EntityReference[]>([]);
  const [allowPartialDecisions, setAllowPartialDecisions] = useState(false);
  const { t } = useTranslation();
  const { isFormDisabled, isNoOp } = useWorkflowModeContext();
  const strategyChoices =
    buildInitialState(node).emptyAssigneeStrategy === EmptyAssigneeStrategy.Wait
      ? [...SELECTABLE_EMPTY_ASSIGNEE_STRATEGIES, EmptyAssigneeStrategy.Wait]
      : SELECTABLE_EMPTY_ASSIGNEE_STRATEGIES;
  const strategyOption = (strategy: EmptyAssigneeStrategy) =>
    isNoOp && strategy === EmptyAssigneeStrategy.None
      ? NONE_IN_TASK_WORKFLOW_OPTION
      : EMPTY_ASSIGNEE_STRATEGY_OPTIONS[strategy];

  useEffect(() => {
    if (!node?.data) {
      return;
    }
    const initial = buildInitialState(node);
    setDisplayName(initial.displayName);
    setDescription(initial.description);
    setApprovalThreshold(initial.approvalThreshold);
    setRejectionThreshold(initial.rejectionThreshold);
    setAddReviewers(initial.addReviewers);
    setAddOwners(initial.addOwners);
    setCascadeOwners(initial.cascadeOwners);
    setEmptyAssigneeStrategy(initial.emptyAssigneeStrategy);
    setCandidates(initial.candidates);
    setAllowPartialDecisions(initial.allowPartialDecisions);
  }, [node]);

  const handleSave = () => {
    const candidatesPayload: AssigneeCandidate[] = candidates.map((c) => ({
      id: c.id,
      type: c.type ?? 'user',
      fullyQualifiedName: c.fullyQualifiedName,
      name: c.name,
    }));

    // TaskResource.validateTransition rejects /resolve calls whose transitionId is not
    // declared here, so a userApprovalTask saved without transitionMetadata is un-resolvable.
    // Emit the default approve/reject pair whenever the node config does not already carry a
    // non-empty list — preserves any hand-tuned metadata coming from a JSON-imported workflow.
    const existingTransitionMetadata = (
      node?.data?.config as { transitionMetadata?: unknown[] } | undefined
    )?.transitionMetadata;
    const transitionMetadata =
      Array.isArray(existingTransitionMetadata) &&
      existingTransitionMetadata.length > 0
        ? existingTransitionMetadata
        : DEFAULT_USER_APPROVAL_TRANSITIONS;

    // Settings this form does not edit, such as domain-owner approvers or the task status, keep
    // their saved values.
    const savedConfig = (node?.data?.config ?? {}) as Record<string, unknown>;
    const config = createNodeConfig({
      displayName,
      description,
      type: NodeType.UserTask,
      subType: NodeSubType.UserApprovalTask,
      config: {
        ...savedConfig,
        // Only a workflow that holds changes can decide them one by one.
        allowPartialDecisions: isEnforceMode && allowPartialDecisions,
        approvalThreshold,
        rejectionThreshold,
        assignees: {
          ...(savedConfig.assignees as AssigneesConfigSlice | undefined),
          addReviewers,
          addOwners,
          cascadeOwners,
          emptyAssigneeStrategy,
          candidates: candidatesPayload,
        },
        transitionMetadata,
      },
    });
    onSave(node.id, config);
    onClose();
  };

  const handleCancel = () => {
    onClose();
  };

  const handleDeleteNode = () => {
    if (onDelete) {
      onDelete(node.id);
    }
    onClose();
  };

  const getApproversButtonLabel = (
    list: EntityReference[],
    translate: (key: string, opts?: { count?: number }) => string
  ): string => {
    if (list.length === 0) {
      return '';
    }
    const names = list.map((c) => c.displayName || c.name || c.id);
    if (list.length <= 2) {
      return names.join(', ');
    }
    const firstTwo = names.slice(0, 2).join(', ');

    return `${firstTwo} ${translate('label.plus-count-more', {
      count: list.length - 2,
    })}`;
  };

  return (
    <>
      <div className="tw:flex-1 tw:flex tw:flex-col">
        <MetadataFormSection
          description={description}
          isStartNode={false}
          name={displayName}
          onDescriptionChange={setDescription}
          onNameChange={setDisplayName}
        />

        <div className="tw:mb-6">
          <Input
            data-testid="user-approval-approval-threshold-label"
            hint={t('message.number-of-approvals-required-to-approve')}
            isDisabled={isFormDisabled}
            label={t('label.approval-threshold')}
            type="number"
            value={approvalThreshold === 0 ? '' : String(approvalThreshold)}
            onChange={(value) => {
              if (value === '') {
                setApprovalThreshold(0);
              } else {
                const numValue = Number.parseInt(value);
                setApprovalThreshold(isNaN(numValue) ? 0 : numValue);
              }
            }}
          />
        </div>

        <div className="tw:mb-6">
          <Input
            data-testid="user-approval-rejection-threshold-label"
            hint={t('message.number-of-rejections-required-to-reject')}
            isDisabled={isFormDisabled}
            label={t('label.rejection-threshold')}
            type="number"
            value={rejectionThreshold === 0 ? '' : String(rejectionThreshold)}
            onChange={(value) => {
              if (value === '') {
                setRejectionThreshold(0);
              } else {
                const numValue = Number.parseInt(value);
                setRejectionThreshold(isNaN(numValue) ? 0 : numValue);
              }
            }}
          />
        </div>

        {isEnforceMode && (
          <div className="tw:mb-6">
            <Toggle
              data-testid="user-approval-allow-partial-decisions"
              hint={t('message.allow-partial-decisions-hint')}
              isDisabled={isFormDisabled}
              isSelected={allowPartialDecisions}
              label={t('label.allow-partial-decisions')}
              size="sm"
              onChange={setAllowPartialDecisions}
            />
          </div>
        )}

        {/* No bottom margin: the Additional approvers FormField below already ends with one. */}
        <div>
          <div className="tw:flex tw:flex-col tw:gap-4">
            <div className="tw:flex tw:items-center tw:gap-2">
              <Typography
                as="span"
                className="tw:text-sm tw:font-medium tw:text-secondary"
                data-testid="user-approval-approver-label">
                {t('label.approver-plural')}
              </Typography>
              <Tooltip title={t('message.approver-tooltip')}>
                <TooltipTrigger>
                  <InfoCircle className="tw:w-4 tw:h-4 tw:shrink-0" />
                </TooltipTrigger>
              </Tooltip>
            </div>
            <div className="tw:flex tw:items-center tw:gap-4">
              <Checkbox
                data-testid="user-approval-add-reviewers-checkbox"
                isDisabled={isFormDisabled}
                isSelected={addReviewers}
                label={t('label.reviewers')}
                onChange={setAddReviewers}
              />
              <Checkbox
                data-testid="user-approval-add-owners-checkbox"
                isDisabled={isFormDisabled}
                isSelected={addOwners}
                label={t('label.owners')}
                onChange={setAddOwners}
              />
            </div>
            <div
              className="tw:flex tw:items-center tw:gap-2 tw:text-xs tw:text-tertiary"
              data-testid="user-approval-no-reviewers-info">
              <InfoCircle className="tw:w-4 tw:h-4 tw:shrink-0" />
              <Typography as="span" className="tw:leading-snug">
                {t('message.approver-no-reviewers-info')}
              </Typography>
            </div>
            <FormField
              description={t('message.approver-users-helper')}
              label={t('label.additional-approvers')}
              showInfoIcon={false}>
              <ModeAwareFormField>
                <UserTeamSelectableList
                  hasPermission
                  listHeight={200}
                  multiple={{ user: true, team: true }}
                  owner={candidates}
                  onUpdate={(updated) => setCandidates(updated ?? [])}>
                  <Button
                    className="tw:h-10 tw:w-full tw:min-w-0 tw:justify-start tw:overflow-hidden"
                    color="secondary"
                    data-testid="user-approval-users-select-trigger"
                    size="md">
                    <Typography
                      as="span"
                      className="tw:block tw:min-w-0 tw:overflow-hidden tw:text-ellipsis tw:whitespace-nowrap">
                      {getApproversButtonLabel(candidates, t)}
                    </Typography>
                  </Button>
                </UserTeamSelectableList>
              </ModeAwareFormField>
            </FormField>
          </div>
        </div>

        <div className="tw:mb-6">
          <Toggle
            data-testid="user-approval-cascade-owners"
            hint={t('message.cascade-owners-hint')}
            isDisabled={isFormDisabled}
            isSelected={cascadeOwners}
            label={t('label.ask-service-and-domain-owners')}
            size="sm"
            onChange={setCascadeOwners}
          />
        </div>

        <div className="tw:mb-6">
          <Select
            data-testid="user-approval-empty-assignee-strategy-select"
            hint={t(strategyOption(emptyAssigneeStrategy).hintKey)}
            isDisabled={isFormDisabled}
            label={t('label.if-no-one-else-can-approve')}
            value={emptyAssigneeStrategy}
            onChange={(key) =>
              setEmptyAssigneeStrategy(key as EmptyAssigneeStrategy)
            }>
            {strategyChoices.map((strategy) => (
              <Select.Item
                data-testid={`user-approval-empty-assignee-strategy-${strategy}`}
                id={strategy}
                key={strategy}
                label={t(strategyOption(strategy).labelKey)}
              />
            ))}
          </Select>
          <Typography
            as="p"
            className="tw:mt-2"
            color="secondary"
            size="text-sm">
            {t('message.empty-assignee-strategy-description')}
          </Typography>
        </div>
      </div>

      <FormActionButtons
        showDelete
        isDisabled={!isValidString(displayName)}
        onCancel={handleCancel}
        onDelete={handleDeleteNode}
        onSave={handleSave}
      />
    </>
  );
};
