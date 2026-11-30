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
import { Config, ConfigContext } from '@react-awesome-query-builder/core';
import { AxiosHeaders } from 'axios';
import { SearchOutputType } from '../components/Explore/AdvanceSearchProvider/AdvanceSearchProvider.interface';
import {
  MULTISELECT_FIELD_OPERATORS,
  NUMBER_FIELD_OPERATORS,
  TEXT_FIELD_OPERATORS,
} from '../constants/AdvancedSearch.constants';
import { EntityFields } from '../enums/AdvancedSearch.enum';
import { SearchIndex } from '../enums/search.enum';
import { getEntityLifecycleStages } from '../rest/metadataTypeAPI';
import { CustomPropertySummary } from '../rest/metadataTypeAPI.interface';
import { getAggregateFieldOptions } from '../rest/miscAPI';
import { AdvancedSearchClassBase } from './AdvancedSearchClassBase';
import { getEntityName } from './EntityNameUtils';
jest.mock('../rest/miscAPI', () => ({
  getAggregateFieldOptions: jest.fn().mockImplementation(() =>
    Promise.resolve({
      data: {},
    })
  ),
}));

const mockGetAggregateFieldOptions =
  getAggregateFieldOptions as jest.MockedFunction<
    typeof getAggregateFieldOptions
  >;

jest.mock('./JSONLogicSearchClassBase', () => ({
  getQueryBuilderFields: jest.fn(),
}));

jest.mock('./EntityNameUtils', () => ({
  getEntityName: jest.fn(),
}));

jest.mock('./AdvancedSearchPureUtils', () => ({}));

describe('autocomplete request ordering', () => {
  type AggregateResponse = Awaited<ReturnType<typeof getAggregateFieldOptions>>;

  const deferredResponse = () => {
    let resolve!: (response: AggregateResponse) => void;
    let reject!: (error: Error) => void;
    const promise = new Promise<AggregateResponse>(
      (resolvePromise, rejectPromise) => {
        resolve = resolvePromise;
        reject = rejectPromise;
      }
    );

    return { promise, resolve, reject };
  };

  const responseFor = (value: string): AggregateResponse => ({
    data: {
      hits: { total: { value: 1 }, hits: [] },
      aggregations: {
        [`sterms#${EntityFields.NAME_KEYWORD}`]: {
          buckets: [{ key: value, doc_count: 1 }],
        },
      },
    },
    status: 200,
    statusText: 'OK',
    headers: {},
    config: { headers: new AxiosHeaders() },
  });

  beforeEach(() => {
    jest.useFakeTimers();
    mockGetAggregateFieldOptions.mockReset();
  });

  afterEach(() => {
    jest.useRealTimers();
  });

  it.each(['older first', 'newer first', 'older fails', 'newer fails'])(
    'keeps each response associated with its search when %s',
    async (order) => {
      const older = deferredResponse();
      const newer = deferredResponse();
      mockGetAggregateFieldOptions
        .mockReturnValueOnce(older.promise)
        .mockReturnValueOnce(newer.promise);
      const search = new AdvancedSearchClassBase().autocomplete({
        searchIndex: SearchIndex.TABLE,
        entityField: EntityFields.NAME_KEYWORD,
      });
      if (!search) {
        throw new Error('Autocomplete must provide an async fetch function');
      }

      const olderResult = search('old');
      jest.advanceTimersByTime(300);
      const newerResult = search('new');
      jest.advanceTimersByTime(300);

      if (order === 'older first') {
        older.resolve(responseFor('old'));
      } else if (order === 'older fails') {
        older.reject(new Error('Older request failed'));
      } else if (order === 'newer fails') {
        newer.reject(new Error('Newer request failed'));
      } else {
        newer.resolve(responseFor('new'));
      }
      await Promise.resolve();
      await Promise.resolve();
      newer.resolve(responseFor('new'));
      older.resolve(responseFor('old'));

      await expect(olderResult).resolves.toEqual({
        values: order === 'older fails' ? [] : [{ value: 'old', title: 'old' }],
        hasMore: false,
      });
      await expect(newerResult).resolves.toEqual({
        values: order === 'newer fails' ? [] : [{ value: 'new', title: 'new' }],
        hasMore: false,
      });
    }
  );
});

describe('AdvancedSearchClassBase', () => {
  let advancedSearchClassBase: AdvancedSearchClassBase;

  beforeEach(() => {
    advancedSearchClassBase = new AdvancedSearchClassBase();
  });

  it.each(['Superseded', 'Invalidated'])(
    'does not offer %s when filtering tables',
    async (status) => {
      const config = advancedSearchClassBase.getCommonConfig({
        entitySearchIndex: [SearchIndex.TABLE],
      });
      const field = config[EntityFields.ENTITY_STATUS];
      if (!('fieldSettings' in field)) {
        throw new Error('Status must be a selectable field');
      }
      const settings = field.fieldSettings;
      const fetch =
        settings && 'asyncFetch' in settings ? settings.asyncFetch : undefined;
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

  it('getCommonConfig function should return expected fields', () => {
    const result = advancedSearchClassBase.getCommonConfig({});

    expect(Object.keys(result)).toEqual([
      EntityFields.DISPLAY_NAME_KEYWORD,
      EntityFields.NAME_KEYWORD,
      'deleted',
      EntityFields.OWNERS,
      EntityFields.DOMAINS,
      EntityFields.DATA_PRODUCT,
      'serviceType',
      EntityFields.TAG,
      EntityFields.GLOSSARY_TERMS,
      EntityFields.CERTIFICATION,
      EntityFields.TIER,
      'extension',
      'description',
      'descriptionStatus',
      EntityFields.ENTITY_TYPE_KEYWORD,
      'descriptionSources.Suggested',
      'tags.labelType',
      'tier.labelType',
      'createdBy',
      EntityFields.ENTITY_STATUS,
    ]);
  });
});

describe('autocomplete', () => {
  type AggregateResponse = Awaited<ReturnType<typeof getAggregateFieldOptions>>;

  const responseFor = (name: string): AggregateResponse => ({
    data: {
      hits: { total: { value: 1 }, hits: [] },
      aggregations: {
        'sterms#name.keyword': { buckets: [{ key: name, doc_count: 1 }] },
      },
    },
    status: 200,
    statusText: 'OK',
    headers: {},
    config: { headers: new AxiosHeaders() },
  });

  const deferredResponse = () => {
    let resolve!: (response: AggregateResponse) => void;
    let reject!: (error: Error) => void;
    const promise = new Promise<AggregateResponse>((res, rej) => {
      resolve = res;
      reject = rej;
    });

    return { promise, resolve, reject };
  };

  const createAutocomplete = () => {
    const autocomplete = new AdvancedSearchClassBase().autocomplete({
      searchIndex: SearchIndex.TABLE,
      entityField: EntityFields.NAME_KEYWORD,
    });
    if (!autocomplete) {
      throw new Error('Autocomplete must provide a fetch function');
    }

    return autocomplete;
  };

  beforeEach(() => {
    jest.useFakeTimers();
    mockGetAggregateFieldOptions.mockReset();
  });

  afterEach(() => {
    jest.clearAllTimers();
    jest.useRealTimers();
  });

  it('settles superseded searches while debouncing the latest request', async () => {
    mockGetAggregateFieldOptions.mockResolvedValue(responseFor('table'));
    const autocomplete = createAutocomplete();
    const previous = autocomplete('ta');
    const latest = autocomplete('table');

    await expect(previous).resolves.toEqual({ values: [], hasMore: false });

    await jest.advanceTimersByTimeAsync(300);

    await expect(latest).resolves.toEqual({
      values: [{ value: 'table', title: 'table' }],
      hasMore: false,
    });
    expect(getAggregateFieldOptions).toHaveBeenCalledTimes(1);
  });

  it('cancels only debounced searches while an earlier request is in flight', async () => {
    const earlierResponse = deferredResponse();
    mockGetAggregateFieldOptions
      .mockReturnValueOnce(earlierResponse.promise)
      .mockResolvedValueOnce(responseFor('table'));
    const autocomplete = createAutocomplete();
    const earlier = autocomplete('old');
    await jest.advanceTimersByTimeAsync(300);
    const superseded = autocomplete('ta');
    await jest.advanceTimersByTimeAsync(150);
    const latest = autocomplete('table');

    await expect(superseded).resolves.toEqual({ values: [], hasMore: false });

    earlierResponse.resolve(responseFor('old'));

    await expect(earlier).resolves.toEqual({
      values: [{ value: 'old', title: 'old' }],
      hasMore: false,
    });

    await jest.advanceTimersByTimeAsync(300);

    await expect(latest).resolves.toEqual({
      values: [{ value: 'table', title: 'table' }],
      hasMore: false,
    });
    expect(getAggregateFieldOptions).toHaveBeenCalledTimes(2);
  });

  it('does not clear a newer search when an earlier request fails', async () => {
    const previousResponse = deferredResponse();
    mockGetAggregateFieldOptions
      .mockReturnValueOnce(previousResponse.promise)
      .mockResolvedValueOnce(responseFor('table'));
    const autocomplete = createAutocomplete();
    const previous = autocomplete('');
    await jest.advanceTimersByTimeAsync(300);
    const latest = autocomplete('table');
    previousResponse.reject(new Error('Earlier request failed'));
    await jest.advanceTimersByTimeAsync(300);

    await expect(previous).resolves.toEqual({ values: [], hasMore: false });
    await expect(latest).resolves.toEqual({
      values: [{ value: 'table', title: 'table' }],
      hasMore: false,
    });
  });

  it('returns empty options when the current request fails', async () => {
    mockGetAggregateFieldOptions.mockRejectedValue(new Error('Search failed'));
    const result = createAutocomplete()('table');
    await jest.advanceTimersByTimeAsync(300);

    await expect(result).resolves.toEqual({ values: [], hasMore: false });
  });
});

describe('getEntitySpecificQueryBuilderFields', () => {
  let advancedSearchClassBase: AdvancedSearchClassBase;

  beforeEach(() => {
    advancedSearchClassBase = new AdvancedSearchClassBase();
  });

  it('should return data contract specific fields', () => {
    const result = advancedSearchClassBase.getEntitySpecificQueryBuilderFields([
      SearchIndex.DATA_CONTRACT,
    ]);

    expect(Object.keys(result)).toEqual([
      EntityFields.DATA_CONTRACT_ENTITY_TYPE,
      EntityFields.DATA_CONTRACT_ENTITY_FQN,
      EntityFields.DATA_CONTRACT_LATEST_RESULT_STATUS,
      EntityFields.REVIEWERS,
    ]);
  });

  it('should return table specific fields', () => {
    const result = advancedSearchClassBase.getEntitySpecificQueryBuilderFields([
      SearchIndex.TABLE,
    ]);

    expect(Object.keys(result)).toEqual([
      EntityFields.DATABASE,
      EntityFields.DATABASE_SCHEMA,
      EntityFields.TABLE_TYPE,
      EntityFields.COLUMN_DESCRIPTION_STATUS,
    ]);
  });

  it('should return pipeline specific fields', () => {
    const result = advancedSearchClassBase.getEntitySpecificQueryBuilderFields([
      SearchIndex.PIPELINE,
    ]);

    expect(Object.keys(result)).toEqual([EntityFields.TASK]);
  });

  it('should return dashboard specific fields', () => {
    const result = advancedSearchClassBase.getEntitySpecificQueryBuilderFields([
      SearchIndex.DASHBOARD,
    ]);

    expect(Object.keys(result)).toEqual([
      EntityFields.DATA_MODEL,
      EntityFields.CHART,
      EntityFields.PROJECT,
    ]);
  });

  it('should return topic specific fields', () => {
    const result = advancedSearchClassBase.getEntitySpecificQueryBuilderFields([
      SearchIndex.TOPIC,
    ]);

    expect(Object.keys(result)).toEqual([EntityFields.SCHEMA_FIELD]);
  });

  it('should return mlModel specific fields', () => {
    const result = advancedSearchClassBase.getEntitySpecificQueryBuilderFields([
      SearchIndex.MLMODEL,
    ]);

    expect(Object.keys(result)).toEqual([EntityFields.FEATURE]);
  });

  it('should return container specific fields', () => {
    const result = advancedSearchClassBase.getEntitySpecificQueryBuilderFields([
      SearchIndex.CONTAINER,
    ]);

    expect(Object.keys(result)).toEqual([EntityFields.CONTAINER_COLUMN]);
  });

  it('should return searchIndex specific fields', () => {
    const result = advancedSearchClassBase.getEntitySpecificQueryBuilderFields([
      SearchIndex.SEARCH_INDEX,
    ]);

    expect(Object.keys(result)).toEqual([EntityFields.FIELD]);
  });

  it('should return dataModel specific fields', () => {
    const result = advancedSearchClassBase.getEntitySpecificQueryBuilderFields([
      SearchIndex.DASHBOARD_DATA_MODEL,
    ]);

    expect(Object.keys(result)).toEqual([
      EntityFields.DATA_MODEL_TYPE,
      EntityFields.PROJECT,
    ]);
  });

  it('should return apiEndpoint specific fields', () => {
    const result = advancedSearchClassBase.getEntitySpecificQueryBuilderFields([
      SearchIndex.API_ENDPOINT,
    ]);

    expect(Object.keys(result)).toEqual([
      EntityFields.API_COLLECTION,
      EntityFields.REQUEST_SCHEMA_FIELD,
      EntityFields.RESPONSE_SCHEMA_FIELD,
    ]);
  });

  it('should return glossary specific fields', () => {
    const result = advancedSearchClassBase.getEntitySpecificQueryBuilderFields([
      SearchIndex.GLOSSARY_TERM,
    ]);

    expect(Object.keys(result)).toEqual([EntityFields.GLOSSARY]);
  });

  it('should return databaseSchema specific fields', () => {
    const result = advancedSearchClassBase.getEntitySpecificQueryBuilderFields([
      SearchIndex.DATABASE_SCHEMA,
    ]);

    expect(Object.keys(result)).toEqual([EntityFields.DATABASE]);
  });

  it('should return empty fields for multiple indices with no common fields', () => {
    const result = advancedSearchClassBase.getEntitySpecificQueryBuilderFields([
      SearchIndex.TABLE,
      SearchIndex.PIPELINE,
    ]);

    expect(Object.keys(result)).toEqual([]);
  });

  it('should return combined fields for multiple indices with common fields', () => {
    const result = advancedSearchClassBase.getEntitySpecificQueryBuilderFields([
      SearchIndex.TABLE,
      SearchIndex.DATABASE_SCHEMA,
    ]);

    expect(Object.keys(result)).toEqual([EntityFields.DATABASE]);
  });

  it('should return empty object for unknown index', () => {
    const result = advancedSearchClassBase.getEntitySpecificQueryBuilderFields([
      'UNKNOWN_INDEX' as SearchIndex,
    ]);

    expect(Object.keys(result)).toEqual([]);
  });
});

describe('elasticSearchFormatValue function', () => {
  let advancedSearchClassBase: AdvancedSearchClassBase;

  beforeEach(() => {
    advancedSearchClassBase = new AdvancedSearchClassBase();
  });

  it('should format regexp operator correctly without nested regexp object', () => {
    const textWidget = advancedSearchClassBase.configWidgets.text;
    const formatValue = textWidget.elasticSearchFormatValue;

    expect(formatValue).toBeDefined();

    const mockContext = { utils: {}, W: {}, O: {} } as ConfigContext;
    const result = (formatValue as NonNullable<typeof formatValue>).call(
      mockContext,
      'text',
      ['test.*pattern'],
      'regexp',
      'testField',
      {} as Config
    );

    expect(result).toEqual({
      testField: { value: 'test.*pattern', case_insensitive: true },
    });
  });

  it('should handle is_null operator correctly', () => {
    const textWidget = advancedSearchClassBase.configWidgets.text;
    const formatValue = textWidget.elasticSearchFormatValue;

    expect(formatValue).toBeDefined();

    const mockContext = { utils: {}, W: {}, O: {} } as ConfigContext;
    const result = (formatValue as NonNullable<typeof formatValue>).call(
      mockContext,
      'text',
      [],
      'is_null',
      'testField',
      {} as Config
    );

    expect(result).toEqual({
      field: 'testField',
    });
  });

  it('should handle is_not_null operator correctly', () => {
    const textWidget = advancedSearchClassBase.configWidgets.text;
    const formatValue = textWidget.elasticSearchFormatValue;

    expect(formatValue).toBeDefined();

    const mockContext = { utils: {}, W: {}, O: {} } as ConfigContext;
    const result = (formatValue as NonNullable<typeof formatValue>).call(
      mockContext,
      'text',
      [],
      'is_not_null',
      'testField',
      {} as Config
    );

    expect(result).toEqual({
      field: 'testField',
    });
  });
});

describe('configOperators', () => {
  let advancedSearchClassBase: AdvancedSearchClassBase;

  beforeEach(() => {
    advancedSearchClassBase = new AdvancedSearchClassBase();
  });

  it('should include sqlOp property for regexp operator', () => {
    const regexpOperator = advancedSearchClassBase.configOperators.regexp;

    expect(regexpOperator).toBeDefined();
    expect(regexpOperator.sqlOp).toBe('REGEXP');
    expect(regexpOperator.elasticSearchQueryType).toBe('regexp');
    expect(regexpOperator.valueSources).toEqual(['value']);
  });

  it('should have correct configuration for like operator', () => {
    const likeOperator = advancedSearchClassBase.configOperators.like;

    expect(likeOperator).toBeDefined();
    expect(likeOperator.elasticSearchQueryType).toBe('wildcard');
  });
});

describe('getCustomPropertiesSubFields', () => {
  let advancedSearchClassBase: AdvancedSearchClassBase;
  const mockGetEntityName = getEntityName as jest.Mock;

  beforeEach(() => {
    advancedSearchClassBase = new AdvancedSearchClassBase();
    jest.clearAllMocks();
  });

  it('should return asyncFetch configuration for enum type custom property with keyword suffix', () => {
    const mockField = {
      name: 'statusField',
      type: 'enum',
      customPropertyConfig: {
        config: {
          values: ['ACTIVE', 'INACTIVE', 'PENDING'],
        },
      },
    };

    const mockLabel = 'Status Field';
    mockGetEntityName.mockReturnValue(mockLabel);

    const result = advancedSearchClassBase.getCustomPropertiesSubFields(
      mockField as CustomPropertySummary,
      SearchOutputType.ElasticSearch
    );

    expect(mockGetEntityName).toHaveBeenCalledWith(mockField);

    expect(result).toEqual({
      subfieldsKey: 'statusField.keyword',
      dataObject: {
        __omPropertyType: 'enum',
        type: 'multiselect',
        label: mockLabel,
        operators: MULTISELECT_FIELD_OPERATORS,
        fieldSettings: {
          asyncFetch: expect.any(Function),
          showSearch: true,
          useAsyncSearch: true,
          useLoadMore: true,
        },
      },
    });
  });

  it('should return correct configuration for entityReference type with displayName.keyword suffix', () => {
    const mockField = {
      name: 'ownerField',
      type: 'entityReference',
    };

    const mockLabel = 'Owner Field';
    mockGetEntityName.mockReturnValue(mockLabel);

    const result = advancedSearchClassBase.getCustomPropertiesSubFields(
      mockField as CustomPropertySummary,
      SearchOutputType.ElasticSearch
    );

    expect(result).toEqual({
      subfieldsKey: 'ownerField.displayName.keyword',
      dataObject: {
        __omPropertyType: 'entityReference',
        type: 'select',
        label: mockLabel,
        fieldSettings: {
          asyncFetch: expect.any(Function),
          useAsyncSearch: true,
        },
      },
    });
  });

  it('should return correct configuration for array<entityReference> type with displayName.keyword suffix', () => {
    const mockField = {
      name: 'ownersField',
      type: 'array<entityReference>',
    };

    const mockLabel = 'Owners Field';
    mockGetEntityName.mockReturnValue(mockLabel);

    const result = advancedSearchClassBase.getCustomPropertiesSubFields(
      mockField as CustomPropertySummary,
      SearchOutputType.ElasticSearch
    );

    expect(result).toEqual({
      subfieldsKey: 'ownersField.displayName.keyword',
      dataObject: {
        __omPropertyType: 'array<entityReference>',
        type: 'select',
        label: mockLabel,
        fieldSettings: {
          asyncFetch: expect.any(Function),
          useAsyncSearch: true,
        },
      },
    });
  });

  it('should return correct configuration for date-cp type with keyword suffix', () => {
    const mockField = {
      name: 'dateField',
      type: 'date-cp',
    };

    const mockLabel = 'Date Field';
    mockGetEntityName.mockReturnValue(mockLabel);

    const result = advancedSearchClassBase.getCustomPropertiesSubFields(
      mockField as CustomPropertySummary,
      SearchOutputType.ElasticSearch
    );

    expect(result).toEqual({
      subfieldsKey: 'dateField.keyword',
      dataObject: {
        __omPropertyType: 'date-cp',
        type: 'date',
        label: mockLabel,
        operators: expect.any(Array),
        fieldSettings: {
          valueFormat: expect.any(String),
          dateFormat: expect.any(String),
        },
      },
    });
  });

  it('should return correct configuration for date-cp type with custom format from customPropertyConfig', () => {
    const mockField = {
      name: 'dateField',
      type: 'date-cp',
      customPropertyConfig: {
        config: 'dd/MM/yyyy',
      },
    };

    const mockLabel = 'Date Field';
    mockGetEntityName.mockReturnValue(mockLabel);

    const result = advancedSearchClassBase.getCustomPropertiesSubFields(
      mockField as CustomPropertySummary,
      SearchOutputType.ElasticSearch
    );

    expect(result).toEqual({
      subfieldsKey: 'dateField.keyword',
      dataObject: {
        __omPropertyType: 'date-cp',
        type: 'date',
        label: mockLabel,
        operators: expect.any(Array),
        fieldSettings: {
          valueFormat: 'DD/MM/YYYY',
          dateFormat: 'DD/MM/YYYY',
        },
      },
    });
  });

  it('should return correct configuration for number type without keyword suffix', () => {
    const mockField = {
      name: 'numberField',
      type: 'number',
    };

    const mockLabel = 'Number Field';
    mockGetEntityName.mockReturnValue(mockLabel);

    const result = advancedSearchClassBase.getCustomPropertiesSubFields(
      mockField as CustomPropertySummary
    );

    expect(result).toEqual({
      subfieldsKey: 'numberField',
      dataObject: {
        __omPropertyType: 'number',
        type: 'number',
        label: mockLabel,
        operators: expect.any(Array),
      },
    });
  });

  it('should return correct configuration for integer type without keyword suffix', () => {
    const mockField = {
      name: 'integerField',
      type: 'integer',
    };

    const mockLabel = 'Integer Field';
    mockGetEntityName.mockReturnValue(mockLabel);

    const result = advancedSearchClassBase.getCustomPropertiesSubFields(
      mockField as CustomPropertySummary
    );

    expect(result).toEqual({
      subfieldsKey: 'integerField',
      dataObject: {
        __omPropertyType: 'integer',
        type: 'number',
        label: mockLabel,
        operators: expect.any(Array),
      },
    });
  });

  it('should return correct configuration for timestamp type without keyword suffix', () => {
    const mockField = {
      name: 'timestampField',
      type: 'timestamp',
    };

    const mockLabel = 'Timestamp Field';
    mockGetEntityName.mockReturnValue(mockLabel);

    const result = advancedSearchClassBase.getCustomPropertiesSubFields(
      mockField as CustomPropertySummary
    );

    expect(result).toEqual({
      subfieldsKey: 'timestampField',
      dataObject: {
        __omPropertyType: 'timestamp',
        type: 'number',
        label: mockLabel,
        operators: expect.any(Array),
      },
    });
  });

  it('should return correct configuration for default text type with keyword suffix', () => {
    const mockField = {
      name: 'textField',
      type: 'string',
    };

    const mockLabel = 'Text Field';
    mockGetEntityName.mockReturnValue(mockLabel);

    const result = advancedSearchClassBase.getCustomPropertiesSubFields(
      mockField as CustomPropertySummary,
      SearchOutputType.ElasticSearch
    );

    expect(result).toEqual({
      subfieldsKey: 'textField.keyword',
      dataObject: {
        __omPropertyType: 'string',
        type: 'text',
        label: mockLabel,
        valueSources: ['value'],
        operators: expect.any(Array),
      },
    });
  });

  it('should return array with start and end subfields for timeInterval type', () => {
    const mockField = {
      name: 'testInterval',
      type: 'timeInterval',
    };
    const mockLabel = 'Test Interval';
    mockGetEntityName.mockReturnValue(mockLabel);

    const result = advancedSearchClassBase.getCustomPropertiesSubFields(
      mockField as CustomPropertySummary
    );

    expect(Array.isArray(result)).toBe(true);

    if (!Array.isArray(result)) {
      return;
    }

    expect(result).toHaveLength(2);

    expect(result[0].subfieldsKey).toBe('testInterval.start');
    expect(result[0].dataObject.type).toBe('number');
    expect(result[0].dataObject.label).toContain('label.start');
    expect(result[0].dataObject.operators).toBe(NUMBER_FIELD_OPERATORS);
    expect(result[0].dataObject.fieldSettings).toEqual({ min: 0 });

    expect(result[1].subfieldsKey).toBe('testInterval.end');
    expect(result[1].dataObject.type).toBe('number');
    expect(result[1].dataObject.label).toContain('label.end');
    expect(result[1].dataObject.operators).toBe(NUMBER_FIELD_OPERATORS);
    expect(result[1].dataObject.fieldSettings).toEqual({ min: 0 });
  });

  it('should return array with subfields for each column in table-cp type', () => {
    const mockField = {
      name: 'testTable',
      type: 'table-cp',
      customPropertyConfig: {
        config: {
          columns: ['Col1', 'Col2', 'Col3'],
        },
      },
    };
    const mockLabel = 'Test Table';
    mockGetEntityName.mockReturnValue(mockLabel);

    const result = advancedSearchClassBase.getCustomPropertiesSubFields(
      mockField as CustomPropertySummary
    );

    expect(Array.isArray(result)).toBe(true);

    if (!Array.isArray(result)) {
      return;
    }

    expect(result).toHaveLength(3);

    expect(result[0].subfieldsKey).toBe('testTable.rows.Col1');
    expect(result[0].dataObject.type).toBe('text');
    expect(result[0].dataObject.label).toContain('Col1');
    expect(result[0].dataObject.operators).toBe(TEXT_FIELD_OPERATORS);
    expect(result[0].dataObject.valueSources).toEqual(['value']);

    expect(result[1].subfieldsKey).toBe('testTable.rows.Col2');
    expect(result[1].dataObject.label).toContain('Col2');

    expect(result[2].subfieldsKey).toBe('testTable.rows.Col3');
    expect(result[2].dataObject.label).toContain('Col3');
  });

  it('should return empty array when table-cp has no columns defined', () => {
    const mockField = {
      name: 'testTable',
      type: 'table-cp',
      customPropertyConfig: {
        config: {
          columns: [],
        },
      },
    };
    const mockLabel = 'Test Table';
    mockGetEntityName.mockReturnValue(mockLabel);

    const result = advancedSearchClassBase.getCustomPropertiesSubFields(
      mockField as CustomPropertySummary
    );

    expect(Array.isArray(result)).toBe(true);
    expect(result).toHaveLength(0);
  });

  it('should return empty array when table-cp has no config', () => {
    const mockField = {
      name: 'testTable',
      type: 'table-cp',
    };
    const mockLabel = 'Test Table';
    mockGetEntityName.mockReturnValue(mockLabel);

    const result = advancedSearchClassBase.getCustomPropertiesSubFields(
      mockField as CustomPropertySummary
    );

    expect(Array.isArray(result)).toBe(true);
    expect(result).toHaveLength(0);
  });

  describe('with searchOutputType parameter', () => {
    describe('EntityReference types', () => {
      it('should use .displayName.keyword for entityReference with ElasticSearch output', () => {
        const mockField = {
          name: 'ownerField',
          type: 'entityReference',
        };
        const mockLabel = 'Owner Field';
        mockGetEntityName.mockReturnValue(mockLabel);

        const result = advancedSearchClassBase.getCustomPropertiesSubFields(
          mockField as CustomPropertySummary,
          SearchOutputType.ElasticSearch
        );

        expect(result).toEqual({
          subfieldsKey: 'ownerField.displayName.keyword',
          dataObject: {
            __omPropertyType: 'entityReference',
            type: 'select',
            label: mockLabel,
            fieldSettings: {
              asyncFetch: expect.any(Function),
              useAsyncSearch: true,
            },
          },
        });
      });

      it('should use .displayName for entityReference with JSONLogic output', () => {
        const mockField = {
          name: 'ownerField',
          type: 'entityReference',
        };
        const mockLabel = 'Owner Field';
        mockGetEntityName.mockReturnValue(mockLabel);

        const result = advancedSearchClassBase.getCustomPropertiesSubFields(
          mockField as CustomPropertySummary,
          SearchOutputType.JSONLogic
        );

        expect(result).toEqual({
          subfieldsKey: 'ownerField.displayName',
          dataObject: {
            __omPropertyType: 'entityReference',
            type: 'select',
            label: mockLabel,
            fieldSettings: {
              asyncFetch: expect.any(Function),
              useAsyncSearch: true,
            },
          },
        });
      });

      it('should use .displayName.keyword for array<entityReference> with ElasticSearch output', () => {
        const mockField = {
          name: 'ownersField',
          type: 'array<entityReference>',
        };
        const mockLabel = 'Owners Field';
        mockGetEntityName.mockReturnValue(mockLabel);

        const result = advancedSearchClassBase.getCustomPropertiesSubFields(
          mockField as CustomPropertySummary,
          SearchOutputType.ElasticSearch
        );

        expect(result).toEqual({
          subfieldsKey: 'ownersField.displayName.keyword',
          dataObject: {
            __omPropertyType: 'array<entityReference>',
            type: 'select',
            label: mockLabel,
            fieldSettings: {
              asyncFetch: expect.any(Function),
              useAsyncSearch: true,
            },
          },
        });
      });

      it('should use .displayName for array<entityReference> with JSONLogic output', () => {
        const mockField = {
          name: 'ownersField',
          type: 'array<entityReference>',
        };
        const mockLabel = 'Owners Field';
        mockGetEntityName.mockReturnValue(mockLabel);

        const result = advancedSearchClassBase.getCustomPropertiesSubFields(
          mockField as CustomPropertySummary,
          SearchOutputType.JSONLogic
        );

        expect(result).toEqual({
          subfieldsKey: 'ownersField.displayName',
          dataObject: {
            __omPropertyType: 'array<entityReference>',
            type: 'select',
            label: mockLabel,
            fieldSettings: {
              asyncFetch: expect.any(Function),
              useAsyncSearch: true,
            },
          },
        });
      });
    });

    describe('String and Enum types', () => {
      it('should use .keyword suffix for string type with ElasticSearch output', () => {
        const mockField = {
          name: 'textField',
          type: 'string',
        };
        const mockLabel = 'Text Field';
        mockGetEntityName.mockReturnValue(mockLabel);

        const result = advancedSearchClassBase.getCustomPropertiesSubFields(
          mockField as CustomPropertySummary,
          SearchOutputType.ElasticSearch
        );

        expect(result).toEqual({
          subfieldsKey: 'textField.keyword',
          dataObject: {
            __omPropertyType: 'string',
            type: 'text',
            label: mockLabel,
            valueSources: ['value'],
            operators: TEXT_FIELD_OPERATORS,
          },
        });
      });

      it('should use base field name for string type with JSONLogic output', () => {
        const mockField = {
          name: 'textField',
          type: 'string',
        };
        const mockLabel = 'Text Field';
        mockGetEntityName.mockReturnValue(mockLabel);

        const result = advancedSearchClassBase.getCustomPropertiesSubFields(
          mockField as CustomPropertySummary,
          SearchOutputType.JSONLogic
        );

        expect(result).toEqual({
          subfieldsKey: 'textField',
          dataObject: {
            __omPropertyType: 'string',
            type: 'text',
            label: mockLabel,
            valueSources: ['value'],
            operators: TEXT_FIELD_OPERATORS,
          },
        });
      });

      it('should use asyncFetch with .keyword suffix for enum type with ElasticSearch output', () => {
        const mockField = {
          name: 'statusField',
          type: 'enum',
          customPropertyConfig: {
            config: {
              values: ['ACTIVE', 'INACTIVE'],
            },
          },
        };
        const mockLabel = 'Status Field';
        mockGetEntityName.mockReturnValue(mockLabel);

        const result = advancedSearchClassBase.getCustomPropertiesSubFields(
          mockField as CustomPropertySummary,
          SearchOutputType.ElasticSearch
        );

        expect(result).toEqual({
          subfieldsKey: 'statusField.keyword',
          dataObject: {
            __omPropertyType: 'enum',
            type: 'multiselect',
            label: mockLabel,
            operators: MULTISELECT_FIELD_OPERATORS,
            fieldSettings: {
              asyncFetch: expect.any(Function),
              showSearch: true,
              useAsyncSearch: true,
              useLoadMore: true,
            },
          },
        });
      });

      it('should use asyncFetch with base field name for enum type with JSONLogic output', () => {
        const mockField = {
          name: 'statusField',
          type: 'enum',
          customPropertyConfig: {
            config: {
              values: ['ACTIVE', 'INACTIVE'],
            },
          },
        };
        const mockLabel = 'Status Field';
        mockGetEntityName.mockReturnValue(mockLabel);

        const result = advancedSearchClassBase.getCustomPropertiesSubFields(
          mockField as CustomPropertySummary,
          SearchOutputType.JSONLogic
        );

        expect(result).toEqual({
          subfieldsKey: 'statusField',
          dataObject: {
            __omPropertyType: 'enum',
            type: 'multiselect',
            label: mockLabel,
            operators: MULTISELECT_FIELD_OPERATORS,
            fieldSettings: {
              asyncFetch: expect.any(Function),
              showSearch: true,
              useAsyncSearch: true,
              useLoadMore: true,
            },
          },
        });
      });
    });

    describe('Numeric types (CP_TYPE_WITHOUT_KEYWORD_FIELD)', () => {
      it('should NOT use .keyword for number type with ElasticSearch output', () => {
        const mockField = {
          name: 'numberField',
          type: 'number',
        };
        const mockLabel = 'Number Field';
        mockGetEntityName.mockReturnValue(mockLabel);

        const result = advancedSearchClassBase.getCustomPropertiesSubFields(
          mockField as CustomPropertySummary,
          SearchOutputType.ElasticSearch
        );

        expect(result).toEqual({
          subfieldsKey: 'numberField',
          dataObject: {
            __omPropertyType: 'number',
            type: 'number',
            label: mockLabel,
            operators: NUMBER_FIELD_OPERATORS,
          },
        });
      });

      it('should use base field name for number type with JSONLogic output', () => {
        const mockField = {
          name: 'numberField',
          type: 'number',
        };
        const mockLabel = 'Number Field';
        mockGetEntityName.mockReturnValue(mockLabel);

        const result = advancedSearchClassBase.getCustomPropertiesSubFields(
          mockField as CustomPropertySummary,
          SearchOutputType.JSONLogic
        );

        expect(result).toEqual({
          subfieldsKey: 'numberField',
          dataObject: {
            __omPropertyType: 'number',
            type: 'number',
            label: mockLabel,
            operators: NUMBER_FIELD_OPERATORS,
          },
        });
      });

      it('should NOT use .keyword for integer type with ElasticSearch output', () => {
        const mockField = {
          name: 'integerField',
          type: 'integer',
        };
        const mockLabel = 'Integer Field';
        mockGetEntityName.mockReturnValue(mockLabel);

        const result = advancedSearchClassBase.getCustomPropertiesSubFields(
          mockField as CustomPropertySummary,
          SearchOutputType.ElasticSearch
        );

        expect(result).toEqual({
          subfieldsKey: 'integerField',
          dataObject: {
            __omPropertyType: 'integer',
            type: 'number',
            label: mockLabel,
            operators: NUMBER_FIELD_OPERATORS,
          },
        });
      });

      it('should use base field name for integer type with JSONLogic output', () => {
        const mockField = {
          name: 'integerField',
          type: 'integer',
        };
        const mockLabel = 'Integer Field';
        mockGetEntityName.mockReturnValue(mockLabel);

        const result = advancedSearchClassBase.getCustomPropertiesSubFields(
          mockField as CustomPropertySummary,
          SearchOutputType.JSONLogic
        );

        expect(result).toEqual({
          subfieldsKey: 'integerField',
          dataObject: {
            __omPropertyType: 'integer',
            type: 'number',
            label: mockLabel,
            operators: NUMBER_FIELD_OPERATORS,
          },
        });
      });

      it('should NOT use .keyword for timestamp type with ElasticSearch output', () => {
        const mockField = {
          name: 'timestampField',
          type: 'timestamp',
        };
        const mockLabel = 'Timestamp Field';
        mockGetEntityName.mockReturnValue(mockLabel);

        const result = advancedSearchClassBase.getCustomPropertiesSubFields(
          mockField as CustomPropertySummary,
          SearchOutputType.ElasticSearch
        );

        expect(result).toEqual({
          subfieldsKey: 'timestampField',
          dataObject: {
            __omPropertyType: 'timestamp',
            type: 'number',
            label: mockLabel,
            operators: NUMBER_FIELD_OPERATORS,
          },
        });
      });

      it('should use base field name for timestamp type with JSONLogic output', () => {
        const mockField = {
          name: 'timestampField',
          type: 'timestamp',
        };
        const mockLabel = 'Timestamp Field';
        mockGetEntityName.mockReturnValue(mockLabel);

        const result = advancedSearchClassBase.getCustomPropertiesSubFields(
          mockField as CustomPropertySummary,
          SearchOutputType.JSONLogic
        );

        expect(result).toEqual({
          subfieldsKey: 'timestampField',
          dataObject: {
            __omPropertyType: 'timestamp',
            type: 'number',
            label: mockLabel,
            operators: NUMBER_FIELD_OPERATORS,
          },
        });
      });
    });

    describe('Date types', () => {
      it('should use .keyword for date-cp type with ElasticSearch output', () => {
        const mockField = {
          name: 'dateField',
          type: 'date-cp',
        };
        const mockLabel = 'Date Field';
        mockGetEntityName.mockReturnValue(mockLabel);

        const result = advancedSearchClassBase.getCustomPropertiesSubFields(
          mockField as CustomPropertySummary,
          SearchOutputType.ElasticSearch
        );

        expect(result).toEqual({
          subfieldsKey: 'dateField.keyword',
          dataObject: {
            __omPropertyType: 'date-cp',
            type: 'date',
            label: mockLabel,
            operators: expect.any(Array),
            fieldSettings: {
              valueFormat: expect.any(String),
              dateFormat: expect.any(String),
            },
          },
        });
      });

      it('should use base field name for date-cp type with JSONLogic output', () => {
        const mockField = {
          name: 'dateField',
          type: 'date-cp',
        };
        const mockLabel = 'Date Field';
        mockGetEntityName.mockReturnValue(mockLabel);

        const result = advancedSearchClassBase.getCustomPropertiesSubFields(
          mockField as CustomPropertySummary,
          SearchOutputType.JSONLogic
        );

        expect(result).toEqual({
          subfieldsKey: 'dateField',
          dataObject: {
            __omPropertyType: 'date-cp',
            type: 'date',
            label: mockLabel,
            operators: expect.any(Array),
            fieldSettings: {
              valueFormat: expect.any(String),
              dateFormat: expect.any(String),
            },
          },
        });
      });
    });

    describe('Backward compatibility - defaults to ElasticSearch', () => {
      it('should default to ElasticSearch behavior (.displayName.keyword) for entityReference when searchOutputType is not provided', () => {
        const mockField = {
          name: 'ownerField',
          type: 'entityReference',
        };
        const mockLabel = 'Owner Field';
        mockGetEntityName.mockReturnValue(mockLabel);

        const result = advancedSearchClassBase.getCustomPropertiesSubFields(
          mockField as CustomPropertySummary
        );

        expect(result).toEqual({
          subfieldsKey: 'ownerField.displayName.keyword',
          dataObject: {
            __omPropertyType: 'entityReference',
            type: 'select',
            label: mockLabel,
            fieldSettings: {
              asyncFetch: expect.any(Function),
              useAsyncSearch: true,
            },
          },
        });
      });

      it('should default to ElasticSearch behavior (.keyword) for string when searchOutputType is not provided', () => {
        const mockField = {
          name: 'textField',
          type: 'string',
        };
        const mockLabel = 'Text Field';
        mockGetEntityName.mockReturnValue(mockLabel);

        const result = advancedSearchClassBase.getCustomPropertiesSubFields(
          mockField as CustomPropertySummary
        );

        expect(result).toEqual({
          subfieldsKey: 'textField.keyword',
          dataObject: {
            __omPropertyType: 'string',
            type: 'text',
            label: mockLabel,
            valueSources: ['value'],
            operators: TEXT_FIELD_OPERATORS,
          },
        });
      });
    });
  });
});

describe('buildEnumAsyncFetch', () => {
  let advancedSearchClassBase: AdvancedSearchClassBase;

  beforeEach(() => {
    advancedSearchClassBase = new AdvancedSearchClassBase();
  });

  it('should return first 100 values when search is empty (offset 0)', async () => {
    const values = Array.from({ length: 150 }, (_, i) => `VAL_${i}`);
    const fetchFn = advancedSearchClassBase.buildEnumAsyncFetch(values);
    const result = await (fetchFn as NonNullable<typeof fetchFn>)('');

    expect(result.values).toHaveLength(100);
    expect(result.values[0]).toEqual({ value: 'VAL_0', title: 'VAL_0' });
    expect(result.hasMore).toBe(true);
  });

  it('should return next page when offset is provided', async () => {
    const values = Array.from({ length: 150 }, (_, i) => `VAL_${i}`);
    const fetchFn = advancedSearchClassBase.buildEnumAsyncFetch(values);
    const result = await (fetchFn as NonNullable<typeof fetchFn>)('', 100);

    expect(result.values).toHaveLength(50);
    expect(result.values[0]).toEqual({ value: 'VAL_100', title: 'VAL_100' });
    expect(result.hasMore).toBe(false);
  });

  it('should return all matching values when search filters below page size', async () => {
    const values = ['ALPHA', 'BETA', 'GAMMA', 'ALPHABET'];
    const fetchFn = advancedSearchClassBase.buildEnumAsyncFetch(values);
    const result = await (fetchFn as NonNullable<typeof fetchFn>)('alpha');

    expect(result.values).toEqual([
      { value: 'ALPHA', title: 'ALPHA' },
      { value: 'ALPHABET', title: 'ALPHABET' },
    ]);
    expect(result.hasMore).toBe(false);
  });

  it('should return all values when list is smaller than page size', async () => {
    const values = ['A', 'B', 'C'];
    const fetchFn = advancedSearchClassBase.buildEnumAsyncFetch(values);
    const result = await (fetchFn as NonNullable<typeof fetchFn>)('');

    expect(result.values).toEqual([
      { value: 'A', title: 'A' },
      { value: 'B', title: 'B' },
      { value: 'C', title: 'C' },
    ]);
    expect(result.hasMore).toBe(false);
  });

  it('should be case-insensitive when filtering', async () => {
    const values = ['Active', 'ACTIVE', 'Pending'];
    const fetchFn = advancedSearchClassBase.buildEnumAsyncFetch(values);
    const result = await (fetchFn as NonNullable<typeof fetchFn>)('active');

    expect(result.values).toHaveLength(2);
    expect(result.values.map((v) => v.value)).toEqual(['Active', 'ACTIVE']);
  });
});

describe('tag-like field autocomplete casing (#31999)', () => {
  // Terms aggregations on lowercase_normalizer fields return lowercased bucket
  // keys; without a sourceFields top-hits sub-aggregation the option label falls
  // back to that lowercased key. These configs must request fullyQualifiedName.
  let advancedSearchClassBase: AdvancedSearchClassBase;

  beforeEach(() => {
    advancedSearchClassBase = new AdvancedSearchClassBase();
    jest.useFakeTimers();
    (getAggregateFieldOptions as jest.Mock).mockClear();
  });

  afterEach(() => {
    jest.useRealTimers();
  });

  const expectSourceFieldsRequested = (field: {
    fieldSettings?: { asyncFetch?: unknown };
  }) => {
    const asyncFetch = field.fieldSettings?.asyncFetch as (
      search: string
    ) => Promise<unknown>;
    asyncFetch('pii');
    jest.advanceTimersByTime(300);

    expect(getAggregateFieldOptions).toHaveBeenCalledWith(
      expect.anything(),
      EntityFields.FULLY_QUALIFIED_NAME,
      'pii',
      expect.anything(),
      'fullyQualifiedName'
    );
  };

  it.each([
    EntityFields.TAG,
    EntityFields.GLOSSARY_TERMS,
    EntityFields.CERTIFICATION,
    EntityFields.TIER,
  ])('%s config should request fullyQualifiedName source field', (key) => {
    const config = advancedSearchClassBase.getCommonConfig({});

    expectSourceFieldsRequested(
      config[key] as { fieldSettings?: { asyncFetch?: unknown } }
    );
  });

  it('column tag config should request fullyQualifiedName source field', () => {
    const config = advancedSearchClassBase.getColumnTagConfig([
      SearchIndex.TABLE,
    ]);

    expectSourceFieldsRequested(
      config[EntityFields.COLUMN_TAG] as {
        fieldSettings?: { asyncFetch?: unknown };
      }
    );
  });
});

describe('getQueryBuilderFields for data contracts', () => {
  const advancedSearchClassBase = new AdvancedSearchClassBase();
  const fieldsUnpopulatedOnContracts = [
    EntityFields.SERVICE,
    EntityFields.DOMAINS,
    EntityFields.DATA_PRODUCT,
    EntityFields.TAG,
    EntityFields.GLOSSARY_TERMS,
    EntityFields.TIER,
    EntityFields.CERTIFICATION,
  ];

  it('should offer the contract own fields and none it never populates', () => {
    const fields = Object.keys(
      advancedSearchClassBase.getQueryBuilderFields({
        entitySearchIndex: [SearchIndex.DATA_CONTRACT],
      })
    );

    expect(fields).toEqual(
      expect.arrayContaining([
        EntityFields.OWNERS,
        EntityFields.NAME_KEYWORD,
        EntityFields.DATA_CONTRACT_ENTITY_FQN,
        EntityFields.DATA_CONTRACT_LATEST_RESULT_STATUS,
        EntityFields.REVIEWERS,
      ])
    );

    fieldsUnpopulatedOnContracts.forEach((field) =>
      expect(fields).not.toContain(field)
    );
  });

  it('should drop those fields when contracts are selected alongside tables', () => {
    const fields = Object.keys(
      advancedSearchClassBase.getQueryBuilderFields({
        entitySearchIndex: [SearchIndex.TABLE, SearchIndex.DATA_CONTRACT],
      })
    );

    fieldsUnpopulatedOnContracts.forEach((field) =>
      expect(fields).not.toContain(field)
    );

    expect(fields).toContain(EntityFields.OWNERS);
  });

  it('should keep domains and tags for tables alone', () => {
    const fields = Object.keys(
      advancedSearchClassBase.getQueryBuilderFields({
        entitySearchIndex: [SearchIndex.TABLE],
      })
    );

    expect(fields).toEqual(
      expect.arrayContaining([EntityFields.DOMAINS, EntityFields.TAG])
    );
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

describe('autocomplete withScope', () => {
  type AggregateResponse = Awaited<ReturnType<typeof getAggregateFieldOptions>>;

  const SCOPE_FILTER = JSON.stringify({
    query: { term: { 'service.displayName.keyword': 'service_a' } },
  });

  const bucketsFor = (field: string, keys: string[]): AggregateResponse => ({
    data: {
      hits: { total: { value: keys.length }, hits: [] },
      aggregations: {
        [`sterms#${field}`]: {
          buckets: keys.map((key) => ({ key, doc_count: 1 })),
        },
      },
    },
    status: 200,
    statusText: 'OK',
    headers: {},
    config: { headers: new AxiosHeaders() },
  });

  beforeEach(() => {
    jest.useFakeTimers();
    mockGetAggregateFieldOptions.mockReset();
  });

  afterEach(() => {
    jest.clearAllTimers();
    jest.useRealTimers();
  });

  it('draws the options from the field on the assets, filtered by the scope', async () => {
    mockGetAggregateFieldOptions.mockResolvedValue(
      bucketsFor(EntityFields.DATABASE, ['sales'])
    );
    const autocomplete = new AdvancedSearchClassBase().autocomplete({
      searchIndex: SearchIndex.DATABASE,
      entityField: EntityFields.DISPLAY_NAME_KEYWORD,
    });

    const scoped = autocomplete.withScope?.({
      searchIndex: SearchIndex.ALL,
      field: EntityFields.DATABASE,
      queryFilter: SCOPE_FILTER,
    });
    const result = scoped?.('sa');
    await jest.advanceTimersByTimeAsync(300);

    await expect(result).resolves.toEqual({
      values: [{ value: 'sales', title: 'sales' }],
      hasMore: false,
    });
    expect(mockGetAggregateFieldOptions).toHaveBeenCalledWith(
      SearchIndex.ALL,
      EntityFields.DATABASE,
      'sa',
      SCOPE_FILTER,
      undefined,
      undefined
    );
  });

  it('falls back to the unscoped options when the assets cannot answer', async () => {
    mockGetAggregateFieldOptions
      .mockRejectedValueOnce(new Error('not aggregatable'))
      .mockResolvedValueOnce(
        bucketsFor(EntityFields.DISPLAY_NAME_KEYWORD, ['sales', 'hr'])
      );
    const autocomplete = new AdvancedSearchClassBase().autocomplete({
      searchIndex: SearchIndex.DATABASE,
      entityField: EntityFields.DISPLAY_NAME_KEYWORD,
    });

    const result = autocomplete.withScope?.({
      searchIndex: SearchIndex.ALL,
      field: EntityFields.DATABASE,
      queryFilter: SCOPE_FILTER,
    })?.('');
    await jest.advanceTimersByTimeAsync(300);

    await expect(result).resolves.toEqual({
      values: [
        { value: 'sales', title: 'sales' },
        { value: 'hr', title: 'hr' },
      ],
      hasMore: false,
    });
    expect(mockGetAggregateFieldOptions).toHaveBeenLastCalledWith(
      SearchIndex.DATABASE,
      EntityFields.DISPLAY_NAME_KEYWORD,
      '',
      '',
      undefined
    );
  });

  it('keeps each scope in its own debounce slot', async () => {
    mockGetAggregateFieldOptions.mockResolvedValue(
      bucketsFor(EntityFields.TAG, ['PII.Sensitive'])
    );
    const autocomplete = new AdvancedSearchClassBase().autocomplete({
      searchIndex: SearchIndex.TABLE,
      entityField: EntityFields.TAG,
    });
    const scope = {
      searchIndex: SearchIndex.ALL,
      field: EntityFields.TAG,
      queryFilter: SCOPE_FILTER,
    };

    const first = autocomplete.withScope?.(scope)?.('');
    const second = autocomplete.withScope?.(scope)?.('');
    await jest.advanceTimersByTimeAsync(300);

    const expected = {
      values: [{ value: 'PII.Sensitive', title: 'PII.Sensitive' }],
      hasMore: false,
    };

    await expect(first).resolves.toEqual(expected);
    await expect(second).resolves.toEqual(expected);
  });

  it.each([
    [
      'a source lookup',
      { sourceFields: 'displayName,fullyQualifiedName' } as const,
    ],
    ['an index-specific query', { q: '{"query":{"match_all":{}}}' } as const],
    [
      'a source option type',
      {
        sourceFieldOptionType: { label: 'displayName', value: 'name' },
      } as const,
    ],
  ])('offers no scope for a field with %s', (_, extra) => {
    const autocomplete = new AdvancedSearchClassBase().autocomplete({
      searchIndex: SearchIndex.USER,
      entityField: EntityFields.DISPLAY_NAME_KEYWORD,
      ...extra,
    });

    expect(autocomplete.withScope).toBeUndefined();
  });

  it('asks for deleted assets when the scope says so', async () => {
    mockGetAggregateFieldOptions.mockResolvedValue(
      bucketsFor(EntityFields.DATABASE, ['sales'])
    );
    const autocomplete = new AdvancedSearchClassBase().autocomplete({
      searchIndex: SearchIndex.DATABASE,
      entityField: EntityFields.DISPLAY_NAME_KEYWORD,
    });

    const result = autocomplete.withScope?.({
      searchIndex: SearchIndex.ALL,
      field: EntityFields.DATABASE,
      queryFilter: SCOPE_FILTER,
      deleted: true,
    })?.('');
    await jest.advanceTimersByTimeAsync(300);
    await result;

    expect(mockGetAggregateFieldOptions).toHaveBeenCalledWith(
      SearchIndex.ALL,
      EntityFields.DATABASE,
      '',
      SCOPE_FILTER,
      undefined,
      true
    );
  });

  // Which of the fields every builder offers draw their options from the assets once scoped. The rest read a label
  // from another index's documents, so they keep their own lookup.
  it('narrows the common fields whose option is the stored value', () => {
    const fields = new AdvancedSearchClassBase().getCommonConfig({});
    const scopable = Object.entries(fields)
      .filter(
        ([, field]) =>
          (
            field as {
              fieldSettings?: { asyncFetch?: { withScope?: unknown } };
            }
          ).fieldSettings?.asyncFetch?.withScope
      )
      .map(([key]) => key)
      .sort();

    expect(scopable).toEqual([
      'createdBy',
      EntityFields.DATA_PRODUCT,
      EntityFields.DISPLAY_NAME_KEYWORD,
      EntityFields.DOMAINS,
      'entityType.keyword',
      EntityFields.OWNERS,
      EntityFields.SERVICE_TYPE,
    ]);
  });
});
