/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0.
 */
import { flushPromises, mount } from '@vue/test-utils';
import Antd from 'ant-design-vue';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { createMemoryHistory, createRouter, type Router } from 'vue-router';
import { createTestI18n } from '@/test/i18n';

vi.mock('@/views/governance/officialFqn', async () => {
  const actual = await vi.importActual<typeof import('@/views/governance/officialFqn')>(
    '@/views/governance/officialFqn',
  );
  return {
    ...actual,
    resolveLeftoverGovernanceLocation: vi.fn(),
  };
});

import { resolveLeftoverGovernanceLocation } from '@/views/governance/officialFqn';
import GovernanceOfficialRedirectView from './GovernanceOfficialRedirectView.vue';

const glossaryId = '3d1f9a6e-2b14-4c0a-9e8f-7a6b5c4d3e2f';

async function mountRedirect(path: string): Promise<{ router: Router }> {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      {
        path: '/governance/glossaries/:id',
        name: 'governance-glossary',
        component: GovernanceOfficialRedirectView,
        props: (route) => ({ kind: 'glossary', id: route.params.id }),
      },
      {
        path: '/governance/classifications/:id',
        name: 'governance-classification',
        component: GovernanceOfficialRedirectView,
        props: (route) => ({ kind: 'classification', id: route.params.id }),
      },
      { path: '/glossary/:fqn', name: 'glossary-official', component: { template: '<div>official-glossary</div>' } },
      { path: '/tags/:fqn', name: 'classification-official', component: { template: '<div>official-tags</div>' } },
      { path: '/glossary', name: 'governance-glossaries', component: { template: '<div>list</div>' } },
    ],
  });
  await router.push(path);
  await router.isReady();
  const wrapper = mount({ template: '<router-view />' }, {
    global: { plugins: [router, Antd, createTestI18n()] },
  });
  await flushPromises();
  await flushPromises();
  return { wrapper, router };
}

describe('GovernanceOfficialRedirectView', () => {
  beforeEach(() => {
    vi.mocked(resolveLeftoverGovernanceLocation).mockReset();
  });

  it('replaces a leftover glossary UUID path with official /glossary/:fqn', async () => {
    vi.mocked(resolveLeftoverGovernanceLocation).mockResolvedValue({
      name: 'glossary-official',
      params: { fqn: 'Business' },
    });
    const { router } = await mountRedirect(`/governance/glossaries/${glossaryId}`);
    expect(resolveLeftoverGovernanceLocation).toHaveBeenCalledWith('glossary', glossaryId);
    expect(router.currentRoute.value.name).toBe('glossary-official');
    expect(router.currentRoute.value.params).toMatchObject({ fqn: 'Business' });
    expect(router.currentRoute.value.path).toBe('/glossary/Business');
  });

  it('replaces a leftover classification id path with official /tags/:fqn', async () => {
    vi.mocked(resolveLeftoverGovernanceLocation).mockResolvedValue({
      name: 'classification-official',
      params: { fqn: 'PII' },
    });
    const { router } = await mountRedirect('/governance/classifications/c1');
    expect(resolveLeftoverGovernanceLocation).toHaveBeenCalledWith('classification', 'c1');
    expect(router.currentRoute.value.name).toBe('classification-official');
    expect(router.currentRoute.value.path).toBe('/tags/PII');
  });
});
