/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import { defineComponent, h } from 'vue';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { WorkflowFlowNode } from '@/types/governance';
import CollectMetadataForm from './CollectMetadataForm.vue';
import { mountWithBuilder } from '../testHarness';

/**
 * Official CollectMetadataForm.test.tsx contract (in-repo official source).
 * These tests cover stage/fields/assignees/revision/conditions — they do
 * not invent a search API. Official SetAction searchQuery tests stay held.
 */

const FIELDS = [
  { field: 'description', rules: '{"!!":[{"var":"description"}]}' },
];

const CONDITIONS =
  '{"some":[{"var":"owners"},{"==":[{"var":"name"},"admin"]}]}';

function collectNode(
  config: Record<string, unknown>,
  overrides: Partial<Pick<WorkflowFlowNode, 'id'>> & {
    data?: Partial<WorkflowFlowNode['data']>;
  } = {},
): WorkflowFlowNode {
  const id = overrides.id ?? 'Collect0';
  return {
    id,
    type: 'automatedTask',
    position: { x: 0, y: 0 },
    data: {
      name: id,
      label: 'Ask for missing fields',
      displayName: 'Ask for missing fields',
      subType: 'collectMetadataTask',
      config,
      ...(overrides.data ?? {}),
    },
  };
}

const node = collectNode({
  stage: 'Draft',
  targetStage: 'In Review',
  fields: FIELDS,
  taskAssignees: 'owners',
  candidates: [],
});

function revisionNode(revision: 'request' | 'resubmit'): WorkflowFlowNode {
  return collectNode(
    {
      stage: 'In Review',
      targetStage: 'Approved',
      fields: [],
      taskAssignees: 'owners',
      candidates: [],
      revision,
    },
    {
      id: `Revision_${revision}`,
      data: {
        name: `Revision_${revision}`,
        label: 'Revision step',
        displayName: 'Revision step',
        subType: 'collectMetadataTask',
        config: {
          stage: 'In Review',
          targetStage: 'Approved',
          fields: [],
          taskAssignees: 'owners',
          candidates: [],
          revision,
        },
      },
    },
  );
}

async function mountForm(
  formNode: WorkflowFlowNode = node,
  entityTypes?: string[],
) {
  const onSave = vi.fn();
  const onClose = vi.fn();
  const Host = defineComponent({
    setup: () =>
      () =>
        h(CollectMetadataForm, {
          node: formNode,
          entityTypes,
          onSave,
          onClose,
        }),
  });
  const mounted = await mountWithBuilder(Host, {
    path: '/workflows/approve-glossary-term/workflow?mode=edit',
  });
  return { ...mounted, onSave, onClose };
}

async function clickAssignee(
  wrapper: Awaited<ReturnType<typeof mountForm>>['wrapper'],
  value: 'owners' | 'reviewers' | 'candidates',
) {
  const input = wrapper.find(
    `[data-testid="collect-metadata-assignees"] input[value="${value}"]`,
  );
  expect(input.exists()).toBe(true);
  await input.trigger('click');
  await input.setValue(value);
}

describe('CollectMetadataForm official contract', () => {
  beforeEach(() => {
    localStorage.clear();
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    document.body.innerHTML = '';
    localStorage.clear();
  });

  it('shows the stage and its required fields by name', { timeout: 15000 }, async () => {
    const { wrapper } = await mountForm();
    const stage = wrapper.find('[data-testid="collect-metadata-stage"]');
    expect(stage.text()).toContain('Draft');
    expect(stage.text()).toContain('In Review');
    expect(wrapper.find('[data-testid="collect-metadata-fields"]').text()).toContain(
      'Description',
    );
  });

  it('saves a new assignee and keeps the stage and its fields', { timeout: 15000 }, async () => {
    const { wrapper, onSave } = await mountForm();
    await clickAssignee(wrapper, 'reviewers');
    await wrapper.find('[data-testid="save-node-configuration-button"]').trigger('click');
    expect(onSave).toHaveBeenCalledWith(
      'Collect0',
      expect.objectContaining({
        config: expect.objectContaining({
          stage: 'Draft',
          targetStage: 'In Review',
          fields: FIELDS,
          taskAssignees: 'reviewers',
          candidates: [],
        }),
      }),
    );
  });

  it(
    'warns that the admins are asked while the asked group is itself a required field',
    { timeout: 15000 },
    async () => {
      const { wrapper } = await mountForm(
        collectNode({
          stage: 'Draft',
          targetStage: 'In Review',
          fields: [
            ...FIELDS,
            {
              field: 'owners',
              rules:
                '{"some":[{"var":"owners"},{"!=":[{"var":"fullyQualifiedName"},null]}]}',
            },
          ],
          taskAssignees: 'owners',
          candidates: [],
        }),
      );
      const warning = wrapper.find('[data-testid="collect-metadata-asks-required-group"]');
      expect(warning.exists()).toBe(true);
      expect(warning.text()).toContain(
        'Owners is a required field here. Until it is set there is nobody in it to ask, so the task goes to the admins.',
      );
      await clickAssignee(wrapper, 'reviewers');
      expect(wrapper.find('[data-testid="collect-metadata-asks-required-group"]').exists()).toBe(
        false,
      );
    },
  );

  it('offers no reviewers for domains, which have none', { timeout: 15000 }, async () => {
    const { wrapper } = await mountForm(node, ['domain']);
    const assignees = wrapper.find('[data-testid="collect-metadata-assignees"]');
    expect(assignees.text()).toContain('Owners');
    expect(assignees.text()).not.toContain('Reviewers');
    expect(
      wrapper.find('[data-testid="collect-metadata-assignees"] input[value="reviewers"]').exists(),
    ).toBe(false);
    expect(
      wrapper.find('[data-testid="collect-metadata-assignees"] input[value="owners"]').exists(),
    ).toBe(true);
  });

  it(
    'shows a condition-only stage read-only and keeps its conditions on save',
    { timeout: 15000 },
    async () => {
      const { wrapper, onSave } = await mountForm(
        collectNode({
          stage: 'Draft',
          targetStage: 'In Review',
          conditions: CONDITIONS,
          taskAssignees: 'owners',
          candidates: [],
        }),
      );
      expect(wrapper.find('[data-testid="collect-metadata-fields"]').exists()).toBe(false);
      const widget = wrapper.find('[data-testid="query-builder-widget"]');
      expect(widget.exists()).toBe(true);
      expect((widget.element as HTMLTextAreaElement).disabled).toBe(true);
      await wrapper.find('[data-testid="save-node-configuration-button"]').trigger('click');
      expect(onSave).toHaveBeenCalledWith(
        'Collect0',
        expect.objectContaining({
          config: expect.objectContaining({ conditions: CONDITIONS }),
        }),
      );
    },
  );

  it('describes a revision request and asks who gets it', { timeout: 15000 }, async () => {
    const { wrapper, onSave } = await mountForm(revisionNode('request'));
    const hint = wrapper.find('[data-testid="collect-metadata-revision"]');
    expect(hint.text()).toContain(
      "When the stage's approval is rejected, asks these people to revise the asset in In Review, with the reviewer's comment. Their next edit resubmits it for approval.",
    );
    expect(wrapper.find('[data-testid="collect-metadata-assignees"]').exists()).toBe(true);
    expect(wrapper.text()).toContain(
      "Who gets the Revise and resubmit task, with the reviewer's comment.",
    );
    await wrapper.find('[data-testid="save-node-configuration-button"]').trigger('click');
    expect(onSave).toHaveBeenCalledWith(
      'Revision_request',
      expect.objectContaining({
        config: expect.objectContaining({ revision: 'request' }),
      }),
    );
  });

  it('describes a resubmit step without asking anyone', { timeout: 15000 }, async () => {
    const { wrapper } = await mountForm(revisionNode('resubmit'));
    expect(wrapper.find('[data-testid="collect-metadata-revision"]').text()).toContain(
      'Closes the Revise and resubmit task of In Review when the stage\'s approval opens again.',
    );
    expect(wrapper.find('[data-testid="collect-metadata-assignees"]').exists()).toBe(false);
  });

  it(
    'neither offers nor requires specific users on a resubmit step',
    { timeout: 15000 },
    async () => {
      const base = revisionNode('resubmit');
      const { wrapper, onSave } = await mountForm({
        ...base,
        data: {
          ...base.data,
          config: { ...base.data.config, taskAssignees: 'candidates' },
        },
      });
      expect(wrapper.find('[data-testid="collect-metadata-candidates-trigger"]').exists()).toBe(
        false,
      );
      await wrapper.find('[data-testid="save-node-configuration-button"]').trigger('click');
      expect(onSave).toHaveBeenCalledWith(
        'Revision_resubmit',
        expect.objectContaining({
          config: expect.objectContaining({ candidates: [] }),
        }),
      );
    },
  );
});
