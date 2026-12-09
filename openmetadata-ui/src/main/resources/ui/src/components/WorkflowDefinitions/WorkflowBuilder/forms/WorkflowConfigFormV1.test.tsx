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

import { fireEvent, render, screen } from '@testing-library/react';
import React from 'react';
import { MemoryRouter } from 'react-router-dom';
import {
  TEST_CASE_RESOLUTION_WORKFLOW_NAME,
  WorkflowType,
} from '../../../../constants/WorkflowBuilder.constants';
import { WorkflowModeProvider } from '../../../../contexts/WorkflowModeContext';
import { ApprovalMode } from '../../../../generated/governance/workflows/elements/triggers/eventBasedEntityTrigger';
import { Type } from '../../../../generated/governance/workflows/workflowDefinition';
import { NodeConfig } from '../../../../interface/workflow-builder-components.interface';

jest.mock('./TriggerConfigSection', () => ({
  TriggerConfigSection: ({
    lockNonIncludeExcludeFields,
    lockPeriodicBatchFields,
  }: {
    lockNonIncludeExcludeFields?: boolean;
    lockPeriodicBatchFields?: boolean;
  }) => (
    <div
      data-lock-non-include-exclude={String(!!lockNonIncludeExcludeFields)}
      data-lock-periodic-batch={String(!!lockPeriodicBatchFields)}
      data-testid="trigger-config-section">
      <div data-testid="trigger-type-select" />
    </div>
  ),
}));

jest.mock('./MetadataFormSection', () => ({
  MetadataFormSection: ({ lockFields }: { lockFields?: boolean }) => (
    <div
      data-lock-fields={String(!!lockFields)}
      data-testid="metadata-form-section-mock"
    />
  ),
}));

jest.mock('./DataAssetFormSection', () => ({
  DataAssetFormSection: ({ lockFields }: { lockFields?: boolean }) => (
    <div
      data-lock-fields={String(!!lockFields)}
      data-testid="data-asset-form-section-mock"
    />
  ),
}));

jest.mock('./DataAssetFiltersSection', () => ({
  DataAssetFiltersSection: ({ lockFields }: { lockFields?: boolean }) => (
    <div
      data-lock-fields={String(!!lockFields)}
      data-testid="data-asset-filters-section-mock"
    />
  ),
}));

jest.mock('./EventTriggerFilterSection', () => ({
  EventTriggerFilterSection: ({ lockFields }: { lockFields?: boolean }) => (
    <div
      data-lock-fields={String(!!lockFields)}
      data-testid="event-trigger-filter-section-mock"
    />
  ),
}));

jest.mock('./ApprovalModeSection', () => ({
  ApprovalModeSection: ({ approvalMode }: { approvalMode?: string }) => (
    <div
      data-approval-mode={approvalMode ?? ''}
      data-testid="approval-mode-section-mock"
    />
  ),
}));

import { FormActionButtons } from './FormActionButtons';
import { WorkflowConfigFormV1 } from './WorkflowConfigFormV1';

const noop = () => {
  return;
};

const baseHandlers = {
  updateConfig: noop as <K extends keyof NodeConfig>(
    key: K,
    value: NodeConfig[K]
  ) => void,
  removeFromArray: noop as <K extends keyof NodeConfig>(
    key: K,
    itemToRemove: string
  ) => void,
  handleEventTypeChange: noop as (event: {
    target: { value: string[] };
  }) => void,
  addDataAssetFilter: noop as (dataAsset?: string) => void,
  onUpdateDataAssetFilter: noop as (dataAssetId: number, value: string) => void,
  removeDataAssetFilter: noop as (dataAssetId: number) => void,
};

const renderWithWorkflowMode = (ui: React.ReactElement) =>
  render(
    <MemoryRouter>
      <WorkflowModeProvider>{ui}</WorkflowModeProvider>
    </MemoryRouter>
  );

describe('WorkflowConfigFormV1 OSS vs Collate start node', () => {
  it.each([
    { mode: 'view', autoAssignOwners: true },
    { mode: 'view', autoAssignOwners: false },
    { mode: 'edit', autoAssignOwners: true },
    { mode: 'edit', autoAssignOwners: false },
  ])(
    'allows changing owner assignment in $mode mode from $autoAssignOwners while showing the other configuration fields',
    ({ mode, autoAssignOwners }) => {
      const updateConfig = jest.fn();
      render(
        <MemoryRouter initialEntries={[`/?mode=${mode}`]}>
          <WorkflowModeProvider
            workflowDefinition={{
              name: TEST_CASE_RESOLUTION_WORKFLOW_NAME,
              description: '',
              trigger: { type: Type.NoOp, config: {} },
            }}
            workflowFqn={TEST_CASE_RESOLUTION_WORKFLOW_NAME}>
            <WorkflowConfigFormV1
              {...baseHandlers}
              showAutoAssignOwners
              allowFullStartNodeConfiguration={false}
              allowScheduledTrigger={false}
              allowStartNodeFilterScheduleAndBatchEdit={false}
              availableDataAssets={[]}
              availableEventTypes={[]}
              availableExcludeFields={[]}
              config={{
                name: TEST_CASE_RESOLUTION_WORKFLOW_NAME,
                description: '',
                triggerType: '',
                eventType: [],
                dataAssets: [],
                dataAssetFilters: [],
                autoAssignOwners,
              }}
              updateConfig={updateConfig}
            />
            <FormActionButtons onCancel={noop} onSave={noop} />
          </WorkflowModeProvider>
        </MemoryRouter>
      );

      const toggle = screen.getByRole('switch', {
        name: /^label\.auto-assign-owners/,
      });

      expect(screen.getByTestId('trigger-config-section')).toBeInTheDocument();
      expect(
        screen.getByTestId('data-asset-form-section-mock')
      ).toBeInTheDocument();
      expect(
        screen.getByTestId('metadata-form-section-mock')
      ).toBeInTheDocument();
      expect(toggle).toBeEnabled();

      if (mode === 'edit') {
        expect(
          screen.getByTestId('save-node-configuration-button')
        ).toBeEnabled();
      } else {
        expect(
          screen.queryByTestId('save-node-configuration-button')
        ).not.toBeInTheDocument();
      }

      fireEvent.click(toggle);

      expect(updateConfig).toHaveBeenCalledWith(
        'autoAssignOwners',
        !autoAssignOwners
      );
      expect(
        screen.getByTestId('save-node-configuration-button')
      ).toBeEnabled();
    }
  );

  it('OSS: locks metadata, data assets, and trigger type but allows filters and periodic schedule/batch when allowStartNodeFilterScheduleAndBatchEdit', () => {
    const config: NodeConfig = {
      name: 'W',
      description: '',
      dataAssets: ['table'],
      triggerType: WorkflowType.PERIODIC_BATCH,
      eventType: [],
      dataAssetFilters: [],
      excludeFields: [],
      include: [],
      scheduleType: 'OnDemand',
      cronExpression: '',
      batchSize: 100,
    };

    renderWithWorkflowMode(
      <WorkflowConfigFormV1
        allowScheduledTrigger
        {...baseHandlers}
        allowStartNodeFilterScheduleAndBatchEdit
        allowFullStartNodeConfiguration={false}
        availableDataAssets={[]}
        availableEventTypes={[]}
        availableExcludeFields={[]}
        config={config}
      />
    );

    expect(screen.getByTestId('workflow-config-form-v1')).toBeInTheDocument();
    expect(screen.getByTestId('metadata-form-section-mock')).toHaveAttribute(
      'data-lock-fields',
      'true'
    );
    expect(screen.getByTestId('data-asset-form-section-mock')).toHaveAttribute(
      'data-lock-fields',
      'true'
    );
    expect(
      screen.getByTestId('data-asset-filters-section-mock')
    ).toHaveAttribute('data-lock-fields', 'false');
    expect(screen.getByTestId('trigger-config-section')).toHaveAttribute(
      'data-lock-non-include-exclude',
      'true'
    );
    expect(screen.getByTestId('trigger-config-section')).toHaveAttribute(
      'data-lock-periodic-batch',
      'false'
    );
  });

  it('locks filters and periodic batch when both start capabilities are false', () => {
    const config: NodeConfig = {
      name: 'W',
      description: '',
      dataAssets: ['table'],
      triggerType: WorkflowType.PERIODIC_BATCH,
      eventType: [],
      dataAssetFilters: [],
      excludeFields: [],
      include: [],
      scheduleType: 'OnDemand',
      cronExpression: '',
      batchSize: 100,
    };

    renderWithWorkflowMode(
      <WorkflowConfigFormV1
        allowScheduledTrigger
        {...baseHandlers}
        allowFullStartNodeConfiguration={false}
        allowStartNodeFilterScheduleAndBatchEdit={false}
        availableDataAssets={[]}
        availableEventTypes={[]}
        availableExcludeFields={[]}
        config={config}
      />
    );

    expect(
      screen.getByTestId('data-asset-filters-section-mock')
    ).toHaveAttribute('data-lock-fields', 'true');
    expect(screen.getByTestId('trigger-config-section')).toHaveAttribute(
      'data-lock-periodic-batch',
      'true'
    );
  });

  it('passes lock flags off for Collate (allowFullStartNodeConfiguration true)', () => {
    const config: NodeConfig = {
      name: 'W',
      description: '',
      dataAssets: ['table'],
      triggerType: WorkflowType.EVENT_BASED,
      eventType: ['entityUpdated'],
      dataAssetFilters: [],
      excludeFields: [],
      include: [],
      scheduleType: '',
      cronExpression: '',
      batchSize: 0,
    };

    renderWithWorkflowMode(
      <WorkflowConfigFormV1
        allowScheduledTrigger
        {...baseHandlers}
        allowFullStartNodeConfiguration
        allowStartNodeFilterScheduleAndBatchEdit
        availableDataAssets={[]}
        availableEventTypes={['entityUpdated']}
        availableExcludeFields={['description']}
        config={config}
      />
    );

    expect(screen.getByTestId('metadata-form-section-mock')).toHaveAttribute(
      'data-lock-fields',
      'false'
    );
    expect(screen.getByTestId('trigger-config-section')).toHaveAttribute(
      'data-lock-non-include-exclude',
      'false'
    );
    expect(screen.getByTestId('trigger-config-section')).toHaveAttribute(
      'data-lock-periodic-batch',
      'false'
    );
    expect(
      screen.getByTestId('event-trigger-filter-section-mock')
    ).toHaveAttribute('data-lock-fields', 'false');
  });

  describe('approval mode', () => {
    const eventConfig: NodeConfig = {
      name: 'W',
      description: '',
      dataAssets: ['glossary'],
      triggerType: WorkflowType.EVENT_BASED,
      eventType: ['Updated'],
      dataAssetFilters: [],
      approvalMode: ApprovalMode.Enforce,
    };

    const renderForm = (config: NodeConfig) =>
      renderWithWorkflowMode(
        <WorkflowConfigFormV1
          {...baseHandlers}
          allowFullStartNodeConfiguration
          allowScheduledTrigger
          allowStartNodeFilterScheduleAndBatchEdit
          availableDataAssets={[]}
          availableEventTypes={[]}
          availableExcludeFields={[]}
          config={config}
        />
      );

    it('shows the saved approval mode for an event based trigger', () => {
      renderForm(eventConfig);

      expect(screen.getByTestId('approval-mode-section-mock')).toHaveAttribute(
        'data-approval-mode',
        ApprovalMode.Enforce
      );
    });

    it('hides the approval mode for a periodic batch trigger', () => {
      renderForm({ ...eventConfig, triggerType: WorkflowType.PERIODIC_BATCH });

      expect(
        screen.queryByTestId('approval-mode-section-mock')
      ).not.toBeInTheDocument();
    });
  });

  describe('start on inherited changes', () => {
    const defaultModeConfig: NodeConfig = {
      name: 'W',
      description: '',
      dataAssets: ['glossaryTerm'],
      triggerType: WorkflowType.EVENT_BASED,
      eventType: ['Updated'],
      dataAssetFilters: [],
      approvalMode: ApprovalMode.Default,
    };

    const renderForm = (config: NodeConfig, updateConfig = jest.fn()) => {
      renderWithWorkflowMode(
        <WorkflowConfigFormV1
          {...baseHandlers}
          allowFullStartNodeConfiguration
          allowScheduledTrigger
          allowStartNodeFilterScheduleAndBatchEdit
          availableDataAssets={[]}
          availableEventTypes={[]}
          availableExcludeFields={[]}
          config={config}
          updateConfig={updateConfig}
        />
      );

      return screen.getByRole('switch', {
        name: /^label\.start-on-inherited-changes/,
      });
    };

    it('turns the option on for a Default-mode workflow', () => {
      const updateConfig = jest.fn();
      const toggle = renderForm(defaultModeConfig, updateConfig);

      expect(toggle).toBeEnabled();
      expect(toggle).not.toBeChecked();

      fireEvent.click(toggle);

      expect(updateConfig).toHaveBeenCalledWith(
        'startOnInheritedChanges',
        true
      );
    });

    it('shows a saved choice as on', () => {
      expect(
        renderForm({ ...defaultModeConfig, startOnInheritedChanges: true })
      ).toBeChecked();
    });

    it('is off and explains why for an Enforce workflow', () => {
      const toggle = renderForm({
        ...defaultModeConfig,
        approvalMode: ApprovalMode.Enforce,
        startOnInheritedChanges: true,
      });

      expect(toggle).toBeDisabled();
      expect(toggle).not.toBeChecked();
      expect(
        screen.getByText('message.start-on-inherited-changes-enforce-hint')
      ).toBeInTheDocument();
    });

    it('is not offered for a periodic batch trigger', () => {
      renderWithWorkflowMode(
        <WorkflowConfigFormV1
          {...baseHandlers}
          allowFullStartNodeConfiguration
          allowScheduledTrigger
          allowStartNodeFilterScheduleAndBatchEdit
          availableDataAssets={[]}
          availableEventTypes={[]}
          availableExcludeFields={[]}
          config={{
            ...defaultModeConfig,
            triggerType: WorkflowType.PERIODIC_BATCH,
          }}
        />
      );

      expect(
        screen.queryByTestId('start-on-inherited-changes-toggle')
      ).not.toBeInTheDocument();
    });
  });

  describe('auto-assign owners', () => {
    const incidentConfig: NodeConfig = {
      name: 'W',
      description: '',
      dataAssets: ['testCase'],
      triggerType: WorkflowType.EVENT_BASED,
      eventType: ['Updated'],
      dataAssetFilters: [],
    };

    const renderForm = (
      config: NodeConfig,
      updateConfig: jest.Mock = jest.fn(),
      showAutoAssignOwners = true
    ) =>
      renderWithWorkflowMode(
        <WorkflowConfigFormV1
          {...baseHandlers}
          allowFullStartNodeConfiguration
          allowScheduledTrigger
          allowStartNodeFilterScheduleAndBatchEdit
          availableDataAssets={[]}
          availableEventTypes={[]}
          availableExcludeFields={[]}
          config={config}
          showAutoAssignOwners={showAutoAssignOwners}
          updateConfig={updateConfig}
        />
      );

    const getAutoAssignToggle = () =>
      screen.getByRole('switch', { name: /^label\.auto-assign-owners/ });

    it('is on when the workflow has no saved flag', () => {
      renderForm(incidentConfig);

      expect(getAutoAssignToggle()).toBeChecked();
    });

    it('stays off when the saved flag is false', () => {
      renderForm({ ...incidentConfig, autoAssignOwners: false });

      expect(getAutoAssignToggle()).not.toBeChecked();
    });

    it('writes the toggled value back to the config', () => {
      const updateConfig = jest.fn();
      renderForm({ ...incidentConfig, autoAssignOwners: true }, updateConfig);

      fireEvent.click(getAutoAssignToggle());

      expect(updateConfig).toHaveBeenCalledWith('autoAssignOwners', false);
    });

    it('is not shown for workflows other than the incident workflow', () => {
      renderForm(incidentConfig, jest.fn(), false);

      expect(
        screen.queryByRole('switch', { name: /^label\.auto-assign-owners/ })
      ).not.toBeInTheDocument();
    });
  });
});
