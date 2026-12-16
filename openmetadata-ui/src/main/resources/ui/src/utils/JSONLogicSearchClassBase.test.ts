/*
 *  Copyright 2024 Collate.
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
  ImmutableTree,
  OldJsonTree,
  Utils as QbUtils,
} from '@react-awesome-query-builder/ui';
import { SearchOutputType } from '../components/Explore/AdvanceSearchProvider/AdvanceSearchProvider.interface';
import { PAGE_SIZE_BASE } from '../constants/constants';
import { EntityReferenceFields } from '../enums/AdvancedSearch.enum';
import { SearchIndex } from '../enums/search.enum';
import { getEntityLifecycleStages } from '../rest/metadataTypeAPI';
import { getAggregateFieldOptions } from '../rest/miscAPI';
import { searchQuery } from '../rest/searchAPI';
import advancedSearchClassBase from './AdvancedSearchClassBase';
import { JSONLogicSearchClassBase } from './JSONLogicSearchClassBase';
import { formatQuery } from './queryBuilder/formatters';
import { generateUUID } from './StringUtils';

// Define extended widget interface for testing widget properties
interface ExtendedWidget {
  jsonLogic?: (...args: unknown[]) => unknown;
  jsonLogicImport?: (...args: unknown[]) => unknown;
  showSearch?: boolean;
  showCheckboxes?: boolean;
  useAsyncSearch?: boolean;
  useLoadMore?: boolean;
  customProps?: {
    popupClassName?: string;
  };
}

jest.mock('../rest/miscAPI', () => ({
  getAggregateFieldOptions: jest.fn().mockImplementation(() =>
    Promise.resolve({
      data: {},
    })
  ),
}));

jest.mock('./AdvancedSearchUtils', () => ({
  getTierOptions: jest.fn().mockResolvedValue([]),
}));

jest.mock('../rest/searchAPI', () => ({
  searchQuery: jest.fn(),
}));

const mockSearchQuery = searchQuery as jest.Mock;

describe('JSONLogicSearchClassBase', () => {
  let jsonLogicSearchClassBase: JSONLogicSearchClassBase;

  beforeEach(() => {
    jsonLogicSearchClassBase = new JSONLogicSearchClassBase();
  });

  describe('updatedBy field', () => {
    it('should use the user name as the option value and display name as the label', async () => {
      jest.useFakeTimers();
      const autocomplete = advancedSearchClassBase.autocomplete as jest.Mock;
      const mockedAutocomplete = autocomplete.getMockImplementation();
      autocomplete.mockImplementation(
        jest.requireActual('./AdvancedSearchClassBase').default.autocomplete
      );
      (getAggregateFieldOptions as jest.Mock).mockResolvedValueOnce({
        data: {
          aggregations: {
            'sterms#displayName.keyword': {
              buckets: [
                {
                  key: 'aaron johnson',
                  doc_count: 1,
                  'top_hits#top': {
                    hits: {
                      hits: [
                        {
                          _source: {
                            displayName: 'aaron johnson',
                            name: 'aaron_johnson0',
                          },
                        },
                      ],
                    },
                  },
                },
              ],
            },
          },
        },
      });

      const field = jsonLogicSearchClassBase.mapFields[
        EntityReferenceFields.UPDATED_BY
      ] as { fieldSettings: { asyncFetch: (q: string) => Promise<unknown> } };
      const result = field.fieldSettings.asyncFetch('aaron');
      jest.runAllTimers();

      await expect(result).resolves.toEqual({
        values: [{ title: 'aaron johnson', value: 'aaron_johnson0' }],
        hasMore: false,
      });

      autocomplete.mockImplementation(mockedAutocomplete);
      jest.useRealTimers();
    });
  });

  describe('configOperators', () => {
    it('should include sqlOp property for regexp operator', () => {
      const regexpOperator = jsonLogicSearchClassBase.configOperators.regexp;

      expect(regexpOperator).toBeDefined();
      expect(regexpOperator.sqlOp).toBe('REGEXP');
      expect(regexpOperator.elasticSearchQueryType).toBe('regexp');
      expect(regexpOperator.valueSources).toEqual(['value']);
    });

    it('should have correct configuration for like operator', () => {
      const likeOperator = jsonLogicSearchClassBase.configOperators.like;

      expect(likeOperator).toBeDefined();
      expect(likeOperator.elasticSearchQueryType).toBe('wildcard');
    });

    it('should have custom operators for reviewers and owners', () => {
      const isReviewerOperator =
        jsonLogicSearchClassBase.configOperators.isReviewer;
      const isOwnerOperator = jsonLogicSearchClassBase.configOperators.isOwner;

      expect(isReviewerOperator).toBeDefined();
      expect(isReviewerOperator.jsonLogic).toBe('isReviewer');
      expect(isReviewerOperator.sqlOp).toBe('IS REVIEWER');
      expect(isReviewerOperator.cardinality).toBe(0);

      expect(isOwnerOperator).toBeDefined();
      expect(isOwnerOperator.jsonLogic).toBe('isOwner');
      expect(isOwnerOperator.sqlOp).toBe('IS OWNER');
      expect(isOwnerOperator.cardinality).toBe(0);
    });

    it('should have array operators for multiselect fields', () => {
      const arrayContains =
        jsonLogicSearchClassBase.configOperators.array_contains;
      const arrayNotContains =
        jsonLogicSearchClassBase.configOperators.array_not_contains;

      expect(arrayContains).toBeDefined();
      expect(arrayContains.jsonLogic).toBe('contains');
      expect(arrayContains.cardinality).toBe(1);
      expect(arrayContains.valueTypes).toEqual(['multiselect', 'select']);

      expect(arrayNotContains).toBeDefined();
      expect(arrayNotContains.reversedOp).toBe('array_contains');
      expect(arrayNotContains.valueTypes).toEqual(['multiselect', 'select']);
    });

    it('should have proper labels for operators', () => {
      const {
        equal,
        not_equal,
        select_equals,
        select_not_equals,
        is_null,
        is_not_null,
      } = jsonLogicSearchClassBase.configOperators;

      expect(equal.label).toContain('label.is');
      expect(not_equal.label).toContain('label.is-not');
      expect(select_equals.label).toContain('label.is');
      expect(select_not_equals.label).toContain('label.is-not');
      expect(is_null.label).toContain('label.is-not-set');
      expect(is_not_null.label).toContain('label.is-set');
    });
  });

  describe('configWidgets', () => {
    it('should have date widget with proper jsonLogic configuration', () => {
      const dateWidget = jsonLogicSearchClassBase.configWidgets.date;

      expect(dateWidget).toBeDefined();
      expect((dateWidget as ExtendedWidget).jsonLogic).toBeDefined();
      expect((dateWidget as ExtendedWidget).jsonLogicImport).toBeDefined();

      // Test jsonLogic function (converts to timestamp)
      expect((dateWidget as ExtendedWidget).jsonLogic).toBeDefined();

      const mockDate = '2024-01-01T00:00:00Z';
      // Mock the context with utils.moment
      const mockContext = {
        utils: {
          moment: {
            utc: (val: string) => ({
              valueOf: () => new Date(val).getTime(),
            }),
          },
        },
      };
      const result = (
        (dateWidget as ExtendedWidget).jsonLogic as NonNullable<
          ExtendedWidget['jsonLogic']
        >
      ).call(mockContext, mockDate);

      expect(typeof result).toBe('number');
      expect(result).toBeGreaterThan(0);

      // jsonLogicImport must hand back the widget's own value format. The date
      // widget is a native `<input type="date">`, which renders its value
      // verbatim and blanks anything that is not `YYYY-MM-DD` — an ISO
      // datetime came back from the API as an empty field.
      expect((dateWidget as ExtendedWidget).jsonLogicImport).toBeDefined();

      const timestamp = 1704067200000; // 2024-01-01T00:00:00Z
      const mockContext2 = {
        utils: {
          moment: {
            utc: (val: number) => ({
              format: (fmt: string) =>
                fmt === 'YYYY-MM-DD'
                  ? new Date(val).toISOString().slice(0, 10)
                  : new Date(val).toISOString(),
              toISOString: () => new Date(val).toISOString(),
            }),
          },
        },
      };
      const result2 = (
        (dateWidget as ExtendedWidget).jsonLogicImport as NonNullable<
          ExtendedWidget['jsonLogicImport']
        >
      ).call(mockContext2, timestamp);

      expect(result2).toBe('2024-01-01');
      expect(result2).not.toMatch(/T\d{2}:\d{2}/);
    });

    it('should have multiselect widget with proper configuration', () => {
      const multiselectWidget =
        jsonLogicSearchClassBase.configWidgets.multiselect;

      expect((multiselectWidget as ExtendedWidget).showSearch).toBe(true);
      expect((multiselectWidget as ExtendedWidget).showCheckboxes).toBe(true);
      expect((multiselectWidget as ExtendedWidget).useAsyncSearch).toBe(true);
      expect((multiselectWidget as ExtendedWidget).useLoadMore).toBe(false);
      expect(
        (multiselectWidget as ExtendedWidget).customProps?.popupClassName
      ).toBe('w-max-600');
    });

    it('should have select widget with proper configuration', () => {
      const selectWidget = jsonLogicSearchClassBase.configWidgets.select;

      expect((selectWidget as ExtendedWidget).showSearch).toBe(true);
      expect((selectWidget as ExtendedWidget).showCheckboxes).toBe(true);
      expect((selectWidget as ExtendedWidget).useAsyncSearch).toBe(true);
      expect((selectWidget as ExtendedWidget).useLoadMore).toBe(false);
      expect((selectWidget as ExtendedWidget).customProps?.popupClassName).toBe(
        'w-max-600'
      );
    });
  });

  describe('configTypes', () => {
    it('should have multiselect type with array operators', () => {
      const multiselectType = jsonLogicSearchClassBase.configTypes.multiselect;

      expect(multiselectType.widgets.multiselect.operators).toContain(
        'array_contains'
      );
      expect(multiselectType.widgets.multiselect.operators).toContain(
        'array_not_contains'
      );
      expect(multiselectType.widgets.text.operators).toEqual([
        'like',
        'not_like',
        'regexp',
      ]);
      expect(multiselectType.valueSources).toEqual(['value']);
    });

    it('should have select type with array operators', () => {
      const selectType = jsonLogicSearchClassBase.configTypes.select;

      expect(selectType.widgets.select.operators).toContain('array_contains');
      expect(selectType.widgets.select.operators).toContain(
        'array_not_contains'
      );
      expect(selectType.widgets.text.operators).toEqual([
        'like',
        'not_like',
        'regexp',
      ]);
      expect(selectType.valueSources).toEqual(['value']);
    });

    it('should have text and date types with proper valueSources', () => {
      const textType = jsonLogicSearchClassBase.configTypes.text;
      const dateType = jsonLogicSearchClassBase.configTypes.date;

      expect(textType.valueSources).toEqual(['value']);
      expect(dateType.valueSources).toEqual(['value']);
    });
  });

  // Tier only exists on a serialized entity as a `Tier.*` entry in the `tags`
  // list — there is no `tier` property — so a governance rule keyed on
  // `{"var":"tier"}` resolves to null under `RuleEngine.apply` and silently never
  // matches. The export pipeline therefore rewrites the Tier group variable to
  // `tags` on save (the entity `tags` list the rule can actually evaluate), while
  // the Tier field keeps its `tier` key so a saved Tags rule is still routed to
  // the Tags field on load.
  describe('Tier field exports a server-evaluable rule', () => {
    const buildTierRuleTree = (
      tierFQN: string,
      operator = 'array_contains'
    ): OldJsonTree => {
      const group = generateUUID();
      const rule = generateUUID();

      return {
        id: generateUUID(),
        type: 'group',
        properties: { conjunction: 'AND', not: false },
        children1: {
          [group]: {
            type: 'rule_group',
            id: group,
            properties: {
              conjunction: 'AND',
              not: false,
              mode: 'some',
              field: EntityReferenceFields.TIER,
              fieldSrc: 'field',
            },
            children1: {
              [rule]: {
                type: 'rule',
                id: rule,
                properties: {
                  field: `${EntityReferenceFields.TIER}.tagFQN`,
                  operator,
                  value: [[tierFQN]],
                  valueSrc: ['value'],
                  valueType: ['multiselect'],
                  fieldSrc: 'field',
                },
              },
            },
          },
        },
      };
    };

    const exportTierRule = (tierFQN: string) => {
      const config = jsonLogicSearchClassBase.getQbConfigs([SearchIndex.TABLE]);
      const tree = QbUtils.checkTree(
        QbUtils.loadTree(buildTierRuleTree(tierFQN)),
        config
      );

      return formatQuery(tree, config, SearchOutputType.JSONLogic).value;
    };

    it('keeps the Tier field on the `tier` key without a `tags` alias (a `fieldName` alias would hijack saved Tags rules on import)', () => {
      const tierField = jsonLogicSearchClassBase.mapFields[
        EntityReferenceFields.TIER
      ] as { fieldName?: string; type: string };

      expect(tierField.type).toBe('!group');
      expect(tierField.fieldName).toBeUndefined();
    });

    it('saves a "Tier is Tier1" rule against the tags list the server can evaluate', () => {
      expect(exportTierRule('Tier.Tier1')).toBe(
        JSON.stringify({
          and: [
            {
              some: [
                { var: 'tags' },
                { contains: [{ var: 'tagFQN' }, ['Tier.Tier1']] },
              ],
            },
          ],
        })
      );
    });

    it('never saves the non-existent "tier" variable a server cannot resolve', () => {
      expect(exportTierRule('Tier.Tier1')).not.toContain('"var":"tier"');
    });
  });

  describe('getQbConfigs', () => {
    it('should return config with proper operators for non-explore page', () => {
      const config = jsonLogicSearchClassBase.getQbConfigs(
        [SearchIndex.TABLE],
        {
          showLabels: false,
        }
      );

      expect(config.operators.equal.label).toContain('label.is');
      expect(config.operators.not_equal.label).toContain('label.is-not');
      expect(config.operators.is_null.label).toContain('label.is-not-set');
      expect(config.operators.is_not_null.label).toContain('label.is-set');
    });

    it('should return config with original labels for explore page', () => {
      const config = jsonLogicSearchClassBase.getQbConfigs(
        [SearchIndex.TABLE],
        {
          showLabels: true,
        }
      );

      // For explore page, labels should be original from base config
      expect(config.settings.showLabels).toBe(true);
    });

    it('should include fields configuration', () => {
      const config = jsonLogicSearchClassBase.getQbConfigs([SearchIndex.TABLE]);

      expect(config.fields).toBeDefined();
      expect(Object.keys(config.fields).length).toBeGreaterThan(0);
    });

    it('should surface column-tag (columns.tags) for TABLE and lock the full field set', () => {
      const config = jsonLogicSearchClassBase.getQbConfigs([SearchIndex.TABLE]);
      const fieldKeys = Object.keys(config.fields);

      expect(fieldKeys).toContain(EntityReferenceFields.COLUMN_TAG);
      expect(fieldKeys).toContain(EntityReferenceFields.TAG);
      expect(fieldKeys).toContain(EntityReferenceFields.DATABASE);

      expect(fieldKeys.sort()).toEqual(
        [
          EntityReferenceFields.SERVICE,
          EntityReferenceFields.OWNERS,
          EntityReferenceFields.DISPLAY_NAME,
          EntityReferenceFields.NAME,
          EntityReferenceFields.DESCRIPTION,
          EntityReferenceFields.TAG,
          EntityReferenceFields.TIER,
          EntityReferenceFields.TAG_CLASSIFICATION,
          EntityReferenceFields.TERM_GLOSSARY,
          EntityReferenceFields.DOMAIN,
          EntityReferenceFields.DATA_PRODUCTS,
          EntityReferenceFields.EXTENSION,
          EntityReferenceFields.UPDATED_AT,
          EntityReferenceFields.UPDATED_BY,
          EntityReferenceFields.VERSION,
          EntityReferenceFields.ENTITY_STATUS,
          EntityReferenceFields.DATABASE,
          EntityReferenceFields.DATABASE_SCHEMA,
          EntityReferenceFields.TABLE_TYPE,
          EntityReferenceFields.TEST_SUITE,
          EntityReferenceFields.COLUMN_TAG,
        ].sort()
      );
    });

    it('should surface column-tag (columns.tags) for DATA_ASSET without leaking table-only fields', () => {
      const config = jsonLogicSearchClassBase.getQbConfigs([
        SearchIndex.DATA_ASSET,
      ]);
      const fieldKeys = Object.keys(config.fields);

      expect(fieldKeys).toContain(EntityReferenceFields.COLUMN_TAG);

      expect(fieldKeys).not.toContain(EntityReferenceFields.DATABASE);
      expect(fieldKeys).not.toContain(EntityReferenceFields.DATABASE_SCHEMA);
      expect(fieldKeys).not.toContain(EntityReferenceFields.TABLE_TYPE);
      expect(fieldKeys).not.toContain(EntityReferenceFields.TEST_SUITE);

      expect(fieldKeys.sort()).toEqual(
        [
          EntityReferenceFields.SERVICE,
          EntityReferenceFields.OWNERS,
          EntityReferenceFields.DISPLAY_NAME,
          EntityReferenceFields.NAME,
          EntityReferenceFields.DESCRIPTION,
          EntityReferenceFields.TAG,
          EntityReferenceFields.TIER,
          EntityReferenceFields.TAG_CLASSIFICATION,
          EntityReferenceFields.TERM_GLOSSARY,
          EntityReferenceFields.DOMAIN,
          EntityReferenceFields.DATA_PRODUCTS,
          EntityReferenceFields.EXTENSION,
          EntityReferenceFields.UPDATED_AT,
          EntityReferenceFields.UPDATED_BY,
          EntityReferenceFields.VERSION,
          EntityReferenceFields.ENTITY_STATUS,
          EntityReferenceFields.COLUMN_TAG,
        ].sort()
      );
    });
  });

  describe('Classification and Glossary fields on rules about the hierarchy itself', () => {
    const fieldKeys = (indices: SearchIndex[]) =>
      Object.keys(
        jsonLogicSearchClassBase.getQueryBuilderFields({
          entitySearchIndex: indices,
        })
      );

    it.each([
      [SearchIndex.GLOSSARY_TERM],
      [SearchIndex.GLOSSARY],
      [SearchIndex.TABLE, SearchIndex.GLOSSARY_TERM],
    ])(
      'does not offer Glossary on %s, where it would read as the parent glossary',
      (...indices) => {
        const keys = fieldKeys(indices);

        expect(keys).not.toContain(EntityReferenceFields.TERM_GLOSSARY);
        expect(keys).toContain(EntityReferenceFields.TAG_CLASSIFICATION);
      }
    );

    it('does not offer Classification on a tag rule, where it would read as the parent classification', () => {
      const keys = fieldKeys([SearchIndex.TAG]);

      expect(keys).not.toContain(EntityReferenceFields.TAG_CLASSIFICATION);
      expect(keys).toContain(EntityReferenceFields.TERM_GLOSSARY);
    });

    it.each([
      [SearchIndex.TABLE],
      [SearchIndex.DASHBOARD],
      [SearchIndex.TOPIC],
    ])('offers both on %s', (index) => {
      const keys = fieldKeys([index]);

      expect(keys).toContain(EntityReferenceFields.TAG_CLASSIFICATION);
      expect(keys).toContain(EntityReferenceFields.TERM_GLOSSARY);
    });
  });

  describe('getEntitySpecificQueryBuilderFields - column tag gating', () => {
    it('should NOT include column-tag for non-column-bearing indices', () => {
      [
        SearchIndex.GLOSSARY_TERM,
        SearchIndex.PIPELINE,
        SearchIndex.DASHBOARD,
        SearchIndex.TOPIC,
        SearchIndex.KNOWLEDGE_PAGE_INDEX,
      ].forEach((index) => {
        const result =
          jsonLogicSearchClassBase.getEntitySpecificQueryBuilderFields([index]);

        expect(Object.keys(result)).not.toContain(
          EntityReferenceFields.COLUMN_TAG
        );
      });
    });

    it('should not leak column-tag into the common config used by semantic-rule fields', () => {
      const commonConfig = jsonLogicSearchClassBase.getCommonConfig();

      expect(Object.keys(commonConfig)).not.toContain(
        EntityReferenceFields.COLUMN_TAG
      );
    });

    it('lets a status rule ask whether a stage is set', () => {
      const config = jsonLogicSearchClassBase.getCommonConfig([
        SearchIndex.TABLE,
      ]);
      const field = config[EntityReferenceFields.ENTITY_STATUS];

      expect('operators' in field ? field.operators : []).toEqual(
        expect.arrayContaining(['is_null', 'is_not_null'])
      );
    });

    it.each(['Superseded', 'Invalidated'])(
      'does not offer %s when filtering tables',
      async (status) => {
        const config = jsonLogicSearchClassBase.getCommonConfig([
          SearchIndex.TABLE,
        ]);
        const field = config[EntityReferenceFields.ENTITY_STATUS];
        if (!('fieldSettings' in field)) {
          throw new Error('Status must be a selectable field');
        }
        const settings = field.fieldSettings;
        const fetch =
          settings && 'asyncFetch' in settings
            ? settings.asyncFetch
            : undefined;
        if (typeof fetch !== 'function') {
          throw new Error(
            'Status options must resolve through lifecycle discovery'
          );
        }

        await expect(fetch('', 0)).resolves.toMatchObject({
          values: expect.arrayContaining([
            expect.objectContaining({ value: 'Approved' }),
          ]),
        });
        await expect(fetch(status, 0)).resolves.toMatchObject({ values: [] });
      }
    );
  });

  describe('getNegativeQueryForNotContainsReverserOperation', () => {
    it('should lift negation out of some for array_not_contains (contains shape)', () => {
      const logic = {
        some: [
          { var: 'tags' },
          { '!': { contains: [{ var: 'tagFQN' }, ['Tag1']] } },
        ],
      };

      const result =
        jsonLogicSearchClassBase.getNegativeQueryForNotContainsReverserOperation(
          logic
        );

      expect(result).toEqual({
        '!': {
          some: [{ var: 'tags' }, { contains: [{ var: 'tagFQN' }, ['Tag1']] }],
        },
      });
    });

    it('should lift negation out of some for select_not_any_in (in shape)', () => {
      const logic = {
        some: [
          { var: 'dataProducts' },
          {
            '!': {
              in: [{ var: 'fullyQualifiedName' }, ['TestDataProduct']],
            },
          },
        ],
      };

      const result =
        jsonLogicSearchClassBase.getNegativeQueryForNotContainsReverserOperation(
          logic
        );

      expect(result).toEqual({
        '!': {
          some: [
            { var: 'dataProducts' },
            { in: [{ var: 'fullyQualifiedName' }, ['TestDataProduct']] },
          ],
        },
      });
    });

    it('should handle and-combined rules where one uses select_not_any_in', () => {
      const logic = {
        and: [
          { '==': [{ var: 'name' }, 'foo'] },
          {
            some: [
              { var: 'dataProducts' },
              {
                '!': {
                  in: [{ var: 'fullyQualifiedName' }, ['TestDataProduct']],
                },
              },
            ],
          },
        ],
      };

      const result =
        jsonLogicSearchClassBase.getNegativeQueryForNotContainsReverserOperation(
          logic
        );

      expect(result).toEqual({
        and: [
          { '==': [{ var: 'name' }, 'foo'] },
          {
            '!': {
              some: [
                { var: 'dataProducts' },
                { in: [{ var: 'fullyQualifiedName' }, ['TestDataProduct']] },
              ],
            },
          },
        ],
      });
    });

    it('should leave unrelated logic unchanged', () => {
      const logic = { '==': [{ var: 'status' }, 'active'] };

      const result =
        jsonLogicSearchClassBase.getNegativeQueryForNotContainsReverserOperation(
          logic
        );

      expect(result).toEqual(logic);
    });

    it('should lift negation out of some for is_null (Is Not Set) on a group field', () => {
      const logic = {
        some: [
          { var: 'owners' },
          { '==': [{ var: 'fullyQualifiedName' }, null] },
        ],
      };

      const result =
        jsonLogicSearchClassBase.getNegativeQueryForNotContainsReverserOperation(
          logic
        );

      expect(result).toEqual({
        '!': {
          some: [
            { var: 'owners' },
            { '!=': [{ var: 'fullyQualifiedName' }, null] },
          ],
        },
      });
    });

    it('should handle and-combined rules where one uses is_null on a group field', () => {
      const logic = {
        and: [
          { '==': [{ var: 'name' }, 'foo'] },
          {
            some: [
              { var: 'domain' },
              { '==': [{ var: 'fullyQualifiedName' }, null] },
            ],
          },
        ],
      };

      const result =
        jsonLogicSearchClassBase.getNegativeQueryForNotContainsReverserOperation(
          logic
        );

      expect(result).toEqual({
        and: [
          { '==': [{ var: 'name' }, 'foo'] },
          {
            '!': {
              some: [
                { var: 'domain' },
                { '!=': [{ var: 'fullyQualifiedName' }, null] },
              ],
            },
          },
        ],
      });
    });

    it('should not alter a "some" whose condition compares to a non-null value', () => {
      const logic = {
        some: [
          { var: 'owners' },
          { '==': [{ var: 'fullyQualifiedName' }, 'x'] },
        ],
      };

      const result =
        jsonLogicSearchClassBase.getNegativeQueryForNotContainsReverserOperation(
          logic
        );

      expect(result).toEqual(logic);
    });
  });

  describe('mainWidgetProps', () => {
    it('should have correct main widget properties', () => {
      const props = jsonLogicSearchClassBase.mainWidgetProps;

      expect(props.fullWidth).toBe(true);
      // The canvas draws the Value column's own label, so the widget no longer
      // carries a "Criteria:" prefix of its own.
      expect(props.valueLabel).toContain('label.value');
    });
  });
});

jest.mock('../rest/metadataTypeAPI', () => ({
  getEntityLifecycleStages: jest.fn(),
}));

beforeEach(() => {
  (
    getEntityLifecycleStages as jest.MockedFunction<
      typeof getEntityLifecycleStages
    >
  ).mockResolvedValue({
    stages: ['Approved', 'In Review', 'Superseded', 'Invalidated'],
    entityTypes: [
      {
        entityType: 'table',
        stages: ['Approved', 'In Review'],
        transitions: [],
        stageWorkflows: [],
      },
      {
        entityType: 'contextMemory',
        stages: ['Approved', 'Superseded', 'Invalidated'],
        transitions: [],
        stageWorkflows: [],
      },
    ],
  });
});

describe('Tags value options', () => {
  const tagOptionsFor = (fieldKey: EntityReferenceFields) => {
    // RAQB's `FieldOrGroup` union does not narrow to a group by key.
    const field = new JSONLogicSearchClassBase().getMapFields()[
      fieldKey
    ] as unknown as {
      subfields: {
        tagFQN: { fieldSettings: { asyncFetch: (search: string) => unknown } };
      };
    };

    return field.subfields.tagFQN.fieldSettings.asyncFetch(
      'Sensitive'
    ) as Promise<{
      values: Array<{ title: string; value: string }>;
    }>;
  };

  beforeEach(() => {
    mockSearchQuery.mockReset();
    mockSearchQuery.mockResolvedValue({
      hits: {
        total: { value: 2 },
        hits: [
          {
            _source: { name: 'Sensitive', fullyQualifiedName: 'PII.Sensitive' },
          },
          {
            _source: {
              name: 'Sensitive',
              fullyQualifiedName: 'Confidential.Sensitive',
            },
          },
        ],
      },
    });
  });

  it.each([EntityReferenceFields.TAG, EntityReferenceFields.COLUMN_TAG])(
    'labels same-named %s options by their FQN so they can be told apart',
    async (fieldKey) => {
      const { values } = await tagOptionsFor(fieldKey);

      expect(values).toEqual([
        { value: 'PII.Sensitive', title: 'PII.Sensitive' },
        { value: 'Confidential.Sensitive', title: 'Confidential.Sensitive' },
      ]);
    }
  );
});

describe('searchAutocomplete paging', () => {
  const responseWith = (names: string[], total: number) => ({
    hits: {
      total: { value: total },
      hits: names.map((name) => ({
        _source: { fullyQualifiedName: name, name },
      })),
    },
  });

  const createAutocomplete = () => {
    const autocomplete = new JSONLogicSearchClassBase().searchAutocomplete({
      searchIndex: SearchIndex.TABLE,
      fieldName: 'fullyQualifiedName',
      fieldLabel: 'name',
    });
    if (!autocomplete) {
      throw new Error('searchAutocomplete must provide a fetch function');
    }

    return autocomplete;
  };

  beforeEach(() => {
    mockSearchQuery.mockReset();
  });

  it('reports more results while the total is past the first page', async () => {
    mockSearchQuery.mockResolvedValue(
      responseWith(['orders', 'vessel'], PAGE_SIZE_BASE + 5)
    );

    const result = await createAutocomplete()('');

    expect(mockSearchQuery).toHaveBeenCalledWith(
      expect.objectContaining({ pageNumber: 1, pageSize: PAGE_SIZE_BASE })
    );
    expect(result).toEqual({
      values: [
        { value: 'orders', title: 'orders' },
        { value: 'vessel', title: 'vessel' },
      ],
      hasMore: true,
    });
  });

  it('turns the offset into the next page number and stops at the total', async () => {
    mockSearchQuery.mockResolvedValue(
      responseWith(['vessel'], PAGE_SIZE_BASE + 1)
    );

    const result = await createAutocomplete()('ves', PAGE_SIZE_BASE);

    expect(mockSearchQuery).toHaveBeenCalledWith(
      expect.objectContaining({ query: 'ves', pageNumber: 2 })
    );
    expect(result).toEqual({
      values: [{ value: 'vessel', title: 'vessel' }],
      hasMore: false,
    });
  });
});

describe('provider field for glossary terms', () => {
  const automationProposal = {
    and: [
      { '==': [{ var: 'provider' }, 'automation'] },
      { '!=': [{ var: 'entityStatus' }, 'Approved'] },
    ],
  };

  it('offers the three providers a glossary term can have', () => {
    const fields = new JSONLogicSearchClassBase().getQbConfigs([
      SearchIndex.GLOSSARY_TERM,
    ]).fields;

    expect(
      Object.keys(
        (
          fields[EntityReferenceFields.PROVIDER] as {
            fieldSettings: { listValues: Record<string, string> };
          }
        ).fieldSettings.listValues
      )
    ).toEqual(['user', 'system', 'automation']);
  });

  it('keeps an automation proposal rule through a load and a save', () => {
    const config = new JSONLogicSearchClassBase().getQbConfigs([
      SearchIndex.GLOSSARY_TERM,
    ]);
    const tree = QbUtils.loadFromJsonLogic(
      automationProposal,
      config
    ) as ImmutableTree;

    expect(QbUtils.jsonLogicFormat(tree, config).logic).toEqual(
      automationProposal
    );
  });
});
