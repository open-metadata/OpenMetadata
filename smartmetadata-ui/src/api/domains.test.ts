/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { persistSession } from '@/auth/token';
import {
  addDomainAssets,
  createDomain,
  getDomainByName,
  listDomainAssets,
  listDomainChildren,
  listDomains,
  removeDomainAssets,
  searchDomains,
} from './domains';

function lastFetch(): { url: string; init?: RequestInit } {
  const mock = vi.mocked(fetch);
  const call = mock.mock.calls.at(-1);
  if (!call) {
    throw new Error('fetch was not called');
  }
  return { url: String(call[0]), init: call[1] };
}

describe('domains API', () => {
  beforeEach(() => {
    localStorage.clear();
    persistSession(localStorage, { accessToken: 'tok', tokenType: 'Bearer' });
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    localStorage.clear();
  });

  it('lists domains from GET /v1/domains', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async () =>
        new Response(
          JSON.stringify({
            data: [{ id: 'd1', name: 'Marketing', description: 'Growth', domainType: 'Consumer-aligned' }],
            paging: { total: 1 },
          }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        ),
      ),
    );
    const page = await listDomains({ limit: 50 });
    expect(page.data[0]?.domainType).toBe('Consumer-aligned');
    expect(lastFetch().url).toContain('/api/v1/domains');
  });

  it('drops empty children so the flat domain list draws no expand icon', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async () =>
        new Response(
          JSON.stringify({
            data: [
              { id: 'd1', name: 'Marketing', domainType: 'Consumer-aligned', children: [] },
              {
                id: 'd2',
                name: 'Growth',
                domainType: 'Consumer-aligned',
                children: [{ id: 'd3', name: 'SEO', type: 'domain' }],
                childrenCount: 1,
              },
            ],
            paging: { total: 2 },
          }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        ),
      ),
    );
    const page = await listDomains({ limit: 50 });
    expect(page.data[0]?.children).toBeUndefined();
    expect(page.data[1]?.children).toHaveLength(1);
    expect(page.data[1]?.childrenCount).toBe(1);
  });

  it('creates a domain with schema-required name, description, and domainType', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async (_input: RequestInfo | URL, init?: RequestInit) => {
        expect(JSON.parse(String(init?.body))).toMatchObject({
          name: 'Payments',
          description: 'Money movement',
          domainType: 'Source-aligned',
        });
        return new Response(
          JSON.stringify({
            id: 'd2',
            name: 'Payments',
            description: 'Money movement',
            domainType: 'Source-aligned',
          }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        );
      }),
    );
    const created = await createDomain({
      name: 'Payments',
      description: 'Money movement',
      domainType: 'Source-aligned',
    });
    expect(created.id).toBe('d2');
    expect(lastFetch().init?.method).toBe('POST');
  });

  it('resolves a domain by name from GET /v1/domains/name/{name}', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async () =>
        new Response(
          JSON.stringify({ id: 'd9', name: 'sales', fullyQualifiedName: 'sales', domainType: 'Source-aligned' }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        ),
      ),
    );
    const domain = await getDomainByName('sales');
    expect(domain.id).toBe('d9');
    expect(lastFetch().url).toContain('/api/v1/domains/name/sales');
  });

  it('lists domain assets from GET /v1/domains/{id}/assets', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async () =>
        new Response(
          JSON.stringify({
            data: [{ id: 'a1', name: 'orders', type: 'table', fullyQualifiedName: 'svc.db.schema.orders' }],
          }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        ),
      ),
    );
    const page = await listDomainAssets('d1');
    expect(page.data[0]?.name).toBe('orders');
    expect(lastFetch().url).toContain('/api/v1/domains/d1/assets');
  });

  it('adds assets with PUT /v1/domains/{fqn}/assets/add and maps the bulk result', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async () =>
        new Response(
          JSON.stringify({
            status: 'success',
            numberOfRowsProcessed: 1,
            numberOfRowsPassed: 0,
            numberOfRowsFailed: 0,
            numberOfRowsPendingApproval: 1,
            successRequest: [],
            failedRequest: [],
          }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        ),
      ),
    );
    const result = await addDomainAssets('finance', [
      { id: 'a1', name: 'orders', type: 'table', fullyQualifiedName: 'svc.db.orders' },
    ]);
    expect(lastFetch().url).toContain('/api/v1/domains/finance/assets/add');
    expect(lastFetch().init?.method).toBe('PUT');
    expect(result.pendingApproval).toBe(1);
  });

  it('searches domains from GET /v1/search/query with index=domain', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: RequestInfo | URL) => {
        const url = String(input);
        expect(url).toContain('/api/v1/search/query');
        expect(url).toContain('index=domain');
        expect(url).toContain('q=*market*');
        expect(url).toContain('track_total_hits=true');
        expect(url).toContain('getHierarchy=true');
        return new Response(
          JSON.stringify({
            hits: {
              total: { value: 1 },
              hits: [
                {
                  _index: 'domain_search_index',
                  _id: 'd1',
                  _source: {
                    id: 'd1',
                    name: 'Marketing',
                    fullyQualifiedName: 'Marketing',
                    description: 'Growth',
                    domainType: 'Consumer-aligned',
                    childrenCount: 2,
                  },
                },
              ],
            },
          }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        );
      }),
    );
    const page = await searchDomains('market');
    expect(page.data).toHaveLength(1);
    expect(page.data[0]?.name).toBe('Marketing');
    expect(page.data[0]?.domainType).toBe('Consumer-aligned');
    expect(page.data[0]?.childrenCount).toBe(2);
    expect(page.total).toBe(1);
  });

  it('passes official domainBuildESQuery as query_filter when filters are active', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: RequestInfo | URL) => {
        const url = String(input);
        expect(url).toContain('/api/v1/search/query');
        expect(url).toContain('index=domain');
        const params = new URL(url, 'http://localhost').searchParams;
        expect(params.get('query_filter')).toBe(
          JSON.stringify({ query: { bool: { must: [{ term: { 'domainType.keyword': 'Aggregate' } }] } } }),
        );
        return new Response(
          JSON.stringify({ hits: { total: { value: 0 }, hits: [] } }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        );
      }),
    );
    const page = await searchDomains('', 0, 25, {
      queryFilter: { query: { bool: { must: [{ term: { 'domainType.keyword': 'Aggregate' } }] } } },
    });
    expect(page.data).toEqual([]);
    expect(page.total).toBe(0);
  });


  it('lists hierarchy roots from GET /v1/domains/hierarchy without a parent', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: RequestInfo | URL) => {
        const url = String(input);
        expect(url).toContain('/api/v1/domains/hierarchy');
        expect(url).toContain('fields=parent');
        expect(url).not.toContain('directChildrenOf');
        return new Response(
          JSON.stringify({
            data: [
              { id: 'd1', name: 'Marketing', domainType: 'Consumer-aligned', childrenCount: 1 },
              { id: 'd2', name: 'Sales', domainType: 'Source-aligned' },
            ],
            paging: { total: 2 },
          }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        );
      }),
    );
    const page = await listDomainChildren(undefined, 0, 15);
    expect(page.data).toHaveLength(2);
    expect(page.data[0]?.childrenCount).toBe(1);
    expect(page.total).toBe(2);
  });

  it('lists direct children with directChildrenOf for a parent fqn', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: RequestInfo | URL) => {
        const url = String(input);
        expect(url).toContain('/api/v1/domains/hierarchy');
        expect(url).toContain('directChildrenOf=Marketing');
        expect(url).toContain('offset=15');
        return new Response(
          JSON.stringify({
            data: [{ id: 'd3', name: 'SEO', fullyQualifiedName: 'Marketing.SEO', domainType: 'Consumer-aligned' }],
            paging: { total: 1 },
          }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        );
      }),
    );
    const page = await listDomainChildren('Marketing', 15, 15);
    expect(page.data).toHaveLength(1);
    expect(page.data[0]?.fullyQualifiedName).toBe('Marketing.SEO');
    expect(page.total).toBe(1);
  });

  it('removes assets with PUT /v1/domains/{fqn}/assets/remove', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async () =>
        new Response(JSON.stringify({ status: 'success', numberOfRowsPassed: 1, successRequest: [] }), {
          status: 200,
          headers: { 'Content-Type': 'application/json' },
        }),
      ),
    );
    const result = await removeDomainAssets('finance', [
      { id: 'a1', name: 'orders', type: 'table', fullyQualifiedName: 'svc.db.orders' },
    ]);
    expect(lastFetch().url).toContain('/api/v1/domains/finance/assets/remove');
    expect(result.passed).toBe(1);
  });
});
