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
import type { Ontology } from '@/types/ontology';
import OntologyCreateForm from './OntologyCreateForm.vue';

const patchOntology = vi.fn();

vi.mock('@/api/ontology', () => ({
  patchOntology: (...args: unknown[]) => patchOntology(...args),
}));

const ontology = {
  id: 'onto-1',
  name: 'sales',
  fullyQualifiedName: 'sales',
  displayName: 'Sales',
  iri: 'urn:sales',
  namespace: 'urn:sales:',
  layer: 'L3',
  version: 0.1,
  owners: [{ id: 'owner', type: 'user', name: 'Owner' }],
  reviewers: [{ id: 'reviewer', type: 'user', name: 'Reviewer' }],
} as Ontology & { namespace: string; layer: string; version: number; reviewers: { id: string; type: string; name: string }[] };

describe('OntologyCreateForm', () => {
  beforeEach(() => {
    patchOntology.mockReset();
  });

  it('edits ontology metadata while preserving its identity and reviewers', async () => {
    const current = { ...ontology, displayName: undefined };
    patchOntology.mockResolvedValue({ ...current, displayName: 'Sales model' });
    const i18n = createTestI18n();
    const t = i18n.global.t as (key: string) => string;
    const wrapper = mount(OntologyCreateForm, {
      props: { ontology: current, canEdit: true },
      global: { plugins: [i18n] },
    });
    expect((wrapper.get(`[aria-label="${t('label.name')}"]`).element as HTMLInputElement).disabled).toBe(true);
    expect((wrapper.get(`[aria-label="${t('label.ontology-iri')}"]`).element as HTMLInputElement).disabled).toBe(true);
    expect(wrapper.text()).toContain(t('label.owner-plural'));
    expect(wrapper.text()).toContain(t('label.reviewer-plural'));
    expect(wrapper.text()).toContain('Reviewer');
    await wrapper.get(`[aria-label="${t('label.display-name')}"]`).setValue('Sales model');
    await wrapper.get('form').trigger('submit');
    await flushPromises();
    expect(patchOntology).toHaveBeenCalledWith(
      ontology.id,
      expect.arrayContaining([
        { op: 'test', path: '/version', value: 0.1 },
        { op: 'add', path: '/displayName', value: 'Sales model' },
      ]),
    );
    wrapper.unmount();
  });

  it('saves the segmented layer through a patch', async () => {
    patchOntology.mockResolvedValue({ ...ontology, layer: 'L2' });
    const i18n = createTestI18n();
    const wrapper = mount(OntologyCreateForm, {
      props: { ontology, canEdit: true },
      global: { plugins: [i18n] },
    });
    const layerTab = wrapper.findAll('[role="tab"]').find((item) => item.text() === 'L2');
    expect(layerTab).toBeTruthy();
    await layerTab!.trigger('click');
    await wrapper.get('form').trigger('submit');
    await flushPromises();
    expect(patchOntology).toHaveBeenCalledWith(
      ontology.id,
      expect.arrayContaining([
        { op: 'test', path: '/version', value: 0.1 },
        expect.objectContaining({ path: '/layer', value: 'L2' }),
      ]),
    );
    wrapper.unmount();
  });

  it('prevents saving when the edit permission is denied', () => {
    const i18n = createTestI18n();
    const t = i18n.global.t as (key: string) => string;
    const wrapper = mount(OntologyCreateForm, {
      props: { ontology, canEdit: false },
      global: { plugins: [i18n] },
    });
    const save = wrapper.findAll('button').find((item) => item.text() === t('label.save'));
    expect(save?.attributes('disabled')).toBeDefined();
    wrapper.unmount();
  });
});
