/*
 *  Copyright 2026 Collate.
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
import { InternalAxiosRequestConfig } from 'axios';
import {
  DEFAULT_DOMAIN_VALUE,
  SKIP_DOMAIN_FILTER_HEADER,
} from '../constants/constants';
import { SearchIndex } from '../enums/search.enum';
import { useDomainStore } from '../hooks/useDomainStore';
import { getPathNameFromWindowLocation } from '../utils/LocationUtils';
import { withDomainFilter } from './withDomainFilter';

jest.mock('../hooks/useDomainStore');
jest.mock('../utils/LocationUtils', () => ({
  getPathNameFromWindowLocation: jest.fn(),
}));

describe('withDomainFilter', () => {
  const mockGetState = jest.fn();

  beforeEach(() => {
    jest.clearAllMocks();
    (useDomainStore as unknown as jest.Mock).mockImplementation(() => ({
      getState: mockGetState,
    }));
    (useDomainStore.getState as jest.Mock) = mockGetState;
  });

  const createMockConfig = (
    method: string = 'get',
    url?: string,
    params?: Record<string, unknown>
  ): InternalAxiosRequestConfig =>
    ({
      method,
      url,
      params,
      headers: {},
    } as InternalAxiosRequestConfig);

  describe('data quality report batch', () => {
    const batchConfig = (requests: Record<string, unknown>[]) =>
      ({
        method: 'post',
        url: '/dataQuality/testSuites/dataQualityReport/batch',
        data: { requests },
        headers: {},
      } as unknown as InternalAxiosRequestConfig);

    beforeEach(() => {
      (getPathNameFromWindowLocation as jest.Mock).mockReturnValue(
        '/data-quality'
      );
    });

    it('should scope each item to the navbar domain unless it names one', () => {
      mockGetState.mockReturnValue({ activeDomain: 'Finance' });

      const result = withDomainFilter(
        batchConfig([
          { key: '0', index: 'table' },
          { key: '1', index: 'table', domain: 'Marketing' },
        ])
      );

      expect(result.data.requests).toEqual([
        { key: '0', index: 'table', domain: 'Finance' },
        { key: '1', index: 'table', domain: 'Marketing' },
      ]);
    });

    it('should leave the batch unscoped under All Domains', () => {
      mockGetState.mockReturnValue({ activeDomain: DEFAULT_DOMAIN_VALUE });

      const result = withDomainFilter(
        batchConfig([{ key: '0', index: 'table' }])
      );

      expect(result.data.requests).toEqual([{ key: '0', index: 'table' }]);
    });
  });

  describe('should not intercept requests', () => {
    it('should return config unchanged when path starts with /domain', () => {
      (getPathNameFromWindowLocation as jest.Mock).mockImplementationOnce(
        () => '/domain/test'
      );
      mockGetState.mockReturnValue({ activeDomain: 'testDomain' });

      const config = createMockConfig();
      const result = withDomainFilter(config);

      expect(result).toBe(config);
      expect(result.params).toBeUndefined();
    });

    it('should return config unchanged when path starts with /auth/logout', () => {
      (getPathNameFromWindowLocation as jest.Mock).mockReturnValueOnce(
        '/auth/logout'
      );
      mockGetState.mockReturnValue({ activeDomain: 'testDomain' });

      const config = createMockConfig();
      const result = withDomainFilter(config);

      expect(result).toBe(config);
      expect(result.params).toBeUndefined();
    });

    it('should return config unchanged when path starts with /auth/refresh', () => {
      (getPathNameFromWindowLocation as jest.Mock).mockReturnValueOnce(
        '/auth/refresh'
      );
      mockGetState.mockReturnValue({ activeDomain: 'testDomain' });

      const config = createMockConfig();
      const result = withDomainFilter(config);

      expect(result).toBe(config);
      expect(result.params).toBeUndefined();
    });

    it('should return config unchanged when method is not GET', () => {
      (getPathNameFromWindowLocation as jest.Mock).mockReturnValueOnce(
        '/api/test'
      );
      mockGetState.mockReturnValue({ activeDomain: 'testDomain' });

      const config = createMockConfig('post');
      const result = withDomainFilter(config);

      expect(result).toBe(config);
      expect(result.params).toBeUndefined();
    });

    it('should return config unchanged when activeDomain is DEFAULT_DOMAIN_VALUE', () => {
      (getPathNameFromWindowLocation as jest.Mock).mockReturnValueOnce(
        '/api/test'
      );
      mockGetState.mockReturnValue({ activeDomain: DEFAULT_DOMAIN_VALUE });

      const config = createMockConfig();
      const result = withDomainFilter(config);

      expect(result).toBe(config);
      expect(result.params).toBeUndefined();
    });
  });

  describe('regular GET requests', () => {
    it('should add domain parameter for regular GET requests with active domain', () => {
      (getPathNameFromWindowLocation as jest.Mock).mockReturnValueOnce(
        '/api/tables'
      );
      mockGetState.mockReturnValue({ activeDomain: 'engineering' });

      const config = createMockConfig('get', '/api/tables');
      const result = withDomainFilter(config);

      expect(result.params).toEqual({
        domain: 'engineering',
      });
    });

    it('should preserve existing params when adding domain parameter', () => {
      (getPathNameFromWindowLocation as jest.Mock).mockReturnValueOnce(
        '/api/tables'
      );
      mockGetState.mockReturnValue({ activeDomain: 'engineering' });

      const config = createMockConfig('get', '/api/tables', {
        limit: 10,
        offset: 0,
      });
      const result = withDomainFilter(config);

      expect(result.params).toEqual({
        limit: 10,
        offset: 0,
        domain: 'engineering',
      });
    });

    it('should scope a user task list and its count to the pick', () => {
      (getPathNameFromWindowLocation as jest.Mock).mockReturnValue('/my-data');
      mockGetState.mockReturnValue({ activeDomain: 'engineering' });

      const assigned = withDomainFilter(
        createMockConfig('get', '/tasks/assigned', { limit: 10 })
      );
      const count = withDomainFilter(
        createMockConfig('get', '/tasks/count', { view: 'visible' })
      );

      expect(assigned.params).toEqual({ limit: 10, domain: 'engineering' });
      expect(count.params).toEqual({ view: 'visible', domain: 'engineering' });
    });

    it.each([
      ['/activity/entity/table/name/svc.db.sch.orders', { days: 30, limit: 0 }],
      [
        '/activity/entity/table/7f8baaa6-6bf2-4b57-9a16-dcc0a38746b6',
        { days: 30 },
      ],
      [
        '/activity/about',
        { entityLink: '<#E::table::svc.db.sch.orders>', days: 30, limit: 200 },
      ],
      [
        '/activity/mentions',
        { entityLink: '<#E::table::svc.db.sch.orders>', days: 30, limit: 200 },
      ],
    ])("should leave an asset's own activity unscoped (%s)", (url, params) => {
      (getPathNameFromWindowLocation as jest.Mock).mockReturnValue(
        '/table/svc.db.sch.orders'
      );
      mockGetState.mockReturnValue({ activeDomain: 'engineering' });

      const result = withDomainFilter(createMockConfig('get', url, params));

      expect(result.params).toEqual(params);
    });

    it.each([
      [
        '/activity/entity/table/name/svc.db.sch.orders',
        { days: 30, limit: 50 },
      ],
      ['/tasks', { aboutEntity: 'svc.db.sch.orders', statusGroup: 'open' }],
      ['/tasks/count', { aboutEntity: 'svc.db.sch.orders' }],
    ])(
      'should drop a domain the caller passed on a request about one asset (%s)',
      (url, params) => {
        (getPathNameFromWindowLocation as jest.Mock).mockReturnValue(
          '/table/svc.db.sch.orders'
        );
        mockGetState.mockReturnValue({ activeDomain: 'engineering' });

        const result = withDomainFilter(
          createMockConfig('get', url, { ...params, domain: 'engineering' })
        );

        expect(result.params).toEqual(params);
      }
    );

    it.each(['/activity', '/activity/mentions'])(
      'should scope the activity feed, which is a list across assets (%s)',
      (url) => {
        (getPathNameFromWindowLocation as jest.Mock).mockReturnValue('/');
        mockGetState.mockReturnValue({ activeDomain: 'engineering' });

        const result = withDomainFilter(
          createMockConfig('get', url, { days: 30, limit: 200 })
        );

        expect(result.params).toEqual({
          days: 30,
          limit: 200,
          domain: 'engineering',
        });
      }
    );

    it.each([
      ['/tasks', { aboutEntity: 'svc.db.sch.orders' }],
      ['/tasks/count', { aboutEntity: 'svc.db.sch.orders', view: 'entity' }],
      ['/tasks', { aboutEntityIds: 'id-1,id-2' }],
      ['/tasks/dataAccessRequests', { dataset: 'svc.db.sch.orders' }],
    ])(
      'should leave a task list about given assets unscoped (%s)',
      (url, params) => {
        (getPathNameFromWindowLocation as jest.Mock).mockReturnValue(
          '/table/svc.db.sch.orders'
        );
        mockGetState.mockReturnValue({ activeDomain: 'engineering' });

        const result = withDomainFilter(createMockConfig('get', url, params));

        expect(result.params).toEqual(params);
      }
    );
  });

  describe('search query requests', () => {
    it('should add should filter with term and prefix for /search/query with active domain', () => {
      (getPathNameFromWindowLocation as jest.Mock).mockReturnValueOnce(
        '/api/search'
      );
      mockGetState.mockReturnValue({ activeDomain: 'engineering' });

      const config = createMockConfig('get', '/search/query', {
        index: SearchIndex.TABLE,
      });
      const result = withDomainFilter(config);

      expect(result.params).toHaveProperty('query_filter');

      const filter = JSON.parse(result.params?.query_filter as string);

      expect(filter).toEqual({
        query: {
          bool: {
            must: [
              {
                bool: {
                  should: [
                    {
                      term: {
                        'domains.fullyQualifiedName': 'engineering',
                      },
                    },
                    {
                      prefix: {
                        'domains.fullyQualifiedName': 'engineering.',
                      },
                    },
                  ],
                },
              },
            ],
          },
        },
      });
    });

    it('should keep articles with no domain in an article search', () => {
      (getPathNameFromWindowLocation as jest.Mock).mockReturnValueOnce(
        '/context-center/articles'
      );
      mockGetState.mockReturnValue({ activeDomain: 'engineering' });

      const result = withDomainFilter(
        createMockConfig('get', '/search/query', {
          index: SearchIndex.KNOWLEDGE_PAGE_INDEX,
        })
      );
      const filter = JSON.parse(result.params?.query_filter as string);

      expect(filter.query.bool.must[0].bool.should).toContainEqual({
        bool: {
          must_not: { exists: { field: 'domains.fullyQualifiedName' } },
        },
      });
    });

    it('should return config unchanged for TAG index searches', () => {
      (getPathNameFromWindowLocation as jest.Mock).mockReturnValueOnce(
        '/api/search'
      );
      mockGetState.mockReturnValue({ activeDomain: 'engineering' });

      const config = createMockConfig('get', '/search/query', {
        index: SearchIndex.TAG,
      });
      const result = withDomainFilter(config);

      expect(result).toBe(config);
      expect(result.params?.query_filter).toBeUndefined();
    });

    it.each([SearchIndex.USER, SearchIndex.TEAM])(
      'should return config unchanged for %s index searches (owner and member pickers)',
      (index) => {
        (getPathNameFromWindowLocation as jest.Mock).mockReturnValueOnce(
          '/api/search'
        );
        mockGetState.mockReturnValue({ activeDomain: 'engineering' });

        const config = createMockConfig('get', '/search/query', { index });
        const result = withDomainFilter(config);

        expect(result).toBe(config);
        expect(result.params?.query_filter).toBeUndefined();
      }
    );

    it.each([['team,user'], [['team', 'user']], ['user,team,tag']])(
      'should return config unchanged for combined people searches (%s)',
      (index) => {
        (getPathNameFromWindowLocation as jest.Mock).mockReturnValueOnce(
          '/api/search'
        );
        mockGetState.mockReturnValue({ activeDomain: 'engineering' });

        const config = createMockConfig('get', '/search/query', { index });
        const result = withDomainFilter(config);

        expect(result).toBe(config);
        expect(result.params?.query_filter).toBeUndefined();
      }
    );

    it('should still filter a combined search that includes a data index', () => {
      (getPathNameFromWindowLocation as jest.Mock).mockReturnValueOnce(
        '/api/search'
      );
      mockGetState.mockReturnValue({ activeDomain: 'engineering' });

      const config = createMockConfig('get', '/search/query', {
        index: 'table,user',
      });
      const result = withDomainFilter(config);

      expect(result.params?.query_filter).toBeDefined();
    });

    it('should leave a request marked to skip the domain filter unfiltered, and drop the marker', () => {
      (getPathNameFromWindowLocation as jest.Mock).mockReturnValueOnce(
        '/api/search'
      );
      mockGetState.mockReturnValue({ activeDomain: 'engineering' });

      const config = createMockConfig('get', '/search/query', {
        index: SearchIndex.GLOSSARY_TERM,
      });
      config.headers = {
        [SKIP_DOMAIN_FILTER_HEADER]: 'true',
      } as unknown as InternalAxiosRequestConfig['headers'];
      const result = withDomainFilter(config);

      expect(result.params?.query_filter).toBeUndefined();
      expect(result.headers?.[SKIP_DOMAIN_FILTER_HEADER]).toBeUndefined();
    });

    it('should use fullyQualifiedName field for DOMAIN index searches', () => {
      (getPathNameFromWindowLocation as jest.Mock).mockReturnValueOnce(
        '/api/search'
      );
      mockGetState.mockReturnValue({ activeDomain: 'engineering' });

      const config = createMockConfig('get', '/search/query', {
        index: SearchIndex.DOMAIN,
      });
      const result = withDomainFilter(config);
      const queryFilter = JSON.parse(result.params?.query_filter as string);
      const shouldClauses =
        queryFilter.query.bool.must[queryFilter.query.bool.must.length - 1].bool
          .should;

      expect(shouldClauses).toEqual([
        { term: { fullyQualifiedName: 'engineering' } },
        { prefix: { fullyQualifiedName: 'engineering.' } },
      ]);
    });

    it('should scope a POST search body, keeping its own filter', () => {
      (getPathNameFromWindowLocation as jest.Mock).mockReturnValueOnce(
        '/metric/m1/assets'
      );
      mockGetState.mockReturnValue({ activeDomain: 'engineering' });

      const ownFilter = { ids: { values: ['a', 'b'] } };
      const config = {
        ...createMockConfig('post', '/search/query'),
        data: {
          index: SearchIndex.ALL,
          queryFilter: JSON.stringify({ query: ownFilter }),
        },
      } as InternalAxiosRequestConfig;
      const result = withDomainFilter(config);
      const filter = JSON.parse(result.data.queryFilter);

      expect(result.data.index).toBe(SearchIndex.ALL);
      expect(filter.query.bool.must).toEqual([
        ownFilter,
        {
          bool: {
            should: [
              { term: { 'domains.fullyQualifiedName': 'engineering' } },
              { prefix: { 'domains.fullyQualifiedName': 'engineering.' } },
            ],
          },
        },
      ]);
    });

    it('should scope a POST search body replayed as a string after a token refresh', () => {
      (getPathNameFromWindowLocation as jest.Mock).mockReturnValueOnce(
        '/metric/m1/assets'
      );
      mockGetState.mockReturnValue({ activeDomain: 'engineering' });

      const ownFilter = { ids: { values: ['a'] } };
      const config = {
        ...createMockConfig('post', '/search/query'),
        data: JSON.stringify({
          index: SearchIndex.ALL,
          from: 20,
          queryFilter: JSON.stringify({ query: ownFilter }),
        }),
      } as InternalAxiosRequestConfig;
      const result = withDomainFilter(config);

      expect(result.data).toMatchObject({ index: SearchIndex.ALL, from: 20 });
      expect(JSON.parse(result.data.queryFilter).query.bool.must[0]).toEqual(
        ownFilter
      );
    });

    it('should leave a POST search body unscoped when no domain is picked', () => {
      (getPathNameFromWindowLocation as jest.Mock).mockReturnValueOnce(
        '/metric/m1/assets'
      );
      mockGetState.mockReturnValue({ activeDomain: DEFAULT_DOMAIN_VALUE });

      const data = { index: SearchIndex.ALL, queryFilter: '{"query":{}}' };
      const config = {
        ...createMockConfig('post', '/search/query'),
        data,
      } as InternalAxiosRequestConfig;

      expect(withDomainFilter(config).data).toBe(data);
    });

    it('should preserve existing query_filter and add should filter', () => {
      (getPathNameFromWindowLocation as jest.Mock).mockReturnValueOnce(
        '/api/search'
      );
      mockGetState.mockReturnValue({ activeDomain: 'engineering' });

      const existingFilter = {
        query: {
          bool: {
            must: [
              {
                term: {
                  entityType: 'table',
                },
              },
            ],
          },
        },
      };

      const config = createMockConfig('get', '/search/query', {
        index: SearchIndex.TABLE,
        query_filter: JSON.stringify(existingFilter),
      });
      const result = withDomainFilter(config);

      const filter = JSON.parse(result.params?.query_filter as string);

      expect(filter.query.bool.must).toHaveLength(2);
      expect(filter.query.bool.must[0]).toEqual({
        term: {
          entityType: 'table',
        },
      });
      expect(filter.query.bool.must[1]).toEqual({
        bool: {
          should: [
            {
              term: {
                'domains.fullyQualifiedName': 'engineering',
              },
            },
            {
              prefix: {
                'domains.fullyQualifiedName': 'engineering.',
              },
            },
          ],
        },
      });
    });

    it('should handle invalid JSON in query_filter gracefully', () => {
      (getPathNameFromWindowLocation as jest.Mock).mockReturnValueOnce(
        '/api/search'
      );
      mockGetState.mockReturnValue({ activeDomain: 'engineering' });

      const config = createMockConfig('get', '/search/query', {
        index: SearchIndex.TABLE,
        query_filter: 'invalid-json',
      });
      const result = withDomainFilter(config);

      const filter = JSON.parse(result.params?.query_filter as string);

      expect(filter).toEqual({
        query: {
          bool: {
            must: [
              {
                bool: {
                  should: [
                    {
                      term: {
                        'domains.fullyQualifiedName': 'engineering',
                      },
                    },
                    {
                      prefix: {
                        'domains.fullyQualifiedName': 'engineering.',
                      },
                    },
                  ],
                },
              },
            ],
          },
        },
      });
    });

    it('should handle query_filter with empty must array', () => {
      (getPathNameFromWindowLocation as jest.Mock).mockReturnValueOnce(
        '/api/search'
      );
      mockGetState.mockReturnValue({ activeDomain: 'engineering' });

      const existingFilter = {
        query: {
          bool: {},
        },
      };

      const config = createMockConfig('get', '/search/query', {
        index: SearchIndex.TABLE,
        query_filter: JSON.stringify(existingFilter),
      });
      const result = withDomainFilter(config);

      const filter = JSON.parse(result.params?.query_filter as string);

      expect(filter.query.bool.must).toHaveLength(1);
      expect(filter.query.bool.must[0]).toEqual({
        bool: {
          should: [
            {
              term: {
                'domains.fullyQualifiedName': 'engineering',
              },
            },
            {
              prefix: {
                'domains.fullyQualifiedName': 'engineering.',
              },
            },
          ],
        },
      });
    });

    it('should handle empty object query_filter gracefully', () => {
      (getPathNameFromWindowLocation as jest.Mock).mockReturnValueOnce(
        '/api/search'
      );
      mockGetState.mockReturnValue({ activeDomain: 'engineering' });

      const config = createMockConfig('get', '/search/query', {
        index: SearchIndex.TABLE,
        query_filter: '{}',
      });
      const result = withDomainFilter(config);

      const filter = JSON.parse(result.params?.query_filter as string);

      expect(filter).toEqual({
        query: {
          bool: {
            must: [
              {
                bool: {
                  should: [
                    {
                      term: {
                        'domains.fullyQualifiedName': 'engineering',
                      },
                    },
                    {
                      prefix: {
                        'domains.fullyQualifiedName': 'engineering.',
                      },
                    },
                  ],
                },
              },
            ],
          },
        },
      });
    });

    it('should preserve existing params when adding query_filter', () => {
      (getPathNameFromWindowLocation as jest.Mock).mockReturnValueOnce(
        '/api/search'
      );
      mockGetState.mockReturnValue({ activeDomain: 'engineering' });

      const config = createMockConfig('get', '/search/query', {
        index: SearchIndex.TABLE,
        limit: 10,
        offset: 0,
      });
      const result = withDomainFilter(config);

      expect(result.params).toHaveProperty('index', SearchIndex.TABLE);
      expect(result.params).toHaveProperty('limit', 10);
      expect(result.params).toHaveProperty('offset', 0);
      expect(result.params).toHaveProperty('query_filter');
    });

    it('should preserve non-bool top-level clauses when adding domain filter', () => {
      (getPathNameFromWindowLocation as jest.Mock).mockReturnValueOnce(
        '/api/search'
      );
      mockGetState.mockReturnValue({ activeDomain: 'engineering' });

      const existingFilter = JSON.stringify({
        query: {
          term: { 'some.field': 'someValue' },
          bool: { must: [{ term: { 'other.field': 'otherValue' } }] },
        },
      });

      const config = createMockConfig('get', '/search/query', {
        index: SearchIndex.TABLE,
        query_filter: existingFilter,
      });
      const result = withDomainFilter(config);

      const parsed = JSON.parse(result.params?.query_filter as string);

      expect(parsed.query.bool.must).toContainEqual({
        term: { 'some.field': 'someValue' },
      });
      expect(parsed.query.bool.must).toContainEqual({
        term: { 'other.field': 'otherValue' },
      });
      expect(parsed.query.bool.must).toContainEqual({
        bool: {
          should: [
            {
              term: {
                'domains.fullyQualifiedName': 'engineering',
              },
            },
            {
              prefix: {
                'domains.fullyQualifiedName': 'engineering.',
              },
            },
          ],
        },
      });
      expect(parsed.query.bool.must).toHaveLength(3);
    });
  });

  describe('natural-language search requests', () => {
    const financeClause = {
      bool: {
        should: [
          { term: { 'domains.fullyQualifiedName': 'Finance' } },
          { prefix: { 'domains.fullyQualifiedName': 'Finance.' } },
        ],
      },
    };

    beforeEach(() => {
      (getPathNameFromWindowLocation as jest.Mock).mockReturnValue('/explore');
      mockGetState.mockReturnValue({ activeDomain: 'Finance' });
    });

    it('should scope a natural-language search with no filter of its own', () => {
      const result = withDomainFilter(
        createMockConfig('get', '/hybrid/nlq/search', {
          q: 'tables with customer data',
          index: SearchIndex.TABLE,
        })
      );

      expect(result.params).not.toHaveProperty('domain');
      expect(JSON.parse(result.params?.query_filter as string)).toEqual({
        query: { bool: { must: [financeClause] } },
      });
    });

    it('should scope a natural-language search while keeping its own filter', () => {
      const ownFilter = { term: { 'tier.tagFQN': 'Tier.Tier1' } };
      const result = withDomainFilter(
        createMockConfig('get', '/hybrid/nlq/search', {
          q: 'tables with customer data',
          index: SearchIndex.TABLE,
          query_filter: JSON.stringify({
            query: { bool: { must: [ownFilter] } },
          }),
        })
      );

      expect(result.params).not.toHaveProperty('domain');
      expect(JSON.parse(result.params?.query_filter as string)).toEqual({
        query: { bool: { must: [ownFilter, financeClause] } },
      });
    });

    it('should leave a natural-language search unscoped under All Domains', () => {
      mockGetState.mockReturnValue({ activeDomain: DEFAULT_DOMAIN_VALUE });

      const result = withDomainFilter(
        createMockConfig('get', '/hybrid/nlq/search', {
          q: 'tables with customer data',
          index: SearchIndex.TABLE,
        })
      );

      expect(result.params).toEqual({
        q: 'tables with customer data',
        index: SearchIndex.TABLE,
      });
    });

    it('should keep passing the domain param to the natural-language aggregate', () => {
      const result = withDomainFilter(
        createMockConfig('get', '/hybrid/nlq/search/aggregate', {
          index: SearchIndex.TABLE,
          field: 'owners.displayName.keyword',
        })
      );

      expect(result.params).toEqual({
        index: SearchIndex.TABLE,
        field: 'owners.displayName.keyword',
        domain: 'Finance',
      });
    });
  });

  describe('nested domain paths', () => {
    it('should handle nested domain paths correctly', () => {
      (getPathNameFromWindowLocation as jest.Mock).mockReturnValueOnce(
        '/api/tables'
      );
      mockGetState.mockReturnValue({
        activeDomain: 'engineering.backend.services',
      });

      const config = createMockConfig('get', '/api/tables');
      const result = withDomainFilter(config);

      expect(result.params).toEqual({
        domain: 'engineering.backend.services',
      });
    });

    it('should add should filter with nested domain for search queries', () => {
      (getPathNameFromWindowLocation as jest.Mock).mockReturnValueOnce(
        '/api/search'
      );
      mockGetState.mockReturnValue({
        activeDomain: 'engineering.backend.services',
      });

      const config = createMockConfig('get', '/search/query', {
        index: SearchIndex.TABLE,
      });
      const result = withDomainFilter(config);

      const filter = JSON.parse(result.params?.query_filter as string);

      expect(filter.query.bool.must[0]).toEqual({
        bool: {
          should: [
            {
              term: {
                'domains.fullyQualifiedName': 'engineering.backend.services',
              },
            },
            {
              prefix: {
                'domains.fullyQualifiedName': 'engineering.backend.services.',
              },
            },
          ],
        },
      });
    });
  });
});
