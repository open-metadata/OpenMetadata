/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import { flushPromises, mount } from '@vue/test-utils';
import Antd from 'ant-design-vue';
import { createPinia, setActivePinia } from 'pinia';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { ref } from 'vue';
import { createTestI18n } from '@/test/i18n';
import type { CreateOntologyChangeSetRequest } from '@/types/ontologyEdit';
import type { OntologyStudioModel } from './ontologyGraph';

const start = vi.fn();
const getOntologyState = vi.fn();

vi.mock('@/api/ontologyEdit', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/api/ontologyEdit')>();
  return {
    ...actual,
    getOntologyState: (...args: unknown[]) => getOntologyState(...args),
  };
});

vi.mock('@/features/ontology/useOntologyChangeSetApply', () => ({
  useOntologyChangeSetApply: () => ({
    start,
    retry: vi.fn(),
    status: ref({ kind: 'idle' }),
    outcomeUnknown: ref(false),
    configurationLocked: ref(false),
  }),
}));

import OntologyNewClassPanel from './OntologyNewClassPanel.vue';

const ontology = {
  id: 'o1',
  name: 'sales-ontology',
  fullyQualifiedName: 'sales-ontology',
  namespace: 'https://example.com/sales#',
  owners: [],
  reviewers: [],
};

const model: OntologyStudioModel = {
  ontology,
  concepts: [{ id: 'c1', name: 'Customer', displayName: 'Customer', iri: 'https://example.com/sales#Customer', owners: [] }],
  properties: [],
  axioms: [],
};

describe('OntologyNewClassPanel', () => {
  beforeEach(() => {
    setActivePinia(createPinia());
    start.mockReset();
    getOntologyState.mockReset();
    getOntologyState.mockResolvedValue({ ontologyId: 'o1', workingRevision: 4 });
    start.mockResolvedValue(undefined);
  });

  it('applies buildNewClassChangeSet through useOntologyChangeSetApply on Create class', async () => {
    const onBeforeCreate = vi.fn();
    const wrapper = mount(OntologyNewClassPanel, {
      props: {
        ontology,
        model,
        canCreate: true,
        canCreateProperty: true,
        canCreateAxiom: true,
        onBeforeCreate,
        onCreated: vi.fn(async () => true),
      },
      global: { plugins: [createPinia(), Antd, createTestI18n()] },
    });
    await wrapper.get('[data-testid="new-class-label"]').setValue('Preferred Customer');
    await wrapper.get('[data-testid="new-class-description"]').setValue('A returning buyer');
    await wrapper.get('[data-testid="new-class-create"]').trigger('click');
    await flushPromises();
    expect(getOntologyState).toHaveBeenCalledWith('o1');
    expect(onBeforeCreate).toHaveBeenCalledTimes(1);
    expect(start).toHaveBeenCalledTimes(1);
    const plan = start.mock.calls[0]?.[0] as CreateOntologyChangeSetRequest;
    expect(plan.ontology).toBe('sales-ontology');
    expect(plan.baseWorkingRevision).toBe(4);
    expect(plan.displayName).toBe('Preferred Customer');
    expect(plan.operations?.[0]?.operationType).toBe('UPSERT_CONCEPT');
    expect(plan.operations?.[0]?.concept).toMatchObject({
      name: 'PreferredCustomer',
      iri: 'https://example.com/sales#PreferredCustomer',
      conceptType: 'OWL_CLASS',
      displayName: 'Preferred Customer',
      description: 'A returning buyer',
    });
    wrapper.unmount();
  });
});
