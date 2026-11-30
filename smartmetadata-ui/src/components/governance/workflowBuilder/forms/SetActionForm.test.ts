/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import { defineComponent, h, ref } from 'vue';
import { flushPromises } from '@vue/test-utils';
import { message } from 'ant-design-vue';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { getEntityLifecycleStages } from '@/api/metadataTypes';
import type { WorkflowFlowNode } from '@/types/governance';
import type { EntityLifecycleStages } from '@/utils/workflowConfig';
import SetActionForm from './SetActionForm.vue';
import { mountWithBuilder } from '../testHarness';

/**
 * Official SetActionForm.test.tsx "workflow lifecycle status options"
 * contract (in-repo official source). These tests cover
 * getEntityLifecycleStages / fetchLifecycleStatuses — they do not invent
 * a search API. Official SetAction searchQuery / certification-picker
 * tests stay held.
 */

vi.mock('@/api/metadataTypes', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/api/metadataTypes')>();
  return {
    ...actual,
    getEntityLifecycleStages: vi.fn(),
  };
});

const lifecycle: EntityLifecycleStages & { stages: string[] } = {
  stages: ['Approved', 'In Review', 'Superseded', 'Invalidated'],
  entityTypes: [
    {
      entityType: 'table',
      stages: ['Approved', 'In Review'],
    },
    {
      entityType: 'contextMemory',
      stages: ['Approved', 'Superseded', 'Invalidated'],
    },
  ],
};

const node: WorkflowFlowNode = {
  id: 'set-status',
  type: 'automatedTask',
  position: { x: 0, y: 0 },
  data: {
    name: 'set-status',
    label: 'Set status',
    displayName: 'Set status',
    subType: 'setEntityAttributeTask',
    config: { fieldName: 'status', fieldValue: 'Superseded' },
  },
};

const EDIT_PATH = '/workflows/approve-glossary-term/workflow?mode=edit';

async function mountForm(
  entityTypes: string[],
  onSave = vi.fn(),
  formNode: WorkflowFlowNode = node,
  entityTypesRef = ref(entityTypes),
) {
  const onClose = vi.fn();
  const Host = defineComponent({
    setup: () =>
      () =>
        h(SetActionForm, {
          node: formNode,
          entityTypes: entityTypesRef.value,
          onSave,
          onClose,
        }),
  });
  const mounted = await mountWithBuilder(Host, { path: EDIT_PATH });
  return { ...mounted, onSave, onClose, entityTypesRef };
}

function saveButton(wrapper: Awaited<ReturnType<typeof mountForm>>['wrapper']) {
  return wrapper.find('[data-testid="save-node-configuration-button"]');
}

function isDisabled(el: ReturnType<typeof saveButton>): boolean {
  return el.attributes('disabled') !== undefined;
}

async function waitSelectEnabled(
  wrapper: Awaited<ReturnType<typeof mountForm>>['wrapper'],
) {
  await vi.waitFor(() => {
    const root = wrapper.find('[data-testid="field-value-select"]');
    expect(root.exists()).toBe(true);
    expect(root.classes()).not.toContain('ant-select-disabled');
  });
}

async function openStatusOptions(
  wrapper: Awaited<ReturnType<typeof mountForm>>['wrapper'],
) {
  await waitSelectEnabled(wrapper);
  const selector = wrapper.find(
    '[data-testid="field-value-select"] .ant-select-selector',
  );
  expect(selector.exists()).toBe(true);
  selector.element.dispatchEvent(new MouseEvent('mousedown', { bubbles: true }));
  selector.element.dispatchEvent(new MouseEvent('click', { bubbles: true }));
  await flushPromises();
}

function optionLabels(): string[] {
  return [...document.querySelectorAll('.ant-select-item-option')].map(
    (el) => el.textContent?.trim() ?? '',
  );
}

describe('workflow lifecycle status options', () => {
  beforeEach(() => {
    vi.mocked(getEntityLifecycleStages).mockReset().mockResolvedValue(lifecycle);
    vi.spyOn(message, 'error').mockImplementation(() => ({}) as never);
  });

  afterEach(() => {
    vi.mocked(message.error).mockRestore();
    vi.unstubAllGlobals();
    document.body.innerHTML = '';
  });

  it('loads the memory vocabulary and saves its own status code', { timeout: 15000 }, async () => {
    // mountWithBuilder flushes promises, so hold discovery until the
    // official "save stays disabled until the vocabulary loads" assertion.
    let resolveStages!: (value: EntityLifecycleStages) => void;
    const pending = new Promise<EntityLifecycleStages>((resolve) => {
      resolveStages = resolve;
    });
    vi.mocked(getEntityLifecycleStages).mockReset().mockReturnValue(pending);

    const { wrapper, onSave } = await mountForm(['contextMemory']);
    expect(isDisabled(saveButton(wrapper))).toBe(true);

    resolveStages(lifecycle);
    await vi.waitFor(() => expect(isDisabled(saveButton(wrapper))).toBe(false));
    await saveButton(wrapper).trigger('click');

    expect(onSave).toHaveBeenCalledWith(
      'set-status',
      expect.objectContaining({
        config: expect.objectContaining({
          fieldName: 'status',
          fieldValue: 'Superseded',
        }),
      }),
    );
  });

  it('keeps a memory-only status from being saved for a mixed target workflow', { timeout: 15000 }, async () => {
    const { wrapper } = await mountForm(['table', 'contextMemory']);
    await openStatusOptions(wrapper);
    await vi.waitFor(() => expect(optionLabels()).toContain('Approved'));

    expect(optionLabels()).not.toContain('Superseded');
    expect(optionLabels()).not.toContain('In Review');
    expect(isDisabled(saveButton(wrapper))).toBe(true);
  });

  it('keeps current target choices when an older discovery request finishes last', { timeout: 15000 }, async () => {
    let resolveOlder!: (value: EntityLifecycleStages) => void;
    const older = new Promise<EntityLifecycleStages>((resolve) => {
      resolveOlder = resolve;
    });
    vi.mocked(getEntityLifecycleStages).mockReturnValueOnce(older);

    const mounted = await mountForm(['contextMemory']);
    mounted.entityTypesRef.value = ['table'];
    await flushPromises();

    await waitSelectEnabled(mounted.wrapper);
    resolveOlder(lifecycle);
    await flushPromises();

    await openStatusOptions(mounted.wrapper);
    await vi.waitFor(() => expect(optionLabels()).toContain('In Review'));

    expect(optionLabels()).not.toContain('Superseded');
    expect(isDisabled(saveButton(mounted.wrapper))).toBe(true);
  });

  it('keeps status writes disabled when discovery fails', { timeout: 15000 }, async () => {
    const error = new Error('Discovery unavailable');
    vi.mocked(getEntityLifecycleStages).mockRejectedValue(error);

    const { wrapper } = await mountForm(['contextMemory']);
    await vi.waitFor(() =>
      expect(message.error).toHaveBeenCalledWith('Discovery unavailable'),
    );

    expect(isDisabled(saveButton(wrapper))).toBe(true);
  });
});
