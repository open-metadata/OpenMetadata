/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 */
import { flushPromises, mount } from '@vue/test-utils';
import Antd from 'ant-design-vue';
import { createPinia, setActivePinia } from 'pinia';
import { describe, expect, it } from 'vitest';
import { createMemoryHistory, createRouter } from 'vue-router';
import { createTestI18n } from '@/test/i18n';
import TagsLeftPanel from './TagsLeftPanel.vue';

const classifications = [
  { id: 'c1', name: 'PII', fullyQualifiedName: 'PII', displayName: 'PII', termCount: 4, owners: [] },
  { id: 'c2', name: 'Tier', fullyQualifiedName: 'Tier', termCount: 5, disabled: true, owners: [] },
];

async function mountPanel(opts: { fqn?: string; canCreate?: boolean } = {}) {
  setActivePinia(createPinia());
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/tags', name: 'governance-classifications', component: { template: '<div />' } },
      { path: '/tags/:fqn', name: 'classification-official', component: { template: '<div />' }, props: true },
    ],
  });
  await router.push(opts.fqn ? `/tags/${opts.fqn}` : '/tags');
  await router.isReady();
  const wrapper = mount(TagsLeftPanel, {
    props: { classifications, canCreate: opts.canCreate ?? true },
    global: { plugins: [createPinia(), router, Antd, createTestI18n()] },
  });
  return { wrapper, router };
}

describe('TagsLeftPanel', () => {
  it('renders official add button, term counts, and a Disabled badge', async () => {
    const { wrapper } = await mountPanel({ fqn: 'Tier.Tier1', canCreate: true });
    expect(wrapper.find('[data-testid="tags-left-panel"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="add-classification"]').exists()).toBe(true);
    const items = wrapper.findAll('[data-testid="side-panel-classification"]');
    expect(items).toHaveLength(2);
    expect(items[1].attributes('aria-current')).toBe('page');
    expect(items[0].attributes('aria-current')).toBeUndefined();
    expect(items[1].find('[data-testid="disabled"]').exists()).toBe(true);
    expect(items[1].find('[data-testid="filter-count"]').text()).toBe('5');
  });

  it('hides the add button without create permission and navigates on click', async () => {
    const { wrapper, router } = await mountPanel({ fqn: 'PII', canCreate: false });
    expect(wrapper.find('[data-testid="add-classification"]').exists()).toBe(false);
    await wrapper.findAll('[data-testid="side-panel-classification"]')[1].trigger('click');
    await flushPromises();
    expect(router.currentRoute.value.params.fqn).toBe('Tier');
  });
});
