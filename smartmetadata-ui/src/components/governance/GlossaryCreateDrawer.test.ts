/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0.
 */
import { flushPromises, mount } from '@vue/test-utils';
import Antd from 'ant-design-vue';
import { createPinia, setActivePinia } from 'pinia';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { createMemoryHistory, createRouter } from 'vue-router';
import { createTestI18n } from '@/test/i18n';
import GlossaryCreateDrawer from './GlossaryCreateDrawer.vue';

vi.mock('@/api/glossaries', () => ({
  createGlossary: vi.fn(async (body: { name: string; description: string }) => ({
    id: 'g-new',
    name: body.name,
    description: body.description,
    fullyQualifiedName: body.name,
  })),
}));

vi.mock('@/governance/catalogOptions', () => ({
  loadGovernanceCatalog: vi.fn(async () => ({ owners: [], tags: [], domains: [] })),
}));

afterEach(() => {
  vi.clearAllMocks();
  document.body.innerHTML = '';
});

describe('GlossaryCreateDrawer', () => {
  it('posts official create fields and emits the new FQN', async () => {
    const { createGlossary } = await import('@/api/glossaries');
    const pinia = createPinia();
    setActivePinia(pinia);
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [{ path: '/', component: { template: '<div />' } }],
    });
    await router.push('/');
    await router.isReady();
    const wrapper = mount(GlossaryCreateDrawer, {
      attachTo: document.body,
      props: { open: true },
      global: { plugins: [pinia, router, Antd, createTestI18n()] },
    });
    await flushPromises();
    const form = document.body.querySelector('[data-testid="add-glossary-form"]');
    expect(form).not.toBeNull();
    const name = document.body.querySelector('[data-testid="create-glossary-name"]') as HTMLInputElement;
    const description = document.body.querySelector(
      '[data-testid="create-glossary-description"]',
    ) as HTMLTextAreaElement;
    name.value = 'Finance';
    name.dispatchEvent(new Event('input', { bubbles: true }));
    description.value = 'Finance terms';
    description.dispatchEvent(new Event('input', { bubbles: true }));
    await flushPromises();
    (document.body.querySelector('[data-testid="save-glossary"]') as HTMLButtonElement).click();
    await flushPromises();
    expect(createGlossary).toHaveBeenCalledWith(
      expect.objectContaining({
        name: 'Finance',
        description: 'Finance terms',
        mutuallyExclusive: false,
      }),
    );
    expect(wrapper.emitted('created')?.[0]).toEqual(['Finance']);
    wrapper.unmount();
  });
});
