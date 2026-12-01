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
import Antd from 'ant-design-vue';
import { createPinia, setActivePinia } from 'pinia';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { createMemoryHistory, createRouter } from 'vue-router';
import { createTestI18n } from '@/test/i18n';
import { useDomainStore } from '@/stores/domain';
import DomainMismatchAlert from './DomainMismatchAlert.vue';

const mockSwitch = vi.fn();

vi.mock('@/composables/useSwitchActiveDomain', () => ({
  useSwitchActiveDomain: () => mockSwitch,
}));

const marketing = {
  id: 'm1',
  type: 'domain',
  name: 'Marketing',
  fullyQualifiedName: 'Marketing',
};

async function mountAlert(entityId: string, domains = [marketing]) {
  const pinia = createPinia();
  setActivePinia(pinia);
  const domainStore = useDomainStore();
  domainStore.domains = [
    { id: 's1', name: 'Sales', fullyQualifiedName: 'Sales', domainType: 'Aggregate', owners: [], experts: [], tags: [] },
    { id: 'm1', name: 'Marketing', fullyQualifiedName: 'Marketing', domainType: 'Aggregate', owners: [], experts: [], tags: [] },
  ];
  domainStore.activeDomainId = 's1';
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [{ path: '/', component: { template: '<div />' } }],
  });
  await router.push('/');
  await router.isReady();
  const wrapper = mount(DomainMismatchAlert, {
    props: { entityId, domains },
    global: { plugins: [pinia, router, Antd, createTestI18n()] },
  });
  await flushPromises();
  return wrapper;
}

describe('DomainMismatchAlert', () => {
  beforeEach(() => {
    mockSwitch.mockReset();
    localStorage.clear();
  });

  it('shows for an entity outside the selected domain and switches to its domain', async () => {
    const wrapper = await mountAlert('e1');
    expect(wrapper.find('[data-testid="domain-mismatch-alert"]').exists()).toBe(true);
    await wrapper.find('[data-testid="domain-mismatch-switch"]').trigger('click');
    expect(mockSwitch).toHaveBeenCalledWith(marketing);
  });

  it('stays hidden for an entity inside the selected domain', async () => {
    const pinia = createPinia();
    setActivePinia(pinia);
    const domainStore = useDomainStore();
    domainStore.domains = [{ id: 'm1', name: 'Marketing', fullyQualifiedName: 'Marketing', domainType: 'Aggregate', owners: [], experts: [], tags: [] }];
    domainStore.activeDomainId = 'm1';
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [{ path: '/', component: { template: '<div />' } }],
    });
    await router.push('/');
    await router.isReady();
    const wrapper = mount(DomainMismatchAlert, {
      props: { entityId: 'e1', domains: [marketing] },
      global: { plugins: [pinia, router, Antd, createTestI18n()] },
    });
    expect(wrapper.find('[data-testid="domain-mismatch-alert"]').exists()).toBe(false);
  });

  it('stays hidden once dismissed for that entity', async () => {
    const wrapper = await mountAlert('e1');
    await wrapper.find('.ant-alert-close-icon').trigger('click');
    await flushPromises();
    expect(wrapper.find('[data-testid="domain-mismatch-alert"]').exists()).toBe(false);
    wrapper.unmount();
    const again = await mountAlert('e1');
    expect(again.find('[data-testid="domain-mismatch-alert"]').exists()).toBe(false);
  });

  it('does not carry a dismissal over to another entity on the same mount', async () => {
    const wrapper = await mountAlert('e1');
    await wrapper.find('.ant-alert-close-icon').trigger('click');
    await flushPromises();
    await wrapper.setProps({ entityId: 'e2', domains: [marketing] });
    await flushPromises();
    expect(wrapper.find('[data-testid="domain-mismatch-alert"]').exists()).toBe(true);
  });
});
