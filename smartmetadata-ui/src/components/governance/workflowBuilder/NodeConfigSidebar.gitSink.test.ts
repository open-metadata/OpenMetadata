/**
 * Copyright 2026 SmartMetadata authors.
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

import { defineComponent, h, nextTick } from 'vue';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { WorkflowDefinitionFull, WorkflowFlowNode, WorkflowNodeConfig } from '@/types/governance';
import NodeConfigSidebar from './NodeConfigSidebar.vue';
import { approvalFixture, mountWithBuilder } from './testHarness';

/**
 * Official NodeConfigSidebar.test.tsx: a Git sink drops query from the
 * start-node trigger's data assets and filters; without a Git sink, query
 * is kept. The start-node description stays editable and is persisted in
 * OSS (restricted start node) and with full start-node configuration.
 */

vi.mock('./forms/WorkflowConfigFormV1.vue', () => ({
  default: {
    name: 'WorkflowConfigFormV1',
    props: ['config', 'updateConfig'],
    template:
      '<div><textarea data-testid="workflow-description-input" :value="config.description" @input="updateConfig(\'description\', $event.target.value)" /><span data-testid="selected-data-assets">{{ (config.dataAssets || []).join(\',\') }}</span><span data-testid="data-asset-filters">{{ (config.dataAssetFilters || []).map((filter) => filter.dataAsset).join(\',\') }}</span></div>',
  },
}));

function gitSinkFixture(hasGitSink: boolean): WorkflowDefinitionFull {
  const base = approvalFixture();
  return {
    ...base,
    type: 'periodicBatchEntity',
    trigger: {
      type: 'periodicBatchEntity',
      config: {
        entityTypes: ['table', 'query'],
        schedule: { scheduleTimeline: 'None', cronExpression: '' },
        filters: {
          table: 'table-filter',
          query: 'query-filter',
        },
      },
    },
    nodes: [
      ...(base.nodes ?? []),
      ...(hasGitSink
        ? [
            {
              type: 'automatedTask',
              subType: 'sinkTask',
              name: 'sinkTask_1',
              displayName: 'Git sink',
              config: { sinkType: 'git' },
            },
          ]
        : []),
    ],
  };
}

function drawerEl(testid: string): HTMLElement | null {
  return document.body.querySelector(`[data-testid="${testid}"]`);
}

async function mountSidebar(definition: WorkflowDefinitionFull) {
  const Host = defineComponent({
    setup: () => () => h(NodeConfigSidebar),
  });
  const mounted = await mountWithBuilder(Host, {
    path: '/workflows/approve-glossary-term/workflow?mode=edit',
    definition,
  });
  // Official fixture carries the pre-sink "All" trigger selection on the
  // start node itself (table + query and their filters).
  const start = mounted.builder.state.state.nodes.find((node) => node.id === 'start');
  expect(start).toBeDefined();
  const next: WorkflowFlowNode = {
    ...start!,
    data: {
      ...start!.data,
      triggerType: 'Periodic Batch',
      scheduleType: 'OnDemand',
      userModified: true,
      dataAssets: ['table', 'query'],
      dataAssetFilters: [
        { id: 1, dataAsset: 'table', filters: 'table-filter' },
        { id: 2, dataAsset: 'query', filters: 'query-filter' },
      ],
    },
  };
  mounted.builder.state.setNodes(
    mounted.builder.state.state.nodes.map((node) => (node.id === 'start' ? next : node)),
  );
  await nextTick();
  mounted.builder.actions.handleNodeClick(
    { stopPropagation: () => undefined } as unknown as MouseEvent,
    next,
  );
  await nextTick();
  return mounted;
}

describe('NodeConfigSidebar trigger of a workflow with a Git sink', () => {
  beforeEach(() => {
    localStorage.clear();
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    document.body.innerHTML = '';
    localStorage.clear();
  });

  it('drops query from data assets and filters selected before the sink was added', { timeout: 15000 }, async () => {
    const mounted = await mountSidebar(gitSinkFixture(true));
    expect(mounted.builder.hasGitSinkNode.value).toBe(true);
    expect(drawerEl('selected-data-assets')?.textContent).toBe('table');
    expect(drawerEl('data-asset-filters')?.textContent).toBe('table');

    const saveSpy = vi.spyOn(mounted.builder, 'handleNodeConfigSave');
    drawerEl('save-node-configuration-button')?.click();
    await nextTick();

    expect(saveSpy).toHaveBeenCalled();
    const saved = saveSpy.mock.calls[0][1] as Pick<WorkflowNodeConfig, 'dataAssets' | 'dataAssetFilters'>;
    expect(saved).toEqual(
      expect.objectContaining({
        dataAssets: ['table'],
        dataAssetFilters: [{ id: 1, dataAsset: 'table', filters: 'table-filter' }],
      }),
    );
  });

  it('keeps query for a workflow without a Git sink', { timeout: 15000 }, async () => {
    const mounted = await mountSidebar(gitSinkFixture(false));
    expect(mounted.builder.hasGitSinkNode.value).toBe(false);
    const saveSpy = vi.spyOn(mounted.builder, 'handleNodeConfigSave');
    drawerEl('save-node-configuration-button')?.click();
    await nextTick();
    expect(saveSpy).toHaveBeenCalled();
    const saved = saveSpy.mock.calls[0][1] as Pick<WorkflowNodeConfig, 'dataAssets'>;
    expect(saved).toEqual(expect.objectContaining({ dataAssets: ['table', 'query'] }));
  });
});

describe('NodeConfigSidebar start node description', () => {
  beforeEach(() => {
    localStorage.clear();
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    document.body.innerHTML = '';
    localStorage.clear();
  });

  it('persists the edited description in OSS (restricted start node)', { timeout: 15000 }, async () => {
    const mounted = await mountSidebar(gitSinkFixture(false));
    const metadataSpy = vi.spyOn(mounted.builder.actions, 'handleWorkflowMetadataUpdate');
    const input = drawerEl('workflow-description-input') as HTMLTextAreaElement | null;
    expect(input).not.toBeNull();
    const setter = Object.getOwnPropertyDescriptor(window.HTMLTextAreaElement.prototype, 'value')!.set!;
    setter.call(input, 'New description');
    input!.dispatchEvent(new window.Event('input', { bubbles: true }));
    await nextTick();
    drawerEl('save-node-configuration-button')?.click();
    await nextTick();
    expect(metadataSpy).toHaveBeenCalledWith(
      expect.objectContaining({
        description: 'New description',
      }),
    );
  });
});
