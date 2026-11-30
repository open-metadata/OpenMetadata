/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 */
import { flushPromises, mount } from '@vue/test-utils';
import Antd from 'ant-design-vue';
import { createPinia, setActivePinia } from 'pinia';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createMemoryHistory, createRouter, type Router } from 'vue-router';
import { createTestI18n } from '@/test/i18n';
import { usePermissionStore } from '@/stores/permissions';
import TagsPageView from './TagsPageView.vue';

function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });
}

function stubClassificationApis(options: {
  classifications?: unknown[];
  permissions?: Record<string, boolean>;
}): void {
  vi.stubGlobal(
    'fetch',
    vi.fn(async (input: RequestInfo | URL) => {
      const url = String(input);
      if (url.includes('/v1/permissions/classification')) {
        const operations = Object.entries(
          options.permissions ?? { ViewAll: true, ViewBasic: true, Create: true },
        )
          .filter(([, allowed]) => allowed)
          .map(([operation]) => ({ operation, access: 'allow' }));
        return jsonResponse({ resource: 'classification', permissions: operations });
      }
      if (url.includes('/v1/classifications') && !url.includes('/v1/permissions/')) {
        return jsonResponse({
          data: options.classifications ?? [],
          paging: { total: (options.classifications ?? []).length },
        });
      }
      if (url.includes('/v1/classifications/name/')) {
        return jsonResponse({
          id: 'c1',
          name: 'PII',
          fullyQualifiedName: 'PII',
        });
      }
      return new Response('not found', { status: 404 });
    }),
  );
}

async function mountPage(path: string): Promise<{ wrapper: ReturnType<typeof mount>; router: Router }> {
  const pinia = createPinia();
  setActivePinia(pinia);
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/tags', name: 'governance-classifications', component: TagsPageView },
      {
        path: '/tags/:fqn',
        name: 'classification-official',
        component: TagsPageView,
        props: true,
        meta: { officialFqnKind: 'classification' },
      },
    ],
  });
  await router.push(path);
  await router.isReady();
  const wrapper = mount(TagsPageView, {
    global: { plugins: [pinia, router, Antd, createTestI18n()] },
  });
  await flushPromises();
  return { wrapper, router };
}

describe('TagsPageView', () => {
  beforeEach(() => {
    localStorage.clear();
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    localStorage.clear();
  });

  it('replace-navigates /tags to the first classification FQN and shows the official left panel', async () => {
    stubClassificationApis({
      classifications: [{ id: 'c1', name: 'PII', fullyQualifiedName: 'PII', displayName: 'PII', termCount: 3 }],
    });
    const { wrapper, router } = await mountPage('/tags');
    await flushPromises();
    expect(router.currentRoute.value.name).toBe('classification-official');
    expect(router.currentRoute.value.params.fqn).toBe('PII');
    expect(wrapper.find('[data-testid="tags-left-panel"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="classifications-table"]').exists()).toBe(false);
  });

  it('shows official empty onboarding when there are no classifications', async () => {
    stubClassificationApis({ classifications: [], permissions: { ViewAll: true, Create: true } });
    const { wrapper, router } = await mountPage('/tags');
    expect(router.currentRoute.value.name).toBe('governance-classifications');
    expect(wrapper.find('[data-testid="classification-empty-state"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="add-classification"]').exists()).toBe(true);
    expect(wrapper.text()).toContain('Bring order to your data with tags');
    const emptyHost = wrapper.find('.tags-page__empty-host');
    expect(emptyHost.exists()).toBe(true);
    expect(emptyHost.find('[data-testid="classification-empty-state"]').exists()).toBe(true);
  });

  it('hides the page behind the official permission placeholder', async () => {
    stubClassificationApis({
      classifications: [{ id: 'c1', name: 'PII', fullyQualifiedName: 'PII' }],
      permissions: {},
    });
    const { wrapper } = await mountPage('/tags');
    const store = usePermissionStore();
    store.isAdminUser = false;
    await flushPromises();
    expect(wrapper.find('[data-testid="permission-error-placeholder"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="tags-left-panel"]').exists()).toBe(false);
    const permissionHost = wrapper.find('.tags-page__permission-host');
    expect(permissionHost.exists()).toBe(true);
    expect(permissionHost.find('[data-testid="permission-error-placeholder"]').exists()).toBe(true);
  });
});
