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
import type { Ontology, OntologyAxiom } from '@/types/ontology';
import OntologyAxiomEditor from './OntologyAxiomEditor.vue';

const createOntologyAxiom = vi.fn();
const patchOntologyAxiom = vi.fn();

vi.mock('@/api/ontologyEdit', () => ({
  createOntologyAxiom: (...args: unknown[]) => createOntologyAxiom(...args),
  patchOntologyAxiom: (...args: unknown[]) => patchOntologyAxiom(...args),
}));

const ontology = {
  id: 'onto-1',
  name: 'sales',
  fullyQualifiedName: 'sales',
  iri: 'urn:sales',
  owners: [],
} as Ontology;

describe('OntologyAxiomEditor', () => {
  beforeEach(() => {
    createOntologyAxiom.mockReset();
    patchOntologyAxiom.mockReset();
  });

  it('creates a subclass axiom with the official required fields and manual provenance', async () => {
    createOntologyAxiom.mockResolvedValue({
      id: 'ax-1',
      name: 'CustomerSubClassOfParty',
      axiomType: 'SUBCLASS_OF',
      owners: [],
    } as OntologyAxiom);
    const i18n = createTestI18n();
    const t = i18n.global.t as (key: string) => string;
    const wrapper = mount(OntologyAxiomEditor, {
      props: { ontology, canEdit: true },
      global: { plugins: [i18n] },
    });
    await wrapper.get(`[aria-label="${t('label.name')}"]`).setValue('CustomerSubClassOfParty');
    await wrapper.get(`[aria-label="${t('label.display-name')}"]`).setValue('Customer is a Party');
    await wrapper.get(`[aria-label="${t('label.description')}"]`).setValue('Customer is a subclass of Party');
    await wrapper.get(`[aria-label="${t('label.subject')}"]`).setValue('urn:sales:customer');
    await wrapper.get('[data-testid="ontology-add-axiom-expression"]').trigger('click');
    await wrapper.get('[data-testid="ontology-axiom-expression-0"]').get(`[aria-label="${t('label.concept-iri')}"]`).setValue('urn:sales:party');
    await wrapper.get('form').trigger('submit');
    await flushPromises();
    expect(createOntologyAxiom).toHaveBeenCalledWith(
      expect.objectContaining({
        name: 'CustomerSubClassOfParty',
        ontology: 'sales',
        axiomType: 'SUBCLASS_OF',
        subjectIri: 'urn:sales:customer',
        provenance: 'Manual',
        expressions: [expect.objectContaining({ kind: 'NAMED_CLASS', classIri: 'urn:sales:party' })],
      }),
    );
    wrapper.unmount();
  });

  it('shows object and literal assertion fields for the official assertion types', async () => {
    const i18n = createTestI18n();
    const t = i18n.global.t as (key: string) => string;
    const wrapper = mount(OntologyAxiomEditor, {
      props: { ontology, canEdit: true },
      global: { plugins: [i18n] },
    });
    (wrapper.vm as unknown as { onAxiomTypeChange: (value: string) => void }).onAxiomTypeChange(
      'OBJECT_PROPERTY_ASSERTION',
    );
    await flushPromises();
    expect(wrapper.find(`[aria-label="${t('label.target')} ${t('label.concept-iri')}"]`).exists()).toBe(true);
    (wrapper.vm as unknown as { onAxiomTypeChange: (value: string) => void }).onAxiomTypeChange(
      'DATA_PROPERTY_ASSERTION',
    );
    await flushPromises();
    expect(wrapper.find(`[aria-label="${t('label.value')}"]`).exists()).toBe(true);
    expect(wrapper.find('[data-testid="ontology-add-axiom-expression"]').exists()).toBe(false);
    wrapper.unmount();
  });
});
