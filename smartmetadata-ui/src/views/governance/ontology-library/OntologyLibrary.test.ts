import { beforeEach, describe, expect, it, vi } from 'vitest';
import { flushPromises, mount } from '@vue/test-utils';
import Antd, { message } from 'ant-design-vue';
import { createPinia, setActivePinia } from 'pinia';
import { createTestI18n } from '@/test/i18n';

vi.mock('@/api/ontology', () => ({
  listOntologyPacks: vi.fn(),
  getOntologyPackSample: vi.fn(),
  getOntology: vi.fn(),
  previewNativeOntologyPack: vi.fn(),
}));

vi.mock('@/api/ontologyEdit', () => ({
  installOntologyPack: vi.fn(),
}));

vi.mock('ant-design-vue', async () => {
  const actual = await vi.importActual<typeof import('ant-design-vue')>('ant-design-vue');
  return {
    ...actual,
    message: {
      success: vi.fn(),
      error: vi.fn(),
    },
  };
});

import { listOntologyPacks, getOntologyPackSample } from '@/api/ontology';
import { installOntologyPack } from '@/api/ontologyEdit';
import OntologyLibrary from './OntologyLibrary.vue';

const PACK = {
  id: 'fibo',
  name: 'Financial Industry Business Ontology',
  abbreviation: 'FIBO',
  standard: 'FIBO',
  industry: 'finance',
  bundled: true,
  version: '1.0',
  description: 'Finance pack',
  license: 'CC0',
  licenseUrl: 'https://example.com/license',
  sourceUrl: 'https://example.com/source',
  modules: [
    {
      id: 'core',
      name: 'Core',
      conceptCount: 2,
      relationshipCount: 1,
      selectedByDefault: true,
      dependencies: [],
    },
  ],
};


function mountLibrary(props: Record<string, unknown>) {
  const pinia = createPinia();
  setActivePinia(pinia);
  return mount(OntologyLibrary, {
    props,
    attachTo: document.body,
    global: { plugins: [pinia, Antd, createTestI18n()] },
  });
}

const qs = (testId: string) => document.body.querySelector(`[data-testid="${testId}"]`) as HTMLElement | null;

describe('OntologyLibrary', () => {
  beforeEach(() => {
    vi.mocked(listOntologyPacks).mockReset();
    vi.mocked(getOntologyPackSample).mockReset();
    vi.mocked(installOntologyPack).mockReset();
    vi.mocked(message.success).mockReset();
    vi.mocked(message.error).mockReset();
    vi.mocked(getOntologyPackSample).mockResolvedValue({
      packId: 'fibo',
      conceptCount: 1,
      relationCount: 0,
      concepts: [{ name: 'Party', label: 'Party', iri: 'urn:party' }],
      relations: [],
    });
  });

  it('loads the official catalogue and opens a bundled pack', async () => {
    vi.mocked(listOntologyPacks).mockResolvedValue({ packs: [PACK], installations: [] });
    const wrapper = mountLibrary({ canInstall: true });
    await flushPromises();
    expect(listOntologyPacks).toHaveBeenCalledTimes(1);
    expect(qs('ontology-library')).toBeTruthy();
    expect(qs('ontology-pack-catalogue')).toBeTruthy();
    expect(qs('ontology-pack-fibo')).toBeTruthy();
    qs('ontology-pack-details-fibo')?.click();
    await flushPromises();
    expect(qs('ontology-pack-detail')).toBeTruthy();
    expect(qs('ontology-pack-target-glossary')).toBeTruthy();
    wrapper.unmount();
  });

  it('dry-runs then installs into a new glossary', async () => {
    vi.mocked(listOntologyPacks).mockResolvedValue({ packs: [PACK], installations: [] });
    vi.mocked(installOntologyPack)
      .mockResolvedValueOnce({
        packId: 'fibo',
        version: '1.0',
        moduleIds: ['core'],
        dryRun: true,
        conceptCount: 2,
        relationshipCount: 1,
        targetGlossaryName: 'Finance Glossary',
      })
      .mockResolvedValueOnce({
        packId: 'fibo',
        version: '1.0',
        moduleIds: ['core'],
        dryRun: false,
        conceptCount: 2,
        relationshipCount: 1,
        targetGlossaryName: 'Finance Glossary',
      });
    const wrapper = mountLibrary({ canInstall: true });
    await flushPromises();
    qs('ontology-pack-details-fibo')?.click();
    await flushPromises();
    const input = qs('ontology-pack-target-glossary') as HTMLInputElement;
    input.value = 'Finance Glossary';
    input.dispatchEvent(new Event('input', { bubbles: true }));
    input.dispatchEvent(new Event('change', { bubbles: true }));
    await flushPromises();
    qs('ontology-pack-dry-run')?.click();
    await flushPromises();
    expect(installOntologyPack).toHaveBeenCalledWith('fibo', {
      dryRun: true,
      moduleIds: ['core'],
      targetGlossaryName: 'Finance Glossary',
    });
    qs('ontology-pack-install')?.click();
    await flushPromises();
    expect(installOntologyPack).toHaveBeenLastCalledWith('fibo', {
      dryRun: false,
      moduleIds: ['core'],
      targetGlossaryName: 'Finance Glossary',
    });
    expect(message.success).toHaveBeenCalled();
    qs('ontology-pack-open-graph')?.click();
    expect(wrapper.emitted('openGlossary')?.[0]).toEqual(['Finance Glossary']);
    wrapper.unmount();
  });

  it('shows official installations in native mode and maps a load error retry', async () => {
    vi.mocked(listOntologyPacks)
      .mockRejectedValueOnce(new Error('boom'))
      .mockResolvedValueOnce({
        packs: [PACK],
        installations: [
          {
            installation: {
              packId: 'fibo',
              version: '1.0',
              modules: ['core'],
            },
            ontology: { id: 'o1', type: 'ontology', name: 'sales', displayName: 'Sales' },
          },
        ],
      });
    const wrapper = mountLibrary({
      native: {
        ontologies: [],
        canCreate: true,
        onOpenOntology: vi.fn(),
      },
    });
    await flushPromises();
    expect(message.error).toHaveBeenCalled();
    const retry = Array.from(document.body.querySelectorAll('button')).find((button) => (button.textContent || '').toLowerCase().includes('retry'));
    expect(retry).toBeTruthy();
    retry!.click();
    await flushPromises();
    expect(qs('ontology-library-installed-count')).toBeTruthy();
    wrapper.unmount();
  });
});
