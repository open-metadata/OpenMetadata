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
  type AsyncFetchListValuesResult,
  type BasicConfig,
  type Field,
  type Fields,
  type ListItem,
  type ListValues,
  type SelectFieldSettings,
} from '@react-awesome-query-builder/ui';
import { debounce, isEmpty, omit, sortBy } from 'lodash';
import {
  SearchOutputType,
  type CustomPropertyEnumConfig,
} from '../components/Explore/AdvanceSearchProvider/AdvanceSearchProvider.interface';
import {
  CP_TYPE_WITHOUT_KEYWORD_FIELD,
  LIST_VALUE_OPERATORS,
  MULTISELECT_FIELD_OPERATORS,
  NULL_CHECK_OPERATORS,
  NUMBER_FIELD_OPERATORS,
  SEARCH_INDICES_WITH_COLUMNS_FIELD,
  TAG_LABEL_TYPE_LIST_VALUES,
  TEXT_FIELD_OPERATORS,
} from '../constants/AdvancedSearch.constants';
import { PAGE_SIZE_LARGE } from '../constants/constants';
import {
  EntityFields,
  EntityReferenceFields,
  SuggestionField,
} from '../enums/AdvancedSearch.enum';
import { SearchIndex } from '../enums/search.enum';
import type { Config } from '../generated/api/data/createCustomProperty';
import { ContractExecutionStatus } from '../generated/type/contractExecutionStatus';
import type { CustomPropertySummary } from '../rest/metadataTypeAPI.interface';
import { getAggregateFieldOptions } from '../rest/miscAPI';
import { getCustomPropertyMomentFormat } from './CustomProperty.utils';
import { buildTermQuery } from './elasticsearchQueryBuilder';
import { getEntityName } from './EntityNameUtils';
import { lifecycleStatusAutocomplete } from './governance/lifecycle/LifecycleStatus.utils';
import { t } from './i18next/LocalUtil';
import type { QueryBuilderConfigModes } from './queryBuilder/types';
import { OMConfig } from './QueryBuilderOMConfig';
import { withGlossaryTermField } from './queryBuilderWidgets/glossaryTermQueryField';
import { matchesTagSelectOption, parseBucketsData } from './SearchPureUtils';

const CLASSIFICATION_NAME_KEYWORD = 'classification.name.keyword';
const ENUM_ASYNC_FETCH_PAGE_SIZE = 100;

// Custom-property types whose sub-field needs an async fetch (select/multiselect).
const ASYNC_CUSTOM_PROPERTY_TYPES: Set<string> = new Set([
  'array<entityReference>',
  'entityReference',
  'enum',
]);

// Custom-property types that expand into multiple sub-fields.
const MULTI_VALUE_CUSTOM_PROPERTY_TYPES: Set<string> = new Set([
  'timeInterval',
  'hyperlink-cp',
  'table-cp',
]);

type OMField = Field & { __omPropertyType: CustomPropertySummary['type'] };

class AdvancedSearchClassBase {
  baseConfig = OMConfig;
  configTypes: BasicConfig['types'] = {
    ...this.baseConfig.types,
    multiselect: {
      ...this.baseConfig.types.multiselect,
      widgets: {
        ...this.baseConfig.types.multiselect.widgets,
        // Adds the "Contains" and "Not contains" options for fields with type multiselect
        text: {
          operators: ['like', 'not_like', 'regexp'],
        },
      },
      // Limits source to user input values, not other fields
      valueSources: ['value'],
    },
    select: {
      ...this.baseConfig.types.select,
      widgets: {
        ...this.baseConfig.types.select.widgets,
        text: {
          operators: ['like', 'not_like', 'regexp'],
        },
      },
      valueSources: ['value'],
    },
    text: {
      ...this.baseConfig.types.text,
      widgets: {
        ...this.baseConfig.types.text.widgets,
        text: {
          ...(this.baseConfig.types.text.widgets?.text ?? {}),
          operators: [
            ...(this.baseConfig.types.text.widgets?.text?.operators ?? []),
            'match_phrase',
            'not_match_phrase',
          ],
        },
      },
      valueSources: ['value'],
    },
  };
  configWidgets: BasicConfig['widgets'] = {
    ...this.baseConfig.widgets,
    multiselect: {
      ...this.baseConfig.widgets.multiselect,
      showSearch: true,
      showCheckboxes: true,
      useAsyncSearch: true,
      useLoadMore: false,
      customProps: {
        popupClassName: 'w-max-600',
      },
    },
    select: {
      ...this.baseConfig.widgets.select,
      showSearch: true,
      showCheckboxes: true,
      useAsyncSearch: true,
      useLoadMore: false,
      customProps: {
        popupClassName: 'w-max-600',
      },
    },
    text: {
      ...this.baseConfig.widgets.text,
      elasticSearchFormatValue: (_queryType, value, operator, fieldName) => {
        const newValue = value[0];

        switch (operator) {
          case 'is_null':
            return { field: fieldName };
          case 'is_not_null':
            return { field: fieldName };
          case 'not_like':
            return {
              wildcard: { [fieldName]: { value: `*${newValue}*` } },
            };
          case 'like':
            return { [fieldName]: { value: `*${newValue}*` } };
          case 'not_equal':
            return { term: { [fieldName]: newValue } };
          case 'equal':
            return { [fieldName]: newValue };
          case 'regexp':
            return {
              [fieldName]: { value: newValue, case_insensitive: true },
            };
          case 'match_phrase':
            return { [fieldName]: newValue };
          default:
            return { [fieldName]: { value: newValue } };
        }
      },
    },
  };
  configOperators = {
    ...this.baseConfig.operators,
    like: {
      ...this.baseConfig.operators.like,
      elasticSearchQueryType: 'wildcard',
    },
    regexp: {
      label: t('label.regular-expression'),
      labelForFormat: t('label.regular-expression'),
      elasticSearchQueryType: 'regexp',
      valueSources: ['value'],
      sqlOp: 'REGEXP',
    },
    multiselect_contains: {
      ...this.baseConfig.operators.multiselect_contains,
      sqlOp: 'IN',
    },
    multiselect_not_contains: {
      ...this.baseConfig.operators.multiselect_not_contains,
      sqlOp: 'NOT IN',
    },
    match_phrase: {
      label: t('label.contain-plural'),
      labelForFormat: t('label.contain-plural'),
      reversedOp: 'not_match_phrase',
      elasticSearchQueryType: 'match_phrase',
      valueSources: ['value'],
      cardinality: 1,
      sqlOp: 'CONTAINS',
    },
    not_match_phrase: {
      label: t('label.not-contain-plural'),
      labelForFormat: t('label.not-contain-plural'),
      reversedOp: 'match_phrase',
      valueSources: ['value'],
      cardinality: 1,
      isNotOp: true,
      sqlOp: 'NOT CONTAINS',
    },
  } as BasicConfig['operators'];

  mainWidgetProps = {
    fullWidth: true,
    valueLabel: t('label.value'),
  };

  // Create an autocomplete function using elasctisearch's suggestion API @param searchIndex Index to search @param
  // suggestField `suggest_` field to use
  public autocomplete: (args: {
    searchIndex: SearchIndex | SearchIndex[];
    entityField: EntityFields | EntityReferenceFields;
    suggestField?: SuggestionField;
    sourceFields?: string;
    sourceFieldOptionType?: {
      label: string;
      value: string;
    };
    q?: string;
  }) => SelectFieldSettings['asyncFetch'] = ({
    searchIndex,
    entityField,
    q = '',
    sourceFields,
    sourceFieldOptionType,
  }) => {
    // The aggregate API takes a size but no offset, so a later page asks for every bucket up to its end and keeps
    // the ones past the offset. A larger size returns the smaller size's buckets first: keys come in order, and a
    // search merges exact, then prefix, then contains matches (SearchUtils.buildMergedBuckets).
    const fetchPage = (
      search: string,
      offset: number
    ): Promise<AsyncFetchListValuesResult> => {
      const size = offset + PAGE_SIZE_LARGE;

      return getAggregateFieldOptions(
        searchIndex,
        entityField,
        search,
        q,
        sourceFields,
        false,
        false,
        undefined,
        size
      )
        .then((response) => {
          const buckets =
            response.data.aggregations[`sterms#${entityField}`].buckets;

          return {
            values: parseBucketsData(
              buckets.slice(offset),
              sourceFields,
              sourceFieldOptionType
            ) as ListItem[],
            hasMore: buckets.length >= size,
          };
        })
        .catch(() => ({ values: [] as ListItem[], hasMore: false }));
    };

    let pendingResolve: ((result: AsyncFetchListValuesResult) => void) | null =
      null;
    const debouncedFetch = debounce((search: string) => {
      // Started requests own their resolvers; only queued searches share this slot.
      const resolve = pendingResolve;
      pendingResolve = null;

      fetchPage(search, 0).then((result) => resolve?.(result));
    }, 300);

    return (search, offset = 0) => {
      // Scrolling for the next page is not typing, so it skips the debounce.
      if (offset > 0) {
        return fetchPage((search as string) ?? '', offset);
      }

      return new Promise((resolve) => {
        // Settle searches cancelled before their debounced request starts.
        if (pendingResolve) {
          pendingResolve({ values: [] as ListItem[], hasMore: false });
        }
        pendingResolve = resolve;
        debouncedFetch((search as string) ?? '');
      });
    };
  };

  // Fields specific to database schema
  databaseSchemaQueryBuilderFields: Fields = {
    [EntityFields.DATABASE]: {
      label: t('label.database'),
      type: 'select',
      mainWidgetProps: this.mainWidgetProps,
      fieldSettings: {
        asyncFetch: this.autocomplete({
          searchIndex: SearchIndex.DATABASE,
          entityField: EntityFields.DISPLAY_NAME_KEYWORD,
        }),
        useAsyncSearch: true,
      },
    },
  };

  // Fields specific to tables
  tableQueryBuilderFields: Fields = {
    [EntityFields.DATABASE]: {
      label: t('label.database'),
      type: 'select',
      mainWidgetProps: this.mainWidgetProps,
      fieldSettings: {
        asyncFetch: this.autocomplete({
          searchIndex: SearchIndex.DATABASE,
          entityField: EntityFields.DISPLAY_NAME_KEYWORD,
        }),
        useAsyncSearch: true,
      },
    },

    [EntityFields.DATABASE_SCHEMA]: {
      label: t('label.database-schema'),
      type: 'select',
      mainWidgetProps: this.mainWidgetProps,
      fieldSettings: {
        asyncFetch: this.autocomplete({
          searchIndex: SearchIndex.DATABASE_SCHEMA,
          entityField: EntityFields.DISPLAY_NAME_KEYWORD,
        }),
        useAsyncSearch: true,
      },
    },

    [EntityFields.TABLE_TYPE]: {
      label: t('label.table-type'),
      type: 'select',
      mainWidgetProps: this.mainWidgetProps,
      fieldSettings: {
        asyncFetch: this.autocomplete({
          searchIndex: SearchIndex.TABLE,
          entityField: EntityFields.TABLE_TYPE,
        }),
        useAsyncSearch: true,
      },
    },

    [EntityFields.COLUMN_DESCRIPTION_STATUS]: {
      label: t('label.column-description'),
      type: 'select',
      operators: LIST_VALUE_OPERATORS,
      mainWidgetProps: this.mainWidgetProps,
      valueSources: ['value'],
      fieldSettings: {
        listValues: {
          INCOMPLETE: t('label.incomplete'),
          COMPLETE: t('label.complete'),
        },
        showSearch: true,
        useAsyncSearch: false,
      },
    },
  };

  // Fields specific to stored procedures
  storedProcedureQueryBuilderFields: Fields = {
    [EntityFields.DATABASE]: {
      label: t('label.database'),
      type: 'select',
      mainWidgetProps: this.mainWidgetProps,
      fieldSettings: {
        asyncFetch: this.autocomplete({
          searchIndex: SearchIndex.DATABASE,
          entityField: EntityFields.DISPLAY_NAME_KEYWORD,
        }),
        useAsyncSearch: true,
      },
    },

    [EntityFields.DATABASE_SCHEMA]: {
      label: t('label.database-schema'),
      type: 'select',
      mainWidgetProps: this.mainWidgetProps,
      fieldSettings: {
        asyncFetch: this.autocomplete({
          searchIndex: SearchIndex.DATABASE_SCHEMA,
          entityField: EntityFields.DISPLAY_NAME_KEYWORD,
        }),
        useAsyncSearch: true,
      },
    },
  };

  // Fields specific to pipelines
  pipelineQueryBuilderFields: Fields = {
    [EntityFields.TASK]: {
      label: t('label.task'),
      type: 'select',
      mainWidgetProps: this.mainWidgetProps,
      fieldSettings: {
        asyncFetch: this.autocomplete({
          searchIndex: SearchIndex.PIPELINE,
          entityField: EntityFields.TASK,
        }),
        useAsyncSearch: true,
      },
    },
  };

  // Fields specific to topics
  topicQueryBuilderFields: Fields = {
    [EntityFields.SCHEMA_FIELD]: {
      label: t('label.schema-field'),
      type: 'select',
      mainWidgetProps: this.mainWidgetProps,
      fieldSettings: {
        asyncFetch: this.autocomplete({
          searchIndex: SearchIndex.TOPIC,
          entityField: EntityFields.SCHEMA_FIELD,
        }),
        useAsyncSearch: true,
      },
    },
  };

  // Fields specific to API endpoints
  apiEndpointQueryBuilderFields: Fields = {
    [EntityFields.API_COLLECTION]: {
      label: t('label.api-collection'),
      type: 'select',
      mainWidgetProps: this.mainWidgetProps,
      fieldSettings: {
        asyncFetch: this.autocomplete({
          searchIndex: SearchIndex.API_COLLECTION,
          entityField: EntityFields.DISPLAY_NAME_KEYWORD,
        }),
        useAsyncSearch: true,
      },
    },
    [EntityFields.REQUEST_SCHEMA_FIELD]: {
      label: t('label.request-schema-field'),
      type: 'select',
      mainWidgetProps: this.mainWidgetProps,
      fieldSettings: {
        asyncFetch: this.autocomplete({
          searchIndex: SearchIndex.API_ENDPOINT,
          entityField: EntityFields.REQUEST_SCHEMA_FIELD,
        }),
        useAsyncSearch: true,
      },
    },
    [EntityFields.RESPONSE_SCHEMA_FIELD]: {
      label: t('label.response-schema-field'),
      type: 'select',
      mainWidgetProps: this.mainWidgetProps,
      fieldSettings: {
        asyncFetch: this.autocomplete({
          searchIndex: SearchIndex.API_ENDPOINT,
          entityField: EntityFields.RESPONSE_SCHEMA_FIELD,
        }),
        useAsyncSearch: true,
      },
    },
  };

  // Fields specific to Glossary
  glossaryTermQueryBuilderFields: Fields = {
    [EntityFields.GLOSSARY]: {
      label: t('label.glossary'),
      type: 'select',
      mainWidgetProps: this.mainWidgetProps,
      fieldSettings: {
        asyncFetch: this.autocomplete({
          searchIndex: SearchIndex.GLOSSARY,
          entityField: EntityFields.DISPLAY_NAME_KEYWORD,
        }),
        useAsyncSearch: true,
      },
    },
  };

  // Common fields a search index never populates. A condition on one of them matches nothing in that index, so it is
  // not offered while the index is selected — the same rule that keeps entity-specific fields to the common ones.
  unsupportedCommonFields: Partial<Record<SearchIndex, string[]>> = {
    // A contract has no tags, tier, domains, data products, certification or service of its own.
    [SearchIndex.DATA_CONTRACT]: [
      EntityFields.SERVICE,
      EntityFields.SERVICE_TYPE,
      EntityFields.DOMAINS,
      EntityFields.DATA_PRODUCT,
      EntityFields.TAG,
      EntityFields.TAGS_LABEL_TYPE,
      EntityFields.GLOSSARY_TERMS,
      EntityFields.CERTIFICATION,
      EntityFields.TIER,
      EntityFields.TIER_LABEL_TYPE,
    ],
  };

  // Fields specific to data contracts
  dataContractQueryBuilderFields: Fields = {
    [EntityFields.DATA_CONTRACT_ENTITY_TYPE]: {
      label: t('label.asset-type'),
      type: 'select',
      mainWidgetProps: this.mainWidgetProps,
      fieldSettings: {
        asyncFetch: this.autocomplete({
          searchIndex: SearchIndex.DATA_CONTRACT,
          entityField: EntityFields.DATA_CONTRACT_ENTITY_TYPE,
        }),
        useAsyncSearch: true,
      },
    },
    [EntityFields.DATA_CONTRACT_ENTITY_FQN]: {
      label: t('label.asset'),
      type: 'select',
      mainWidgetProps: this.mainWidgetProps,
      fieldSettings: {
        asyncFetch: this.autocomplete({
          searchIndex: SearchIndex.DATA_CONTRACT,
          entityField: EntityFields.DATA_CONTRACT_ENTITY_FQN,
        }),
        useAsyncSearch: true,
      },
    },
    [EntityFields.DATA_CONTRACT_LATEST_RESULT_STATUS]: {
      label: t('label.contract-execution-status'),
      type: 'select',
      operators: LIST_VALUE_OPERATORS,
      mainWidgetProps: this.mainWidgetProps,
      valueSources: ['value'],
      fieldSettings: {
        listValues: Object.values(ContractExecutionStatus).map((status) => ({
          value: status,
          title: status,
        })),
        showSearch: true,
        useAsyncSearch: false,
      },
    },
    [EntityFields.REVIEWERS]: {
      label: t('label.reviewer-plural'),
      type: 'select',
      mainWidgetProps: this.mainWidgetProps,
      fieldSettings: {
        asyncFetch: this.autocomplete({
          searchIndex: [SearchIndex.USER, SearchIndex.TEAM],
          entityField: EntityFields.DISPLAY_NAME_KEYWORD,
        }),
        useAsyncSearch: true,
      },
    },
  };

  // Fields specific to dashboard
  dashboardQueryBuilderFields: Fields = {
    [EntityFields.DATA_MODEL]: {
      label: t('label.data-model'),
      type: 'select',
      mainWidgetProps: this.mainWidgetProps,
      fieldSettings: {
        asyncFetch: this.autocomplete({
          searchIndex: SearchIndex.DASHBOARD_DATA_MODEL,
          entityField: EntityFields.DISPLAY_NAME_KEYWORD,
        }),
        useAsyncSearch: true,
      },
    },
    [EntityFields.CHART]: {
      label: t('label.chart'),
      type: 'select',
      mainWidgetProps: this.mainWidgetProps,
      fieldSettings: {
        asyncFetch: this.autocomplete({
          searchIndex: SearchIndex.CHART,
          entityField: EntityFields.DISPLAY_NAME_KEYWORD,
        }),
        useAsyncSearch: true,
      },
    },
    [EntityFields.PROJECT]: {
      label: t('label.project'),
      type: 'select',
      mainWidgetProps: this.mainWidgetProps,
      fieldSettings: {
        asyncFetch: this.autocomplete({
          searchIndex: SearchIndex.DASHBOARD,
          entityField: EntityFields.PROJECT,
        }),
        useAsyncSearch: true,
      },
    },
  };

  // Fields specific to ML models
  mlModelQueryBuilderFields: Fields = {
    [EntityFields.FEATURE]: {
      label: t('label.feature'),
      type: 'select',
      mainWidgetProps: this.mainWidgetProps,
      fieldSettings: {
        asyncFetch: this.autocomplete({
          searchIndex: SearchIndex.MLMODEL,
          entityField: EntityFields.FEATURE,
        }),
        useAsyncSearch: true,
      },
    },
  };

  // Fields specific to containers
  containerQueryBuilderFields: Fields = {
    [EntityFields.CONTAINER_COLUMN]: {
      label: t('label.container-column'),
      type: 'select',
      mainWidgetProps: this.mainWidgetProps,
      fieldSettings: {
        asyncFetch: this.autocomplete({
          searchIndex: SearchIndex.CONTAINER,
          entityField: EntityFields.CONTAINER_COLUMN,
        }),
        useAsyncSearch: true,
      },
    },
  };

  // Fields specific to search indexes
  searchIndexQueryBuilderFields: Fields = {
    [EntityFields.FIELD]: {
      label: t('label.field'),
      type: 'select',
      mainWidgetProps: this.mainWidgetProps,
      fieldSettings: {
        asyncFetch: this.autocomplete({
          searchIndex: SearchIndex.SEARCH_INDEX,
          entityField: EntityFields.FIELD,
        }),
        useAsyncSearch: true,
      },
    },
  };

  // Fields specific to dashboard data models
  dataModelQueryBuilderFields: Fields = {
    [EntityFields.DATA_MODEL_TYPE]: {
      label: t('label.data-model-type'),
      type: 'select',
      mainWidgetProps: this.mainWidgetProps,
      fieldSettings: {
        asyncFetch: this.autocomplete({
          searchIndex: SearchIndex.DASHBOARD_DATA_MODEL,
          entityField: EntityFields.DATA_MODEL_TYPE,
        }),
        useAsyncSearch: true,
      },
    },
    [EntityFields.PROJECT]: {
      label: t('label.project'),
      type: 'select',
      mainWidgetProps: this.mainWidgetProps,
      fieldSettings: {
        asyncFetch: this.autocomplete({
          searchIndex: SearchIndex.DASHBOARD_DATA_MODEL,
          entityField: EntityFields.PROJECT,
        }),
        useAsyncSearch: true,
      },
    },
  };

  // Fields specific to directories
  directorySearchQueryBuilderFields: Fields = {
    [EntityFields.PARENT]: {
      label: t('label.entity-parent', { entity: t('label.directory') }),
      type: 'select',
      mainWidgetProps: this.mainWidgetProps,
      fieldSettings: {
        asyncFetch: this.autocomplete({
          searchIndex: SearchIndex.DIRECTORY,
          entityField: EntityFields.DISPLAY_NAME_KEYWORD,
        }),
        useAsyncSearch: true,
      },
    },
  };

  // Fields specific to files
  fileSearchQueryBuilderFields: Fields = {
    [EntityFields.DIRECTORY]: {
      label: t('label.directory'),
      type: 'select',
      mainWidgetProps: this.mainWidgetProps,
      fieldSettings: {
        asyncFetch: this.autocomplete({
          searchIndex: SearchIndex.DIRECTORY,
          entityField: EntityFields.DISPLAY_NAME_KEYWORD,
        }),
        useAsyncSearch: true,
      },
    },
    [EntityFields.FILE_EXTENSION]: {
      label: t('label.file-extension'),
      type: 'text',
      mainWidgetProps: this.mainWidgetProps,
      // The text type's own list includes operators the Elasticsearch writer has no query for (`starts_with`,
      // `ends_with`, `proximity`) or writes an invalid `exists` for (`is_empty`, `is_not_empty`).
      operators: [
        'equal',
        'not_equal',
        'like',
        'not_like',
        'is_null',
        'is_not_null',
        'match_phrase',
        'not_match_phrase',
      ],
    },
    [EntityFields.FILE_TYPE]: {
      label: t('label.file-type'),
      type: 'select',
      mainWidgetProps: this.mainWidgetProps,
      fieldSettings: {
        asyncFetch: this.autocomplete({
          searchIndex: SearchIndex.FILE,
          entityField: EntityFields.FILE_TYPE,
        }),
        useAsyncSearch: true,
      },
    },
  };

  // Fields specific to spreadsheets
  spreadsheetSearchQueryBuilderFields: Fields = {
    [EntityFields.DIRECTORY]: {
      label: t('label.directory'),
      type: 'select',
      mainWidgetProps: this.mainWidgetProps,
      fieldSettings: {
        asyncFetch: this.autocomplete({
          searchIndex: SearchIndex.DIRECTORY,
          entityField: EntityFields.DISPLAY_NAME_KEYWORD,
        }),
        useAsyncSearch: true,
      },
    },
    [EntityFields.LAST_MODIFIED_BY]: {
      label: t('label.last-modified-by'),
      type: 'select',
      mainWidgetProps: this.mainWidgetProps,
      fieldSettings: {
        asyncFetch: this.autocomplete({
          searchIndex: SearchIndex.USER,
          entityField: EntityFields.DISPLAY_NAME_KEYWORD,
        }),
        useAsyncSearch: true,
      },
    },
  };

  // Fields specific to spreadsheets
  worksheetSearchQueryBuilderFields: Fields = {
    [EntityFields.SPREADSHEET]: {
      label: t('label.spreadsheet'),
      type: 'select',
      mainWidgetProps: this.mainWidgetProps,
      fieldSettings: {
        asyncFetch: this.autocomplete({
          searchIndex: SearchIndex.SPREADSHEET,
          entityField: EntityFields.DISPLAY_NAME_KEYWORD,
        }),
        useAsyncSearch: true,
      },
    },
  };

  // Overriding default configurations.
  public getInitialConfigWithoutFields = (
    modes: QueryBuilderConfigModes = {}
  ) => {
    const { showLabels = true, useFriendlyOperatorLabels = false } = modes;

    const initialConfigWithoutFields: BasicConfig = {
      ...this.baseConfig,
      types: this.configTypes,
      widgets: this.configWidgets,
      operators: {
        ...this.configOperators,
        like: {
          ...this.baseConfig.operators.like,
          elasticSearchQueryType: 'wildcard',
        },
        ...(useFriendlyOperatorLabels
          ? {
              equal: {
                ...this.baseConfig.operators.equal,
                label: t('label.is'),
              },
              not_equal: {
                ...this.baseConfig.operators.not_equal,
                label: t('label.is-not'),
              },
              select_equals: {
                ...this.baseConfig.operators.select_equals,
                label: t('label.is'),
              },
              select_not_equals: {
                ...this.baseConfig.operators.select_not_equals,
                label: t('label.is-not'),
              },
              is_null: {
                ...this.baseConfig.operators.is_null,
                label: t('label.is-not-set'),
              },
              is_not_null: {
                ...this.baseConfig.operators.is_not_null,
                label: t('label.is-set'),
              },
            }
          : {}),
      },
      settings: {
        ...this.baseConfig.settings,
        showLabels,
        canReorder: false,
        renderSize: 'medium',
        fieldLabel: t('label.field'),
        operatorLabel: t('label.operator'),
        showNot: false,
        valueLabel: t('label.value'),
        removeEmptyGroupsOnLoad: false,
        setOpOnChangeField: ['none'],
        defaultField: EntityFields.OWNERS,

        customFieldSelectProps: {
          ...this.baseConfig.settings.customFieldSelectProps,
          showSearch: true,
          ['data-testid']: 'advanced-search-field-select',
          // Adding filterOption to search by label Since the default search behavior is by value which gives incorrect
          // results Ex.
          filterOption: (input: string, option: { label: string }) => {
            return option.label.toLowerCase().includes(input.toLowerCase());
          },
        },
      },
    };

    return initialConfigWithoutFields;
  };

  public autoCompleteTier: (
    tierOptions?: Promise<ListValues>
  ) => SelectFieldSettings['asyncFetch'] = (tierOptions) => {
    return async (search) => {
      const resolvedTierOptions = (await tierOptions) as ListItem[];

      const query = Array.isArray(search) ? search.join(',') : search;

      return {
        values: query
          ? resolvedTierOptions.filter((tier) =>
              matchesTagSelectOption(tier, query)
            )
          : resolvedTierOptions,
        hasMore: false,
      } as AsyncFetchListValuesResult;
    };
  };

  public buildEnumAsyncFetch(
    values: string[]
  ): SelectFieldSettings['asyncFetch'] {
    return async (search, offset = 0) => {
      const query = (typeof search === 'string' ? search : '').toLowerCase();
      const filtered = query
        ? values.filter((v) => v.toLowerCase().includes(query))
        : values;
      const page = filtered.slice(offset, offset + ENUM_ASYNC_FETCH_PAGE_SIZE);

      return {
        values: page.map((v) => ({ value: v, title: v })) as ListItem[],
        hasMore: offset + ENUM_ASYNC_FETCH_PAGE_SIZE < filtered.length,
      } as AsyncFetchListValuesResult;
    };
  }

  public getCommonConfig(args: {
    entitySearchIndex?: Array<SearchIndex>;
  }): Fields {
    const { entitySearchIndex = [SearchIndex.TABLE] } = args;

    return {
      [EntityFields.DISPLAY_NAME_KEYWORD]: {
        label: t('label.display-name'),
        type: 'select',
        mainWidgetProps: this.mainWidgetProps,
        fieldSettings: {
          asyncFetch: this.autocomplete({
            searchIndex: entitySearchIndex,
            entityField: EntityFields.DISPLAY_NAME_KEYWORD,
          }),
          useAsyncSearch: true,
        },
        operators: [
          'select_equals',
          'select_not_equals',
          'select_any_in',
          'select_not_any_in',
          'like',
          'not_like',
          'regexp',
        ],
      },
      [EntityFields.NAME_KEYWORD]: {
        label: t('label.name'),
        type: 'select',
        mainWidgetProps: this.mainWidgetProps,
        fieldSettings: {
          asyncFetch: this.autocomplete({
            searchIndex: entitySearchIndex,
            entityField: EntityFields.NAME_KEYWORD,
            sourceFields: 'name',
          }),
          useAsyncSearch: true,
        },
        operators: [
          'select_equals',
          'select_not_equals',
          'select_any_in',
          'select_not_any_in',
          'like',
          'not_like',
          'regexp',
        ],
      },

      deleted: {
        label: t('label.deleted'),
        type: 'boolean',
        defaultValue: true,
      },

      [EntityFields.OWNERS]: {
        label: t('label.owner-plural'),
        type: 'select',
        mainWidgetProps: this.mainWidgetProps,

        fieldSettings: {
          asyncFetch: this.autocomplete({
            searchIndex: [SearchIndex.USER, SearchIndex.TEAM],
            entityField: EntityFields.DISPLAY_NAME_KEYWORD,
          }),
          useAsyncSearch: true,
        },
      },

      [EntityFields.DOMAINS]: {
        label: t('label.domain-plural'),
        type: 'select',
        mainWidgetProps: this.mainWidgetProps,

        fieldSettings: {
          asyncFetch: this.autocomplete({
            searchIndex: SearchIndex.DOMAIN,
            entityField: EntityFields.DISPLAY_NAME_KEYWORD,
          }),
          useAsyncSearch: true,
        },
      },

      [EntityFields.DATA_PRODUCT]: {
        label: t('label.data-product'),
        type: 'select',
        mainWidgetProps: this.mainWidgetProps,

        fieldSettings: {
          asyncFetch: this.autocomplete({
            searchIndex: SearchIndex.DATA_PRODUCT,
            entityField: EntityFields.DISPLAY_NAME_KEYWORD,
          }),
          useAsyncSearch: true,
        },
      },

      [EntityFields.SERVICE_TYPE]: {
        label: t('label.service-type'),
        type: 'select',
        mainWidgetProps: this.mainWidgetProps,

        fieldSettings: {
          asyncFetch: this.autocomplete({
            searchIndex: entitySearchIndex,
            entityField: EntityFields.SERVICE_TYPE,
          }),
          useAsyncSearch: true,
        },
      },

      [EntityFields.TAG]: {
        label: t('label.tag-plural'),
        type: 'select',
        mainWidgetProps: this.mainWidgetProps,
        fieldSettings: {
          asyncFetch: this.autocomplete({
            searchIndex: [SearchIndex.TAG, SearchIndex.GLOSSARY_TERM],
            entityField: EntityFields.FULLY_QUALIFIED_NAME,
            sourceFields: 'fullyQualifiedName',
            q: buildTermQuery(
              [
                {
                  field: CLASSIFICATION_NAME_KEYWORD,
                  value: 'tier',
                  negate: true,
                },
                {
                  field: CLASSIFICATION_NAME_KEYWORD,
                  value: 'certification',
                  negate: true,
                },
              ],
              true
            ) as string,
          }),
          useAsyncSearch: true,
        },
      },

      [EntityFields.GLOSSARY_TERMS]: {
        label: t('label.glossary-term-plural'),
        type: 'select',
        mainWidgetProps: this.mainWidgetProps,
        fieldSettings: withGlossaryTermField({
          asyncFetch: this.autocomplete({
            searchIndex: SearchIndex.GLOSSARY_TERM,
            entityField: EntityFields.FULLY_QUALIFIED_NAME,
            sourceFields: 'fullyQualifiedName',
          }),
          useAsyncSearch: true,
        }),
      },

      [EntityFields.CERTIFICATION]: {
        label: t('label.certification'),
        type: 'select',
        mainWidgetProps: this.mainWidgetProps,
        fieldSettings: {
          asyncFetch: this.autocomplete({
            searchIndex: [SearchIndex.TAG],
            entityField: EntityFields.FULLY_QUALIFIED_NAME,
            sourceFields: 'fullyQualifiedName',
            q: buildTermQuery(
              {
                field: CLASSIFICATION_NAME_KEYWORD,
                value: 'certification',
              },
              true
            ) as string,
          }),
          useAsyncSearch: true,
        },
      },

      [EntityFields.TIER]: {
        label: t('label.tier'),
        type: 'select',
        mainWidgetProps: this.mainWidgetProps,
        fieldSettings: {
          asyncFetch: this.autocomplete({
            searchIndex: [SearchIndex.TAG],
            entityField: EntityFields.FULLY_QUALIFIED_NAME,
            sourceFields: 'fullyQualifiedName',
            q: buildTermQuery(
              {
                field: CLASSIFICATION_NAME_KEYWORD,
                value: 'tier',
              },
              true
            ) as string,
          }),
          useAsyncSearch: true,
        },
      },
      extension: {
        label: t('label.custom-property-plural'),
        type: '!group',
        mainWidgetProps: this.mainWidgetProps,
        subfields: {},
      },
      description: {
        label: t('label.description'),
        type: 'text',
        operators: [
          'match_phrase',
          'not_match_phrase',
          'is_null',
          'is_not_null',
        ],
        mainWidgetProps: this.mainWidgetProps,
        valueSources: ['value'],
      },
      descriptionStatus: {
        label: t('label.description-status'),
        type: 'select',
        operators: LIST_VALUE_OPERATORS,
        mainWidgetProps: this.mainWidgetProps,
        valueSources: ['value'],
        fieldSettings: {
          listValues: {
            INCOMPLETE: t('label.incomplete'),
            COMPLETE: t('label.complete'),
          },
          showSearch: true,
          useAsyncSearch: false,
        },
      },
      [EntityFields.ENTITY_TYPE_KEYWORD]: {
        label: t('label.entity-type-plural', { entity: t('label.entity') }),
        type: 'select',
        mainWidgetProps: this.mainWidgetProps,

        fieldSettings: {
          asyncFetch: this.autocomplete({
            searchIndex: entitySearchIndex,
            entityField: EntityFields.ENTITY_TYPE_KEYWORD,
          }),
          useAsyncSearch: true,
        },
      },
      [EntityFields.SUGGESTED_DESCRIPTION]: {
        label: t('label.suggested-description'),
        type: 'select',
        operators: NULL_CHECK_OPERATORS,
        mainWidgetProps: this.mainWidgetProps,
        valueSources: ['value'],
      },
      [EntityFields.TAGS_LABEL_TYPE]: {
        label: t('label.tag-label-type'),
        type: 'select',
        mainWidgetProps: this.mainWidgetProps,
        valueSources: ['value'],
        fieldSettings: {
          listValues: TAG_LABEL_TYPE_LIST_VALUES,
        },
      },
      [EntityFields.TIER_LABEL_TYPE]: {
        label: t('label.tier-label-type'),
        type: 'select',
        mainWidgetProps: this.mainWidgetProps,
        valueSources: ['value'],
        fieldSettings: {
          listValues: TAG_LABEL_TYPE_LIST_VALUES,
        },
      },
      [EntityFields.CREATED_BY]: {
        label: t('label.created-by'),
        type: 'select',
        mainWidgetProps: this.mainWidgetProps,
        fieldSettings: {
          asyncFetch: this.autocomplete({
            searchIndex: [SearchIndex.USER],
            entityField: EntityFields.DISPLAY_NAME_KEYWORD,
          }),
          useAsyncSearch: true,
        },
      },
      [EntityFields.ENTITY_STATUS]: {
        label: t('label.status'),
        type: 'select',
        operators: LIST_VALUE_OPERATORS,
        mainWidgetProps: this.mainWidgetProps,
        valueSources: ['value'],
        fieldSettings: {
          asyncFetch: lifecycleStatusAutocomplete(entitySearchIndex),
          showSearch: true,
          useAsyncSearch: true,
        },
      },
    };
  }

  // Since the column field key 'columns.name.keyword` is common in table and data model, Following function is used to
  // get the column field config if all the search Indices have columns field or for ALL and DATA_ASSET search indices
  public getColumnConfig = (entitySearchIndex: SearchIndex[]) => {
    const shouldAddColumnField = entitySearchIndex.every((index) =>
      SEARCH_INDICES_WITH_COLUMNS_FIELD.includes(index)
    );

    return shouldAddColumnField
      ? {
          [EntityFields.COLUMN]: {
            label: t('label.column'),
            type: 'select',
            mainWidgetProps: this.mainWidgetProps,
            fieldSettings: {
              asyncFetch: this.autocomplete({
                searchIndex: entitySearchIndex,
                entityField: EntityFields.COLUMN,
              }),
              useAsyncSearch: true,
            },
          },
        }
      : {};
  };

  // columns.tags.tagFQN is only present in indices that have a columns field, so we gate it the same way as
  // getColumnConfig
  public getColumnTagConfig = (entitySearchIndex: SearchIndex[]) => {
    const shouldAddField = entitySearchIndex.every((index) =>
      SEARCH_INDICES_WITH_COLUMNS_FIELD.includes(index)
    );

    return shouldAddField
      ? {
          [EntityFields.COLUMN_TAG]: {
            label: t('label.column-tag-plural'),
            type: 'select',
            mainWidgetProps: this.mainWidgetProps,
            fieldSettings: {
              asyncFetch: this.autocomplete({
                searchIndex: [SearchIndex.TAG, SearchIndex.GLOSSARY_TERM],
                entityField: EntityFields.FULLY_QUALIFIED_NAME,
                sourceFields: 'fullyQualifiedName',
              }),
              useAsyncSearch: true,
            },
          },
        }
      : {};
  };

  // Get entity specific fields for the query builder
  public getEntitySpecificQueryBuilderFields(
    entitySearchIndex = [SearchIndex.TABLE]
  ): Fields {
    let configs: Fields = {};
    const configIndexMapping: Partial<Record<SearchIndex, Fields>> = {
      [SearchIndex.TABLE]: this.tableQueryBuilderFields,
      [SearchIndex.PIPELINE]: this.pipelineQueryBuilderFields,
      [SearchIndex.DASHBOARD]: this.dashboardQueryBuilderFields,
      [SearchIndex.TOPIC]: this.topicQueryBuilderFields,
      [SearchIndex.MLMODEL]: this.mlModelQueryBuilderFields,
      [SearchIndex.CONTAINER]: this.containerQueryBuilderFields,
      [SearchIndex.SEARCH_INDEX]: this.searchIndexQueryBuilderFields,
      [SearchIndex.DASHBOARD_DATA_MODEL]: this.dataModelQueryBuilderFields,
      [SearchIndex.API_ENDPOINT]: this.apiEndpointQueryBuilderFields,
      [SearchIndex.GLOSSARY_TERM]: this.glossaryTermQueryBuilderFields,
      [SearchIndex.DATABASE_SCHEMA]: this.databaseSchemaQueryBuilderFields,
      [SearchIndex.STORED_PROCEDURE]: this.storedProcedureQueryBuilderFields,
      [SearchIndex.DIRECTORY]: this.directorySearchQueryBuilderFields,
      [SearchIndex.FILE]: this.fileSearchQueryBuilderFields,
      [SearchIndex.SPREADSHEET]: this.spreadsheetSearchQueryBuilderFields,
      [SearchIndex.WORKSHEET]: this.worksheetSearchQueryBuilderFields,
      [SearchIndex.DATA_CONTRACT]: this.dataContractQueryBuilderFields,
      [SearchIndex.ALL]: {
        ...this.tableQueryBuilderFields,
        ...this.pipelineQueryBuilderFields,
        ...this.dashboardQueryBuilderFields,
        ...this.topicQueryBuilderFields,
        ...this.mlModelQueryBuilderFields,
        ...this.containerQueryBuilderFields,
        ...this.searchIndexQueryBuilderFields,
        ...this.dataModelQueryBuilderFields,
        ...this.apiEndpointQueryBuilderFields,
        ...this.directorySearchQueryBuilderFields,
        ...this.fileSearchQueryBuilderFields,
        ...this.spreadsheetSearchQueryBuilderFields,
        ...this.worksheetSearchQueryBuilderFields,
      },
      [SearchIndex.DATA_ASSET]: {
        ...this.tableQueryBuilderFields,
        ...this.pipelineQueryBuilderFields,
        ...this.dashboardQueryBuilderFields,
        ...this.topicQueryBuilderFields,
        ...this.mlModelQueryBuilderFields,
        ...this.containerQueryBuilderFields,
        ...this.searchIndexQueryBuilderFields,
        ...this.dataModelQueryBuilderFields,
        ...this.apiEndpointQueryBuilderFields,
        ...this.glossaryTermQueryBuilderFields,
        ...this.directorySearchQueryBuilderFields,
        ...this.fileSearchQueryBuilderFields,
        ...this.spreadsheetSearchQueryBuilderFields,
        ...this.worksheetSearchQueryBuilderFields,
      },
    };

    // Find out the common fields between the selected indices
    if (!isEmpty(entitySearchIndex)) {
      const firstIndex = entitySearchIndex[0];

      // Fields config for the first index
      configs = { ...configIndexMapping[firstIndex] };

      // Iterate over the rest of the indices to see the common fields
      entitySearchIndex.slice(1).forEach((index) => {
        // Get the current config for the current iteration index
        const currentConfig = configIndexMapping[index] ?? {};

        // Filter out the fields that are not common between the current and previous configs
        configs = Object.keys(configs).reduce((acc, key) => {
          // If the key exists in the current config, add it to the accumulator
          if (currentConfig[key]) {
            acc[key] = configs[key];
          }

          return acc;
        }, {} as Fields);
      });
    }

    return configs;
  }

  // Common fields that exit for all searchable entities
  public getQueryBuilderFields = ({
    entitySearchIndex = [SearchIndex.TABLE],
    shouldAddServiceField = true,
  }: {
    entitySearchIndex?: Array<SearchIndex>;
    shouldAddServiceField?: boolean;
  }) => {
    const serviceQueryBuilderFields: Fields = {
      [EntityFields.SERVICE]: {
        label: t('label.service'),
        type: 'select',
        mainWidgetProps: this.mainWidgetProps,
        fieldSettings: {
          asyncFetch: this.autocomplete({
            searchIndex: entitySearchIndex,
            entityField: EntityFields.SERVICE,
          }),
          useAsyncSearch: true,
        },
      },
    };

    const unsupportedFields = entitySearchIndex.flatMap(
      (index) => this.unsupportedCommonFields[index] ?? []
    );
    const fieldsConfig = omit(
      {
        ...this.getCommonConfig({ entitySearchIndex }),
        ...(shouldAddServiceField ? serviceQueryBuilderFields : {}),
        ...this.getEntitySpecificQueryBuilderFields(entitySearchIndex),
        ...this.getColumnConfig(entitySearchIndex),
        ...this.getColumnTagConfig(entitySearchIndex),
      },
      unsupportedFields
    );

    // Sort the fields according to the label
    const sortedFieldsConfig = sortBy(Object.entries(fieldsConfig), '1.label');

    return Object.fromEntries(sortedFieldsConfig);
  };

  // Builds search index specific configuration for the query builder
  public getQbConfigs: (
    entitySearchIndex?: Array<SearchIndex>,
    modes?: QueryBuilderConfigModes
  ) => BasicConfig = (entitySearchIndex, modes) => {
    const searchIndexWithServices = [
      SearchIndex.DATA_ASSET,
      SearchIndex.TABLE,
      SearchIndex.DASHBOARD,
      SearchIndex.PIPELINE,
      SearchIndex.MLMODEL,
      SearchIndex.TOPIC,
      SearchIndex.CONTAINER,
      SearchIndex.SEARCH_INDEX,
      SearchIndex.DATABASE,
      SearchIndex.DATABASE_SCHEMA,
      SearchIndex.DATABASE_SERVICE,
      SearchIndex.MESSAGING_SERVICE,
      SearchIndex.DASHBOARD_SERVICE,
      SearchIndex.PIPELINE_SERVICE,
      SearchIndex.ML_MODEL_SERVICE,
      SearchIndex.SEARCH_SERVICE,
      SearchIndex.STORAGE_SERVICE,
      SearchIndex.API_SERVICE,
      SearchIndex.API_ENDPOINT,
      SearchIndex.API_COLLECTION,
      SearchIndex.DASHBOARD_DATA_MODEL,
      SearchIndex.STORED_PROCEDURE,
    ];

    const shouldAddServiceField =
      entitySearchIndex &&
      searchIndexWithServices.some((index) =>
        entitySearchIndex.includes(index)
      );

    return {
      ...this.getInitialConfigWithoutFields(modes),
      fields: {
        ...this.getQueryBuilderFields({
          entitySearchIndex,
          shouldAddServiceField,
        }),
      },
    };
  };

  public getCustomPropertiesSubFields(
    field: CustomPropertySummary,
    searchOutputType: SearchOutputType = SearchOutputType.ElasticSearch
  ):
    | { subfieldsKey: string; dataObject: OMField }
    | Array<{ subfieldsKey: string; dataObject: OMField }> {
    const result = this.buildCustomPropertiesSubFields(field, searchOutputType);
    const attachType = (entry: {
      subfieldsKey: string;
      dataObject: Field;
    }): { subfieldsKey: string; dataObject: OMField } => ({
      subfieldsKey: entry.subfieldsKey,
      dataObject: {
        ...entry.dataObject,
        __omPropertyType: field.type,
      },
    });

    return Array.isArray(result) ? result.map(attachType) : attachType(result);
  }

  private resolveCustomPropertySubfieldsKey(
    field: CustomPropertySummary,
    searchOutputType: SearchOutputType
  ): string {
    const isEntityReferenceType =
      field.type === 'array<entityReference>' ||
      field.type === 'entityReference';

    if (isEntityReferenceType) {
      return searchOutputType === SearchOutputType.ElasticSearch
        ? field.name + '.displayName.keyword'
        : field.name + '.displayName';
    }

    if (searchOutputType === SearchOutputType.ElasticSearch) {
      return CP_TYPE_WITHOUT_KEYWORD_FIELD.includes(field.type)
        ? field.name
        : field.name + '.keyword';
    }

    return field.name;
  }

  private buildAsyncCustomPropertySubField(
    field: CustomPropertySummary,
    subfieldsKey: string,
    label: string
  ): { subfieldsKey: string; dataObject: Field } {
    if (field.type === 'enum') {
      const enumValues =
        (field.customPropertyConfig?.config as CustomPropertyEnumConfig)
          .values ?? [];

      return {
        subfieldsKey,
        dataObject: {
          type: 'multiselect',
          label,
          operators: MULTISELECT_FIELD_OPERATORS,
          fieldSettings: {
            asyncFetch: this.buildEnumAsyncFetch(enumValues),
            showSearch: true,
            useAsyncSearch: true,
            useLoadMore: true,
          },
        },
      };
    }

    // array<entityReference> | entityReference
    return {
      subfieldsKey,
      dataObject: {
        type: 'select',
        label,
        fieldSettings: {
          asyncFetch: this.autocomplete({
            searchIndex: (
              (field.customPropertyConfig?.config ?? []) as string[]
            ).join(',') as SearchIndex,
            entityField: EntityFields.DISPLAY_NAME_KEYWORD,
          }),
          useAsyncSearch: true,
        },
      },
    };
  }

  private buildScalarCustomPropertySubField(
    field: CustomPropertySummary,
    subfieldsKey: string,
    label: string
  ): { subfieldsKey: string; dataObject: Field } {
    switch (field.type) {
      case 'date-cp':
      case 'dateTime-cp': {
        const dateFormat = getCustomPropertyMomentFormat(
          field.type,
          field.customPropertyConfig?.config
        );

        return {
          subfieldsKey,
          dataObject: {
            type: 'date',
            label,
            operators: NUMBER_FIELD_OPERATORS,
            fieldSettings: {
              valueFormat: dateFormat,
              dateFormat,
            },
          },
        };
      }

      case 'timestamp':
      case 'integer':
      case 'number':
        return {
          subfieldsKey,
          dataObject: {
            type: 'number',
            label,
            operators: NUMBER_FIELD_OPERATORS,
          },
        };

      default:
        return {
          subfieldsKey,
          dataObject: {
            type: 'text',
            label,
            valueSources: ['value'],
            operators: TEXT_FIELD_OPERATORS,
          },
        };
    }
  }

  // A table property as one `some` group over its rows.
  private buildTableCustomPropertyGroup(
    field: CustomPropertySummary,
    label: string,
    columns: string[]
  ): Array<{ subfieldsKey: string; dataObject: Field }> {
    const subfields: Record<string, Field> = {};
    columns.forEach((columnName) => {
      subfields[columnName] = {
        type: 'text',
        label: columnName,
        operators: TEXT_FIELD_OPERATORS,
        valueSources: ['value'],
      };
    });

    return [
      {
        subfieldsKey: `${field.name}.rows`,
        dataObject: {
          type: '!group',
          mode: 'some',
          label,
          subfields,
        } as Field,
      },
    ];
  }

  private buildMultiValueCustomPropertySubFields(
    field: CustomPropertySummary,
    label: string,
    searchOutputType: SearchOutputType
  ): Array<{ subfieldsKey: string; dataObject: Field }> {
    switch (field.type) {
      case 'timeInterval':
        return [
          {
            subfieldsKey: `${field.name}.start`,
            dataObject: {
              type: 'number',
              label: `${label} (${t('label.start')})`,
              operators: NUMBER_FIELD_OPERATORS,
              fieldSettings: {
                min: 0,
              },
            },
          },
          {
            subfieldsKey: `${field.name}.end`,
            dataObject: {
              type: 'number',
              label: `${label} (${t('label.end')})`,
              operators: NUMBER_FIELD_OPERATORS,
              fieldSettings: {
                min: 0,
              },
            },
          },
        ];

      case 'hyperlink-cp':
        return [
          {
            subfieldsKey: `${field.name}.url`,
            dataObject: {
              type: 'text',
              label: `${label} ${t('label.url')}`,
              operators: TEXT_FIELD_OPERATORS,
            },
          },
          {
            subfieldsKey: `${field.name}.displayText`,
            dataObject: {
              type: 'text',
              label: `${label} ${t('label.display-text')}`,
              operators: TEXT_FIELD_OPERATORS,
            },
          },
        ];

      case 'table-cp': {
        const config = field.customPropertyConfig?.config as Config | undefined;
        const columns = config?.columns ?? [];

        if (columns.length === 0) {
          return [];
        }

        if (searchOutputType === SearchOutputType.JSONLogic) {
          return this.buildTableCustomPropertyGroup(field, label, columns);
        }

        return columns.map((columnName) => ({
          subfieldsKey: `${field.name}.rows.${columnName}`,
          dataObject: {
            type: 'text',
            label: `${label} - ${columnName}`,
            operators: TEXT_FIELD_OPERATORS,
            valueSources: ['value'],
          },
        }));
      }

      default:
        return [];
    }
  }

  private buildCustomPropertiesSubFields(
    field: CustomPropertySummary,
    searchOutputType: SearchOutputType
  ):
    | { subfieldsKey: string; dataObject: Field }
    | Array<{ subfieldsKey: string; dataObject: Field }> {
    const label = getEntityName(field);
    const subfieldsKey = this.resolveCustomPropertySubfieldsKey(
      field,
      searchOutputType
    );

    if (ASYNC_CUSTOM_PROPERTY_TYPES.has(field.type)) {
      return this.buildAsyncCustomPropertySubField(field, subfieldsKey, label);
    }

    if (MULTI_VALUE_CUSTOM_PROPERTY_TYPES.has(field.type)) {
      return this.buildMultiValueCustomPropertySubFields(
        field,
        label,
        searchOutputType
      );
    }

    return this.buildScalarCustomPropertySubField(field, subfieldsKey, label);
  }
}

const advancedSearchClassBase = new AdvancedSearchClassBase();

export default advancedSearchClassBase;

export { AdvancedSearchClassBase };
