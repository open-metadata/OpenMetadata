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
import type { Ontology, OntologyProperty } from '@/types/ontology';
import OntologyPropertyEditor from './OntologyPropertyEditor.vue';

const createOntologyProperty = vi.fn();
const patchOntologyProperty = vi.fn();

vi.mock('@/api/ontologyEdit', () => ({
  createOntologyProperty: (...args: unknown[]) => createOntologyProperty(...args),
  patchOntologyProperty: (...args: unknown[]) => patchOntologyProperty(...args),
}));

const ontology = {
  id: 'onto-1',
  name: 'sales',
  fullyQualifiedName: 'sales',
  iri: 'urn:sales',
  owners: [],
} as Ontology;

const property = {
  id: 'prop-1',
  name: 'hasAccount',
  iri: 'urn:sales:hasAccount',
  kind: 'OBJECT',
  owners: [],
  version: 1,
} as OntologyProperty & { version: number };

describe('OntologyPropertyEditor', () => {
  beforeEach(() => {
    createOntologyProperty.mockReset();
    patchOntologyProperty.mockReset();
  });

  it('creates a property against the selected ontology and leaves IRI minting to the server', async () => {
    createOntologyProperty.mockResolvedValue({ ...property, iri: 'urn:sales:hasAccount' });
    const i18n = createTestI18n();
    const t = i18n.global.t as (key: string) => string;
    const wrapper = mount(OntologyPropertyEditor, {
      props: { ontology, canEdit: true },
      global: { plugins: [i18n] },
    });
    await wrapper.get(`[aria-label="${t('label.name')}"]`).setValue('hasAccount');
    await wrapper.get('form').trigger('submit');
    await flushPromises();
    expect(createOntologyProperty).toHaveBeenCalledWith(
      expect.objectContaining({
        name: 'hasAccount',
        ontology: 'sales',
        kind: 'OBJECT',
        iri: undefined,
        domain: [],
        range: [],
      }),
    );
    wrapper.unmount();
  });

  it('keeps name, type and IRI read-only when editing', async () => {
    const i18n = createTestI18n();
    const t = i18n.global.t as (key: string) => string;
    const wrapper = mount(OntologyPropertyEditor, {
      props: { ontology, property, canEdit: true },
      global: { plugins: [i18n] },
    });
    expect((wrapper.get(`[aria-label="${t('label.name')}"]`).element as HTMLInputElement).disabled).toBe(true);
    expect((wrapper.get(`[aria-label="${t('label.property-iri')}"]`).element as HTMLInputElement).disabled).toBe(true);
    wrapper.unmount();
  });
});
