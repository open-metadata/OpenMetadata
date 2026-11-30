/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

import { defineComponent, h, nextTick, ref } from 'vue';
import { describe, expect, it, vi, beforeEach } from 'vitest';
import { mount, flushPromises } from '@vue/test-utils';
import type { CreateOntologyChangeSetRequest, OntologyChangeSet } from '@/types/ontologyEdit';

const acquireOwned = {
  isOwned: ref(true),
  lock: ref({ sessionId: 'lease-1', version: 4 }),
  state: ref<'idle' | 'acquiring' | 'owned' | 'contended' | 'lost'>('owned'),
  retry: vi.fn(),
};

vi.mock('@/features/ontology/useOntologyEditLease', () => ({
  useOntologyEditLease: () => acquireOwned,
}));

const createOntologyChangeSet = vi.fn();
const getOntologyChangeSet = vi.fn();
const listOntologyChangeSets = vi.fn();
const applyOntologyChangeSet = vi.fn();

vi.mock('@/api/ontologyEdit', () => ({
  createOntologyChangeSet: (...args: unknown[]) => createOntologyChangeSet(...args),
  getOntologyChangeSet: (...args: unknown[]) => getOntologyChangeSet(...args),
  listOntologyChangeSets: (...args: unknown[]) => listOntologyChangeSets(...args),
  applyOntologyChangeSet: (...args: unknown[]) => applyOntologyChangeSet(...args),
}));

vi.mock('vue-i18n', () => ({
  useI18n: () => ({ t: (key: string) => key }),
}));

vi.mock('ant-design-vue', () => ({
  message: { error: vi.fn(), success: vi.fn() },
}));

import { useOntologyChangeSetApply } from '@/features/ontology/useOntologyChangeSetApply';

const plan: CreateOntologyChangeSetRequest = {
  name: 'cs-import',
  displayName: 'cs-import',
  description: 'native import',
  ontology: 'library.one',
  baseWorkingRevision: 2,
  undoCursor: 1,
  operations: [{ opType: 'CREATE_TERM' } as never],
};

const draft = (state: OntologyChangeSet['state'] = 'DRAFT'): OntologyChangeSet =>
  ({
    id: 'cs-1',
    name: 'cs-import',
    state,
    operations: plan.operations ?? [],
    undoCursor: 1,
    ontology: { fullyQualifiedName: 'library.one' },
    baseWorkingRevision: 2,
  }) as OntologyChangeSet;

describe('useOntologyChangeSetApply', () => {
  beforeEach(() => {
    createOntologyChangeSet.mockReset();
    getOntologyChangeSet.mockReset();
    listOntologyChangeSets.mockReset();
    applyOntologyChangeSet.mockReset();
    acquireOwned.isOwned.value = true;
    acquireOwned.lock.value = { sessionId: 'lease-1', version: 4 };
    acquireOwned.state.value = 'owned';
  });

  it('applies the retained draft under the edit lease and calls onApplied', async () => {
    createOntologyChangeSet.mockResolvedValue(draft('DRAFT'));
    getOntologyChangeSet.mockResolvedValue(draft('DRAFT'));
    applyOntologyChangeSet.mockResolvedValue(draft('APPLIED'));
    const onApplied = vi.fn();
    const status = ref('idle');

    const Host = defineComponent({
      setup() {
        const apply = useOntologyChangeSetApply({ canApply: true, onApplied });
        const start = () => apply.start(plan);
        status.value = apply.status.value.kind;
        return { start, status: apply.status };
      },
      render() {
        return h('button', { onClick: this.start, 'data-testid': 'start' }, this.status.kind);
      },
    });

    const wrapper = mount(Host);
    await wrapper.get('[data-testid="start"]').trigger('click');
    await flushPromises();
    await nextTick();
    await flushPromises();
    expect(createOntologyChangeSet).toHaveBeenCalledWith(plan);
    expect(applyOntologyChangeSet).toHaveBeenCalledWith('cs-1', { sessionId: 'lease-1', version: 4 });
    expect(onApplied).toHaveBeenCalledTimes(1);
    wrapper.unmount();
  });

  it('finishes as unchanged when the official plan has no operations', async () => {
    const onApplied = vi.fn();
    const Host = defineComponent({
      setup() {
        const apply = useOntologyChangeSetApply({ canApply: true, onApplied });
        return { start: () => apply.start({ ...plan, operations: [] }), status: apply.status };
      },
      render() {
        return h('button', { onClick: this.start, 'data-testid': 'start' }, this.status.kind);
      },
    });
    const wrapper = mount(Host);
    await wrapper.get('[data-testid="start"]').trigger('click');
    await flushPromises();
    expect(createOntologyChangeSet).not.toHaveBeenCalled();
    expect(onApplied).not.toHaveBeenCalled();
    expect(wrapper.text()).toBe('unchanged');
    wrapper.unmount();
  });
});
