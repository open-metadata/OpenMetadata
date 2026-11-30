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
import { defineComponent } from 'vue';
import { describe, expect, it } from 'vitest';
import { createMemoryHistory, createRouter } from 'vue-router';
import { createTestI18n } from '@/test/i18n';
import OntologyStudioRedirectView from './OntologyStudioRedirectView.vue';

const Root = defineComponent({
  template: '<router-view />',
});

async function openLeftover(path: string) {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      {
        path: '/governance/ontology',
        name: 'ontology-explorer',
        component: { template: '<div data-testid="ontology-explorer-stub" />' },
      },
      {
        path: '/govern/ontology/studio',
        name: 'ontology-studio',
        component: OntologyStudioRedirectView,
      },
    ],
  });
  const wrapper = mount(Root, {
    global: { plugins: [router, createTestI18n()] },
  });
  await router.push(path);
  await router.isReady();
  await flushPromises();
  await flushPromises();
  return { wrapper, router };
}

describe('OntologyStudioRedirectView', () => {
  it('replace-navigates leftover studio onto official Ontology Studio in edit mode', async () => {
    const { wrapper, router } = await openLeftover('/govern/ontology/studio?ontology=o1');
    expect(router.currentRoute.value.name).toBe('ontology-explorer');
    expect(router.currentRoute.value.query).toMatchObject({ ontology: 'o1' });
    expect(router.options.history.state).toMatchObject({ ontologyStudioMode: 'edit' });
    wrapper.unmount();
  });

  it('opens review when the leftover path already carries ?draft=', async () => {
    const { wrapper, router } = await openLeftover('/govern/ontology/studio?ontology=o1&draft=d1');
    expect(router.currentRoute.value.query).toMatchObject({ ontology: 'o1', draft: 'd1' });
    expect(router.options.history.state).toMatchObject({ ontologyStudioMode: 'review' });
    wrapper.unmount();
  });
});
