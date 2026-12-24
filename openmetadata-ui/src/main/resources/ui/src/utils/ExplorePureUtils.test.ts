/*
 *  Copyright 2025 Collate.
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
  ExploreQuickFilterField,
  SearchHitCounts,
} from '../components/Explore/ExplorePage.interface';
import { ExploreTreeNode } from '../components/Explore/ExploreTree/ExploreTree.interface';
import { DATA_ASSET_DROPDOWN_ITEMS } from '../constants/AdvancedSearch.constants';
import { EntityType } from '../enums/entity.enum';
import { SearchIndex } from '../enums/search.enum';
import { ExploreSearchIndex } from '../interface/discovery/explore.interface';
import {
  QueryFieldInterface,
  TabsInfoData,
} from '../pages/ExplorePage/ExplorePage.interface';
import { buildCuratedQueryFilter, DEFAULT_CURATED_RULE } from './curatedRule';
import {
  buildQuickFilterWithChips,
  buildTreeCountQueryFilter,
  findActiveSearchIndex,
  findTreeNodeKeyByBrowsePath,
  getBrowsePathAncestorKeys,
  getBrowsePathQueryFilter,
  getCanonicalEntityType,
  getCustomPropertyQueryFilter,
  getDisabledExploreTreeKeys,
  getExploreClearQueryFilterSearchParams,
  getExploreResetFiltersSearchParams,
  getNonChipQuickFilter,
  getQuickFilterMust,
  getSelectedValuesFromQuickFilter,
  hasServiceDrillDownFilter,
  isEntityTypeBucketSelected,
  isSelectionWithinBrowsePath,
  parseBrowsePathFields,
  parseExploreQueryFilterParam,
  reconcilePresentRoots,
  refreshRootCounts,
  truncateBrowsePath,
} from './ExplorePureUtils';

const field = (key: string, value: string): ExploreQuickFilterField => ({
  key,
  label: key,
  value: [{ key: value, label: value }],
});

const DATABASE_KEY = 'database_root';
const DASHBOARD_KEY = 'dashboard_root';
const PIPELINE_KEY = 'pipeline_root';
const GOVERNANCE_KEY = 'governance_root';

const treeNodes = [
  {
    key: DATABASE_KEY,
    title: 'Databases',
    data: {
      isRoot: true,
      childEntities: [
        EntityType.DATABASE,
        EntityType.DATABASE_SCHEMA,
        EntityType.STORED_PROCEDURE,
        EntityType.TABLE,
        EntityType.TABLE_COLUMN,
      ],
    },
  },
  {
    key: DASHBOARD_KEY,
    title: 'Dashboards',
    data: {
      isRoot: true,
      childEntities: [
        EntityType.DASHBOARD_DATA_MODEL,
        EntityType.DASHBOARD,
        EntityType.CHART,
      ],
    },
  },
  {
    key: PIPELINE_KEY,
    title: 'Pipelines',
    data: { isRoot: true, childEntities: [EntityType.PIPELINE] },
  },
  {
    key: GOVERNANCE_KEY,
    title: 'Governance',
    data: {
      isRoot: true,
      childEntities: [EntityType.TAG, EntityType.GLOSSARY_TERM],
    },
  },
] as ExploreTreeNode[];

describe('getQuickFilterMust', () => {
  it('returns an empty array for missing or invalid input', () => {
    expect(getQuickFilterMust(undefined)).toEqual([]);
    expect(getQuickFilterMust('')).toEqual([]);
    expect(getQuickFilterMust('not-json')).toEqual([]);
    expect(getQuickFilterMust('{"query":{"bool":{}}}')).toEqual([]);
  });

  it('extracts the must clauses from a serialized quick filter', () => {
    const must = [
      { bool: { should: [{ term: { 'tier.tagFQN': 'Tier.Tier1' } }] } },
    ];

    expect(
      getQuickFilterMust(JSON.stringify({ query: { bool: { must } } }))
    ).toEqual(must);
  });
});

const CHIP_DROPDOWN_ITEMS = [
  { key: 'entityType.keyword', label: 'label.data-asset-plural' },
  { key: 'tier.tagFQN', label: 'label.tier' },
];
const TYPE_CLAUSE: QueryFieldInterface = {
  bool: { should: [{ term: { 'entityType.keyword': 'table' } }] },
};
const TIER_CLAUSE: QueryFieldInterface = {
  bool: {
    should: [{ term: { 'tier.tagFQN': 'Tier.Tier1' } }],
    minimum_should_match: 1,
  },
};
const DOMAIN_CLAUSE: QueryFieldInterface = {
  bool: {
    should: [
      { term: { 'domains.fullyQualifiedName': 'Sales' } },
      { prefix: { 'domains.fullyQualifiedName': 'Sales.' } },
    ],
  },
};
const NO_TEST_SUITE: QueryFieldInterface = {
  exists: { field: 'testSuite.id' },
};

describe('getNonChipQuickFilter', () => {
  it('returns undefined when every clause is shown as a chip', () => {
    expect(getNonChipQuickFilter(CHIP_DROPDOWN_ITEMS)).toBeUndefined();
    expect(
      getNonChipQuickFilter(CHIP_DROPDOWN_ITEMS, { query: { bool: {} } })
    ).toBeUndefined();
    expect(
      getNonChipQuickFilter(CHIP_DROPDOWN_ITEMS, {
        query: { bool: { must: [TYPE_CLAUSE, TIER_CLAUSE] } },
      })
    ).toBeUndefined();
  });

  it('keeps must clauses that yield no chip and every other bool key', () => {
    expect(
      getNonChipQuickFilter(CHIP_DROPDOWN_ITEMS, {
        query: {
          bool: {
            must: [TYPE_CLAUSE, TIER_CLAUSE, DOMAIN_CLAUSE],
            must_not: [NO_TEST_SUITE],
          },
        },
      })
    ).toEqual({
      query: { bool: { must: [DOMAIN_CLAUSE], must_not: [NO_TEST_SUITE] } },
    });
  });

  it('leaves a clause to the chips once it yields one chip value', () => {
    const noTierClause: QueryFieldInterface = {
      bool: {
        should: [{ bool: { must_not: { exists: { field: 'tier.tagFQN' } } } }],
      },
    };
    const partlyChipClause: QueryFieldInterface = {
      bool: {
        should: [
          { term: { 'tier.tagFQN': 'Tier.Tier2' } },
          { prefix: { 'tier.tagFQN': 'Tier.Tier3' } },
        ],
      },
    };

    expect(
      getNonChipQuickFilter(CHIP_DROPDOWN_ITEMS, {
        query: { bool: { must: [noTierClause, partlyChipClause] } },
      })
    ).toBeUndefined();
  });

  it('reads a plain term on a dropdown field as a chip, as the curated-assets link sends it', () => {
    const curatedFilter = buildCuratedQueryFilter(DEFAULT_CURATED_RULE);

    expect(
      getSelectedValuesFromQuickFilter(DATA_ASSET_DROPDOWN_ITEMS, curatedFilter)
    ).toEqual(
      expect.objectContaining({
        'label.tier': [{ key: 'Tier.Tier1', label: 'Tier.Tier1' }],
        'label.certification': [
          { key: 'Certification.Gold', label: 'Certification.Gold' },
        ],
      })
    );
    expect(
      getNonChipQuickFilter(DATA_ASSET_DROPDOWN_ITEMS, curatedFilter)
    ).toBeUndefined();
  });

  it('keeps whole a should clause whose bool carries more than a chip rebuilds', () => {
    const withMustNot: QueryFieldInterface = {
      bool: {
        should: [{ term: { 'tier.tagFQN': 'Tier.Tier1' } }],
        must_not: [NO_TEST_SUITE],
      },
    };
    const optionalShould: QueryFieldInterface = {
      bool: {
        should: [{ term: { 'tier.tagFQN': 'Tier.Tier2' } }],
        minimum_should_match: 0,
      },
    };
    const quickFilter = {
      query: { bool: { must: [TYPE_CLAUSE, withMustNot, optionalShould] } },
    };

    expect(
      getSelectedValuesFromQuickFilter(CHIP_DROPDOWN_ITEMS, quickFilter)
    ).toEqual({
      'label.data-asset-plural': [{ key: 'table', label: 'table' }],
      'label.tier': [],
    });
    expect(getNonChipQuickFilter(CHIP_DROPDOWN_ITEMS, quickFilter)).toEqual({
      query: { bool: { must: [withMustNot, optionalShould] } },
    });
  });

  it('keeps a plain term on a field with no dropdown', () => {
    const notDeleted: QueryFieldInterface = { term: { deleted: false } };

    expect(
      getNonChipQuickFilter(DATA_ASSET_DROPDOWN_ITEMS, {
        query: {
          bool: {
            must: [{ term: { 'tier.tagFQN': 'Tier.Tier1' } }, notDeleted],
          },
        },
      })
    ).toEqual({ query: { bool: { must: [notDeleted] } } });
  });
});

describe('buildQuickFilterWithChips', () => {
  it('returns undefined when there is nothing to filter on', () => {
    expect(buildQuickFilterWithChips([])).toBeUndefined();
  });

  it('builds a must-only filter from the chips when nothing else is kept', () => {
    expect(buildQuickFilterWithChips([TYPE_CLAUSE])).toEqual({
      query: { bool: { must: [TYPE_CLAUSE] } },
    });
  });

  it('ANDs the chips onto the kept clauses', () => {
    expect(
      buildQuickFilterWithChips([TYPE_CLAUSE], {
        query: { bool: { must: [DOMAIN_CLAUSE], must_not: [NO_TEST_SUITE] } },
      })
    ).toEqual({
      query: {
        bool: {
          must: [TYPE_CLAUSE, DOMAIN_CLAUSE],
          must_not: [NO_TEST_SUITE],
        },
      },
    });
  });

  it('keeps the non-chip clauses when every chip is removed', () => {
    expect(
      buildQuickFilterWithChips([], {
        query: { bool: { must_not: [NO_TEST_SUITE] } },
      })
    ).toEqual({ query: { bool: { must_not: [NO_TEST_SUITE] } } });
  });
});

describe('getExploreResetFiltersSearchParams', () => {
  it('clears filter params while resetting currentPage and preserving pageSize', () => {
    const search = getExploreResetFiltersSearchParams({
      browsePath: '[{"key":"serviceType"}]',
      currentPage: '3',
      customPropertyFilter: '{"query":{"match_all":{}}}',
      pageSize: '25',
      queryFilter: '{"some":"value"}',
      quickFilter: '{"some":"value"}',
      search: 'orders',
      showDeleted: 'true',
    });
    const searchParams = new URLSearchParams(search);

    expect(searchParams.get('currentPage')).toBe('1');
    expect(searchParams.get('pageSize')).toBe('25');
    expect(searchParams.get('search')).toBe('orders');
    expect(searchParams.has('browsePath')).toBe(false);
    expect(searchParams.has('customPropertyFilter')).toBe(false);
    expect(searchParams.has('queryFilter')).toBe(false);
    expect(searchParams.has('quickFilter')).toBe(false);
    expect(searchParams.has('showDeleted')).toBe(false);
  });
});

describe('getCustomPropertyQueryFilter', () => {
  it('wraps the filter as one required clause, so an "any" filter stays required beside other filters', () => {
    const anyOf = {
      bool: {
        should: [
          { term: { 'customPropertiesTyped.name': 'a' } },
          { term: { 'customPropertiesTyped.name': 'b' } },
        ],
      },
    };

    expect(
      getCustomPropertyQueryFilter(JSON.stringify({ query: anyOf }))
    ).toEqual({ query: { bool: { must: [anyOf] } } });
  });

  it.each([undefined, '', 'not json', '{"type":"group"}'])(
    'returns undefined for %p',
    (value) => {
      expect(getCustomPropertyQueryFilter(value)).toBeUndefined();
    }
  );
});

describe('getExploreClearQueryFilterSearchParams', () => {
  it('clears advanced search while resetting currentPage and preserving other filters', () => {
    const search = getExploreClearQueryFilterSearchParams({
      browsePath: '[{"key":"serviceType"}]',
      currentPage: '3',
      pageSize: '25',
      queryFilter: '{"some":"value"}',
      quickFilter: '{"some":"value"}',
      search: 'orders',
      showDeleted: 'true',
    });
    const searchParams = new URLSearchParams(search);

    expect(searchParams.get('browsePath')).toBe('[{"key":"serviceType"}]');
    expect(searchParams.get('currentPage')).toBe('1');
    expect(searchParams.get('pageSize')).toBe('25');
    expect(searchParams.get('quickFilter')).toBe('{"some":"value"}');
    expect(searchParams.get('search')).toBe('orders');
    expect(searchParams.get('showDeleted')).toBe('true');
    expect(searchParams.has('queryFilter')).toBe(false);
  });

  it('writes the advanced search as its Elasticsearch filter', () => {
    const queryFilter = {
      query: {
        bool: {
          must: [{ bool: { should: [{ term: { 'tier.tagFQN': 'Tier1' } }] } }],
        },
      },
    };
    const search = getExploreClearQueryFilterSearchParams(
      { currentPage: '3', search: 'orders' },
      queryFilter
    );
    const searchParams = new URLSearchParams(search);

    expect(JSON.parse(searchParams.get('queryFilter') ?? '')).toEqual(
      queryFilter
    );
    expect(searchParams.get('currentPage')).toBe('1');
    expect(searchParams.get('search')).toBe('orders');
  });

  it('writes no advanced search for a filter with no conditions', () => {
    const search = getExploreClearQueryFilterSearchParams(
      { queryFilter: '{"query":{}}' },
      { query: undefined }
    );

    expect(new URLSearchParams(search).has('queryFilter')).toBe(false);
  });
});

describe('parseExploreQueryFilterParam', () => {
  it('reads the Elasticsearch filter Explore writes', () => {
    const queryFilter = { query: { bool: { must: [{ term: { a: 'b' } }] } } };

    expect(parseExploreQueryFilterParam(JSON.stringify(queryFilter))).toEqual({
      queryFilter,
    });
  });

  it('reads the builder tree older links carry', () => {
    const tree = { id: 'root', type: 'group', children1: {} };

    expect(parseExploreQueryFilterParam(JSON.stringify(tree))).toEqual({
      tree,
    });
  });

  it.each([
    ['no value', undefined],
    ['a value that is not JSON', '{not json'],
    ['JSON that is neither', '{"some":"value"}'],
    ['a filter with no query', '{"query":null}'],
    ['a filter with an empty query', '{"query":{}}'],
    ['a list of values', ['{"query":{"term":{"a":"b"}}}']],
  ])('reads nothing from %s', (_name, value) => {
    expect(parseExploreQueryFilterParam(value)).toEqual({});
  });
});

describe('buildTreeCountQueryFilter', () => {
  const base = {
    query: { bool: { must: [{ term: { serviceType: 'bigquery' } }] } },
  };

  it('keeps the hierarchy filter and scopes a root to its childEntities', () => {
    const result = buildTreeCountQueryFilter({
      baseQueryFilter: base,
      isRoot: true,
      childEntities: ['table', 'tableColumn'],
    });
    const must = result.query.bool.must;

    expect(must[0]).toEqual({ term: { serviceType: 'bigquery' } });
    expect(must[1]).toEqual({
      bool: {
        should: [
          { term: { 'entityType.keyword': 'table' } },
          { term: { 'entityType.keyword': 'tablecolumn' } },
        ],
      },
    });
  });

  it('does not add the childEntities scope for a non-root node', () => {
    const result = buildTreeCountQueryFilter({
      baseQueryFilter: base,
      isRoot: false,
      childEntities: ['table', 'tableColumn'],
    });

    expect(result.query.bool.must).toEqual([
      { term: { serviceType: 'bigquery' } },
    ]);
  });

  it('merges the active quick filter so counts reflect entity-type/tier/owner', () => {
    const quickFilter = JSON.stringify({
      query: {
        bool: {
          must: [
            { bool: { should: [{ term: { 'entityType.keyword': 'table' } }] } },
          ],
        },
      },
    });
    const result = buildTreeCountQueryFilter({
      baseQueryFilter: base,
      isRoot: false,
      childEntities: [],
      activeQuickFilter: quickFilter,
    });

    expect(result.query.bool.must).toEqual([
      { term: { serviceType: 'bigquery' } },
      { bool: { should: [{ term: { 'entityType.keyword': 'table' } }] } },
    ]);
  });
});

describe('isEntityTypeBucketSelected', () => {
  it('allows every bucket when nothing is selected', () => {
    expect(isEntityTypeBucketSelected('table', [])).toBe(true);
    expect(isEntityTypeBucketSelected('tableColumn', [])).toBe(true);
  });

  it('hides Columns when only Table is selected', () => {
    expect(isEntityTypeBucketSelected('table', ['table'])).toBe(true);
    expect(isEntityTypeBucketSelected('tableColumn', ['table'])).toBe(false);
  });

  it('shows both when Table and Column are selected', () => {
    const selected = ['table', 'tablecolumn'];

    expect(isEntityTypeBucketSelected('table', selected)).toBe(true);
    expect(isEntityTypeBucketSelected('tableColumn', selected)).toBe(true);
  });

  it('matches case-insensitively (camelCase bucket vs lowercase selection)', () => {
    expect(isEntityTypeBucketSelected('tableColumn', ['tablecolumn'])).toBe(
      true
    );
    expect(isEntityTypeBucketSelected('storedProcedure', ['table'])).toBe(
      false
    );
  });
});

describe('getDisabledExploreTreeKeys', () => {
  it('disables nothing when no entity type is selected', () => {
    expect(getDisabledExploreTreeKeys(treeNodes, []).size).toBe(0);
  });

  it('disables every category except Database when Table is selected', () => {
    const disabled = getDisabledExploreTreeKeys(treeNodes, [EntityType.TABLE]);

    expect(disabled.has(DATABASE_KEY)).toBe(false);
    expect(disabled.has(DASHBOARD_KEY)).toBe(true);
    expect(disabled.has(PIPELINE_KEY)).toBe(true);
    expect(disabled.has(GOVERNANCE_KEY)).toBe(true);
  });

  it('keeps the Database category enabled for a nested asset type like Column', () => {
    const disabled = getDisabledExploreTreeKeys(treeNodes, [
      EntityType.TABLE_COLUMN,
    ]);

    expect(disabled.has(DATABASE_KEY)).toBe(false);
    expect(disabled.has(DASHBOARD_KEY)).toBe(true);
  });

  it('enables every category that holds any selected type (multi-select)', () => {
    const disabled = getDisabledExploreTreeKeys(treeNodes, [
      EntityType.TABLE,
      EntityType.DASHBOARD,
    ]);

    expect(disabled.has(DATABASE_KEY)).toBe(false);
    expect(disabled.has(DASHBOARD_KEY)).toBe(false);
    expect(disabled.has(PIPELINE_KEY)).toBe(true);
    expect(disabled.has(GOVERNANCE_KEY)).toBe(true);
  });

  it('disables all categories when the selected type belongs to none of them', () => {
    const disabled = getDisabledExploreTreeKeys(treeNodes, ['nonExistentType']);

    expect(disabled.size).toBe(treeNodes.length);
  });

  it('matches entity types case-insensitively (e.g. aggregated tablecolumn vs enum tableColumn)', () => {
    const disabled = getDisabledExploreTreeKeys(treeNodes, ['tablecolumn']);

    expect(disabled.has(DATABASE_KEY)).toBe(false);
    expect(disabled.has(DASHBOARD_KEY)).toBe(true);
  });

  it('treats a category with no childEntities as disabled under any selection', () => {
    const nodes = [
      { key: 'empty_root', title: 'Empty', data: { isRoot: true } },
    ] as ExploreTreeNode[];

    expect(
      getDisabledExploreTreeKeys(nodes, [EntityType.TABLE]).has('empty_root')
    ).toBe(true);
  });

  it('disables empty roots only when directional service filtering is active', () => {
    const nodes = [
      {
        ...treeNodes[0],
        totalCount: 4,
      },
      {
        ...treeNodes[1],
        totalCount: 0,
      },
    ];

    expect(getDisabledExploreTreeKeys(nodes, []).size).toBe(0);

    const disabled = getDisabledExploreTreeKeys(nodes, [], {
      disableEmptyRoots: true,
    });

    expect(disabled.has(DATABASE_KEY)).toBe(false);
    expect(disabled.has(DASHBOARD_KEY)).toBe(true);
  });
});

describe('hasServiceDrillDownFilter', () => {
  it('detects service type and service filters in quick filters', () => {
    const serviceTypeFilter = JSON.stringify({
      query: {
        bool: {
          must: [{ bool: { should: [{ term: { serviceType: 'BigQuery' } }] } }],
        },
      },
    });
    const serviceFilter = JSON.stringify({
      query: {
        bool: {
          must: [
            {
              bool: {
                should: [
                  {
                    term: {
                      'service.displayName.keyword': 'bigquery',
                    },
                  },
                ],
              },
            },
          ],
        },
      },
    });

    expect(hasServiceDrillDownFilter(serviceTypeFilter)).toBe(true);
    expect(hasServiceDrillDownFilter(serviceFilter)).toBe(true);
  });

  it('detects service browse paths and ignores non-directional filters', () => {
    const tierFilter = JSON.stringify({
      query: {
        bool: {
          must: [
            { bool: { should: [{ term: { 'tier.tagFQN': 'Tier.Tier1' } }] } },
          ],
        },
      },
    });
    const browsePath = JSON.stringify([
      {
        key: 'service.displayName.keyword',
        label: 'service.displayName.keyword',
        value: [{ key: 'bigquery', label: 'bigquery' }],
      },
    ]);

    expect(hasServiceDrillDownFilter(tierFilter)).toBe(false);
    expect(hasServiceDrillDownFilter(undefined, browsePath)).toBe(true);
  });

  it('detects service filters from an additional query filter object', () => {
    const queryFilter = {
      query: {
        bool: {
          must: [
            {
              bool: {
                should: [
                  {
                    term: {
                      serviceType: 'BigQuery',
                    },
                  },
                ],
              },
            },
          ],
        },
      },
    };

    expect(hasServiceDrillDownFilter(undefined, undefined, queryFilter)).toBe(
      true
    );
  });

  it('does not inspect nested term keys inside a term value object', () => {
    const queryFilter = {
      query: {
        bool: {
          must: [
            {
              term: {
                customField: {
                  term: {
                    serviceType: 'BigQuery',
                  },
                },
              },
            },
          ],
        },
      },
    };

    expect(hasServiceDrillDownFilter(undefined, undefined, queryFilter)).toBe(
      false
    );
  });
});

const browseFields: ExploreQuickFilterField[] = [
  {
    key: 'entityType',
    label: 'Databases',
    value: [
      { key: 'table', label: 'table' },
      { key: 'tableColumn', label: 'tableColumn' },
    ],
  },
  {
    key: 'serviceType',
    label: 'serviceType',
    value: [{ key: 'Redshift', label: 'Redshift' }],
  },
  {
    key: 'service.displayName.keyword',
    label: 'service.displayName.keyword',
    value: [{ key: 'redshift prod', label: 'redshift prod' }],
  },
  {
    key: 'database.displayName',
    label: 'database.displayName',
    value: [{ key: 'dev', label: 'dev' }],
  },
];

describe('parseBrowsePathFields', () => {
  it('returns an empty array for undefined, empty, or invalid JSON', () => {
    expect(parseBrowsePathFields(undefined)).toEqual([]);
    expect(parseBrowsePathFields('')).toEqual([]);
    expect(parseBrowsePathFields('not-json')).toEqual([]);
    expect(parseBrowsePathFields('{"a":1}')).toEqual([]);
  });

  it('round-trips a serialized browse path', () => {
    expect(parseBrowsePathFields(JSON.stringify(browseFields))).toEqual(
      browseFields
    );
  });

  it('drops malformed elements from a crafted browsePath param', () => {
    expect(parseBrowsePathFields('[1,2,3]')).toEqual([]);
    expect(parseBrowsePathFields('[{}]')).toEqual([]);
    expect(parseBrowsePathFields('[null]')).toEqual([]);
    expect(
      parseBrowsePathFields('[{"key":"serviceType","value":"not-an-array"}]')
    ).toEqual([]);
  });

  it('drops a field whose value array has elements without a string key', () => {
    expect(
      parseBrowsePathFields('[{"key":"serviceType","value":[null]}]')
    ).toEqual([]);
    expect(
      parseBrowsePathFields('[{"key":"serviceType","value":[{}]}]')
    ).toEqual([]);
    expect(
      parseBrowsePathFields('[{"key":"serviceType","value":[{"key":1}]}]')
    ).toEqual([]);
  });

  it('keeps well-formed fields while dropping garbage siblings', () => {
    const valid = {
      key: 'serviceType',
      label: 'serviceType',
      value: [{ key: 'Mysql', label: 'Mysql' }],
    };
    const noValue = { key: 'entityType' };

    expect(
      parseBrowsePathFields(JSON.stringify([valid, 42, {}, noValue]))
    ).toEqual([valid, noValue]);
  });
});

describe('getBrowsePathQueryFilter', () => {
  it('returns undefined for an empty path', () => {
    expect(getBrowsePathQueryFilter([])).toBeUndefined();
  });

  it('builds an AND of per-level should terms', () => {
    const filter = getBrowsePathQueryFilter(browseFields);
    const must = filter?.query?.bool?.must as Array<{
      bool: { should: Array<{ term: Record<string, string> }> };
    }>;

    expect(must).toHaveLength(4);
    expect(must[1].bool.should).toEqual([
      { term: { serviceType: 'Redshift' } },
    ]);
    expect(must[2].bool.should).toEqual([
      { term: { 'service.displayName.keyword': 'redshift prod' } },
    ]);
  });

  it('keeps existing lowercase semantics for the category entityType level', () => {
    const filter = getBrowsePathQueryFilter([browseFields[0]]);
    const must = filter?.query?.bool?.must as Array<{
      bool: { should: Array<{ term: Record<string, string> }> };
    }>;

    expect(must[0].bool.should).toEqual([
      { term: { 'entityType.keyword': 'table' } },
      { term: { 'entityType.keyword': 'tablecolumn' } },
    ]);
  });
});

describe('truncateBrowsePath', () => {
  it('removes the given level and everything after it', () => {
    const result = truncateBrowsePath(
      browseFields,
      'service.displayName.keyword'
    );

    expect(result.map((field) => field.key)).toEqual([
      'entityType',
      'serviceType',
    ]);
  });

  it('removing the first level clears the whole path', () => {
    expect(truncateBrowsePath(browseFields, 'entityType')).toEqual([]);
  });

  it('returns the path unchanged when the level is not present', () => {
    expect(truncateBrowsePath(browseFields, 'unknown.key')).toEqual(
      browseFields
    );
  });
});

describe('getBrowsePathQueryFilter — OR within a field, AND across fields', () => {
  it('two tiers in one field become one must clause with two should terms (Tier1 OR Tier2)', () => {
    const filter = getBrowsePathQueryFilter([
      {
        key: 'tier.tagFQN',
        label: 'tier.tagFQN',
        value: [
          { key: 'Tier.Tier1', label: 'Tier.Tier1' },
          { key: 'Tier.Tier2', label: 'Tier.Tier2' },
        ],
      },
    ]);
    const must = filter?.query?.bool?.must as Array<{
      bool: { should: Array<{ term: Record<string, string> }> };
    }>;

    expect(must).toHaveLength(1);
    expect(must[0].bool.should).toEqual([
      { term: { 'tier.tagFQN': 'Tier.Tier1' } },
      { term: { 'tier.tagFQN': 'Tier.Tier2' } },
    ]);
  });

  it('values across two fields become two must clauses (tier AND tag)', () => {
    const filter = getBrowsePathQueryFilter([
      {
        key: 'tier.tagFQN',
        label: 'tier.tagFQN',
        value: [
          { key: 'Tier.Tier1', label: 'Tier.Tier1' },
          { key: 'Tier.Tier2', label: 'Tier.Tier2' },
        ],
      },
      {
        key: 'tags.tagFQN',
        label: 'tags.tagFQN',
        value: [{ key: 'PII.Sensitive', label: 'PII.Sensitive' }],
      },
    ]);
    const must = filter?.query?.bool?.must as Array<{
      bool: { should: Array<{ term: Record<string, string> }> };
    }>;

    expect(must).toHaveLength(2);
    expect(must[0].bool.should).toHaveLength(2);
    expect(must[1].bool.should).toEqual([
      { term: { 'tags.tagFQN': 'PII.Sensitive' } },
    ]);
  });

  it('fields without values contribute no must clause', () => {
    const filter = getBrowsePathQueryFilter([
      { key: 'tier.tagFQN', label: 'tier.tagFQN', value: [] },
      {
        key: 'tags.tagFQN',
        label: 'tags.tagFQN',
        value: [{ key: 'PII.Sensitive', label: 'PII.Sensitive' }],
      },
    ]);
    const must = filter?.query?.bool?.must as unknown[];

    expect(must).toHaveLength(1);
  });
});

describe('getCanonicalEntityType', () => {
  it('resolves lowercase aggregation keys to the EntityType enum casing', () => {
    expect(getCanonicalEntityType('tablecolumn')).toBe('tableColumn');
    expect(getCanonicalEntityType('storedprocedure')).toBe('storedProcedure');
    expect(getCanonicalEntityType('table')).toBe('table');
  });

  it('passes through unknown values unchanged', () => {
    expect(getCanonicalEntityType('somethingElse')).toBe('somethingElse');
  });
});

describe('findTreeNodeKeyByBrowsePath', () => {
  const serviceField: ExploreQuickFilterField = {
    key: 'serviceType',
    label: 'serviceType',
    value: [{ key: 'Mysql', label: 'Mysql' }],
  };
  const nodes = [
    {
      key: 'db_root',
      title: 'Databases',
      data: {
        isRoot: true,
        childEntities: [EntityType.TABLE, EntityType.TABLE_COLUMN],
      },
      children: [
        {
          key: 'svc_mysql',
          title: 'mysql',
          data: { filterField: [serviceField] },
        },
      ],
    },
  ] as unknown as ExploreTreeNode[];

  it('matches a category root by its childEntities set', () => {
    const key = findTreeNodeKeyByBrowsePath(nodes, [
      {
        key: 'entityType',
        label: 'Databases',
        value: [
          { key: 'table', label: 'table' },
          { key: 'tableColumn', label: 'tableColumn' },
        ],
      },
    ]);

    expect(key).toBe('db_root');
  });

  it('matches a nested node by its filter-field signature', () => {
    expect(findTreeNodeKeyByBrowsePath(nodes, [serviceField])).toBe(
      'svc_mysql'
    );
  });

  it('returns null when no loaded node corresponds to the path', () => {
    expect(
      findTreeNodeKeyByBrowsePath(nodes, [
        {
          key: 'serviceType',
          label: 'serviceType',
          value: [{ key: 'Redshift', label: 'Redshift' }],
        },
      ])
    ).toBeNull();
  });

  it('returns null for an empty path', () => {
    expect(findTreeNodeKeyByBrowsePath(nodes, [])).toBeNull();
  });
});

describe('getBrowsePathAncestorKeys', () => {
  const serviceType = field('serviceType', 'postgres');
  const service = field('service.displayName.keyword', 'mns_db');
  const database = field('database.displayName', 'postgres');
  const schema = field('databaseSchema.displayName', 'ppg');
  const nodes = [
    {
      key: 'db_root',
      title: 'Databases',
      data: { isRoot: true, childEntities: [EntityType.TABLE] },
      children: [
        {
          key: 'svc_type',
          data: { filterField: [serviceType] },
          children: [
            {
              key: 'svc',
              data: { filterField: [serviceType, service] },
              children: [
                {
                  key: 'db',
                  data: { filterField: [serviceType, service, database] },
                },
              ],
            },
            {
              key: 'other_svc',
              data: {
                filterField: [
                  serviceType,
                  field('service.displayName.keyword', 'other'),
                ],
              },
            },
          ],
        },
      ],
    },
  ] as unknown as ExploreTreeNode[];

  it('returns the loaded ancestors of the browsed node, not the node itself', () => {
    expect(
      getBrowsePathAncestorKeys(nodes, [serviceType, service, database])
    ).toEqual(['svc_type', 'svc']);
  });

  it('includes only the category roots that hold matches for the path', () => {
    const roots = [
      { key: 'db_root', totalCount: 0, data: { isRoot: true } },
      { key: 'dashboard_root', totalCount: 4, data: { isRoot: true } },
      { key: 'pipeline_root', data: { isRoot: true } },
    ] as unknown as ExploreTreeNode[];

    expect(
      getBrowsePathAncestorKeys(roots, [field('serviceType', 'superset')], {
        rootCountsMatchPath: true,
      })
    ).toEqual(['dashboard_root']);
  });

  it('ignores category roots while their counts belong to an earlier path', () => {
    const roots = [
      { key: 'db_root', totalCount: 9, data: { isRoot: true } },
      { key: 'dashboard_root', totalCount: 4, data: { isRoot: true } },
    ] as unknown as ExploreTreeNode[];

    expect(
      getBrowsePathAncestorKeys(roots, [field('serviceType', 'superset')])
    ).toEqual([]);
  });

  it('returns only the loaded levels of a deeper path', () => {
    expect(
      getBrowsePathAncestorKeys(nodes, [serviceType, service, database, schema])
    ).toEqual(['svc_type', 'svc', 'db']);
  });

  it('returns nothing for an empty or category path', () => {
    expect(getBrowsePathAncestorKeys(nodes, [])).toEqual([]);
    expect(
      getBrowsePathAncestorKeys(nodes, [field('entityType', 'table')])
    ).toEqual([]);
  });
});

describe('refreshRootCounts', () => {
  const serviceField: ExploreQuickFilterField = {
    key: 'serviceType',
    label: 'serviceType',
    value: [{ key: 'BigQuery', label: 'BigQuery' }],
  };
  const buildTree = () =>
    [
      {
        key: 'database_root',
        title: 'Databases',
        data: {
          isRoot: true,
          childEntities: [EntityType.TABLE, EntityType.TABLE_COLUMN],
        },
        children: [
          {
            key: 'service-uuid',
            title: 'BigQuery',
            count: 1687,
            data: { filterField: [serviceField] },
            children: [
              {
                key: 'tables-uuid',
                title: 'Tables',
                count: 24,
                isLeaf: true,
                data: { filterField: [serviceField] },
              },
            ],
          },
        ],
      },
      {
        key: 'governance_root',
        title: 'Governance',
        data: {
          isRoot: true,
          childEntities: [EntityType.TAG, EntityType.GLOSSARY_TERM],
        },
        children: [
          {
            key: EntityType.GLOSSARY_TERM,
            title: 'Glossaries',
            isLeaf: true,
            data: { entityType: EntityType.GLOSSARY_TERM, isStatic: true },
          },
          {
            key: EntityType.TAG,
            title: 'Tags',
            isLeaf: true,
            data: { entityType: EntityType.TAG, isStatic: true },
          },
        ],
      },
    ] as unknown as ExploreTreeNode[];

  it('recomputes the root totalCount from the childEntities buckets', () => {
    const result = refreshRootCounts(buildTree(), [
      { key: 'table', doc_count: 5 },
      { key: 'glossaryTerm', doc_count: 9 },
    ]);

    expect(result[0].totalCount).toBe(5);
    expect(result[1].totalCount).toBe(9);
  });

  it('preserves lazily-loaded hierarchical children, their counts and subtree', () => {
    const result = refreshRootCounts(buildTree(), [
      { key: 'table', doc_count: 5 },
    ]);
    const serviceNode = result[0].children?.[0];

    expect(serviceNode?.key).toBe('service-uuid');
    expect(serviceNode?.count).toBe(1687);
    expect(serviceNode?.children?.[0].key).toBe('tables-uuid');
    expect(serviceNode?.children?.[0].count).toBe(24);
  });

  it('refreshes static governance leaves, defaulting to 0 when absent', () => {
    const result = refreshRootCounts(buildTree(), [
      { key: 'glossaryTerm', doc_count: 9 },
    ]);
    const [glossaries, tags] = result[1].children ?? [];

    expect(glossaries.count).toBe(9);
    expect(tags.count).toBe(0);
  });

  it('does not mutate the input nodes', () => {
    const tree = buildTree();
    refreshRootCounts(tree, [{ key: 'table', doc_count: 5 }]);

    expect(tree[0].totalCount).toBeUndefined();
  });
});

describe('reconcilePresentRoots', () => {
  const liveDatabases = {
    key: 'Database',
    title: 'Databases',
    data: { isRoot: true, childEntities: [EntityType.TABLE] },
    children: [{ key: 'service-uuid', title: 'mysql', count: 12 }],
  } as unknown as ExploreTreeNode;
  const staticDatabases = {
    key: 'Database',
    title: 'Databases',
    data: { isRoot: true, childEntities: [EntityType.TABLE] },
  } as unknown as ExploreTreeNode;
  const staticDashboards = {
    key: 'Dashboard',
    title: 'Dashboards',
    data: { isRoot: true, childEntities: [EntityType.DASHBOARD] },
  } as unknown as ExploreTreeNode;

  it('reuses the live root so its expanded children survive', () => {
    const result = reconcilePresentRoots([staticDatabases], [liveDatabases]);

    expect(result[0]).toBe(liveDatabases);
    expect(result[0].children?.[0].key).toBe('service-uuid');
  });

  it('re-adds a present root that is no longer in the live tree', () => {
    // Databases is the only live root, but the presence set now also has
    // Dashboards — it must come back rather than stay dropped.
    const result = reconcilePresentRoots(
      [staticDatabases, staticDashboards],
      [liveDatabases]
    );

    expect(result.map((node) => node.key)).toEqual(['Database', 'Dashboard']);
    expect(result[0]).toBe(liveDatabases);
    expect(result[1]).toBe(staticDashboards);
  });
});

describe('findActiveSearchIndex', () => {
  const tabsInTabOrder = (
    indexes: ExploreSearchIndex[]
  ): Record<ExploreSearchIndex, TabsInfoData> =>
    indexes.reduce(
      (acc, index) => ({ ...acc, [index]: {} as TabsInfoData }),
      {} as Record<ExploreSearchIndex, TabsInfoData>
    );

  it('prefers the top relevance-ranked hit over the largest bucket', () => {
    const counts = {
      [SearchIndex.DASHBOARD]: 4,
      [SearchIndex.CHART]: 1,
    } as SearchHitCounts;

    const result = findActiveSearchIndex(
      counts,
      tabsInTabOrder([SearchIndex.DASHBOARD, SearchIndex.CHART]),
      SearchIndex.CHART
    );

    expect(result).toBe(SearchIndex.CHART);
  });

  it('falls back to the index with the most hits', () => {
    const counts = {
      [SearchIndex.DASHBOARD]: 1,
      [SearchIndex.CHART]: 4,
    } as SearchHitCounts;

    const result = findActiveSearchIndex(
      counts,
      tabsInTabOrder([SearchIndex.DASHBOARD, SearchIndex.CHART])
    );

    expect(result).toBe(SearchIndex.CHART);
  });

  it('keeps the original tab order when counts tie', () => {
    const counts = {
      [SearchIndex.DASHBOARD]: 2,
      [SearchIndex.CHART]: 2,
    } as SearchHitCounts;

    const result = findActiveSearchIndex(
      counts,
      tabsInTabOrder([SearchIndex.DASHBOARD, SearchIndex.CHART])
    );

    expect(result).toBe(SearchIndex.DASHBOARD);
  });

  it('returns null when no tab has any hits', () => {
    const counts = {
      [SearchIndex.DASHBOARD]: 0,
      [SearchIndex.CHART]: 0,
    } as SearchHitCounts;

    const result = findActiveSearchIndex(
      counts,
      tabsInTabOrder([SearchIndex.DASHBOARD, SearchIndex.CHART])
    );

    expect(result).toBeNull();
  });
});

describe('isSelectionWithinBrowsePath', () => {
  const serviceType = field('serviceType', 'BigQuery');
  const service = field('service.name.keyword', 'bigquery');
  const database = field('database.displayName.keyword', 'modified-leaf');
  const schema = field('databaseSchema.displayName.keyword', 'Bronze');
  const entityType = field('entityType', 'table');
  const schemaPath = [serviceType, service, database, schema];

  const tree = [
    {
      key: 'database_root',
      data: { isRoot: true, childEntities: [EntityType.TABLE] },
      children: [
        {
          key: 'schema-node',
          data: { filterField: schemaPath },
          children: [
            {
              key: 'tables-leaf',
              isLeaf: true,
              data: { filterField: [...schemaPath, entityType] },
            },
          ],
        },
      ],
    },
  ] as unknown as ExploreTreeNode[];

  it('matches when the selected node is the browsed node itself', () => {
    expect(isSelectionWithinBrowsePath(tree, ['schema-node'], schemaPath)).toBe(
      true
    );
  });

  it('matches an entity-type leaf whose parent levels are the browse path', () => {
    expect(isSelectionWithinBrowsePath(tree, ['tables-leaf'], schemaPath)).toBe(
      true
    );
  });

  it('does not match after a chip removal shortens the path', () => {
    expect(
      isSelectionWithinBrowsePath(
        tree,
        ['schema-node'],
        [serviceType, service, database]
      )
    ).toBe(false);
  });

  it('returns false for an empty selection or empty path', () => {
    expect(isSelectionWithinBrowsePath(tree, [], schemaPath)).toBe(false);
    expect(isSelectionWithinBrowsePath(tree, ['schema-node'], [])).toBe(false);
  });

  it('returns false when the selected key is not in the tree', () => {
    expect(isSelectionWithinBrowsePath(tree, ['missing'], schemaPath)).toBe(
      false
    );
  });

  it('matches a selected category root by its entity-type set', () => {
    expect(
      isSelectionWithinBrowsePath(
        tree,
        ['database_root'],
        [field('entityType', EntityType.TABLE)]
      )
    ).toBe(true);
  });

  it('does not match a category root whose entity types differ', () => {
    expect(
      isSelectionWithinBrowsePath(
        tree,
        ['database_root'],
        [field('entityType', EntityType.DASHBOARD)]
      )
    ).toBe(false);
  });
});
