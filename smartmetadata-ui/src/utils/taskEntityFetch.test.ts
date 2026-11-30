/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import { beforeEach, describe, expect, it, vi } from 'vitest';

const apiRequest = vi.fn();
const getGlossaryByFqn = vi.fn();
const getGlossaryTermByFqn = vi.fn();
const getDataProductByName = vi.fn();
const getMetricByFqn = vi.fn();
const resolveDetailEndpoint = vi.fn();

vi.mock('@/api/client', () => ({
  apiRequest: (...args: unknown[]) => apiRequest(...args),
}));
vi.mock('@/api/glossaries', () => ({
  getGlossaryByFqn: (...args: unknown[]) => getGlossaryByFqn(...args),
}));
vi.mock('@/api/glossaryTerms', () => ({
  getGlossaryTermByFqn: (...args: unknown[]) => getGlossaryTermByFqn(...args),
}));
vi.mock('@/api/dataProducts', () => ({
  getDataProductByName: (...args: unknown[]) => getDataProductByName(...args),
}));
vi.mock('@/api/metrics', () => ({
  getMetricByFqn: (...args: unknown[]) => getMetricByFqn(...args),
}));
vi.mock('@/catalog/entityRoutes', () => ({
  resolveDetailEndpoint: (...args: unknown[]) => resolveDetailEndpoint(...args),
}));

import { fetchEntityDetail, getBreadCrumbList } from './taskEntityFetch';

describe('fetchEntityDetail', () => {
  beforeEach(() => {
    apiRequest.mockReset();
    getGlossaryByFqn.mockReset();
    getGlossaryTermByFqn.mockReset();
    getDataProductByName.mockReset();
    getMetricByFqn.mockReset();
    resolveDetailEndpoint.mockReset();
  });

  it('loads a glossary through the official by-FQN API including reviewers', async () => {
    getGlossaryByFqn.mockResolvedValue({
      id: 'g1',
      name: 'Business',
      fullyQualifiedName: 'Business',
      reviewers: [{ id: 'r1', name: 'reviewer.one', type: 'user' }],
      tags: [{ tagFQN: 'PII.Sensitive' }],
    });
    const entity = await fetchEntityDetail('glossary', 'Business');
    expect(getGlossaryByFqn).toHaveBeenCalledWith('Business');
    expect(entity.reviewers).toEqual([{ id: 'r1', name: 'reviewer.one', type: 'user' }]);
    expect(entity.tags).toEqual([{ tagFQN: 'PII.Sensitive' }]);
  });

  it('loads a wired table entity and appends reviewers to the official fields', async () => {
    resolveDetailEndpoint.mockReturnValue({
      path: '/v1/tables/name/svc.db.schema.orders',
      fields: 'owners,tags,columns,database,databaseSchema,service',
    });
    apiRequest.mockResolvedValue({
      id: 't1',
      name: 'orders',
      fullyQualifiedName: 'svc.db.schema.orders',
      reviewers: [{ id: 'r1', name: 'reviewer.one', type: 'user' }],
      columns: [{ name: 'amount', tags: [{ tagFQN: 'PII.Sensitive' }] }],
      service: { name: 'svc', displayName: 'Service' },
      database: { name: 'db', fullyQualifiedName: 'svc.db' },
    });
    const entity = await fetchEntityDetail('table', 'svc.db.schema.orders');
    expect(apiRequest).toHaveBeenCalledWith('/v1/tables/name/svc.db.schema.orders', {
      query: { fields: 'owners,tags,columns,database,databaseSchema,service,reviewers' },
    });
    expect(entity.columns?.[0]?.tags).toEqual([{ tagFQN: 'PII.Sensitive' }]);
  });

  it('rejects an unsupported entity type instead of inventing a stub fetch', async () => {
    resolveDetailEndpoint.mockReturnValue(undefined);
    await expect(fetchEntityDetail('unknownType', 'x')).rejects.toThrow(
      /Unsupported entity type for a tag task/,
    );
  });
});

describe('getBreadCrumbList', () => {
  it('uses the official glossary list plus the entity, and leaves a category-unknown service unlinked', () => {
    expect(
      getBreadCrumbList(
        { name: 'Business', fullyQualifiedName: 'Business' },
        'glossary',
      ),
    ).toEqual([
      { label: 'Glossary', to: '/glossary' },
      { label: 'Business', to: '/glossary/Business' },
    ]);

    const crumbs = getBreadCrumbList(
      {
        name: 'orders',
        fullyQualifiedName: 'svc.db.schema.orders',
        service: { name: 'svc', displayName: 'Service' },
        database: { name: 'db', fullyQualifiedName: 'svc.db' },
      },
      'table',
    );
    expect(crumbs[0]).toEqual({ label: 'Service' });
    expect(crumbs[0].to).toBeUndefined();
    expect(crumbs.some((item) => item.label === 'db' || item.label === 'orders')).toBe(true);
  });
});
