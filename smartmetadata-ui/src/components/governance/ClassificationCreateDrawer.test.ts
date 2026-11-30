/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 */
import { flushPromises, mount } from '@vue/test-utils';
import Antd from 'ant-design-vue';
import { createPinia, setActivePinia } from 'pinia';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { createMemoryHistory, createRouter } from 'vue-router';
import { createTestI18n } from '@/test/i18n';
import ClassificationCreateDrawer from './ClassificationCreateDrawer.vue';

vi.mock('@/api/classifications', () => ({
  createClassification: vi.fn(async (body: { name: string; description: string }) => ({
    id: 'c-new',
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

describe('ClassificationCreateDrawer', () => {
  it('posts official create fields and emits the new FQN', async () => {
    const { createClassification } = await import('@/api/classifications');
    const pinia = createPinia();
    setActivePinia(pinia);
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [{ path: '/', component: { template: '<div />' } }],
    });
    await router.push('/');
    await router.isReady();
    const wrapper = mount(ClassificationCreateDrawer, {
      attachTo: document.body,
      props: { open: true },
      global: { plugins: [pinia, router, Antd, createTestI18n()] },
    });
    await flushPromises();
    const form = document.body.querySelector('[data-testid="tags-form"]');
    expect(form).not.toBeNull();
    const name = document.body.querySelector('[data-testid="create-classification-name"]') as HTMLInputElement;
    const description = document.body.querySelector(
      '[data-testid="create-classification-description"]',
    ) as HTMLTextAreaElement;
    name.value = 'Sensitivity';
    name.dispatchEvent(new Event('input', { bubbles: true }));
    description.value = 'Sensitivity labels';
    description.dispatchEvent(new Event('input', { bubbles: true }));
    await flushPromises();
    (document.body.querySelector('[data-testid="save-button"]') as HTMLButtonElement).click();
    await flushPromises();
    expect(createClassification).toHaveBeenCalledWith(
      expect.objectContaining({
        name: 'Sensitivity',
        description: 'Sensitivity labels',
        mutuallyExclusive: false,
      }),
    );
    expect(wrapper.emitted('created')?.[0]).toEqual(['Sensitivity']);
    wrapper.unmount();
  });
});
