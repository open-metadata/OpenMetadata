/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0.
 */
import { flushPromises, mount } from '@vue/test-utils';
import Antd from 'ant-design-vue';
import { createPinia, setActivePinia } from 'pinia';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createMemoryHistory, createRouter, type Router } from 'vue-router';
import { createTestI18n } from '@/test/i18n';
import { usePermissionStore } from '@/stores/permissions';
import GlossaryPageView from './GlossaryPageView.vue';

function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });
}

function stubGlossaryApis(options: {
  glossaries?: unknown[];
  after?: string;
  permissions?: Record<string, boolean>;
}): void {
  vi.stubGlobal(
    'fetch',
    vi.fn(async (input: RequestInfo | URL) => {
      const url = String(input);
      if (url.includes('/v1/permissions/glossary')) {
        const operations = Object.entries(
          options.permissions ?? { ViewAll: true, ViewBasic: true, Create: true },
        )
          .filter(([, allowed]) => allowed)
          .map(([operation]) => ({ operation, access: 'allow' }));
        return jsonResponse({ resource: 'glossary', permissions: operations });
      }
      if (url.includes('/v1/glossaries') && !url.includes('/v1/permissions/')) {
        return jsonResponse({
          data: options.glossaries ?? [],
          paging: { total: (options.glossaries ?? []).length, after: options.after },
        });
      }
      if (url.includes('/v1/glossaries/name/')) {
        return jsonResponse({
          id: 'g1',
          name: 'Business',
          fullyQualifiedName: 'Business',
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
      { path: '/glossary', name: 'governance-glossaries', component: GlossaryPageView },
      {
        path: '/glossary/:fqn',
        name: 'glossary-official',
        component: GlossaryPageView,
        props: true,
        meta: { officialFqnKind: 'glossary-or-term' },
      },
      {
        path: '/glossary/:fqn/:tab',
        name: 'glossary-official-tab',
        component: GlossaryPageView,
        props: true,
        meta: { officialFqnKind: 'glossary-or-term' },
      },
    ],
  });
  await router.push(path);
  await router.isReady();
  const wrapper = mount(GlossaryPageView, {
    global: { plugins: [pinia, router, Antd, createTestI18n()] },
  });
  await flushPromises();
  return { wrapper, router };
}

describe('GlossaryPageView', () => {
  beforeEach(() => {
    localStorage.clear();
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    localStorage.clear();
  });

  it('replace-navigates /glossary to the first glossary FQN and shows the official left panel', async () => {
    stubGlossaryApis({
      glossaries: [{ id: 'g1', name: 'Business', fullyQualifiedName: 'Business', displayName: 'Business Glossary' }],
    });
    const { wrapper, router } = await mountPage('/glossary');
    await flushPromises();
    expect(router.currentRoute.value.name).toBe('glossary-official');
    expect(router.currentRoute.value.params.fqn).toBe('Business');
    expect(wrapper.find('[data-testid="glossary-left-panel"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="glossaries-table"]').exists()).toBe(false);
  });

  it('shows official empty onboarding when there are no glossaries', async () => {
    stubGlossaryApis({ glossaries: [], permissions: { ViewAll: true, Create: true } });
    const { wrapper, router } = await mountPage('/glossary');
    expect(router.currentRoute.value.name).toBe('governance-glossaries');
    expect(wrapper.find('[data-testid="glossary-empty-state"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="add-glossary"]').exists()).toBe(true);
    expect(wrapper.text()).toContain('Build your business dictionary');
    const emptyHost = wrapper.find('.glossary-page__empty-host');
    expect(emptyHost.exists()).toBe(true);
    expect(emptyHost.classes()).toContain('content-height-with-resizable-panel');
    expect(emptyHost.find('[data-testid="glossary-empty-state"]').exists()).toBe(true);
  });


  it('hides the left resizable list on official term view', async () => {
    stubGlossaryApis({
      glossaries: [{ id: 'g1', name: 'Business', fullyQualifiedName: 'Business' }],
    });
    const { wrapper } = await mountPage('/glossary/Business.Customer');
    await flushPromises();
    expect(wrapper.find('[data-testid="glossary-left-panel"]').exists()).toBe(false);
    expect(wrapper.find('[data-testid="glossary-term-host"]').exists()).toBe(true);
  });

  it('hides the page behind the official permission placeholder', async () => {
    stubGlossaryApis({
      glossaries: [{ id: 'g1', name: 'Business', fullyQualifiedName: 'Business' }],
      permissions: {},
    });
    const { wrapper } = await mountPage('/glossary');
    const store = usePermissionStore();
    store.isAdminUser = false;
    await flushPromises();
    expect(wrapper.find('[data-testid="permission-error-placeholder"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="glossary-left-panel"]').exists()).toBe(false);
    const permissionHost = wrapper.find('.glossary-page__permission-host');
    expect(permissionHost.exists()).toBe(true);
    expect(permissionHost.find('[data-testid="permission-error-placeholder"]').exists()).toBe(true);
  });
});
