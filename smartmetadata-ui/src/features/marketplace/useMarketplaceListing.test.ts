/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import { afterEach, describe, expect, it, vi } from 'vitest';
import { DOMAIN_FILTERS, domainRootBaseFilter } from '@/catalog/marketplaceListingFilters';
import { searchMarketplaceListing } from './useMarketplaceListing';

function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });
}

describe('searchMarketplaceListing (official useDataFetching searchQuery)', () => {
  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it('queries the official index with query_filter, page size, and aggregations', async () => {
    const fetchMock = vi.fn(async (input: RequestInfo | URL) => {
      const url = new URL(String(input), 'http://localhost');
      expect(url.pathname).toBe('/api/v1/search/query');
      expect(url.searchParams.get('index')).toBe('domain');
      expect(url.searchParams.get('from')).toBe('0');
      expect(url.searchParams.get('size')).toBe('9');
      expect(url.searchParams.get('include_aggregations')).toBe('true');
      expect(url.searchParams.get('deleted')).toBe('false');
      const filter = JSON.parse(url.searchParams.get('query_filter') ?? '{}') as {
        query: { bool: { must_not: unknown[]; must: unknown[] } };
      };
      expect(filter.query.bool.must_not).toEqual([{ exists: { field: 'parent' } }]);
      expect(filter.query.bool.must).toEqual([{ term: { ownerDisplayName: 'Pat' } }]);
      return jsonResponse({
        hits: {
          total: { value: 1 },
          hits: [
            {
              _index: 'domain_search_index',
              _id: 'd1',
              _source: { id: 'd1', name: 'Marketing', fullyQualifiedName: 'Marketing' },
            },
          ],
        },
        aggregations: {
          'sterms#ownerDisplayName': { buckets: [{ key: 'Pat', doc_count: 1 }] },
        },
      });
    });
    vi.stubGlobal('fetch', fetchMock);
    const result = await searchMarketplaceListing({
      query: '',
      from: 0,
      size: 9,
      index: 'domain',
      queryFilter: {
        query: {
          bool: {
            must: [{ term: { ownerDisplayName: 'Pat' } }],
            must_not: [{ exists: { field: 'parent' } }],
          },
        },
      },
    });
    expect(result.total).toBe(1);
    expect(result.hits[0]?.name).toBe('Marketing');
    expect(result.aggregations.ownerDisplayName).toEqual([{ key: 'Pat', count: 1 }]);
    expect(DOMAIN_FILTERS.length).toBe(4);
    expect(domainRootBaseFilter().query).toBeTruthy();
  });
});
