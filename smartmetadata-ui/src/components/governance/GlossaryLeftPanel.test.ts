/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0.
 */
import { flushPromises, mount } from '@vue/test-utils';
import Antd from 'ant-design-vue';
import { createPinia, setActivePinia } from 'pinia';
import { describe, expect, it } from 'vitest';
import { createMemoryHistory, createRouter } from 'vue-router';
import { createTestI18n } from '@/test/i18n';
import GlossaryLeftPanel from './GlossaryLeftPanel.vue';

const glossaries = [
  { id: 'g1', name: 'Business', fullyQualifiedName: 'Business', displayName: 'Business Glossary' },
  { id: 'g2', name: 'Finance', fullyQualifiedName: 'Finance' },
];

async function mountPanel(opts: { fqn?: string; canCreate?: boolean } = {}) {
  setActivePinia(createPinia());
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/glossary', name: 'governance-glossaries', component: { template: '<div />' } },
      { path: '/glossary/:fqn', name: 'glossary-official', component: { template: '<div />' }, props: true },
    ],
  });
  await router.push(opts.fqn ? `/glossary/${opts.fqn}` : '/glossary');
  await router.isReady();
  const wrapper = mount(GlossaryLeftPanel, {
    props: { glossaries, canCreate: opts.canCreate ?? true },
    global: { plugins: [createPinia(), router, Antd, createTestI18n()] },
  });
  return { wrapper, router };
}

describe('GlossaryLeftPanel', () => {
  it('renders official add button and highlights the parent glossary of a term FQN', async () => {
    const { wrapper } = await mountPanel({ fqn: 'Business.Customer', canCreate: true });
    expect(wrapper.find('[data-testid="glossary-left-panel"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="add-glossary"]').exists()).toBe(true);
    const active = wrapper.find('[data-testid="glossary-row-g1"]');
    expect(active.attributes('aria-current')).toBe('page');
    expect(wrapper.find('[data-testid="glossary-row-g2"]').attributes('aria-current')).toBeUndefined();
  });

  it('hides the add button without create permission and navigates on click', async () => {
    const { wrapper, router } = await mountPanel({ fqn: 'Business', canCreate: false });
    expect(wrapper.find('[data-testid="add-glossary"]').exists()).toBe(false);
    await wrapper.find('[data-testid="glossary-row-g2"]').trigger('click');
    await flushPromises();
    expect(router.currentRoute.value.params.fqn).toBe('Finance');
  });
});
