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

import {
  buildRegistryFilter,
  classifyApplication,
  formatReviewCreatedAt,
  readRegistryFilters,
  registryIndexTypes,
} from './RegistryBrowse.utils';

import {
  getRegistryStatus,
  registryStatusFilter,
} from './RegistryStatus.utils';

describe('registry search filters', () => {
  it('combines domain, data product, and lifecycle across the complete result set', () => {
    expect(
      buildRegistryFilter({
        domain: ['Finance'],
        product: ['Revenue'],
        status: ['Archived'],
      })
    ).toEqual({
      query: {
        bool: {
          filter: [
            { terms: { 'domains.fullyQualifiedName': ['Finance'] } },
            { terms: { 'dataProducts.fullyQualifiedName': ['Revenue'] } },
            {
              bool: {
                should: [
                  { term: { entityStatus: 'Archived' } },
                  { term: { 'entityStatus.keyword': 'Archived' } },
                ],
                minimum_should_match: 1,
              },
            },
          ],
        },
      },
    });
  });

  it('matches any of several picked statuses', () => {
    expect(buildRegistryFilter({ status: ['Draft', 'Rejected'] })).toEqual({
      query: {
        bool: {
          filter: [
            {
              bool: {
                should: [
                  registryStatusFilter('Draft'),
                  registryStatusFilter('Rejected'),
                ],
                minimum_should_match: 1,
              },
            },
          ],
        },
      },
    });
  });

  it('splits agents from other applications only when one of the two is picked', () => {
    const agents = {
      terms: { 'applicationType.keyword': ['Agent', 'MultiAgent'] },
    };

    expect(
      buildRegistryFilter({ type: ['agent', 'aiApplication'] })
    ).toBeUndefined();
    expect(
      buildRegistryFilter({ type: ['aiApplication', 'llmModel'] })
    ).toEqual({
      query: { bool: { filter: [{ bool: { must_not: [agents] } }] } },
    });
    expect(buildRegistryFilter({ type: ['agent', 'llmModel'] })).toEqual({
      query: {
        bool: {
          filter: [
            {
              bool: {
                must_not: [
                  {
                    bool: {
                      filter: [{ term: { entityType: 'aiApplication' } }],
                      must_not: [agents],
                    },
                  },
                ],
              },
            },
          ],
        },
      },
    });
    expect([...registryIndexTypes(['agent', 'llmModel'])]).toEqual([
      'aiApplication',
      'llmModel',
    ]);
  });

  it('reads repeated filter params and drops unknown asset types', () => {
    expect(
      readRegistryFilters(
        new URLSearchParams('type=agent&type=bogus&type=llmModel&status=Draft')
      )
    ).toEqual({
      domain: [],
      product: [],
      status: ['Draft'],
      type: ['agent', 'llmModel'],
    });
  });

  it('recognizes both agent subtypes and leaves other applications in their own category', () => {
    expect(
      ['Agent', 'MultiAgent', 'Copilot', undefined].map(classifyApplication)
    ).toEqual([true, true, false, false]);
  });
});

describe('registry lifecycle and registration', () => {
  it('honors explicit lifecycle states and falls back for legacy catalog rows', () => {
    expect(
      getRegistryStatus({
        entityStatus: 'Archived',
        governanceStatus: 'Approved',
      })
    ).toBe('Archived');
    expect(
      getRegistryStatus({
        entityStatus: 'Unprocessed',
        governanceMetadata: { registrationStatus: 'Registered' },
      })
    ).toBe('Registered');
    expect(getRegistryStatus({ governanceStatus: 'PendingReview' })).toBe(
      'In Review'
    );
    expect(getRegistryStatus({ entityStatus: 'Unprocessed' })).toBe(
      'Unprocessed'
    );
    expect(getRegistryStatus({})).toBeUndefined();
  });

  it('limits legacy filter matches to assets without an explicit workflow state', () => {
    const clause = (field: string, value: string) => ({
      bool: {
        minimum_should_match: 1,
        should: [
          { term: { [field]: value } },
          { term: { [field + '.keyword']: value } },
        ],
      },
    });

    expect(registryStatusFilter('Unregistered')).toMatchObject({
      bool: {
        should: [
          clause('entityStatus', 'Unregistered'),
          {
            bool: {
              filter: [
                {
                  bool: {
                    should: [
                      {
                        bool: {
                          must_not: [{ exists: { field: 'entityStatus' } }],
                        },
                      },
                      clause('entityStatus', 'Unprocessed'),
                    ],
                  },
                },
                {
                  bool: {
                    should: [
                      {
                        term: {
                          'aiGovernance.registrationStatus': 'Unregistered',
                        },
                      },
                      clause(
                        'governanceMetadata.registrationStatus',
                        'Unregistered'
                      ),
                      clause('governanceStatus', 'Unauthorized'),
                    ],
                  },
                },
              ],
            },
          },
        ],
      },
    });
  });
});

describe('registry review timestamps', () => {
  const now = new Date(2026, 4, 18, 15).getTime();

  it.each([
    [new Date(2026, 4, 18, 13), '2 hours ago'],
    [new Date(2026, 4, 18, 9, 42), 'Today, 09:42'],
    [new Date(2026, 4, 17, 23, 59), 'Yesterday'],
    [new Date(2026, 4, 15), 'May 15'],
    [new Date(2025, 4, 15), 'May 15, 2025'],
  ] as const)(
    'formats the recorded task date %s as %s',
    (recorded, expected) => {
      expect(formatReviewCreatedAt(recorded.getTime(), 'en', now)).toBe(
        expected
      );
    }
  );

  it('leaves missing timestamps blank', () => {
    expect(formatReviewCreatedAt(undefined, 'en', now)).toBe('');
  });
});
