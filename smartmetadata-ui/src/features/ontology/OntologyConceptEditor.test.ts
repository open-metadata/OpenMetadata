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
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { createTestI18n } from '@/test/i18n';
import type { Ontology, OntologyConcept } from '@/types/ontology';
import OntologyConceptEditor from './OntologyConceptEditor.vue';

const createOntologyConcept = vi.fn();
const patchOntologyConcept = vi.fn();

vi.mock('@/api/ontologyEdit', () => ({
  createOntologyConcept: (...args: unknown[]) => createOntologyConcept(...args),
  patchOntologyConcept: (...args: unknown[]) => patchOntologyConcept(...args),
}));

const ontology = {
  id: 'onto-1',
  name: 'sales',
  fullyQualifiedName: 'sales',
  displayName: 'Sales',
  iri: 'urn:sales',
  owners: [],
} as Ontology;

const concept = {
  id: 'concept-1',
  name: 'Customer',
  iri: 'urn:sales:customer',
  conceptType: 'OWL_CLASS',
  owners: [{ id: 'owner', type: 'user' }],
  version: 0.1,
} as OntologyConcept & { version: number };

function label(t: (key: string) => string, key: string): string {
  return t(key);
}

describe('OntologyConceptEditor', () => {
  beforeEach(() => {
    createOntologyConcept.mockReset();
    patchOntologyConcept.mockReset();
  });

  it('creates an independent concept and leaves IRI minting to the server', async () => {
    const saved = { ...concept, description: 'A customer', iri: 'urn:sales:customer' };
    createOntologyConcept.mockResolvedValue(saved);
    const i18n = createTestI18n();
    const t = i18n.global.t as (key: string) => string;
    const wrapper = mount(OntologyConceptEditor, {
      props: { ontology, canEdit: true },
      global: { plugins: [i18n] },
    });
    await wrapper.get(`[aria-label="${label(t, 'label.name')}"]`).setValue('Customer');
    await wrapper.get(`[aria-label="${label(t, 'label.description')}"]`).setValue('A customer');
    await wrapper.get('form').trigger('submit');
    await flushPromises();
    expect(createOntologyConcept).toHaveBeenCalledWith(
      expect.objectContaining({
        name: 'Customer',
        ontology: 'sales',
        conceptType: 'OWL_CLASS',
        displayName: undefined,
        description: 'A customer',
        iri: undefined,
      }),
    );
    wrapper.unmount();
  });

  it('updates editable fields with a version precondition and preserves unrelated metadata', async () => {
    patchOntologyConcept.mockResolvedValue({ ...concept, displayName: 'Customers' });
    const i18n = createTestI18n();
    const t = i18n.global.t as (key: string) => string;
    const wrapper = mount(OntologyConceptEditor, {
      props: { ontology, concept, canEdit: true },
      global: { plugins: [i18n] },
    });
    expect((wrapper.get(`[aria-label="${label(t, 'label.name')}"]`).element as HTMLInputElement).disabled).toBe(true);
    expect((wrapper.get(`[aria-label="${label(t, 'label.concept-iri')}"]`).element as HTMLInputElement).disabled).toBe(
      true,
    );
    await wrapper.get(`[aria-label="${label(t, 'label.display-name')}"]`).setValue('Customers');
    await wrapper.get('form').trigger('submit');
    await flushPromises();
    expect(patchOntologyConcept).toHaveBeenCalledWith(
      concept.id,
      expect.arrayContaining([
        { op: 'test', path: '/version', value: 0.1 },
        { op: 'add', path: '/displayName', value: 'Customers' },
      ]),
    );
    wrapper.unmount();
  });

  it('rejects a relative IRI before saving', async () => {
    const i18n = createTestI18n();
    const t = i18n.global.t as (key: string) => string;
    const wrapper = mount(OntologyConceptEditor, {
      props: { ontology, canEdit: true },
      global: { plugins: [i18n] },
    });
    await wrapper.get(`[aria-label="${label(t, 'label.name')}"]`).setValue('Customer');
    await wrapper.get(`[aria-label="${label(t, 'label.concept-iri')}"]`).setValue('relative/iri');
    await wrapper.get('form').trigger('submit');
    await flushPromises();
    expect(wrapper.text()).toContain(t('message.invalid-concept-iri'));
    expect(createOntologyConcept).not.toHaveBeenCalled();
    wrapper.unmount();
  });

  it('validates and saves external mappings with their scheme and source', async () => {
    createOntologyConcept.mockResolvedValue(concept);
    const i18n = createTestI18n();
    const t = i18n.global.t as (key: string) => string;
    const wrapper = mount(OntologyConceptEditor, {
      props: { ontology, canEdit: true },
      global: { plugins: [i18n] },
    });
    await wrapper.get(`[aria-label="${label(t, 'label.name')}"]`).setValue('Customer');
    await wrapper.get('[data-testid="ontology-add-concept-mapping"]').trigger('click');
    const mapping = wrapper.get('[data-testid="ontology-concept-mapping-0"]');
    const iris = mapping.findAll(`[aria-label="${label(t, 'label.concept-iri')}"]`);
    await iris[0].setValue('https://example.org/Customer');
    await mapping.get(`[aria-label="${label(t, 'label.scheme-iri')}"]`).setValue('https://example.org/scheme');
    await mapping.get(`[aria-label="${label(t, 'label.source')}"]`).setValue('fibo');
    await wrapper.get('form').trigger('submit');
    await flushPromises();
    expect(createOntologyConcept).toHaveBeenCalledWith(
      expect.objectContaining({
        conceptMappings: [
          expect.objectContaining({
            conceptIri: 'https://example.org/Customer',
            mappingType: 'EXACT_MATCH',
            schemeIri: 'https://example.org/scheme',
            source: 'fibo',
          }),
        ],
      }),
    );
    wrapper.unmount();
  });
});
