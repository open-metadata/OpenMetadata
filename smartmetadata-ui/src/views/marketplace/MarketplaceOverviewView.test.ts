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
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createMemoryHistory, createRouter } from 'vue-router';
import { createTestI18n } from '@/test/i18n';
import MarketplaceOverviewView from './MarketplaceOverviewView.vue';

function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });
}

function searchPayload(hits: Record<string, unknown>[]): Record<string, unknown> {
  return {
    hits: {
      total: { value: hits.length },
      hits: hits.map((source) => ({ _index: 'x_search_index', _source: source })),
    },
  };
}

const PRODUCT_HIT = {
  id: 'dp1',
  name: 'sales-metrics',
  displayName: 'Sales Metrics',
  fullyQualifiedName: 'sales-metrics',
  description: 'Key sales performance indicators',
  entityType: 'dataProduct',
};

const DOMAIN_HIT = {
  id: 'd1',
  name: 'sales',
  displayName: 'Sales',
  fullyQualifiedName: 'sales',
  description: 'Sales domain',
  entityType: 'domain',
};

function stubFetch(
  onPost?: (url: string, init?: RequestInit) => Response,
  persona?: { personas?: Record<string, unknown>[]; doc?: Record<string, unknown> },
): void {
  vi.stubGlobal(
    'fetch',
    vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = String(input);
      if (init?.method === 'POST') {
        return onPost ? onPost(url, init) : jsonResponse({});
      }
      if (url.includes('/v1/personas')) {
        const list = persona?.personas ?? [];
        return jsonResponse({ data: list, paging: { total: list.length } });
      }
      if (url.includes('/v1/docStore/name/')) {
        return persona?.doc
          ? jsonResponse(persona.doc)
          : new Response('not found', { status: 404 });
      }
      if (url.includes('/v1/search/query')) {
        const index = new URL(url).searchParams.get('index');
        return jsonResponse(searchPayload(index === 'domain' ? [DOMAIN_HIT] : [PRODUCT_HIT]));
      }
      if (url.includes('/v1/announcements')) {
        return jsonResponse({
          data: [
            {
              id: 'a1',
              name: 'launch',
              displayName: 'Launch',
              description: 'New domain launched',
              entityLink: '<#E::domain::sales>',
            },
            { id: 'a2', name: 'other', description: 'Unrelated', entityLink: '<#E::table::t>' },
          ],
          paging: { total: 2 },
        });
      }
      if (url.includes('/v1/domains')) {
        return jsonResponse({
          data: [{ id: 'd1', name: 'sales', fullyQualifiedName: 'sales' }],
          paging: { total: 1 },
        });
      }
      if (url.includes('/v1/permissions/')) {
        // The marketplace widgets gate their Add buttons on resource-level
        // Create permission; allow it so the create flows are exercised.
        // mapResourcePermission requires the resource name in the payload.
        const resource = url.split('/v1/permissions/')[1]?.split('?')[0] ?? 'dataProduct';
        return jsonResponse({
          resource,
          permissions: [{ operation: 'Create', access: 'allow' }],
        });
      }
      return new Response('not found', { status: 404 });
    }),
  );
}

function mountPage() {
  const pinia = createPinia();
  setActivePinia(pinia);
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/data-marketplace', name: 'marketplace-overview', component: MarketplaceOverviewView },
      { path: '/domain', name: 'governance-domains', component: { template: '<div />' } },
      { path: '/dataProduct', name: 'governance-data-products', component: { template: '<div />' } },
      { path: '/domain/:fqn', name: 'governance-domain', component: { template: '<div />' } },
      { path: '/dataProduct/:fqn', name: 'governance-data-product', component: { template: '<div />' } },
    ],
  });
  return { pinia, router };
}

describe('MarketplaceOverviewView', () => {
  beforeEach(() => {
    localStorage.clear();
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    localStorage.clear();
  });

  it('renders the greeting hero, announcements, and both widgets', { timeout: 15000 }, async () => {
    stubFetch();
    const { pinia, router } = mountPage();
    await router.push('/data-marketplace');
    await router.isReady();
    const wrapper = mount(MarketplaceOverviewView, {
      global: { plugins: [pinia, router, Antd, createTestI18n()] },
    });
    await flushPromises();
    expect(wrapper.find('[data-testid="marketplace-overview"]').exists()).toBe(true);
    // The widgets self-fetch: wait for the search round-trip to land.
    await vi.waitFor(() => {
      expect(wrapper.find('[data-testid="marketplace-dp-widget"]').text()).toContain('Sales Metrics');
    });
    expect(wrapper.find('[data-testid="marketplace-domains-widget"]').text()).toContain('Sales');
    expect(wrapper.find('[data-testid="marketplace-announcements"]').text()).toContain('Launch');
    expect(wrapper.find('[data-testid="marketplace-announcements"]').text()).not.toContain('Unrelated');
  });

  it('searches both indexes and shows result links', { timeout: 15000 }, async () => {
    stubFetch();
    const { pinia, router } = mountPage();
    await router.push('/data-marketplace');
    await router.isReady();
    const wrapper = mount(MarketplaceOverviewView, {
      global: { plugins: [pinia, router, Antd, createTestI18n()] },
    });
    await flushPromises();
    const search = wrapper.get('[data-testid="marketplace-search"]');
    const native = search.find('input');
    if (native.exists()) {
      await native.setValue('sales');
    } else {
      await search.setValue('sales');
    }
    await wrapper.find('.ant-input-search-button').trigger('click');
    await flushPromises();
    const results = wrapper.find('[data-testid="marketplace-search-results"]');
    expect(results.exists()).toBe(true);
    expect(results.text()).toContain('Sales Metrics');
    expect(results.text()).toContain('Sales');
  });

  it('shows search results grouped into data products and domains', { timeout: 15000 }, async () => {
    stubFetch();
    const { pinia, router } = mountPage();
    await router.push('/data-marketplace');
    await router.isReady();
    const wrapper = mount(MarketplaceOverviewView, {
      global: { plugins: [pinia, router, Antd, createTestI18n()] },
    });
    await flushPromises();
    const search = wrapper.get('[data-testid="marketplace-search"]');
    const native = search.find('input');
    if (native.exists()) {
      await native.setValue('sales');
    } else {
      await search.setValue('sales');
    }
    await wrapper.find('.ant-input-search-button').trigger('click');
    await flushPromises();
    const productGroup = wrapper.find('[data-testid="marketplace-search-data-products"]');
    const domainGroup = wrapper.find('[data-testid="marketplace-search-domains"]');
    expect(productGroup.exists()).toBe(true);
    expect(productGroup.text()).toContain('Sales Metrics');
    expect(domainGroup.exists()).toBe(true);
    expect(domainGroup.text()).toContain('Sales');
  });

  it('navigates an announcement click to the domain detail via fqn resolution', { timeout: 15000 }, async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
        const url = String(input);
        if (init?.method === 'POST') {
          return jsonResponse({});
        }
        if (url.includes('/v1/domains/name/')) {
          return jsonResponse({ id: 'd1', name: 'sales', fullyQualifiedName: 'sales', domainType: 'Source-aligned' });
        }
        if (url.includes('/v1/search/query')) {
          const index = new URL(url).searchParams.get('index');
          return jsonResponse(searchPayload(index === 'domain' ? [DOMAIN_HIT] : [PRODUCT_HIT]));
        }
        if (url.includes('/v1/announcements')) {
          return jsonResponse({
            data: [
              {
                id: 'a1',
                name: 'launch',
                displayName: 'Launch',
                description: 'New domain launched',
                entityLink: '<#E::domain::sales>',
              },
            ],
            paging: { total: 1 },
          });
        }
        if (url.includes('/v1/domains')) {
          return jsonResponse({
            data: [{ id: 'd1', name: 'sales', fullyQualifiedName: 'sales' }],
            paging: { total: 1 },
          });
        }
        return new Response('not found', { status: 404 });
      }),
    );
    const { pinia, router } = mountPage();
    await router.push('/data-marketplace');
    await router.isReady();
    const wrapper = mount(MarketplaceOverviewView, {
      global: { plugins: [pinia, router, Antd, createTestI18n()] },
    });
    await flushPromises();
    const item = wrapper.find('[data-testid="marketplace-announcements"] .ant-list-item');
    expect(item.exists()).toBe(true);
    await item.trigger('click');
    await flushPromises();
    expect(router.currentRoute.value.name).toBe('governance-domain');
    expect(router.currentRoute.value.params.fqn).toBe('sales');
  });

  it('offers NLQ only when enabled, and NLQ search hits the nlq endpoint', { timeout: 15000 }, async () => {
    const urls: string[] = [];
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
        const url = String(input);
        urls.push(url);
        if (init?.method === 'POST') {
          return jsonResponse({});
        }
        if (url.includes('/v1/system/search/nlq')) {
          return jsonResponse(true);
        }
        if (url.includes('/v1/search/nlq/query')) {
          const index = new URL(url).searchParams.get('index');
          return jsonResponse(searchPayload(index === 'domain' ? [DOMAIN_HIT] : [PRODUCT_HIT]));
        }
        if (url.includes('/v1/search/query')) {
          const index = new URL(url).searchParams.get('index');
          return jsonResponse(searchPayload(index === 'domain' ? [DOMAIN_HIT] : [PRODUCT_HIT]));
        }
        if (url.includes('/v1/announcements')) {
          return jsonResponse({ data: [], paging: { total: 0 } });
        }
        if (url.includes('/v1/domains')) {
          return jsonResponse({ data: [], paging: { total: 0 } });
        }
        return new Response('not found', { status: 404 });
      }),
    );
    const { pinia, router } = mountPage();
    await router.push('/data-marketplace');
    await router.isReady();
    const wrapper = mount(MarketplaceOverviewView, {
      global: { plugins: [pinia, router, Antd, createTestI18n()] },
    });
    await flushPromises();
    const toggle = wrapper.find('[data-testid="marketplace-nlq-toggle"]');
    expect(toggle.exists()).toBe(true);
    await toggle.trigger('click');
    await flushPromises();
    const search = wrapper.get('[data-testid="marketplace-search"]');
    const native = search.find('input');
    if (native.exists()) {
      await native.setValue('sales');
    } else {
      await search.setValue('sales');
    }
    await wrapper.find('.ant-input-search-button').trigger('click');
    await flushPromises();
    const nlqUrls = urls.filter((u) => u.includes('/v1/search/nlq/query'));
    expect(nlqUrls.length).toBe(2);
    expect(nlqUrls.some((u) => u.includes('index=dataProduct'))).toBe(true);
    expect(nlqUrls.some((u) => u.includes('index=domain'))).toBe(true);
    expect(wrapper.find('[data-testid="marketplace-search-data-products"]').text()).toContain('Sales Metrics');
    expect(wrapper.find('[data-testid="marketplace-search-domains"]').text()).toContain('Sales');
  });

  it('hides the NLQ toggle when the server reports NLQ disabled', { timeout: 15000 }, async () => {
    stubFetch();
    const { pinia, router } = mountPage();
    await router.push('/data-marketplace');
    await router.isReady();
    const wrapper = mount(MarketplaceOverviewView, {
      global: { plugins: [pinia, router, Antd, createTestI18n()] },
    });
    await flushPromises();
    expect(wrapper.find('[data-testid="marketplace-nlq-toggle"]').exists()).toBe(false);
  });

  it('renders owners, experts, icon, and color fields in both shared create drawers', { timeout: 15000 }, async () => {
    stubFetch();
    const { pinia, router } = mountPage();
    await router.push('/data-marketplace');
    await router.isReady();
    const wrapper = mount(MarketplaceOverviewView, {
      global: { plugins: [pinia, router, Antd, createTestI18n()] },
    });
    await flushPromises();
    await vi.waitFor(() => {
      expect(wrapper.find('[data-testid="add-data-product-btn"]').exists()).toBe(true);
    });
    await wrapper.find('[data-testid="add-data-product-btn"]').trigger('click');
    await flushPromises();
    expect(wrapper.find('.ant-drawer').exists()).toBe(true);
    expect(wrapper.find('[data-testid="create-data-product-owners"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="create-data-product-experts"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="create-data-product-icon"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="create-data-product-color"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="create-data-product-cover-image"]').exists()).toBe(true);
    await wrapper.find('[data-testid="add-domain-btn"]').trigger('click');
    await flushPromises();
    expect(wrapper.find('[data-testid="create-domain-owners"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="create-domain-experts"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="create-domain-icon"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="create-domain-color"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="create-domain-cover-image"]').exists()).toBe(true);
  });

  it('orders widgets by the selected persona layout and keeps hero and announcements fixed', { timeout: 15000 }, async () => {
    const persona = { id: 'p1', name: 'analyst', fullyQualifiedName: 'analyst', displayName: 'Analyst' };
    const doc = {
      name: 'analyst-persona',
      fullyQualifiedName: 'persona.analyst',
      entityType: 'Page',
      data: {
        pages: [
          {
            pageType: 'DataMarketplace',
            tabs: [
              {
                id: 'overview',
                name: 'overview',
                layout: [
                  { i: 'KnowledgePanel.MarketplaceDomains', y: 0 },
                  { i: 'KnowledgePanel.MarketplaceDataProducts', y: 1 },
                ],
              },
            ],
          },
        ],
      },
    };
    stubFetch(undefined, { personas: [persona], doc });
    const { pinia, router } = mountPage();
    localStorage.setItem('sm.persona.v1', 'p1');
    await router.push('/data-marketplace');
    await router.isReady();
    const wrapper = mount(MarketplaceOverviewView, {
      global: { plugins: [pinia, router, Antd, createTestI18n()] },
    });
    await flushPromises();
    await flushPromises();
    await flushPromises();
    const html = wrapper.find('[data-testid="marketplace-overview"]').html();
    const hero = html.indexOf('data-testid="marketplace-hero"');
    const announcements = html.indexOf('data-testid="marketplace-announcements"');
    const products = html.indexOf('data-testid="marketplace-dp-widget"');
    const domains = html.indexOf('data-testid="marketplace-domains-widget"');
    expect(hero).toBeGreaterThan(-1);
    expect(announcements).toBeGreaterThan(-1);
    expect(products).toBeGreaterThan(-1);
    expect(domains).toBeGreaterThan(-1);
    expect(hero).toBeLessThan(announcements);
    expect(announcements).toBeLessThan(domains);
    expect(domains).toBeLessThan(products);
  });

  it('falls back to the default widget order without a selected persona', { timeout: 15000 }, async () => {
    stubFetch();
    const { pinia, router } = mountPage();
    await router.push('/data-marketplace');
    await router.isReady();
    const wrapper = mount(MarketplaceOverviewView, {
      global: { plugins: [pinia, router, Antd, createTestI18n()] },
    });
    await flushPromises();
    await flushPromises();
    const html = wrapper.find('[data-testid="marketplace-overview"]').html();
    const products = html.indexOf('data-testid="marketplace-dp-widget"');
    const domains = html.indexOf('data-testid="marketplace-domains-widget"');
    expect(products).toBeGreaterThan(-1);
    expect(domains).toBeGreaterThan(-1);
    expect(products).toBeLessThan(domains);
  });

  it('skips unknown layout entries instead of rendering them', { timeout: 15000 }, async () => {
    const persona = { id: 'p1', name: 'analyst', fullyQualifiedName: 'analyst', displayName: 'Analyst' };
    const doc = {
      name: 'analyst-persona',
      fullyQualifiedName: 'persona.analyst',
      entityType: 'Page',
      data: {
        pages: [
          {
            pageType: 'DataMarketplace',
            tabs: [
              {
                id: 'overview',
                name: 'overview',
                layout: [
                  { i: 'KnowledgePanel.SomethingElse', y: 0 },
                  { i: 'KnowledgePanel.MarketplaceDomains', y: 1 },
                  { i: 'KnowledgePanel.MarketplaceDataProducts', y: 2 },
                ],
              },
            ],
          },
        ],
      },
    };
    stubFetch(undefined, { personas: [persona], doc });
    const { pinia, router } = mountPage();
    localStorage.setItem('sm.persona.v1', 'p1');
    await router.push('/data-marketplace');
    await router.isReady();
    const wrapper = mount(MarketplaceOverviewView, {
      global: { plugins: [pinia, router, Antd, createTestI18n()] },
    });
    await flushPromises();
    await flushPromises();
    await flushPromises();
    const html = wrapper.find('[data-testid="marketplace-overview"]').html();
    const products = html.indexOf('data-testid="marketplace-dp-widget"');
    const domains = html.indexOf('data-testid="marketplace-domains-widget"');
    expect(products).toBeGreaterThan(-1);
    expect(domains).toBeGreaterThan(-1);
    expect(domains).toBeLessThan(products);
  });

  // Ruling c*: the column is full-width, one widget per layout entry,
  // with no dedup — a repeated kind renders twice, in y order.
  it('renders one widget per layout entry in a full-width column, repeating kinds included', { timeout: 15000 }, async () => {
    const persona = { id: 'p1', name: 'analyst', fullyQualifiedName: 'analyst', displayName: 'Analyst' };
    const doc = {
      name: 'analyst-persona',
      fullyQualifiedName: 'persona.analyst',
      entityType: 'Page',
      data: {
        pages: [
          {
            pageType: 'DataMarketplace',
            tabs: [
              {
                id: 'overview',
                name: 'overview',
                layout: [
                  { i: 'KnowledgePanel.MarketplaceDomains', y: 0 },
                  { i: 'KnowledgePanel.MarketplaceDomains', y: 1 },
                  { i: 'KnowledgePanel.MarketplaceDataProducts', y: 2 },
                ],
              },
            ],
          },
        ],
      },
    };
    stubFetch(undefined, { personas: [persona], doc });
    const { pinia, router } = mountPage();
    localStorage.setItem('sm.persona.v1', 'p1');
    await router.push('/data-marketplace');
    await router.isReady();
    const wrapper = mount(MarketplaceOverviewView, {
      global: { plugins: [pinia, router, Antd, createTestI18n()] },
    });
    await flushPromises();
    await flushPromises();
    await flushPromises();
    const column = wrapper.find('.marketplace-widget-column');
    expect(column.exists()).toBe(true);
    const columnHtml = column.html();
    expect(column.findAll('[data-testid="marketplace-domains-widget"]')).toHaveLength(2);
    expect(column.findAll('[data-testid="marketplace-dp-widget"]')).toHaveLength(1);
    const firstDomains = columnHtml.indexOf('data-testid="marketplace-domains-widget"');
    const secondDomains = columnHtml.indexOf(
      'data-testid="marketplace-domains-widget"',
      firstDomains + 1,
    );
    const products = columnHtml.indexOf('data-testid="marketplace-dp-widget"');
    expect(firstDomains).toBeGreaterThan(-1);
    expect(secondDomains).toBeGreaterThan(firstDomains);
    expect(products).toBeGreaterThan(secondDomains);
  });

  // Ruling c*: with no tabs the page layout branch is unreachable, so
  // a tab-less page renders the default order whatever its layout says.
  it('ignores a tab-less page layout and renders the default order', { timeout: 15000 }, async () => {
    const persona = { id: 'p1', name: 'analyst', fullyQualifiedName: 'analyst', displayName: 'Analyst' };
    const doc = {
      name: 'analyst-persona',
      fullyQualifiedName: 'persona.analyst',
      entityType: 'Page',
      data: {
        pages: [
          {
            pageType: 'DataMarketplace',
            layout: [
              { i: 'KnowledgePanel.MarketplaceDomains', y: 0 },
              { i: 'KnowledgePanel.MarketplaceDataProducts', y: 1 },
            ],
          },
        ],
      },
    };
    stubFetch(undefined, { personas: [persona], doc });
    const { pinia, router } = mountPage();
    localStorage.setItem('sm.persona.v1', 'p1');
    await router.push('/data-marketplace');
    await router.isReady();
    const wrapper = mount(MarketplaceOverviewView, {
      global: { plugins: [pinia, router, Antd, createTestI18n()] },
    });
    await flushPromises();
    await flushPromises();
    await flushPromises();
    const html = wrapper.find('[data-testid="marketplace-overview"]').html();
    const products = html.indexOf('data-testid="marketplace-dp-widget"');
    const domains = html.indexOf('data-testid="marketplace-domains-widget"');
    expect(products).toBeGreaterThan(-1);
    expect(domains).toBeGreaterThan(-1);
    expect(products).toBeLessThan(domains);
  });

  // C-4 §4.4 D4: a non-empty object layout renders an explicit error
  // state and no widgets — never the silent default. (The `{}` fallthrough
  // half of the bifurcation is pinned in marketplaceLayout.test.ts.)
  it('renders an error state for a non-empty object layout instead of defaulting', { timeout: 15000 }, async () => {
    const persona = { id: 'p1', name: 'analyst', fullyQualifiedName: 'analyst', displayName: 'Analyst' };
    const badDoc = {
      name: 'analyst-persona',
      fullyQualifiedName: 'persona.analyst',
      entityType: 'Page',
      data: {
        pages: [
          {
            pageType: 'DataMarketplace',
            tabs: [{ id: 'overview', name: 'overview', layout: { a: 1 } }],
          },
        ],
      },
    };
    stubFetch(undefined, { personas: [persona], doc: badDoc });
    const { pinia, router } = mountPage();
    localStorage.setItem('sm.persona.v1', 'p1');
    await router.push('/data-marketplace');
    await router.isReady();
    const wrapper = mount(MarketplaceOverviewView, {
      global: { plugins: [pinia, router, Antd, createTestI18n()] },
    });
    await flushPromises();
    await flushPromises();
    await flushPromises();
    expect(wrapper.find('[data-testid="marketplace-layout-error"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="marketplace-dp-widget"]').exists()).toBe(false);
    expect(wrapper.find('[data-testid="marketplace-domains-widget"]').exists()).toBe(false);
    wrapper.unmount();
  });

  it('falls back to the default widget order when the persona document fetch fails', { timeout: 15000 }, async () => {
    const persona = { id: 'p1', name: 'analyst', fullyQualifiedName: 'analyst', displayName: 'Analyst' };
    stubFetch(undefined, { personas: [persona] });
    const { pinia, router } = mountPage();
    localStorage.setItem('sm.persona.v1', 'p1');
    await router.push('/data-marketplace');
    await router.isReady();
    const wrapper = mount(MarketplaceOverviewView, {
      global: { plugins: [pinia, router, Antd, createTestI18n()] },
    });
    await flushPromises();
    await flushPromises();
    await flushPromises();
    const html = wrapper.find('[data-testid="marketplace-overview"]').html();
    const products = html.indexOf('data-testid="marketplace-dp-widget"');
    const domains = html.indexOf('data-testid="marketplace-domains-widget"');
    expect(products).toBeGreaterThan(-1);
    expect(domains).toBeGreaterThan(-1);
    expect(products).toBeLessThan(domains);
  });

  it('creates a data product with name + description', { timeout: 15000 }, async () => {
    const posts: Array<{ url: string; body: Record<string, unknown> }> = [];
    stubFetch((url, init) => {
      const body = JSON.parse(String(init?.body)) as Record<string, unknown>;
      posts.push({ url, body });
      return jsonResponse({ id: 'dp9', name: body.name });
    });
    const { pinia, router } = mountPage();
    await router.push('/data-marketplace');
    await router.isReady();
    const wrapper = mount(MarketplaceOverviewView, {
      global: { plugins: [pinia, router, Antd, createTestI18n()] },
    });
    await flushPromises();
    await vi.waitFor(() => {
      expect(wrapper.find('[data-testid="add-data-product-btn"]').exists()).toBe(true);
    });
    await wrapper.find('[data-testid="add-data-product-btn"]').trigger('click');
    await wrapper.find('[data-testid="create-data-product-name"]').setValue('churn-metrics');
    await wrapper.find('[data-testid="create-data-product-submit"]').trigger('click');
    await flushPromises();
    // Description is required: without it the official drawer posts nothing.
    expect(posts.length).toBe(0);
    expect(wrapper.find('[data-testid="marketplace-form-error"]').exists()).toBe(false);
    await wrapper.find('[data-testid="create-data-product-description"]').setValue('Churn signals');
    await wrapper.find('[data-testid="create-data-product-submit"]').trigger('click');
    await flushPromises();
    expect(posts.length).toBe(1);
    expect(posts[0].url).toContain('/api/v1/dataProducts');
    expect(posts[0].body).toMatchObject({ name: 'churn-metrics', description: 'Churn signals' });
  });
});
