/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import { flushPromises, mount } from '@vue/test-utils';
import Antd, { message } from 'ant-design-vue';
import { computed, ref } from 'vue';
import { createMemoryHistory, createRouter } from 'vue-router';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { createTestI18n } from '@/test/i18n';
import type { OntologyChangeSet } from '@/types/ontologyEdit';
import OntologyMemoryReviewPanel from './OntologyMemoryReviewPanel.vue';

const {
  applyOntologyChangeSet,
  discardOntologyChangeSet,
  getOntologyChangeSet,
  listOntologyChangeSets,
  submitOntologyChangeSet,
  getContextMemoryById,
} = vi.hoisted(() => ({
  applyOntologyChangeSet: vi.fn(),
  discardOntologyChangeSet: vi.fn(),
  getOntologyChangeSet: vi.fn(),
  listOntologyChangeSets: vi.fn(),
  submitOntologyChangeSet: vi.fn(),
  getContextMemoryById: vi.fn(),
}));

vi.mock('@/api/ontologyEdit', () => ({
  applyOntologyChangeSet,
  discardOntologyChangeSet,
  getOntologyChangeSet,
  listOntologyChangeSets,
  submitOntologyChangeSet,
}));

vi.mock('@/api/contextCenter', () => ({
  getContextMemoryById,
}));

vi.mock('@/composables/useEntityPermissions', () => ({
  useEntityPermissions: () => ({ canEditAll: computed(() => true) }),
}));

vi.mock('./useOntologyEditLease', () => ({
  useOntologyEditLease: () => ({
    isOwned: computed(() => true),
    lock: ref({ sessionId: 'session-1', version: 2 }),
    retry: vi.fn(),
    state: ref('owned'),
  }),
}));

const draft: OntologyChangeSet = {
  description: 'Derived from an inactive customer memory',
  displayName: 'memory-glossary-16',
  fullyQualifiedName: 'memory-glossary-16',
  glossaries: [{ id: 'business-id', name: 'business', type: 'glossary' }],
  id: 'draft-16',
  name: 'memory-glossary-16',
  operations: [
    {
      confidence: 0.85,
      id: 'operation-1',
      operationType: 'CREATE_TERM',
      sourceMemoryIds: ['memory-1'],
      state: 'ACTIVE',
      term: { description: 'A customer inactive for at least three months', name: 'inactive_customer' },
    },
  ],
  state: 'DRAFT',
  undoCursor: 1,
  updatedAt: 10,
};

const lease = { sessionId: 'session-1', version: 2 };

async function renderPanel(props?: Record<string, unknown>) {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/context-center/memories', component: { template: '<div />' } },
      { path: '/:pathMatch(.*)*', component: { template: '<div />' } },
    ],
  });
  await router.push('/');
  await router.isReady();
  const wrapper = mount(OntologyMemoryReviewPanel, {
    props: {
      canApply: true,
      canDiscard: true,
      canSubmit: true,
      ...props,
    },
    global: { plugins: [Antd, createTestI18n(), router] },
  });
  await flushPromises();
  return wrapper;
}

describe('OntologyMemoryReviewPanel', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    listOntologyChangeSets.mockResolvedValue({ data: [draft], paging: { total: 1 } });
    getContextMemoryById.mockResolvedValue({
      id: 'memory-1',
      name: 'inactive-customer',
      title: 'Inactive customer',
    });
  });

  it('reviews a native concept with its ontology scope and source memory', async () => {
    const nativeDraft: OntologyChangeSet = {
      ...draft,
      id: 'native-draft',
      glossaries: [],
      ontology: { id: 'native-id', name: 'Sales model' },
      baseWorkingRevision: 3,
      operations: [
        {
          ...draft.operations[0],
          term: undefined,
          operationType: 'UPSERT_CONCEPT',
          concept: {
            id: 'customer',
            name: 'Customer',
            iri: 'urn:Customer',
            ontology: { id: 'native-id', type: 'ontology' },
          },
        },
      ],
    };
    listOntologyChangeSets.mockResolvedValue({
      data: [draft, nativeDraft],
      paging: { total: 2 },
    });
    const wrapper = await renderPanel({ ontologyId: 'native-id' });

    expect(wrapper.text()).toContain('Customer');
    expect(wrapper.get('[data-testid="ontology-memory-definition"]').text()).toContain('urn:Customer');
    expect(wrapper.text()).toContain('Sales model');
    expect(wrapper.text()).not.toContain('inactive_customer');
    expect(wrapper.get('a').text()).toBe('Inactive customer');
  });

  it('shows the persisted glossary, term, and a link to the source memory', async () => {
    const wrapper = await renderPanel();

    expect(wrapper.text()).toContain('inactive_customer');
    expect(wrapper.text()).toContain('business');
    expect(wrapper.get('a').attributes('href')).toBe(
      '/context-center/memories?memory=inactive-customer',
    );
    expect(wrapper.text()).not.toContain('memory-1');
    expect(wrapper.text()).toContain('85%');
    expect(listOntologyChangeSets).toHaveBeenCalledTimes(1);
    expect(listOntologyChangeSets).toHaveBeenCalledWith({
      fields: 'operations',
      limit: 50,
      memorySourced: true,
      state: ['DRAFT', 'SUBMITTED', 'APPLY_FAILED'],
    });
  });

  it('counts source memories the reviewer cannot open without naming them', async () => {
    getContextMemoryById.mockRejectedValue(new Error('forbidden'));
    const wrapper = await renderPanel();

    expect(wrapper.get('[data-testid="ontology-memory-sources"]').text()).toContain('+1');
    expect(wrapper.text()).not.toContain('memory-1');
  });

  it('opens a linked draft that is not on the first page', async () => {
    listOntologyChangeSets.mockResolvedValue({ data: [], paging: { total: 0 } });
    getOntologyChangeSet.mockResolvedValue(draft);
    const wrapper = await renderPanel({ initialDraftId: 'draft-16' });

    expect(wrapper.get('[data-testid="ontology-memory-draft-draft-16"]').attributes('aria-pressed')).toBe(
      'true',
    );
    expect(getOntologyChangeSet).toHaveBeenCalledWith('draft-16', 'operations');
  });

  it('loads older reviewable drafts using the server cursor', async () => {
    const older: OntologyChangeSet = {
      ...draft,
      id: 'draft-15',
      name: 'memory-glossary-15',
      displayName: 'memory-glossary-15',
      updatedAt: 5,
    };
    listOntologyChangeSets
      .mockResolvedValueOnce({ data: [draft], paging: { after: 'older-cursor', total: 2 } })
      .mockResolvedValueOnce({ data: [older], paging: { total: 2 } });

    const wrapper = await renderPanel();
    await wrapper.get('[data-testid="ontology-memory-load-more"]').trigger('click');
    await flushPromises();

    expect(wrapper.find('[data-testid="ontology-memory-draft-draft-15"]').exists()).toBe(true);
    expect(listOntologyChangeSets).toHaveBeenNthCalledWith(2, {
      after: 'older-cursor',
      fields: 'operations',
      limit: 50,
      memorySourced: true,
      state: ['DRAFT', 'SUBMITTED', 'APPLY_FAILED'],
    });
    expect(wrapper.get('[data-testid="ontology-memory-draft-draft-16"]').attributes('aria-pressed')).toBe(
      'true',
    );
    expect(wrapper.find('[data-testid="ontology-memory-load-more"]').exists()).toBe(false);
  });

  it('discards a draft so its memory can be proposed again', async () => {
    const success = vi.spyOn(message, 'success').mockImplementation(() => undefined as never);
    discardOntologyChangeSet.mockResolvedValue({ ...draft, state: 'DISCARDED' });
    const wrapper = await renderPanel();

    await wrapper.get('[data-testid="ontology-memory-discard"]').trigger('click');
    await flushPromises();

    expect(wrapper.text()).toContain('No data');
    expect(discardOntologyChangeSet).toHaveBeenCalledWith('draft-16', lease);
    expect(success).toHaveBeenCalledWith('Draft discarded.');
    success.mockRestore();
  });

  it('surfaces the server message when an action is rejected', async () => {
    const error = new Error('Glossary already exists: business');
    const failure = vi.spyOn(message, 'error').mockImplementation(() => undefined as never);
    submitOntologyChangeSet.mockRejectedValue(error);
    const wrapper = await renderPanel();

    await wrapper.get('[data-testid="ontology-memory-submit"]').trigger('click');
    await flushPromises();

    expect(failure).toHaveBeenCalledWith('Glossary already exists: business');
    failure.mockRestore();
  });

  it('selects the linked draft even when another proposal is newer', async () => {
    const newer: OntologyChangeSet = {
      ...draft,
      id: 'draft-17',
      name: 'memory-glossary-17',
      displayName: 'memory-glossary-17',
      updatedAt: 20,
    };
    listOntologyChangeSets.mockResolvedValue({ data: [newer, draft], paging: { total: 2 } });
    const wrapper = await renderPanel({ initialDraftId: 'draft-16' });

    expect(wrapper.get('[data-testid="ontology-memory-draft-draft-16"]').attributes('aria-pressed')).toBe(
      'true',
    );
  });

  it('submits the draft and applies it only after review', async () => {
    submitOntologyChangeSet.mockResolvedValue({ ...draft, state: 'SUBMITTED' });
    applyOntologyChangeSet.mockResolvedValue({ ...draft, state: 'APPLIED' });
    const success = vi.spyOn(message, 'success').mockImplementation(() => undefined as never);
    const wrapper = await renderPanel();

    await wrapper.get('[data-testid="ontology-memory-submit"]').trigger('click');
    await flushPromises();

    expect(submitOntologyChangeSet).toHaveBeenCalledTimes(1);
    expect(applyOntologyChangeSet).not.toHaveBeenCalled();

    await wrapper.get('[data-testid="ontology-memory-apply"]').trigger('click');
    await flushPromises();

    expect(wrapper.emitted('applied')).toHaveLength(1);
    expect(applyOntologyChangeSet).toHaveBeenCalledWith('draft-16', lease);
    expect(success).toHaveBeenCalled();
    success.mockRestore();
  });

  it('keeps a failed apply available for retry', async () => {
    const failure = vi.spyOn(message, 'error').mockImplementation(() => undefined as never);
    listOntologyChangeSets.mockResolvedValue({
      data: [{ ...draft, state: 'SUBMITTED' }],
      paging: { total: 1 },
    });
    applyOntologyChangeSet.mockResolvedValue({ ...draft, state: 'APPLY_FAILED' });
    const wrapper = await renderPanel();

    await wrapper.get('[data-testid="ontology-memory-apply"]').trigger('click');
    await flushPromises();

    expect(failure).toHaveBeenCalled();
    expect(wrapper.find('[data-testid="ontology-memory-apply"]').exists()).toBe(true);
    failure.mockRestore();
  });
});
