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
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { createTestI18n } from '@/test/i18n';
import OntologyImportExportMenu from './OntologyImportExportMenu.vue';

vi.mock('@/composables/useEntityPermissions', () => ({
  useEntityPermissions: () => ({ canEditAll: { value: true } }),
}));

vi.mock('./OntologyImportExportModal.vue', () => ({
  default: {
    name: 'OntologyImportExportModal',
    template: '<div data-testid="ontology-import-export-modal-stub" />',
  },
}));

vi.mock('./OntologyReleaseExportModal.vue', () => ({
  default: {
    name: 'OntologyReleaseExportModal',
    props: ['ontology', 'canImport'],
    template: '<div data-testid="ontology-release-export-modal-stub" />',
  },
}));

vi.mock('./OntologyNativeImportDialog.vue', () => ({
  default: {
    name: 'OntologyNativeImportDialog',
    template: '<div data-testid="ontology-native-import-dialog-stub" />',
  },
}));

const ontology = {
  id: 'ont-1',
  name: 'RetailCommerce',
  owners: [],
  reviewers: [],
};

function mountMenu(props: Record<string, unknown>) {
  return mount(OntologyImportExportMenu, {
    props,
    global: { plugins: [Antd, createTestI18n()] },
  });
}

describe('OntologyImportExportMenu (official header trigger)', () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  it('opens the import/export modal from the header trigger', async () => {
    const wrapper = mountMenu({
      kind: 'glossary',
      glossaries: [{ id: 'g1', name: 'Business' }],
      isAdminUser: true,
      relationCount: '3',
      termCount: '12',
    });
    expect(wrapper.find('[data-testid="ontology-import-export-modal-stub"]').exists()).toBe(false);
    await wrapper.get('[data-testid="ontology-import-export-trigger"]').trigger('click');
    expect(wrapper.find('[data-testid="ontology-import-export-modal-stub"]').exists()).toBe(true);
  });

  it('opens the active-release export modal for a native ontology', async () => {
    const wrapper = mountMenu({ kind: 'ontology', ontology, canImport: true });
    await wrapper.get('[data-testid="ontology-import-export-trigger"]').trigger('click');
    expect(wrapper.find('[data-testid="ontology-release-export-modal-stub"]').exists()).toBe(true);
  });

  it('opens Import with a new-ontology target when no ontology exists yet', async () => {
    const wrapper = mountMenu({
      kind: 'allOntologies',
      isCatalogEmpty: true,
      ontologies: [],
    });
    await wrapper.get('[data-testid="ontology-import-export-trigger"]').trigger('click');
    expect(wrapper.find('[data-testid="ontology-native-import-dialog-stub"]').exists()).toBe(true);
  });

  it('keeps the ontology picker when the list is empty only because it failed to load', async () => {
    const wrapper = mountMenu({
      kind: 'allOntologies',
      isCatalogEmpty: false,
      ontologies: [],
    });
    await wrapper.get('[data-testid="ontology-import-export-trigger"]').trigger('click');
    await flushPromises();
    // Official picker lives in ant-design-vue Modal, which teleports to document.body.
    expect(document.querySelector('[data-testid="ontology-import-target-picker"]')).not.toBeNull();
    expect(document.querySelector('[data-testid="ontology-native-import-dialog-stub"]')).toBeNull();
    wrapper.unmount();
  });
});
