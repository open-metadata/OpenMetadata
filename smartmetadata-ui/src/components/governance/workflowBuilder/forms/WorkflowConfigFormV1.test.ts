/**
 * Copyright 2026 SmartMetadata authors.
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

import { mount, type VueWrapper } from '@vue/test-utils';
import { describe, expect, it } from 'vitest';
import { WORKFLOW_TYPES } from '@/constants/workflowBuilder';
import type { WorkflowNodeConfig } from '@/types/governance';
import WorkflowConfigFormV1 from './WorkflowConfigFormV1.vue';

/**
 * Official WorkflowConfigFormV1.test.tsx (pin / current OSS): the start-node
 * form locks core fields unless allowFullStartNodeConfiguration, and keeps
 * filter / periodic-batch fields editable when
 * allowStartNodeFilterScheduleAndBatchEdit is on (the OSS default).
 */

const noop = () => undefined;

const baseProps = {
  availableDataAssets: [] as string[],
  availableEventTypes: [] as string[],
  availableExcludeFields: [] as string[],
  updateConfig: noop as WorkflowConfigFormV1 extends never ? never : (key: string, value: unknown) => void,
  removeFromArray: noop as (key: string, item: string) => void,
  handleEventTypeChange: noop as (event: { target: { value: string[] } }) => void,
  addDataAssetFilter: noop as (dataAsset?: string) => void,
  onUpdateDataAssetFilter: noop as (dataAssetId: number, value: string) => void,
  removeDataAssetFilter: noop as (filterId: number) => void,
};

function periodicConfig(): WorkflowNodeConfig {
  return {
    name: 'W',
    description: '',
    dataAssets: ['table'],
    triggerType: WORKFLOW_TYPES.PERIODIC_BATCH,
    eventType: [],
    dataAssetFilters: [],
    excludeFields: [],
    include: [],
    scheduleType: 'OnDemand',
    cronExpression: '',
    batchSize: 100,
  };
}

function eventConfig(): WorkflowNodeConfig {
  return {
    name: 'W',
    description: '',
    dataAssets: ['glossary'],
    triggerType: WORKFLOW_TYPES.EVENT_BASED,
    eventType: ['Updated'],
    dataAssetFilters: [],
    approvalMode: 'Enforce',
  };
}

const sectionStubs = {
  MetadataFormSection: {
    props: ['lockFields'],
    template:
      '<div data-testid="metadata-form-section-mock" :data-lock-fields="String(!!lockFields)" />',
  },
  DataAssetFormSection: {
    props: ['lockFields'],
    template:
      '<div data-testid="data-asset-form-section-mock" :data-lock-fields="String(!!lockFields)" />',
  },
  DataAssetFiltersSection: {
    props: ['lockFields'],
    template:
      '<div data-testid="data-asset-filters-section-mock" :data-lock-fields="String(!!lockFields)" />',
  },
  TriggerConfigSection: {
    props: ['lockNonIncludeExcludeFields', 'lockPeriodicBatchFields'],
    template:
      '<div data-testid="trigger-config-section" :data-lock-non-include-exclude="String(!!lockNonIncludeExcludeFields)" :data-lock-periodic-batch="String(!!lockPeriodicBatchFields)"><div data-testid="trigger-type-select" /></div>',
  },
  EventTriggerFilterSection: {
    props: ['lockFields'],
    template:
      '<div data-testid="event-trigger-filter-section-mock" :data-lock-fields="String(!!lockFields)" />',
  },
  ApprovalModeSection: {
    props: ['approvalMode'],
    template:
      '<div data-testid="approval-mode-section-mock" :data-approval-mode="approvalMode ?? \'\'" />',
  },
};

function mountForm(
  config: WorkflowNodeConfig,
  caps: {
    allowFullStartNodeConfiguration: boolean;
    allowStartNodeFilterScheduleAndBatchEdit: boolean;
    allowScheduledTrigger?: boolean;
  },
): VueWrapper {
  return mount(WorkflowConfigFormV1, {
    global: { stubs: sectionStubs },
    props: {
      ...baseProps,
      config,
      allowFullStartNodeConfiguration: caps.allowFullStartNodeConfiguration,
      allowStartNodeFilterScheduleAndBatchEdit:
        caps.allowStartNodeFilterScheduleAndBatchEdit,
      allowScheduledTrigger: caps.allowScheduledTrigger ?? true,
    },
  });
}

function attr(wrapper: VueWrapper, testid: string, name: string): string | undefined {
  return wrapper.find(`[data-testid="${testid}"]`).attributes(name);
}

describe('WorkflowConfigFormV1 OSS vs Collate start node', () => {
  it('OSS: locks metadata, data assets, and trigger type but allows filters and periodic schedule/batch when allowStartNodeFilterScheduleAndBatchEdit', () => {
    const wrapper = mountForm(periodicConfig(), {
      allowFullStartNodeConfiguration: false,
      allowStartNodeFilterScheduleAndBatchEdit: true,
    });

    expect(wrapper.find('[data-testid="workflow-config-form-v1"]').exists()).toBe(true);
    expect(attr(wrapper, 'metadata-form-section-mock', 'data-lock-fields')).toBe('true');
    expect(attr(wrapper, 'data-asset-form-section-mock', 'data-lock-fields')).toBe('true');
    expect(attr(wrapper, 'data-asset-filters-section-mock', 'data-lock-fields')).toBe('false');
    expect(attr(wrapper, 'trigger-config-section', 'data-lock-non-include-exclude')).toBe('true');
    expect(attr(wrapper, 'trigger-config-section', 'data-lock-periodic-batch')).toBe('false');
  });

  it('locks filters and periodic batch when both start capabilities are false', () => {
    const wrapper = mountForm(periodicConfig(), {
      allowFullStartNodeConfiguration: false,
      allowStartNodeFilterScheduleAndBatchEdit: false,
    });

    expect(attr(wrapper, 'data-asset-filters-section-mock', 'data-lock-fields')).toBe('true');
    expect(attr(wrapper, 'trigger-config-section', 'data-lock-periodic-batch')).toBe('true');
  });

  it('passes lock flags off for Collate (allowFullStartNodeConfiguration true)', () => {
    const wrapper = mountForm(
      {
        ...eventConfig(),
        eventType: ['entityUpdated'],
        excludeFields: [],
        include: [],
        scheduleType: '',
        cronExpression: '',
        batchSize: 0,
      },
      {
        allowFullStartNodeConfiguration: true,
        allowStartNodeFilterScheduleAndBatchEdit: true,
      },
    );

    expect(attr(wrapper, 'metadata-form-section-mock', 'data-lock-fields')).toBe('false');
    expect(attr(wrapper, 'trigger-config-section', 'data-lock-non-include-exclude')).toBe('false');
    expect(attr(wrapper, 'trigger-config-section', 'data-lock-periodic-batch')).toBe('false');
    expect(attr(wrapper, 'event-trigger-filter-section-mock', 'data-lock-fields')).toBe('false');
  });

  describe('approval mode', () => {
    it('shows the saved approval mode for an event based trigger', () => {
      const wrapper = mountForm(eventConfig(), {
        allowFullStartNodeConfiguration: true,
        allowStartNodeFilterScheduleAndBatchEdit: true,
      });
      expect(attr(wrapper, 'approval-mode-section-mock', 'data-approval-mode')).toBe('Enforce');
    });

    it('hides the approval mode for a periodic batch trigger', () => {
      const wrapper = mountForm(
        { ...eventConfig(), triggerType: WORKFLOW_TYPES.PERIODIC_BATCH },
        {
          allowFullStartNodeConfiguration: true,
          allowStartNodeFilterScheduleAndBatchEdit: true,
        },
      );
      expect(wrapper.find('[data-testid="approval-mode-section-mock"]').exists()).toBe(false);
    });
  });
});
