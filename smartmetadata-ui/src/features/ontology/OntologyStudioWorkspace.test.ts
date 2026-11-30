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
import { describe, expect, it, vi } from 'vitest';
import { ref } from 'vue';
import { createTestI18n } from '@/test/i18n';
import type { Ontology, OntologyConcept } from '@/types/ontology';
import OntologyStudioWorkspace from './OntologyStudioWorkspace.vue';

const listOntologyConcepts = vi.fn();
const listOntologyProperties = vi.fn();
const listOntologyAxioms = vi.fn();

vi.mock('@/api/ontology', () => ({
  listOntologyConcepts: (...args: unknown[]) => listOntologyConcepts(...args),
  listOntologyProperties: (...args: unknown[]) => listOntologyProperties(...args),
  listOntologyAxioms: (...args: unknown[]) => listOntologyAxioms(...args),
  patchOntology: vi.fn(),
}));

vi.mock('@/composables/useEntityPermissions', () => ({
  useEntityPermissions: () => ({
    canEditAll: ref(true),
    canCreate: ref(true),
    canDelete: ref(true),
    hasViewAccess: ref(true),
    isLoading: ref(false),
  }),
}));

const ontology = {
  id: 'onto-1',
  name: 'sales',
  fullyQualifiedName: 'sales',
  iri: 'urn:sales',
  owners: [],
} as Ontology;

const concept = {
  id: 'concept-1',
  name: 'Customer',
  displayName: 'Customer',
  iri: 'urn:sales:customer',
  conceptType: 'OWL_CLASS',
  description: 'A buyer',
  owners: [],
} as OntologyConcept;

describe('OntologyStudioWorkspace', () => {
  it('lists official definition tabs and opens the concept editor from the concept list', async () => {
    listOntologyConcepts.mockResolvedValue({ data: [concept], after: 'cursor-2' });
    listOntologyProperties.mockResolvedValue({ data: [] });
    listOntologyAxioms.mockResolvedValue({ data: [] });
    const i18n = createTestI18n();
    const t = i18n.global.t as (key: string) => string;
    const wrapper = mount(OntologyStudioWorkspace, {
      props: { ontology },
      global: { plugins: [i18n] },
    });
    await flushPromises();
    expect(wrapper.get('[data-testid="ontology-studio-workspace"]').text()).toContain(t('label.concept-plural'));
    expect(wrapper.get('[data-testid="ontology-studio-workspace"]').text()).toContain(t('label.property-plural'));
    expect(wrapper.get('[data-testid="ontology-studio-workspace"]').text()).toContain(t('label.constraint-plural'));
    expect(wrapper.get('[data-testid="ontology-studio-workspace"]').text()).toContain(t('label.setting-plural'));
    expect(wrapper.get('[data-testid="ontology-add-concept"]').exists()).toBe(true);
    expect(wrapper.text()).toContain('Customer');
    await wrapper.findAll('button').find((item) => item.text().includes('Customer'))!.trigger('click');
    await flushPromises();
    expect(wrapper.get('[data-testid="ontology-concept-editor"]').exists()).toBe(true);
    expect((wrapper.get(`[aria-label="${t('label.concept-iri')}"]`).element as HTMLInputElement).value).toBe(
      concept.iri,
    );
    wrapper.unmount();
  });

  it('pages concept lists with the official server cursor', async () => {
    listOntologyConcepts
      .mockResolvedValueOnce({ data: [concept], after: 'cursor-2' })
      .mockResolvedValueOnce({ data: [{ ...concept, id: 'concept-2', name: 'Account', displayName: 'Account' }], before: 'cursor-2' });
    listOntologyProperties.mockResolvedValue({ data: [] });
    listOntologyAxioms.mockResolvedValue({ data: [] });
    const i18n = createTestI18n();
    const t = i18n.global.t as (key: string) => string;
    const wrapper = mount(OntologyStudioWorkspace, {
      props: { ontology },
      global: { plugins: [i18n] },
    });
    await flushPromises();
    await wrapper.findAll('button').find((item) => item.text() === t('label.next'))!.trigger('click');
    await flushPromises();
    expect(listOntologyConcepts).toHaveBeenLastCalledWith(expect.objectContaining({ after: 'cursor-2', limit: 25 }));
    expect(wrapper.text()).toContain('Account');
    expect(wrapper.findAll('button').some((item) => item.text() === t('label.previous'))).toBe(true);
    wrapper.unmount();
  });
});
