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
  AsyncFetchListValuesResult,
  Config,
  FieldOrGroup,
  Fields,
  ListItem,
  MultiSelectWidget,
  Operators,
  SelectFieldSettings,
} from '@react-awesome-query-builder/ui';
import { get, sortBy } from 'lodash';
import {
  LIST_VALUE_OPERATORS,
  MULTISELECT_FIELD_OPERATORS,
  NULL_CHECK_OPERATORS,
  RANGE_FIELD_OPERATORS,
  SEARCH_INDICES_WITH_COLUMNS_FIELD,
  TEXT_FIELD_DESCRIPTION_OPERATORS,
} from '../constants/AdvancedSearch.constants';
import { CERTIFICATION_CATEGORY, PAGE_SIZE_BASE } from '../constants/constants';
import { SEMANTIC_TAG_OPERATORS } from '../constants/DataContract.constants';
import {
  COMMON_ENTITY_FIELDS_KEYS,
  DATA_PRODUCT_ENTITY_FIELDS_KEYS,
  GLOSSARY_ENTITY_FIELDS_KEYS,
  KNOWLEDGE_PAGE_ENTITY_FIELDS_KEYS,
  TABLE_ENTITY_FIELDS_KEYS,
} from '../constants/JSONLogicSearch.constants';
import {
  EntityFields,
  EntityReferenceFields,
} from '../enums/AdvancedSearch.enum';
import { EntityType } from '../enums/entity.enum';
import { SearchIndex } from '../enums/search.enum';
import { ProviderType } from '../generated/entity/data/glossaryTerm';
import { TagSource } from '../generated/type/tagLabel';
import { getGlossariesList } from '../rest/glossaryAPI';
import { searchQuery } from '../rest/searchAPI';
import { getAllClassifications, getTags } from '../rest/tagAPI';
import advancedSearchClassBase from './AdvancedSearchClassBase';
import { getEntityFeedLink } from './EntityPureUtils';
import { lifecycleStatusAutocomplete } from './governance/lifecycle/LifecycleStatus.utils';
import { t } from './i18next/LocalUtil';
import type { QueryBuilderConfigModes } from './queryBuilder/types';
import { OMConfig } from './QueryBuilderOMConfig';
import { getFieldsByKeys } from './QueryBuilderPureUtils';
import { withGlossaryTermField } from './queryBuilderWidgets/glossaryTermQueryField';
import { matchesTagSelectOption, toTagSelectOptions } from './SearchPureUtils';
import { escapeESReservedCharacters, getEncodedFqn } from './StringUtils';

const TAG_PARENT_FETCH_LIMIT = 1000;

// Custom op evaluated by the server's LogicOps: the element sits under a picked parent, each saved as its entity link.
export const HAS_PARENT_OPERATOR = 'hasParent';
// The value widget of "Has parent": lists the parents the field names in `fieldSettings.parentAsyncFetch`.
const PARENT_WIDGET = 'parentPicker';

// Where a field that offers "Has parent" lists its parents (Tags: classifications and glossaries).
export interface ParentFieldSettings {
  parentAsyncFetch?: SelectFieldSettings['asyncFetch'];
}

// Spread into a field's `fieldSettings`, which RAQB types without room for the parent list.
export const withParentFetch = (
  parentAsyncFetch: SelectFieldSettings['asyncFetch']
): ParentFieldSettings => ({ parentAsyncFetch });

const tagSourceListValues = (): Record<TagSource, string> => ({
  [TagSource.Classification]: t('label.classification'),
  [TagSource.Glossary]: t('label.glossary'),
});

// The value format RAQB's `date` widget stores and the native `<input type="date">` renders.
const DATE_WIDGET_VALUE_FORMAT = 'YYYY-MM-DD';

const providerListValues = (): Record<ProviderType, string> => ({
  [ProviderType.User]: t('label.user'),
  [ProviderType.System]: t('label.system'),
  [ProviderType.Automation]: t('label.automation'),
});

class JSONLogicSearchClassBase {
  baseConfig = OMConfig as Config;
  configTypes: Config['types'] = {
    ...this.baseConfig.types,
    multiselect: {
      ...this.baseConfig.types.multiselect,
      widgets: {
        ...this.baseConfig.types.multiselect.widgets,
        // Adds the "Contains" and "Not contains" options for fields with type multiselect
        text: {
          operators: ['like', 'not_like', 'regexp'],
        },
        multiselect: {
          operators: [
            ...(this.baseConfig.types.multiselect?.widgets?.multiselect
              ?.operators || []),
            'array_contains',
            'array_not_contains',
          ],
        },
        [PARENT_WIDGET]: {
          operators: [HAS_PARENT_OPERATOR],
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
        select: {
          operators: [
            ...(this.baseConfig.types.select?.widgets?.select?.operators || []),
            'array_contains',
            'array_not_contains',
          ],
        },
        [PARENT_WIDGET]: {
          operators: [HAS_PARENT_OPERATOR],
        },
      },
      valueSources: ['value'],
    },
    text: {
      ...this.baseConfig.types.text,
      valueSources: ['value'],
    },
    date: {
      ...this.baseConfig.types.date,
      valueSources: ['value'],
    },
  };
  configWidgets: Config['widgets'] = {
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
    [PARENT_WIDGET]: this.parentWidget(),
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
    },
    date: {
      ...this.baseConfig.widgets.date,
      jsonLogic: function (val) {
        // Convert date to Unix timestamp (milliseconds)
        return this.utils.moment.utc(val).valueOf();
      },
      jsonLogicImport: function (val) {
        // Return the widget's own `valueFormat`, not an ISO string.
        return this.utils.moment.utc(val).format(DATE_WIDGET_VALUE_FORMAT);
      },
    },
  };
  configOperators: Config['operators'] = {
    ...this.baseConfig.operators,
    like: {
      ...this.baseConfig.operators.like,
      elasticSearchQueryType: 'wildcard',
    },
    regexp: {
      ...this.baseConfig.operators.regexp,
      label: t('label.regular-expression'),
      labelForFormat: t('label.regular-expression'),
      elasticSearchQueryType: 'regexp',
      valueSources: ['value'],
      sqlOp: 'REGEXP',
    },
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
    isReviewer: {
      label: t('label.is-entity', { entity: t('label.reviewer') }),
      labelForFormat: t('label.is-entity', { entity: t('label.reviewer') }),
      cardinality: 0,
      jsonLogic: 'isReviewer',
      sqlOp: 'IS REVIEWER',
    },
    isOwner: {
      label: t('label.is-entity', { entity: t('label.owner') }),
      labelForFormat: t('label.is-entity', { entity: t('label.owner') }),
      cardinality: 0,
      jsonLogic: 'isOwner',
      sqlOp: 'IS OWNER',
    },
    [HAS_PARENT_OPERATOR]: {
      label: t('label.has-parent'),
      labelForFormat: t('label.has-parent'),
      cardinality: 1,
      valueTypes: ['multiselect'],
      valueSources: ['value'],
      jsonLogic: HAS_PARENT_OPERATOR,
    },
    array_contains: {
      label: t('label.contain-plural'),
      labelForFormat: t('label.contain-plural'),
      valueTypes: ['multiselect', 'select'],
      cardinality: 1,
      valueSources: ['value'],
      jsonLogic: 'contains',
    },
    array_not_contains: {
      label: t('label.not-contain-plural'),
      labelForFormat: t('label.not-contain-plural'),
      valueTypes: ['multiselect', 'select'],
      valueSources: ['value'],
      reversedOp: 'array_contains',
    },
  };

  private _mapFieldsCache?: Record<string, FieldOrGroup>;

  defaultSelectOperators = [
    'select_equals',
    'select_not_equals',
    'select_any_in',
    'select_not_any_in',
    'is_null',
    'is_not_null',
  ];

  public get mapFields(): Record<string, FieldOrGroup> {
    if (this._mapFieldsCache) {
      return this._mapFieldsCache;
    }

    this._mapFieldsCache = {
      [EntityReferenceFields.SERVICE]: {
        label: t('label.service'),
        type: 'select',
        mainWidgetProps: this.mainWidgetProps,
        operators: this.defaultSelectOperators,
        fieldSettings: {
          asyncFetch: advancedSearchClassBase.autocomplete({
            searchIndex: SearchIndex.ALL,
            entityField: EntityFields.SERVICE_NAME,
            sourceFields: 'service.name',
          }),
          useAsyncSearch: true,
        },
      },
      [EntityReferenceFields.OWNERS]: {
        label: t('label.owner-plural'),
        type: '!group',
        mode: 'some',
        defaultField: EntityFields.FULLY_QUALIFIED_NAME,
        subfields: {
          [EntityFields.FULLY_QUALIFIED_NAME]: {
            label: 'Owners',
            type: 'select',
            mainWidgetProps: this.mainWidgetProps,
            operators: this.defaultSelectOperators,
            fieldSettings: {
              asyncFetch: advancedSearchClassBase.autocomplete({
                searchIndex: [SearchIndex.USER, SearchIndex.TEAM],
                entityField: EntityFields.DISPLAY_NAME_KEYWORD,
                sourceFields: 'displayName,fullyQualifiedName',
                sourceFieldOptionType: {
                  label: 'displayName',
                  value: 'fullyQualifiedName',
                },
              }),
              useAsyncSearch: true,
            },
          },
        },
      },
      [EntityReferenceFields.DISPLAY_NAME]: {
        label: t('label.display-name'),
        type: 'select',
        mainWidgetProps: this.mainWidgetProps,
        fieldSettings: {
          asyncFetch: advancedSearchClassBase.autocomplete({
            searchIndex: SearchIndex.DATA_ASSET,
            entityField: EntityFields.DISPLAY_NAME_ACTUAL_CASE,
          }),
          useAsyncSearch: true,
        },
        operators: this.defaultSelectOperators,
      },
      [EntityReferenceFields.NAME]: {
        label: t('label.name'),
        type: 'select',
        mainWidgetProps: this.mainWidgetProps,
        fieldSettings: {
          asyncFetch: advancedSearchClassBase.autocomplete({
            searchIndex: SearchIndex.DATA_ASSET,
            entityField: EntityFields.NAME_KEYWORD,
          }),
          useAsyncSearch: true,
        },
        operators: this.defaultSelectOperators,
      },
      deleted: {
        label: t('label.deleted'),
        type: 'boolean',
        defaultValue: true,
      },
      [EntityReferenceFields.DESCRIPTION]: {
        label: t('label.description'),
        type: 'text',
        defaultOperator: 'like',
        mainWidgetProps: this.mainWidgetProps,
        operators: TEXT_FIELD_DESCRIPTION_OPERATORS,
      },
      [EntityReferenceFields.TAG]: {
        label: t('label.tag-plural'),
        type: '!group',
        mode: 'some',
        defaultField: 'tagFQN',
        subfields: {
          tagFQN: {
            label: 'Tags',
            type: 'select',
            mainWidgetProps: this.mainWidgetProps,
            operators: [...this.defaultSelectOperators, HAS_PARENT_OPERATOR],
            fieldSettings: {
              asyncFetch: this.searchAutocomplete({
                searchIndex: SearchIndex.TAG,
                fieldName: 'fullyQualifiedName',
                // Labelled by FQN: the same tag name in two classifications (PII.Sensitive,
                // Confidential.Sensitive) would otherwise show as identical options.
                fieldLabel: 'fullyQualifiedName',
              }),
              ...withParentFetch(this.autoCompleteTagParent),
              useAsyncSearch: true,
            },
          },
        },
      },
      [EntityReferenceFields.COLUMN_TAG]: {
        label: t('label.column-tag-plural'),
        type: '!group',
        mode: 'some',
        defaultField: 'tagFQN',
        subfields: {
          tagFQN: {
            label: t('label.column-tag-plural'),
            type: 'select',
            mainWidgetProps: this.mainWidgetProps,
            operators: this.defaultSelectOperators,
            fieldSettings: {
              asyncFetch: this.searchAutocomplete({
                searchIndex: [SearchIndex.TAG, SearchIndex.GLOSSARY_TERM],
                fieldName: 'fullyQualifiedName',
                // Labelled by FQN: the same tag name in two classifications (PII.Sensitive,
                // Confidential.Sensitive) would otherwise show as identical options.
                fieldLabel: 'fullyQualifiedName',
              }),
              useAsyncSearch: true,
            },
          },
        },
      },
      [EntityReferenceFields.TIER]: {
        label: t('label.tier'),
        type: '!group',
        mode: 'some',
        // The group keeps the `tier` key (without a `fieldName: 'tags'` alias) so a
        // saved Tags rule — which also serializes to `{"var":"tags"}` — still loads
        // back into the Tags field. RAQB therefore emits the group variable as
        // `{"var":"tier"}`, which has no property on any serialized entity. The
        // export/import pipeline (utils/queryBuilder/jsonLogicTierVar) rewrites that
        // variable to `tags` on the way out and routes the `contains`-family rules
        // (the only operators this multiselect exposes) back to `tier` on the way
        // in, mirroring the Data Contract semantics builder's `tags` remap.
        defaultField: 'tagFQN',
        subfields: {
          tagFQN: {
            label: t('label.tier'),
            type: 'multiselect',
            defaultOperator: 'array_contains',
            mainWidgetProps: this.mainWidgetProps,
            operators: SEMANTIC_TAG_OPERATORS,
            fieldSettings: {
              asyncFetch: this.autoCompleteTier,
              useAsyncSearch: true,
            },
          },
        },
      },
      [EntityReferenceFields.DOMAIN]: {
        label: t('label.domain'),
        type: '!group',
        mode: 'some',
        defaultField: 'fullyQualifiedName',
        subfields: {
          fullyQualifiedName: {
            label: 'Domain',
            type: 'select',
            mainWidgetProps: this.mainWidgetProps,
            operators: this.defaultSelectOperators,
            fieldSettings: {
              asyncFetch: this.searchAutocomplete({
                searchIndex: SearchIndex.DOMAIN,
                fieldName: 'fullyQualifiedName',
                fieldLabel: 'name',
              }),
              useAsyncSearch: true,
            },
          },
        },
      },
      [EntityReferenceFields.DATA_PRODUCTS]: {
        label: t('label.data-product'),
        type: '!group',
        mode: 'some',
        defaultField: 'fullyQualifiedName',
        subfields: {
          fullyQualifiedName: {
            label: 'Data Product',
            type: 'select',
            mainWidgetProps: this.mainWidgetProps,
            operators: this.defaultSelectOperators,
            fieldSettings: {
              asyncFetch: this.searchAutocomplete({
                searchIndex: SearchIndex.DATA_PRODUCT,
                fieldName: 'fullyQualifiedName',
                fieldLabel: 'name',
              }),
              useAsyncSearch: true,
            },
          },
        },
      },
      [EntityReferenceFields.EXTENSION]: {
        label: t('label.custom-property-plural'),
        type: '!struct',
        mainWidgetProps: this.mainWidgetProps,
        subfields: {},
      },
      [EntityReferenceFields.DATABASE]: {
        label: t('label.database'),
        type: 'select',
        mainWidgetProps: this.mainWidgetProps,
        operators: this.defaultSelectOperators,
        fieldSettings: {
          asyncFetch: advancedSearchClassBase.autocomplete({
            searchIndex: SearchIndex.TABLE,
            entityField: EntityFields.DATABASE_NAME,
            sourceFields: 'database.name',
          }),
          useAsyncSearch: true,
        },
      },

      [EntityReferenceFields.DATABASE_SCHEMA]: {
        label: t('label.database-schema'),
        type: 'select',
        mainWidgetProps: this.mainWidgetProps,
        operators: this.defaultSelectOperators,
        fieldSettings: {
          asyncFetch: advancedSearchClassBase.autocomplete({
            searchIndex: SearchIndex.TABLE,
            entityField: EntityFields.DATABASE_SCHEMA_NAME,
            sourceFields: 'databaseSchema.name',
          }),
          useAsyncSearch: true,
        },
      },

      [EntityReferenceFields.TABLE_TYPE]: {
        label: t('label.table-type'),
        type: 'select',
        mainWidgetProps: this.mainWidgetProps,
        operators: this.defaultSelectOperators,
        fieldSettings: {
          asyncFetch: advancedSearchClassBase.autocomplete({
            searchIndex: SearchIndex.TABLE,
            entityField: EntityFields.TABLE_TYPE,
          }),
          useAsyncSearch: true,
        },
      },

      [EntityReferenceFields.ENTITY_STATUS]: {
        label: t('label.status'),
        type: 'select',
        // A lifecycle starts an entity that has no stage yet, so a rule may ask whether one is set.
        operators: [...LIST_VALUE_OPERATORS, ...NULL_CHECK_OPERATORS],
        mainWidgetProps: this.mainWidgetProps,
        valueSources: ['value'],
        fieldSettings: {
          asyncFetch: lifecycleStatusAutocomplete([SearchIndex.TABLE]),
          showSearch: true,
          useAsyncSearch: true,
        },
      },

      [EntityReferenceFields.PROVIDER]: {
        label: t('label.provider'),
        type: 'select',
        operators: LIST_VALUE_OPERATORS,
        mainWidgetProps: this.mainWidgetProps,
        valueSources: ['value'],
        // Served like the Status field's values, so the two render the same control side by side.
        fieldSettings: {
          listValues: providerListValues(),
          asyncFetch: async (search) => {
            const query = (
              Array.isArray(search) ? search.join(',') : search ?? ''
            ).toLowerCase();

            return {
              values: Object.entries(providerListValues())
                .filter(([, title]) => title.toLowerCase().includes(query))
                .map(([value, title]) => ({ value, title })),
              hasMore: false,
            };
          },
          showSearch: true,
          useAsyncSearch: true,
        },
      },

      [EntityReferenceFields.TEST_SUITE]: {
        label: t('label.test-suite'),
        type: 'select',
        mainWidgetProps: this.mainWidgetProps,
        operators: ['is_null', 'is_not_null'],
      },

      [EntityReferenceFields.REVIEWERS]: {
        label: t('label.reviewer-plural'),
        type: '!group',
        mode: 'some',
        defaultField: EntityFields.FULLY_QUALIFIED_NAME,
        subfields: {
          [EntityFields.FULLY_QUALIFIED_NAME]: {
            label: 'Reviewers New',
            type: 'select',
            mainWidgetProps: this.mainWidgetProps,
            operators: this.defaultSelectOperators,
            fieldSettings: {
              asyncFetch: advancedSearchClassBase.autocomplete({
                searchIndex: [SearchIndex.USER, SearchIndex.TEAM],
                entityField: EntityFields.DISPLAY_NAME_KEYWORD,
                sourceFields: 'displayName,fullyQualifiedName',
                sourceFieldOptionType: {
                  label: 'displayName',
                  value: 'fullyQualifiedName',
                },
              }),
              useAsyncSearch: true,
            },
          },
        },
      },
      [EntityReferenceFields.SYNONYMS]: {
        label: t('label.synonym-plural'),
        type: 'multiselect',
        preferWidgets: ['multiselect'],
        defaultOperator: 'like',
        mainWidgetProps: this.mainWidgetProps,
        operators: ['like', 'not_like', 'is_null', 'is_not_null'],
        widgets: {
          multiselect: {
            operators: ['like', 'not_like', 'is_null', 'is_not_null'],
            widgetProps: {
              customProps: {
                open: false,
              },
            },
          },
        },
        fieldSettings: {
          allowCustomValues: true,
          showSearch: false,
        },
      },
      [EntityReferenceFields.RELATED_TERMS]: {
        label: t('label.related-term-plural'),
        type: '!group',
        mode: 'some',
        defaultField: EntityFields.FULLY_QUALIFIED_NAME,
        subfields: {
          [EntityFields.FULLY_QUALIFIED_NAME]: {
            label: 'Related Terms',
            type: 'multiselect',
            defaultOperator: 'multiselect_equals',
            mainWidgetProps: this.mainWidgetProps,
            operators: MULTISELECT_FIELD_OPERATORS,
            fieldSettings: withGlossaryTermField({
              asyncFetch: this.searchAutocomplete({
                searchIndex: SearchIndex.GLOSSARY_TERM,
                fieldName: 'fullyQualifiedName',
                fieldLabel: 'name',
              }),
              useAsyncSearch: true,
            }),
          },
        },
      },
      [EntityReferenceFields.UPDATED_BY]: {
        label: t('label.updated-by'),
        type: 'select',
        mainWidgetProps: this.mainWidgetProps,
        operators: [...this.defaultSelectOperators, 'isOwner', 'isReviewer'],
        fieldSettings: {
          asyncFetch: advancedSearchClassBase.autocomplete({
            searchIndex: [SearchIndex.USER, SearchIndex.TEAM],
            entityField: EntityFields.DISPLAY_NAME_KEYWORD,
            sourceFields: 'displayName,name',
            // Entities store updatedBy as the user name, so the rule must compare against it.
            sourceFieldOptionType: {
              label: 'displayName',
              value: 'name',
            },
          }),
          useAsyncSearch: true,
        },
      },
      [EntityReferenceFields.UPDATED_AT]: {
        label: t('label.updated-on'),
        type: 'date',
        mainWidgetProps: this.mainWidgetProps,
        defaultOperator: 'between',
        operators: [
          ...RANGE_FIELD_OPERATORS,
          'less',
          'less_or_equal',
          'greater',
          'greater_or_equal',
        ],
      },
      [EntityReferenceFields.ASSETS_COUNT]: {
        label: t('label.asset-count'),
        type: 'number',
        mainWidgetProps: this.mainWidgetProps,
        operators: [
          'equal',
          'not_equal',
          'less',
          'less_or_equal',
          'greater',
          'greater_or_equal',
        ],
      },
      [EntityReferenceFields.OUTPUT_PORTS_COUNT]: {
        label: t('label.output-port-count'),
        type: 'number',
        mainWidgetProps: this.mainWidgetProps,
        operators: [
          'equal',
          'not_equal',
          'less',
          'less_or_equal',
          'greater',
          'greater_or_equal',
        ],
      },
      [EntityReferenceFields.VERSION]: {
        label: t('label.version'),
        type: 'number',
        mainWidgetProps: this.mainWidgetProps,
        operators: [
          'equal',
          'not_equal',
          'less',
          'less_or_equal',
          'greater',
          'greater_or_equal',
        ],
      },
    };

    return this._mapFieldsCache;
  }

  public getMapFields = () => {
    return this.mapFields;
  };

  public searchAutocomplete: (args: {
    searchIndex: SearchIndex | SearchIndex[];
    fieldName: string;
    fieldLabel: string;
    queryFilter?: Record<string, unknown>;
  }) => SelectFieldSettings['asyncFetch'] = ({
    searchIndex,
    fieldName,
    fieldLabel,
    queryFilter,
  }) => {
    return (search, offset = 0) => {
      const text = Array.isArray(search) ? search.join(',') : search ?? '';

      return searchQuery({
        // The text lands in the URL unencoded, so a name with "#" or "&" was cut short ("Cost#Center" searched
        // "Cost") and the exact tag could fall off the page. Escaped and encoded as the tag picker does.
        query: getEncodedFqn(escapeESReservedCharacters(text)),
        pageNumber: Math.floor(offset / PAGE_SIZE_BASE) + 1,
        pageSize: PAGE_SIZE_BASE,
        queryFilter,
        searchIndex: searchIndex ?? SearchIndex.DATA_ASSET,
      }).then((response) => {
        const data = response.hits.hits;

        return {
          values: data.map((item) => ({
            value: get(item._source, fieldName, ''),
            title: get(item._source, fieldLabel, ''),
          })),
          hasMore: offset + data.length < response.hits.total.value,
        };
      });
    };
  };

  mainWidgetProps = {
    fullWidth: true,
    valueLabel: t('label.value'),
  };

  // Tier, Source and tag-parent options are short, complete lists, so they are fetched whole and
  // filtered here: the title and the FQN value are both things a user types.
  private filterTagOptions = (
    options: ListItem[],
    searchOrValues: string | (string | number)[] | null
  ): AsyncFetchListValuesResult => {
    const search = Array.isArray(searchOrValues)
      ? searchOrValues.join(',')
      : searchOrValues;

    return {
      values: !search
        ? options
        : options.filter((option: ListItem) =>
            matchesTagSelectOption(option, search)
          ),
      hasMore: false,
    } as AsyncFetchListValuesResult;
  };

  public autoCompleteTier: SelectFieldSettings['asyncFetch'] = async (
    searchOrValues: string | (string | number)[] | null
  ) => {
    let resolvedTierOptions: ListItem[] = [];

    try {
      const { data: tiers } = await getTags({
        parent: 'Tier',
        limit: 50,
      });

      resolvedTierOptions = toTagSelectOptions(tiers) as ListItem[];
    } catch {
      // A failed fetch leaves the picker empty rather than breaking the whole rule editor.
      resolvedTierOptions = [];
    }

    return this.filterTagOptions(resolvedTierOptions, searchOrValues);
  };

  // Same picker as the multiselect, fed with the field's parents rather than its own options. A prototype method, so
  // the widget map can call it while the instance fields are still being set.
  private parentWidget(): MultiSelectWidget {
    const multiselect = this.baseConfig.widgets
      .multiselect as MultiSelectWidget;

    return {
      ...multiselect,
      showSearch: true,
      showCheckboxes: true,
      useAsyncSearch: true,
      useLoadMore: false,
      customProps: {
        popupClassName: 'w-max-600',
      },
      factory: (props, ctx) =>
        multiselect.factory(
          {
            ...props,
            asyncFetch: (props as ParentFieldSettings).parentAsyncFetch,
          },
          ctx
        ),
    };
  }

  // The parents a tag can sit under: every classification (but Certification) and every glossary. Both lists are
  // short and complete, so they are fetched whole and filtered here; a name used by both is one option.
  public autoCompleteTagParent: SelectFieldSettings['asyncFetch'] = async (
    searchOrValues: string | (string | number)[] | null
  ) => {
    const [classifications, glossaries] = await Promise.allSettled([
      getAllClassifications({ limit: TAG_PARENT_FETCH_LIMIT }),
      getGlossariesList({ limit: TAG_PARENT_FETCH_LIMIT }),
    ]);

    // Certification tags are served in the asset's `certification`, never in its `tags`, so no tag sits under it.
    const sources = [
      {
        entityType: EntityType.CLASSIFICATION,
        source: TagSource.Classification,
        parents:
          classifications.status === 'fulfilled'
            ? classifications.value.data.filter(
                (classification) =>
                  classification.name !== CERTIFICATION_CATEGORY
              )
            : [],
      },
      {
        entityType: EntityType.GLOSSARY,
        source: TagSource.Glossary,
        parents: glossaries.status === 'fulfilled' ? glossaries.value.data : [],
      },
    ];

    // Each parent is saved as its entity link, so the rule names which kind of parent it is: a classification and a
    // glossary with the same name are two options, and the server matches only tags from that source. Sorted by name
    // across kinds, so glossaries are not buried under every classification.
    const options = sortBy(
      sources.flatMap(({ entityType, source, parents }) =>
        toTagSelectOptions(parents).map(({ value, title }) => ({
          value: getEntityFeedLink(entityType, String(value)),
          title: `${title} (${tagSourceListValues()[source]})`,
        }))
      ),
      (option) => option.title.toLowerCase()
    );

    return this.filterTagOptions(options as ListItem[], searchOrValues);
  };

  public getCommonConfig = (
    entitySearchIndex: SearchIndex[] = [SearchIndex.TABLE]
  ): Fields => {
    const common = getFieldsByKeys(COMMON_ENTITY_FIELDS_KEYS, this.mapFields);

    return {
      ...common,
      [EntityReferenceFields.ENTITY_STATUS]: {
        ...common[EntityReferenceFields.ENTITY_STATUS],
        fieldSettings: {
          asyncFetch: lifecycleStatusAutocomplete(entitySearchIndex),
          showSearch: true,
          useAsyncSearch: true,
        },
      },
    };
  };

  public getEntitySpecificQueryBuilderFields(
    entitySearchIndex = [SearchIndex.TABLE]
  ): Fields {
    let configs: Fields = {};
    const configIndexMapping: Partial<Record<SearchIndex, Fields>> = {
      [SearchIndex.TABLE]: getFieldsByKeys(
        TABLE_ENTITY_FIELDS_KEYS,
        this.mapFields
      ),
      [SearchIndex.KNOWLEDGE_PAGE_INDEX]: getFieldsByKeys(
        KNOWLEDGE_PAGE_ENTITY_FIELDS_KEYS,
        this.mapFields
      ),
      [SearchIndex.GLOSSARY_TERM]: getFieldsByKeys(
        GLOSSARY_ENTITY_FIELDS_KEYS,
        this.mapFields
      ),
      [SearchIndex.DATA_PRODUCT]: getFieldsByKeys(
        DATA_PRODUCT_ENTITY_FIELDS_KEYS,
        this.mapFields
      ),
    };

    for (const index of entitySearchIndex) {
      configs = { ...configs, ...(configIndexMapping[index] ?? {}) };
    }

    const shouldAddColumnTag = entitySearchIndex.every((index) =>
      SEARCH_INDICES_WITH_COLUMNS_FIELD.includes(index)
    );
    if (shouldAddColumnTag) {
      configs = {
        ...configs,
        ...getFieldsByKeys([EntityReferenceFields.COLUMN_TAG], this.mapFields),
      };
    }

    return configs;
  }
  // Common fields that exit for all searchable entities
  public getQueryBuilderFields = ({
    entitySearchIndex = [SearchIndex.TABLE],
  }: {
    entitySearchIndex?: Array<SearchIndex>;
  }) => {
    const fieldsConfig = {
      ...this.getCommonConfig(entitySearchIndex),
      ...this.getEntitySpecificQueryBuilderFields(entitySearchIndex),
    };

    // Sort the fields according to the label
    const sortedFieldsConfig = sortBy(Object.entries(fieldsConfig), '1.label');

    return Object.fromEntries(sortedFieldsConfig);
  };

  // Overriding default configurations.
  public getInitialConfigWithoutFields = (
    modes: QueryBuilderConfigModes = {}
  ) => {
    const { showLabels = true } = modes;

    const initialConfigWithoutFields: Config = {
      ...this.baseConfig,
      types: this.configTypes,
      widgets: this.configWidgets,
      operators: this.configOperators as Operators,
      settings: {
        ...this.baseConfig.settings,
        showLabels,
        canReorder: false,
        renderSize: 'medium',
        fieldLabel: t('label.field'),
        operatorLabel: t('label.operator'),
        showNot: false,
        valueLabel: t('label.value'),
        customFieldSelectProps: {
          ...this.baseConfig.settings.customFieldSelectProps,
          popupClassName: 'json-logic-field-select',
        },
      },
    };

    return initialConfigWithoutFields;
  };

  public getQbConfigs: (
    entitySearchIndex?: Array<SearchIndex>,
    modes?: QueryBuilderConfigModes
  ) => Config = (entitySearchIndex, modes) => {
    return {
      ...this.getInitialConfigWithoutFields(modes),
      fields: {
        ...this.getQueryBuilderFields({
          entitySearchIndex,
        }),
      },
    };
  };

  // RAQB emits `{some: [var, cond]}` for group/some fields (Owners, Domain, Data Product), and JsonLogic's `some` is
  // vacuously false on an empty array — so "Is Not Set" would never match. Rewrite it as `!some(field != null)`.
  getNegativeQueryForNotContainsReverserOperation = (
    logic: Record<string, unknown>
  ) => {
    const buildNegatedSome = (
      variable: unknown,
      negated: Record<string, unknown>
    ): Record<string, unknown> | undefined => {
      if (negated.contains) {
        return { '!': { some: [variable, { contains: negated.contains }] } };
      }

      if (negated.in) {
        return { '!': { some: [variable, { in: negated.in }] } };
      }

      return undefined;
    };

    // Check if this is a "some" operation with nested "!" and "contains".
    const handleSomeOperation = (
      logic: Record<string, unknown>
    ): Record<string, unknown> | undefined => {
      if (!logic.some || !Array.isArray(logic.some)) {
        return undefined;
      }

      const [variable, condition] = logic.some as [
        unknown,
        Record<string, unknown>
      ];

      const negation = condition?.['!'];
      if (negation && typeof negation === 'object') {
        const result = buildNegatedSome(
          variable,
          negation as Record<string, unknown>
        );

        if (result) {
          return result;
        }
      }

      // Pattern generated by the "Is Not Set" (is_null) operator: {"some": [var, {"==": [field, null]}]}
      const equalsNullArgs = condition?.['=='];
      if (
        Array.isArray(equalsNullArgs) &&
        equalsNullArgs.length === 2 &&
        equalsNullArgs[1] === null
      ) {
        const [field] = equalsNullArgs;

        return { '!': { some: [variable, { '!=': [field, null] }] } };
      }

      return undefined;
    };

    const processNotContains = (
      logic: Record<string, unknown>
    ): Record<string, unknown> | unknown => {
      if (!logic || typeof logic !== 'object') {
        return logic;
      }

      const someResult = handleSomeOperation(logic);
      if (someResult !== undefined) {
        return someResult;
      }

      // Recursively process nested logic
      if (logic.and && Array.isArray(logic.and)) {
        return {
          and: logic.and.map((item: unknown) =>
            processNotContains(item as Record<string, unknown>)
          ),
        };
      }
      if (logic.or && Array.isArray(logic.or)) {
        return {
          or: logic.or.map((item: unknown) =>
            processNotContains(item as Record<string, unknown>)
          ),
        };
      }

      return logic;
    };

    return processNotContains(logic);
  };
}

const jsonLogicSearchClassBase = new JSONLogicSearchClassBase();

export default jsonLogicSearchClassBase;

export { JSONLogicSearchClassBase };
