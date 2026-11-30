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
import { computed, ref } from 'vue';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createMemoryHistory, createRouter } from 'vue-router';
import { createTestI18n } from '@/test/i18n';

const getClassificationByName = vi.fn();
const getGovernanceVersion = vi.fn();
const listGovernanceVersions = vi.fn();
const hasViewAccess = ref(true);
const isPermissionsLoading = ref(false);
const permissionsError = ref<unknown>(null);

vi.mock('@/api/classifications', () => ({
  getClassificationByName: (...args: unknown[]) => getClassificationByName(...args),
}));

vi.mock('@/api/governanceVersions', () => ({
  getGovernanceVersion: (...args: unknown[]) => getGovernanceVersion(...args),
  listGovernanceVersions: (...args: unknown[]) => listGovernanceVersions(...args),
}));

vi.mock('@/composables/useEntityPermissions', () => ({
  useEntityPermissions: vi.fn(() => ({
    permissions: ref({}),
    isLoading: isPermissionsLoading,
    error: permissionsError,
    hasViewAccess,
    canEditAll: computed(() => false),
    canDelete: computed(() => false),
  })),
}));

vi.mock('@/views/governance/ClassificationDetailView.vue', () => ({
  default: {
    name: 'ClassificationDetailView',
    props: ['id', 'isVersionView', 'currentClassification'],
    template: '<div data-testid="classification-details">ClassificationDetails</div>',
  },
}));

vi.mock('@/components/ingestion/ServiceVersionTimeline.vue', () => ({
  default: {
    name: 'ServiceVersionTimeline',
    props: ['versions', 'currentVersion', 'entityType'],
    emits: ['select', 'close'],
    template: '<div data-testid="entity-version-timeline">testEntityVersionTimeLine</div>',
  },
}));

import ClassificationVersionPage from './ClassificationVersionPage.vue';
import { useEntityPermissions } from '@/composables/useEntityPermissions';

describe('ClassificationVersionPage', () => {
  beforeEach(() => {
    hasViewAccess.value = true;
    isPermissionsLoading.value = false;
    permissionsError.value = null;
    getClassificationByName.mockReset();
    getGovernanceVersion.mockReset();
    listGovernanceVersions.mockReset();
    getClassificationByName.mockResolvedValue({
      id: 'c1',
      name: 'PersonalData',
      fullyQualifiedName: 'PersonalData',
    });
    listGovernanceVersions.mockResolvedValue([{ version: 0.1 }, { version: 0.2 }]);
    getGovernanceVersion.mockResolvedValue({
      id: 'c1',
      name: 'PersonalData',
      fullyQualifiedName: 'PersonalData',
      description: 'Test Description',
      version: 0.1,
      owners: [],
    });
  });

  afterEach(() => {
    document.body.innerHTML = '';
  });

  async function mountPage(path = '/tags/PersonalData/versions/0.1') {
    const pinia = createPinia();
    setActivePinia(pinia);
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        {
          path: '/tags/:fqn',
          name: 'classification-official',
          component: { template: '<div>tags</div>' },
        },
        {
          path: '/tags/:fqn/versions/:version',
          name: 'classification-official-version',
          component: ClassificationVersionPage,
          props: true,
        },
      ],
    });
    await router.push(path);
    await router.isReady();
    const wrapper = mount(ClassificationVersionPage, {
      props: {
        fqn: String(router.currentRoute.value.params.fqn),
        version: String(router.currentRoute.value.params.version),
      },
      global: { plugins: [pinia, router, Antd, createTestI18n()] },
      attachTo: document.body,
    });
    await flushPromises();
    await flushPromises();
    return { wrapper, router };
  }

  it('renders the loader while permissions are loading', async () => {
    isPermissionsLoading.value = true;
    const { wrapper } = await mountPage();
    expect(wrapper.find('[data-testid="loader"]').exists()).toBe(true);
    wrapper.unmount();
  });

  it('renders ClassificationDetails in version view with the official timeline', async () => {
    const { wrapper } = await mountPage();
    expect(useEntityPermissions).toHaveBeenCalled();
    expect(getClassificationByName).toHaveBeenCalledWith('PersonalData');
    expect(listGovernanceVersions).toHaveBeenCalledWith('classification', 'c1');
    expect(getGovernanceVersion).toHaveBeenCalledWith('classification', 'c1', '0.1');
    expect(wrapper.find('[data-testid="version-data"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="classification-details"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="entity-version-timeline"]').text()).toContain(
      'testEntityVersionTimeLine',
    );
    const details = wrapper.findComponent({ name: 'ClassificationDetailView' });
    expect(details.props('isVersionView')).toBe(true);
    expect(details.props('id')).toBe('c1');
    wrapper.unmount();
  });

  it('shows the permission placeholder when view access is denied', async () => {
    hasViewAccess.value = false;
    const { wrapper } = await mountPage();
    expect(wrapper.find('[data-testid="permission-error-placeholder"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="version-data"]').exists()).toBe(false);
    expect(getClassificationByName).not.toHaveBeenCalled();
    wrapper.unmount();
  });
});
