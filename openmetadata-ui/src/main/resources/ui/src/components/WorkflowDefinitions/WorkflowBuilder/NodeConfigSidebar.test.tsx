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

import { act, fireEvent, render, screen } from '@testing-library/react';
import React from 'react';
import { Node } from 'reactflow';
import {
  TEST_CASE_RESOLUTION_WORKFLOW_NAME,
  WorkflowType,
} from '../../../constants/WorkflowBuilder.constants';
import { EntityType } from '../../../enums/entity.enum';
import { NodeType } from '../../../generated/governance/workflows/elements/nodeType';
import { Type } from '../../../generated/governance/workflows/workflowDefinition';
import { NodeConfig } from '../../../interface/workflow-builder-components.interface';
import { NodeConfigSidebar } from './NodeConfigSidebar';

jest.mock('@openmetadata/ui-core-components', () => {
  const SlideoutMenu = ({
    children,
  }: {
    children: (state: { close: () => void }) => React.ReactNode;
  }) => <div>{children({ close: jest.fn() })}</div>;
  const Section = ({ children }: { children?: React.ReactNode }) => (
    <div>{children}</div>
  );
  SlideoutMenu.Header = Section;
  SlideoutMenu.Content = Section;
  SlideoutMenu.Footer = Section;

  const Button = ({
    children,
    isDisabled,
    onClick,
    'data-testid': testId,
  }: {
    children: React.ReactNode;
    isDisabled?: boolean;
    onClick: () => void;
    'data-testid'?: string;
  }) => (
    <button data-testid={testId} disabled={isDisabled} onClick={onClick}>
      {children}
    </button>
  );

  return {
    Box: Section,
    Button,
    FeaturedIcon: () => null,
    SlideoutMenu,
    Typography: Section,
  };
});

jest.mock('./forms/WorkflowConfigFormV1', () => ({
  WorkflowConfigFormV1: ({
    config,
    updateConfig,
  }: {
    config: NodeConfig;
    updateConfig: (key: keyof NodeConfig, value: string | boolean) => void;
  }) => (
    <div>
      <input
        aria-label="Auto-assign owners"
        checked={config.autoAssignOwners !== false}
        type="checkbox"
        onChange={(e) => updateConfig('autoAssignOwners', e.target.checked)}
      />
      <textarea
        aria-label="description"
        data-testid="workflow-description-input"
        value={config.description}
        onChange={(e) => updateConfig('description', e.target.value)}
      />
      <span data-testid="selected-data-assets">
        {config.dataAssets.join(',')}
      </span>
      <span data-testid="data-asset-filters">
        {config.dataAssetFilters.map((filter) => filter.dataAsset).join(',')}
      </span>
    </div>
  ),
}));

const FULL_WORKFLOW_MODE = {
  allowFullStartNodeConfiguration: true,
  allowStartNodeFilterScheduleAndBatchEdit: true,
  allowScheduledTrigger: true,
  canSave: true,
};

const mockUseWorkflowModeContext = jest
  .fn()
  .mockReturnValue(FULL_WORKFLOW_MODE);

jest.mock('../../../contexts/WorkflowModeContext', () => ({
  useWorkflowModeContext: () => mockUseWorkflowModeContext(),
}));

jest.mock('../../../rest/metadataTypeAPI', () => ({
  getCustomPropertiesByEntityType: jest.fn().mockResolvedValue([]),
}));

jest.mock('../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
}));

// A trigger saved as "All" before the workflow had a Git sink.
const START_NODE: Node = {
  id: 'start',
  type: NodeType.StartEvent,
  position: { x: 0, y: 0 },
  data: {
    label: 'Start',
    name: 'GitSyncWorkflow',
    userModified: true,
    triggerType: WorkflowType.PERIODIC_BATCH,
    scheduleType: 'OnDemand',
    dataAssets: [EntityType.TABLE, EntityType.QUERY],
    dataAssetFilters: [
      { id: 1, dataAsset: EntityType.TABLE, filters: 'table-filter' },
      { id: 2, dataAsset: EntityType.QUERY, filters: 'query-filter' },
    ],
  },
};

const renderSidebar = async (hasGitSinkNode: boolean) => {
  const onSave = jest.fn();
  render(
    <NodeConfigSidebar
      isOpen
      hasGitSinkNode={hasGitSinkNode}
      node={START_NODE}
      triggerFieldsConfig={{ common: [], entitySpecific: {} }}
      workflowDefinition={null}
      onClose={jest.fn()}
      onSave={onSave}
      onWorkflowUpdate={jest.fn()}
    />
  );
  // Let the custom-property lookup for the selected data assets settle.
  await act(async () => undefined);

  return onSave;
};

const getSavedTriggerConfig = (onSave: jest.Mock) =>
  onSave.mock.calls[0][1] as Pick<
    NodeConfig,
    'dataAssets' | 'dataAssetFilters'
  >;

describe('NodeConfigSidebar trigger of a workflow with a Git sink', () => {
  it('drops query from data assets and filters selected before the sink was added', async () => {
    const onSave = await renderSidebar(true);

    expect(screen.getByTestId('selected-data-assets').textContent).toBe(
      EntityType.TABLE
    );
    expect(screen.getByTestId('data-asset-filters').textContent).toBe(
      EntityType.TABLE
    );

    fireEvent.click(screen.getByTestId('save-node-configuration-button'));

    expect(getSavedTriggerConfig(onSave)).toEqual(
      expect.objectContaining({
        dataAssets: [EntityType.TABLE],
        dataAssetFilters: [
          { id: 1, dataAsset: EntityType.TABLE, filters: 'table-filter' },
        ],
      })
    );
  });

  it('keeps query for a workflow without a Git sink', async () => {
    const onSave = await renderSidebar(false);

    fireEvent.click(screen.getByTestId('save-node-configuration-button'));

    expect(getSavedTriggerConfig(onSave)).toEqual(
      expect.objectContaining({
        dataAssets: [EntityType.TABLE, EntityType.QUERY],
      })
    );
  });
});

describe('NodeConfigSidebar owner assignment', () => {
  it('does not add incident assignment settings when saving an unrelated workflow', async () => {
    const onSave = await renderSidebar(false);

    fireEvent.click(screen.getByTestId('save-node-configuration-button'));

    expect(onSave).toHaveBeenCalledTimes(1);
    expect(onSave.mock.calls[0][1]).not.toHaveProperty('autoAssignOwners');
  });

  it('saves system incident settings without requiring trigger data assets', async () => {
    mockUseWorkflowModeContext.mockReturnValue({
      ...FULL_WORKFLOW_MODE,
      isNoOp: true,
    });
    const onSave = jest.fn();
    render(
      <NodeConfigSidebar
        isOpen
        node={{
          ...START_NODE,
          data: {
            name: TEST_CASE_RESOLUTION_WORKFLOW_NAME,
            dataAssets: [],
            dataAssetFilters: [],
          },
        }}
        triggerFieldsConfig={{ common: [], entitySpecific: {} }}
        workflowDefinition={{
          name: TEST_CASE_RESOLUTION_WORKFLOW_NAME,
          description: '',
          trigger: { type: Type.NoOp, config: {} },
          config: { autoAssignOwners: true, storeStageStatus: true },
        }}
        onClose={jest.fn()}
        onSave={onSave}
        onWorkflowUpdate={jest.fn()}
      />
    );
    await act(async () => undefined);

    fireEvent.click(
      screen.getByRole('checkbox', { name: 'Auto-assign owners' })
    );

    expect(screen.getByTestId('save-node-configuration-button')).toBeEnabled();

    fireEvent.click(screen.getByTestId('save-node-configuration-button'));

    expect(onSave.mock.calls[0][1].autoAssignOwners).toBe(false);

    mockUseWorkflowModeContext.mockReturnValue(FULL_WORKFLOW_MODE);
  });

  it.each([true, false])(
    'retains a toggle edit when reopening before saving the workflow (initially %s)',
    async (initialValue) => {
      const onSave = jest.fn();
      const node = {
        ...START_NODE,
        data: {
          ...START_NODE.data,
          config: { autoAssignOwners: initialValue, storeStageStatus: true },
        },
      };
      const props = {
        isOpen: true,
        node,
        triggerFieldsConfig: { common: [], entitySpecific: {} },
        workflowDefinition: {
          name: TEST_CASE_RESOLUTION_WORKFLOW_NAME,
          description: '',
          trigger: { type: Type.NoOp, config: {} },
          config: { autoAssignOwners: initialValue, storeStageStatus: true },
        },
        onClose: jest.fn(),
        onSave,
        onWorkflowUpdate: jest.fn(),
      };
      const { rerender } = render(<NodeConfigSidebar {...props} />);
      await act(async () => undefined);

      fireEvent.click(
        screen.getByRole('checkbox', { name: 'Auto-assign owners' })
      );
      fireEvent.click(screen.getByTestId('save-node-configuration-button'));

      const savedConfig = onSave.mock.calls[0][1];

      expect(savedConfig.autoAssignOwners).toBe(!initialValue);

      rerender(<></>);
      rerender(
        <NodeConfigSidebar
          {...props}
          node={{ ...node, data: { ...node.data, ...savedConfig } }}
        />
      );
      await act(async () => undefined);

      expect(
        screen.getByRole('checkbox', { name: 'Auto-assign owners' })
      ).toHaveProperty('checked', !initialValue);

      fireEvent.click(screen.getByTestId('save-node-configuration-button'));

      expect(onSave.mock.calls[1][1].autoAssignOwners).toBe(!initialValue);
    }
  );
});

describe('NodeConfigSidebar start node description', () => {
  afterEach(() => {
    mockUseWorkflowModeContext.mockReturnValue(FULL_WORKFLOW_MODE);
  });

  const renderWithMetadata = async () => {
    const onWorkflowMetadataUpdate = jest.fn();
    render(
      <NodeConfigSidebar
        isOpen
        node={START_NODE}
        triggerFieldsConfig={{ common: [], entitySpecific: {} }}
        workflowDefinition={null}
        workflowMetadata={{
          displayName: 'Git Sync Workflow',
          description: 'Old description',
        }}
        onClose={jest.fn()}
        onSave={jest.fn()}
        onWorkflowMetadataUpdate={onWorkflowMetadataUpdate}
        onWorkflowUpdate={jest.fn()}
      />
    );
    await act(async () => undefined);

    fireEvent.change(screen.getByTestId('workflow-description-input'), {
      target: { value: 'New description' },
    });
    fireEvent.click(screen.getByTestId('save-node-configuration-button'));

    return onWorkflowMetadataUpdate;
  };

  it.each([
    ['OSS (restricted start node)', false],
    ['full start node configuration', true],
  ])('persists the edited description in %s', async (_, allowFull) => {
    mockUseWorkflowModeContext.mockReturnValue({
      allowFullStartNodeConfiguration: allowFull,
      allowStartNodeFilterScheduleAndBatchEdit: allowFull,
      allowScheduledTrigger: allowFull,
      canSave: true,
    });

    const onWorkflowMetadataUpdate = await renderWithMetadata();

    expect(onWorkflowMetadataUpdate).toHaveBeenCalledWith(
      expect.objectContaining({
        displayName: 'Git Sync Workflow',
        description: 'New description',
      })
    );
  });
});

describe('NodeConfigSidebar footer', () => {
  afterEach(() => {
    mockUseWorkflowModeContext.mockReturnValue(FULL_WORKFLOW_MODE);
  });

  it('offers only cancel when the workflow cannot be saved', async () => {
    mockUseWorkflowModeContext.mockReturnValue({
      ...FULL_WORKFLOW_MODE,
      canSave: false,
    });
    const onClose = jest.fn();
    render(
      <NodeConfigSidebar
        isOpen
        node={START_NODE}
        triggerFieldsConfig={{ common: [], entitySpecific: {} }}
        workflowDefinition={null}
        onClose={onClose}
        onSave={jest.fn()}
        onWorkflowUpdate={jest.fn()}
      />
    );
    await act(async () => undefined);

    expect(
      screen.queryByTestId('save-node-configuration-button')
    ).not.toBeInTheDocument();

    fireEvent.click(screen.getByTestId('cancel-workflow-button'));

    expect(onClose).toHaveBeenCalled();
  });
});
