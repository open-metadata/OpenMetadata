/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import { flushPromises, mount } from '@vue/test-utils';
import Antd from 'ant-design-vue';
import { computed, defineComponent, h, nextTick } from 'vue';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createTestI18n } from '@/test/i18n';
import type { Ontology } from '@/types/ontology';

const mockReleasePanel = vi.fn();

vi.mock('@/composables/useEntityPermissions', () => ({
  useEntityPermissions: () => ({ canEditAll: computed(() => true) }),
}));

vi.mock('./OntologyReleasePanel.vue', () => ({
  default: defineComponent({
    name: 'OntologyReleasePanelStub',
    props: {
      canEdit: { type: Boolean, required: true },
      ontology: { type: Object, required: true },
      view: { type: String, required: true },
    },
    setup(props) {
      return () => {
        mockReleasePanel({ canEdit: props.canEdit, ontology: props.ontology, view: props.view });
        return h('div', { 'data-testid': 'ontology-release-panel' }, [
          h('input', { 'aria-label': 'draft notes' }),
        ]);
      };
    },
  }),
}));

import OntologyPublicationModal from './OntologyPublicationModal.vue';

const ontology: Ontology = {
  fullyQualifiedName: 'RetailCommerce',
  id: 'ontology-retail',
  iri: 'urn:retail',
  name: 'RetailCommerce',
  namespace: 'urn:retail:',
  owners: [],
  reviewers: [],
};

function render(props?: Record<string, unknown>) {
  return mount(OntologyPublicationModal, {
    props: {
      canEdit: true,
      ...props,
    },
    global: { plugins: [Antd, createTestI18n()] },
    attachTo: document.body,
  });
}

function byTestId(id: string): HTMLElement {
  const el = document.body.querySelector(`[data-testid="${id}"]`);
  if (!el) {
    throw new Error(`Unable to get [data-testid="${id}"] within document.body`);
  }
  return el as HTMLElement;
}

function buttonByText(pattern: RegExp) {
  return Array.from(document.body.querySelectorAll('button')).find((button) =>
    pattern.test(button.textContent ?? ''),
  );
}

describe('OntologyPublicationModal', () => {
  let wrapper: ReturnType<typeof render> | undefined;

  beforeEach(() => {
    mockReleasePanel.mockClear();
  });

  afterEach(() => {
    wrapper?.unmount();
    wrapper = undefined;
    document.body.innerHTML = '';
  });

  it('opens the named Releases tab from a history entry point', () => {
    wrapper = render({ initialTab: 'releases', ontology });
    expect(byTestId('ontology-publication-tab-releases').getAttribute('aria-selected')).toBe('true');
    expect(mockReleasePanel).toHaveBeenLastCalledWith(expect.objectContaining({ view: 'releases' }));
    wrapper.unmount();
  });

  it('requires an explicit native owner before showing release contents', async () => {
    wrapper = render({ canEdit: false, ontologies: [ontology] });
    expect(byTestId('ontology-publication-picker')).toBeTruthy();
    expect(mockReleasePanel).not.toHaveBeenCalled();

    byTestId(`ontology-publication-select-${ontology.id}`).click();
    await flushPromises();
    await flushPromises();

    expect(document.body.querySelector('[data-testid="ontology-release-panel"]')).toBeTruthy();
    expect(mockReleasePanel).toHaveBeenLastCalledWith(
      expect.objectContaining({ ontology, canEdit: true }),
    );
    wrapper.unmount();
  });

  it('opens on Changes and switches the same release workflow to Releases', async () => {
    wrapper = render({ ontology });
    expect(byTestId('ontology-publication-modal')).toBeTruthy();
    expect((document.body.querySelector('#ontology-publication-title') as HTMLElement).textContent).toMatch(/Review & publish|审查并发布/);
    expect(mockReleasePanel).toHaveBeenLastCalledWith(expect.objectContaining({ view: 'changes' }));

    byTestId('ontology-publication-tab-releases').click();
    await nextTick();
    await flushPromises();
    expect(mockReleasePanel).toHaveBeenLastCalledWith(expect.objectContaining({ view: 'releases' }));

    byTestId('ontology-publication-close').click();
    await flushPromises();
    expect(wrapper.emitted('close')).toHaveLength(1);
    wrapper.unmount();
  });

  it('discards the previous owner editor when choosing a different ontology', async () => {
    const other: Ontology = { ...ontology, id: 'other-owner', name: 'Other owner' };
    wrapper = render({ initialOntology: ontology, ontologies: [ontology, other] });
    await flushPromises();
    ((document.body.querySelector('input[aria-label="draft notes"]') as HTMLInputElement).value = 'First owner notes');

    const change = buttonByText(/change ontology|更换本体|更改本体|切换本体/i);
    expect(change).toBeTruthy();
    change!.click();
    await nextTick();
    await flushPromises();
    expect(byTestId('ontology-publication-picker')).toBeTruthy();

    byTestId(`ontology-publication-select-${other.id}`).click();
    await flushPromises();
    await flushPromises();
    expect(mockReleasePanel).toHaveBeenLastCalledWith(expect.objectContaining({ ontology: other }));
    expect((byTestId('ontology-publication-modal').querySelector('input[aria-label="draft notes"]') as HTMLInputElement).value).toBe('');
    wrapper.unmount();
  });
});
