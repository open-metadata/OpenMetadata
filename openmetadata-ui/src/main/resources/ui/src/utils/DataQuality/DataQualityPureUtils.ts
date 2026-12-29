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
  Accuracy,
  ActivityAssetUpdated,
  Completeness,
  Dimension,
  Integrity,
  Sql,
  SuccessfulTests,
  Uniqueness,
} from '@openmetadata/ui-core-components/icons';
import { compare, type Operation } from 'fast-json-patch';
import {
  cloneDeep,
  has,
  isArray,
  isEmpty,
  isNil,
  isString,
  isUndefined,
  lowerCase,
  omit,
  omitBy,
  parseInt,
  pick,
} from 'lodash';
import QueryString from 'qs';
import type { TestCaseFormType } from '../../components/DataQuality/AddDataQualityTest/AddDataQualityTest.interface';
import type { StatusData } from '../../components/DataQuality/ChartWidgets/StatusCardWidget/StatusCardWidget.interface';
import type { TestCaseSearchParams } from '../../components/DataQuality/DataQuality.interface';
import type { SearchDropdownOption } from '../../components/SearchDropdown/SearchDropdown.interface';
import { DEFAULT_DIMENSIONS_DATA } from '../../constants/DataQuality.constants';
import { DATA_QUALITY_DIMENSION_INDEX_FIELD } from '../../constants/DataQualityDimension.constants';
import { TEST_CASE_FILTERS } from '../../constants/profiler.constant';
import { EntityFields } from '../../enums/AdvancedSearch.enum';
import { DataQualityDimensions } from '../../enums/DataQuality.enum';
import { EntityType } from '../../enums/entity.enum';
import { TestCaseType } from '../../enums/TestSuite.enum';
import type { CreateTestCase } from '../../generated/api/tests/createTestCase';
import type { Table } from '../../generated/entity/data/table';
import type { TestCaseStatus } from '../../generated/entity/feed/testCaseResult';
import type { DataQualityReport } from '../../generated/tests/dataQualityReport';
import type {
  EntityReference,
  TestCase,
  TestCaseParameterValue,
} from '../../generated/tests/testCase';
import {
  TestDataType,
  type TestDefinition,
} from '../../generated/tests/testDefinition';
import { type DataQualityDashboardChartFilters } from '../../interface/observability/dataQuality.interface';
import type { TableSearchSource } from '../../interface/search.interface';
import { DataQualityPageTabs } from '../../pages/DataQuality/DataQualityPage.interface';
import type {
  ListTestCaseParamsBySearch,
  TestCaseExportFilters,
} from '../../rest/testAPI';
import { formatDate } from '../date-time/DateTimeUtils';
import { CUSTOM_DATE_RANGE_KEY } from '../DatePickerMenuUtils';
import { getDomainSubtreeClauses } from '../DomainFilterUtils';
import EntityLink from '../EntityLink';
import { getColumnNameFromEntityLink } from '../EntityPureUtils';
import { getEntityFQN } from '../FeedUtilsPure';
import { getDataQualityPagePath } from '../RouterUtils';
import { generateEntityLink, getTierTags } from '../TablePureUtils';

const COLUMNS_ENTITY_LINK_SEGMENT = '::columns::';

export const buildTestCaseParams = (
  params: ListTestCaseParamsBySearch | undefined,
  filters: string[]
): ListTestCaseParamsBySearch => {
  if (!params) {
    return {};
  }

  const filterParams = (
    paramKey: keyof ListTestCaseParamsBySearch,
    filterKey: string
  ) => (filters.includes(filterKey) ? { [paramKey]: params[paramKey] } : {});

  return {
    ...filterParams('endTimestamp', TEST_CASE_FILTERS.lastRun),
    ...filterParams('startTimestamp', TEST_CASE_FILTERS.lastRun),
    ...filterParams('entityLink', TEST_CASE_FILTERS.table),
    ...filterParams('testPlatforms', TEST_CASE_FILTERS.platform),
    ...filterParams('testCaseType', TEST_CASE_FILTERS.type),
    ...filterParams('testCaseStatus', TEST_CASE_FILTERS.status),
    ...filterParams('tags', TEST_CASE_FILTERS.tags),
    ...filterParams('tier', TEST_CASE_FILTERS.tier),
    ...filterParams('serviceName', TEST_CASE_FILTERS.service),
    ...filterParams('dataQualityDimension', TEST_CASE_FILTERS.dimension),
    ...filterParams('dataProductFqn', TEST_CASE_FILTERS.dataProduct),
  };
};

export const createTestCaseParameters = (
  params?: Record<string, string | { [key: string]: string }[]>,
  selectedDefinition?: TestDefinition
): TestCaseParameterValue[] | undefined => {
  return params
    ? Object.entries(params).reduce((acc, [key, value]) => {
        const paramDef = selectedDefinition?.parameterDefinition?.find(
          (param) => param.name === key
        );

        if (paramDef?.dataType === TestDataType.Array && isArray(value)) {
          const arrayValues = value.map((item) => item.value).filter(Boolean);
          if (arrayValues.length) {
            acc.push({ name: key, value: JSON.stringify(arrayValues) });
          }
        } else if (!isNil(value)) {
          acc.push({ name: key, value: value as string });
        }

        return acc;
      }, [] as TestCaseParameterValue[])
    : params;
};

/**
 * The form holds the dimension by name; the test case holds a reference to the dimension
 * entity. An unchanged name keeps the existing reference so no patch operation is emitted,
 * and a new one is sent without an id — the server resolves the dimension by name and fails
 * the request if it does not exist.
 */
const toDimensionReference = (
  dimensionName: string | undefined,
  testCase: TestCase
): EntityReference | undefined => {
  if (!dimensionName) {
    return undefined;
  }
  if (testCase.dataQualityDimension?.name === dimensionName) {
    return testCase.dataQualityDimension;
  }

  return {
    type: 'dataQualityDimension',
    name: dimensionName,
    fullyQualifiedName: dimensionName,
  } as EntityReference;
};

export interface CreateUpdatedTestCasePatchArgs {
  testCase: TestCase;
  value: TestCaseFormType;
  createTestCaseObject: Partial<CreateTestCase>;
  showOnlyParameter?: boolean;
  isComputeRowCountFieldVisible: boolean;
  /**
   * Dimension the test case inherits from its test definition, used to tell an
   * untouched prefill apart from a deliberate override.
   */
  inheritedDimension?: string;
}

const resolvePatchedDescription = (
  showOnlyParameter: boolean | undefined,
  testCase: TestCase,
  value: TestCaseFormType
): string | undefined => {
  if (showOnlyParameter) {
    return testCase.description;
  }

  return isEmpty(value.description) ? undefined : value.description;
};

const resolvePatchedTags = (
  showOnlyParameter: boolean | undefined,
  rebuiltTags: TestCase['tags'],
  testCase: TestCase
): TestCase['tags'] => {
  const hasNoTagChanges = isEmpty(rebuiltTags) && isEmpty(testCase.tags);

  return showOnlyParameter || hasNoTagChanges ? testCase.tags : rebuiltTags;
};

const resolvePatchedDimensionColumns = (
  testCase: TestCase,
  value: TestCaseFormType
) => {
  if (isUndefined(value.dimensionColumns)) {
    return testCase.dimensionColumns;
  }

  return value.dimensionColumns || undefined;
};

const resolvePatchedTopDimensions = (
  testCase: TestCase,
  value: TestCaseFormType
) => {
  if (isUndefined(value.topDimensions)) {
    return testCase.topDimensions;
  }

  return value.topDimensions ?? undefined;
};

/**
 * The dimension field is rendered (and prefilled) in both the full form and the
 * parameter-only drawer — it is part of the parameter box on the test case result
 * page — so a submitted empty value means the user cleared the override and the
 * patch must drop it. Only a missing key counts as untouched.
 *
 * A test case that carries no dimension of its own inherits the one of its test
 * definition, and that inherited value is what the field is prefilled with.
 * Submitting it back unchanged — editing a parameter, say — must leave the test
 * case inheriting instead of pinning today's default as an override, so it
 * counts as untouched too.
 */
const resolvePatchedDimension = (
  testCase: TestCase,
  value: TestCaseFormType,
  inheritedDimension: string | undefined
): EntityReference | undefined => {
  if (!has(value, 'dataQualityDimension')) {
    return testCase.dataQualityDimension;
  }

  const isUntouchedInheritedValue =
    isUndefined(testCase.dataQualityDimension) &&
    value.dataQualityDimension === inheritedDimension;

  return isUntouchedInheritedValue
    ? testCase.dataQualityDimension
    : toDimensionReference(value.dataQualityDimension, testCase);
};

export const createUpdatedTestCasePatch = ({
  testCase,
  value,
  createTestCaseObject,
  showOnlyParameter,
  isComputeRowCountFieldVisible,
  inheritedDimension,
}: CreateUpdatedTestCasePatchArgs): Operation[] => {
  const tierTag = testCase.tags ? getTierTags(testCase.tags) : undefined;
  const rebuiltTags = [
    ...(tierTag ? [tierTag] : []),
    ...(value.tags ?? []),
    ...(value.glossaryTerms ?? []),
  ];
  const updatedTestCase = {
    ...testCase,
    ...createTestCaseObject,
    description: resolvePatchedDescription(showOnlyParameter, testCase, value),
    displayName: showOnlyParameter ? testCase?.displayName : value.displayName,
    computePassedFailedRowCount: isComputeRowCountFieldVisible
      ? value.computePassedFailedRowCount
      : testCase?.computePassedFailedRowCount,
    tags: resolvePatchedTags(showOnlyParameter, rebuiltTags, testCase),
    dimensionColumns: resolvePatchedDimensionColumns(testCase, value),
    topDimensions: resolvePatchedTopDimensions(testCase, value),
    dataQualityDimension: resolvePatchedDimension(
      testCase,
      value,
      inheritedDimension
    ),
  };

  return compare(testCase, updatedTestCase);
};

export const getTestCaseFiltersValue = (
  values: TestCaseSearchParams,
  selectedFilter: string[]
) => {
  const { lastRunRange, tableFqn } = values;
  const startTimestamp = lastRunRange?.startTs;
  const endTimestamp = lastRunRange?.endTs;
  const entityLink = tableFqn ? generateEntityLink(tableFqn) : undefined;

  const apiParams = {
    ...omit(values, ['lastRunRange', 'tableFqn', 'searchValue']),
    startTimestamp,
    endTimestamp,
    entityLink,
  };

  const updatedParams = omitBy(
    buildTestCaseParams(apiParams, selectedFilter),
    isUndefined
  );

  return updatedParams;
};

/**
 * The filters the test case list sends to `/search/list`. The Bulk Edit export
 * is built from the same params so it loads the rows the list showed.
 */
export const getTestCaseListFilterParams = (
  params: TestCaseSearchParams,
  selectedFilter: string[],
  searchValue?: string
): ListTestCaseParamsBySearch => ({
  ...getTestCaseFiltersValue(params, selectedFilter),
  testCaseStatus: isEmpty(params?.testCaseStatus)
    ? undefined
    : params?.testCaseStatus,
  q: searchValue || undefined,
});

const TEST_CASE_EXPORT_FILTER_KEYS: (keyof TestCaseExportFilters)[] = [
  'testCaseStatus',
  'testCaseType',
  'entityLink',
  'tags',
  'tier',
  'owner',
  'q',
  'testPlatforms',
  'dataQualityDimension',
  'serviceName',
  'dataProductFqn',
  'startTimestamp',
  'endTimestamp',
];

const isEmptyFilterValue = (value: unknown) =>
  isNil(value) || ((isString(value) || isArray(value)) && isEmpty(value));

/**
 * Keeps only the list params the test case export accepts. Paging, sorting and
 * listing-only params such as `fields` or `include` must not reach the export.
 */
export const getTestCaseExportFilters = (
  params?: ListTestCaseParamsBySearch
): TestCaseExportFilters =>
  omitBy(
    pick(params ?? {}, TEST_CASE_EXPORT_FILTER_KEYS),
    isEmptyFilterValue
  ) as TestCaseExportFilters;

/**
 * Bulk Edit carries the export filters in its URL, next to
 * `sourceEntityType`, so a reload keeps the rows the user opened it with.
 */
export const getTestCaseBulkEditSearch = (
  sourceEntityType?: string,
  filters?: TestCaseExportFilters
) =>
  QueryString.stringify(
    { sourceEntityType, ...getTestCaseExportFilters(filters) },
    // Only the comma joining array items stays raw, so a comma inside a
    // value (e.g. the search text) is not split back into an array.
    {
      arrayFormat: 'comma',
      encodeValuesOnly: true,
      skipNulls: true,
      addQueryPrefix: true,
    }
  );

export const getTestCaseExportFiltersFromSearch = (search: string) =>
  getTestCaseExportFilters(
    QueryString.parse(search, {
      ignoreQueryPrefix: true,
      comma: true,
    }) as ListTestCaseParamsBySearch
  );

export const transformToTestCaseStatusObject = (
  data: DataQualityReport['data']
) => {
  const outputData = {
    success: 0,
    failed: 0,
    aborted: 0,
    total: 0,
  };

  const updatedData = data.reduce((acc, item) => {
    const count = parseInt(item.document_count);
    const status = item['testCaseResult.testCaseStatus'];

    // The chart renders only these known statuses, so its total must exclude
    // unknown aggregation buckets as well.
    if (status === 'success') {
      acc.success += count;
      acc.total += count;
    } else if (status === 'failed') {
      acc.failed += count;
      acc.total += count;
    } else if (status === 'aborted') {
      acc.aborted += count;
      acc.total += count;
    }

    return acc;
  }, outputData);

  return updatedData;
};

export const buildMustEsFilterForTags = (
  tags: string[],
  isTestCaseResult = false
) => {
  return {
    nested: {
      path: isTestCaseResult ? 'testCase.tags' : 'tags',
      query: {
        bool: {
          should: tags.map((tag) => ({
            match: {
              [isTestCaseResult ? 'testCase.tags.tagFQN' : 'tags.tagFQN']: tag,
            },
          })),
        },
      },
    },
  };
};

export const buildMustEsFilterForOwner = (
  ownerFqn: string,
  isTestCaseResult = false
) => {
  const path = isTestCaseResult ? 'testCase.owners' : 'owners';
  const field = isTestCaseResult ? 'testCase.owners.name' : 'owners.name';

  return {
    nested: {
      path,
      query: {
        term: {
          [field]: ownerFqn,
        },
      },
    },
  };
};

export const buildMustEsFilterForTier = (
  tiers: string[],
  isTestCaseResult = false
) => {
  const field = isTestCaseResult ? 'testCase.tier.tagFQN' : 'tier.tagFQN';

  return {
    bool: {
      should: tiers.map((tier) => ({
        term: { [field]: tier },
      })),
      minimum_should_match: 1,
    },
  };
};

export const buildMustEsFilterForDataProducts = (
  dataProductFqns: string[],
  testCaseFieldPrefix = ''
) => {
  const field = `${testCaseFieldPrefix}dataProducts.fullyQualifiedName`;

  return {
    bool: {
      should: dataProductFqns.map((fqn) => ({
        term: { [field]: fqn },
      })),
      minimum_should_match: 1,
    },
  };
};

/**
 * Builds only filters backed by fields in the table index. Test-case filters
 * must stay out of this query so values such as Column do not exclude all
 * table documents while calculating total asset coverage.
 */
export const buildDataQualityTableFilters = (
  filters?: DataQualityDashboardChartFilters
) => {
  const mustFilter = [];

  if (filters?.ownerFqn) {
    mustFilter.push(buildMustEsFilterForOwner(filters.ownerFqn));
  }

  if (filters?.tags?.length) {
    mustFilter.push({
      bool: {
        should: filters.tags.map((tag) => ({
          term: { 'tags.tagFQN': tag },
        })),
      },
    });
  }

  if (filters?.tier?.length) {
    mustFilter.push({
      bool: {
        should: filters.tier.map((tier) => ({
          term: { 'tier.tagFQN': tier },
        })),
      },
    });
  }

  if (filters?.certification?.length) {
    mustFilter.push({
      bool: {
        should: filters.certification.map((fqn) => ({
          term: { 'certification.tagLabel.tagFQN': fqn },
        })),
      },
    });
  }

  if (filters?.dataProductFqns?.length) {
    mustFilter.push(buildMustEsFilterForDataProducts(filters.dataProductFqns));
  }

  if (filters?.entityFQN) {
    mustFilter.push({
      term: { 'fullyQualifiedName.keyword': filters.entityFQN },
    });
  }

  if (filters?.serviceName) {
    mustFilter.push({
      term: { 'service.name.keyword': filters.serviceName },
    });
  }

  mustFilter.push({ term: { deleted: false } });

  return mustFilter;
};

/**
 * Explore filter for the Data Assets Coverage "Not covered" segment. The chart
 * counts coverage from test-case results in the selected time range, which the
 * table index cannot express, so "no test suite" is the closest table-level match.
 */
/**
 * Matches table documents that have at least one test case. A table keeps its
 * test suite after its last test is deleted, so those empty suites are excluded.
 */
export const getTableHasTestsClause = (emptyTestSuiteIds: string[] = []) => {
  const hasTestSuite = { exists: { field: 'testSuite.id' } };

  return isEmpty(emptyTestSuiteIds)
    ? hasTestSuite
    : {
        bool: {
          must: [hasTestSuite],
          must_not: [{ terms: { 'testSuite.id.keyword': emptyTestSuiteIds } }],
        },
      };
};

// Explore filter for the tables a coverage chart segment counts.
const buildCoverageTablesQueryFilter = (
  filters: DataQualityDashboardChartFilters | undefined,
  must: object[],
  mustNot: object[]
) => ({
  query: {
    bool: {
      must: [
        {
          bool: {
            should: [
              {
                term: { [EntityFields.ENTITY_TYPE_KEYWORD]: EntityType.TABLE },
              },
            ],
          },
        },
        ...buildDataQualityTableFilters(filters),
        // The chart scopes counts by domain (and its sub-domains) through the
        // API's domain param, so the domain has to travel as an explicit clause here.
        ...(filters?.domainFqn
          ? [{ bool: { should: getDomainSubtreeClauses(filters.domainFqn) } }]
          : []),
        ...must,
      ],
      ...(isEmpty(mustNot) ? {} : { must_not: mustNot }),
    },
  },
});

// Covered tables are the ones with tests, minus those not run. Asking for them
// this way keeps the id lists short however many tables are covered.
export const getCoveredTablesQueryFilter = (
  notRunTestSuiteIds: string[],
  emptyTestSuiteIds: string[],
  filters?: DataQualityDashboardChartFilters
) =>
  buildCoverageTablesQueryFilter(
    filters,
    [getTableHasTestsClause(emptyTestSuiteIds)],
    isEmpty(notRunTestSuiteIds)
      ? []
      : [{ terms: { 'testSuite.id.keyword': notRunTestSuiteIds } }]
  );

export const getNotCoveredTablesQueryFilter = (
  filters?: DataQualityDashboardChartFilters,
  emptyTestSuiteIds: string[] = []
) =>
  buildCoverageTablesQueryFilter(
    filters,
    [],
    [getTableHasTestsClause(emptyTestSuiteIds)]
  );

export const getNotRunTablesQueryFilter = (
  testSuiteIds: string[],
  filters?: DataQualityDashboardChartFilters
) =>
  buildCoverageTablesQueryFilter(
    filters,
    [{ terms: { 'testSuite.id.keyword': testSuiteIds } }],
    []
  );

const buildDataQualityDimensionFilter = (dimension: string) => {
  // No Dimension is represented by an absent field in the search document,
  // matching the Test Cases listing endpoint's filter semantics.
  if (dimension === DataQualityDimensions.NoDimension) {
    return {
      bool: {
        must_not: [{ exists: { field: DATA_QUALITY_DIMENSION_INDEX_FIELD } }],
      },
    };
  }

  return { term: { [DATA_QUALITY_DIMENSION_INDEX_FIELD]: dimension } };
};

type EsFilterClause = Record<string, unknown>;

/** Owner/tagging-related filters (unhealthy status, owner, certification, tags, tier, data products). */
const buildOwnershipAndTaggingFilters = (
  filters: DataQualityDashboardChartFilters | undefined,
  unhealthy: boolean
): EsFilterClause[] => {
  const clauses: EsFilterClause[] = [];

  if (unhealthy) {
    clauses.push({
      terms: {
        // The latest status is stored under testCaseResult in the testCase
        // index; the top-level testCaseStatus field belongs to result documents.
        'testCaseResult.testCaseStatus': ['Failed', 'Aborted'],
      },
    });
  }

  if (filters?.ownerFqn) {
    clauses.push(buildMustEsFilterForOwner(filters.ownerFqn));
  }

  if (filters?.certification) {
    clauses.push({
      bool: {
        should: filters.certification.map((fqn) => ({
          term: { 'certification.tagLabel.tagFQN': fqn },
        })),
      },
    });
  }

  if (filters?.tags && filters.tags.length > 0) {
    clauses.push(buildMustEsFilterForTags(filters.tags));
  }

  if (filters?.tier && filters.tier.length > 0) {
    clauses.push(buildMustEsFilterForTier(filters.tier));
  }

  if (filters?.dataProductFqns && filters.dataProductFqns.length > 0) {
    clauses.push(buildMustEsFilterForDataProducts(filters.dataProductFqns));
  }

  return clauses;
};

/** Entity/service/platform/dimension-related filters. */
const buildEntityAndServiceFilters = (
  filters: DataQualityDashboardChartFilters | undefined
): EsFilterClause[] => {
  const clauses: EsFilterClause[] = [];

  if (filters?.entityFQN) {
    clauses.push({
      term: { originEntityFQN: filters.entityFQN },
    });
  }

  if (filters?.serviceName) {
    clauses.push({
      term: {
        'service.name.keyword': filters.serviceName,
      },
    });
  }

  if (filters?.testPlatforms) {
    clauses.push({
      terms: {
        testPlatforms: filters.testPlatforms,
      },
    });
  }

  if (filters?.dataQualityDimension) {
    clauses.push(buildDataQualityDimensionFilter(filters.dataQualityDimension));
  }

  return clauses;
};

/** Status/type/time-range-related filters. */
const buildStatusTypeAndTimeFilters = (
  filters: DataQualityDashboardChartFilters | undefined
): EsFilterClause[] => {
  const clauses: EsFilterClause[] = [];

  if (!isEmpty(filters?.testCaseStatus)) {
    // Elasticsearch `term` only accepts one value; URL-backed multi-selects
    // need `terms` so the selected statuses are matched with OR semantics.
    if (isArray(filters?.testCaseStatus)) {
      clauses.push({
        terms: {
          'testCaseResult.testCaseStatus': filters.testCaseStatus,
        },
      });
    } else {
      clauses.push({
        term: {
          'testCaseResult.testCaseStatus': filters?.testCaseStatus,
        },
      });
    }
  }

  if (filters?.testCaseType) {
    if (filters.testCaseType === TestCaseType.table) {
      clauses.push({
        bool: { must_not: [{ regexp: { entityLink: '.*::columns::.*' } }] },
      });
    }

    if (filters.testCaseType === TestCaseType.column) {
      clauses.push({ regexp: { entityLink: '.*::columns::.*' } });
    }
  }

  if (filters?.startTs && filters?.endTs) {
    clauses.push({
      range: {
        'testCaseResult.timestamp': {
          gte: filters.startTs,
          lte: filters.endTs,
        },
      },
    });
  }

  return clauses;
};

/** Builds the complete filter set supported by the testCase index. */
export const buildDataQualityDashboardFilters = (data: {
  filters?: DataQualityDashboardChartFilters;
  unhealthy?: boolean;
  /** Retained for compatibility with callers using the former table mode. */
  isTableApi?: boolean;
}) => {
  const { filters, unhealthy = false, isTableApi = false } = data;

  // Route legacy table-mode calls through the dedicated builder so private
  // consumers keep their existing contract without mixing index field sets.
  if (isTableApi) {
    return buildDataQualityTableFilters(filters);
  }

  const mustFilter = [
    ...buildOwnershipAndTaggingFilters(filters, unhealthy),
    ...buildEntityAndServiceFilters(filters),
    ...buildStatusTypeAndTimeFilters(filters),
  ];

  mustFilter.push({
    term: {
      deleted: false,
    },
  });

  return mustFilter;
};

export const getDimensionIcon = (dimension: DataQualityDimensions) => {
  switch (dimension) {
    case DataQualityDimensions.Accuracy:
      return Accuracy;
    case DataQualityDimensions.Consistency:
      return ActivityAssetUpdated;
    case DataQualityDimensions.Completeness:
      return Completeness;
    case DataQualityDimensions.Integrity:
      return Integrity;
    case DataQualityDimensions.SQL:
      return Sql;
    case DataQualityDimensions.Uniqueness:
      return Uniqueness;
    case DataQualityDimensions.Validity:
      return SuccessfulTests;
    default:
      return Dimension;
  }
};

const DIMENSION_ICON_CLASS: Partial<Record<DataQualityDimensions, string>> = {
  [DataQualityDimensions.Accuracy]: 'tw:text-utility-blue-500',
  [DataQualityDimensions.Completeness]: 'tw:text-utility-blue-700',
  [DataQualityDimensions.Consistency]: 'tw:text-utility-warning-500',
  [DataQualityDimensions.Integrity]: 'tw:text-utility-error-500',
  [DataQualityDimensions.SQL]: 'tw:text-utility-brand-900',
  [DataQualityDimensions.Uniqueness]: 'tw:text-utility-brand-900',
  [DataQualityDimensions.Validity]: 'tw:text-utility-green-500',
};

export const getDimensionIconClassName = (dimension: DataQualityDimensions) =>
  DIMENSION_ICON_CLASS[dimension] ?? 'tw:text-utility-blue-700';

export const convertSearchSourceToTable = (
  searchSource: TableSearchSource
): Table =>
  ({
    ...searchSource,
    columns: searchSource.columns || [],
  } as Table);

export type TestCaseCountByStatus = {
  success: number;
  failed: number;
  aborted: number;
  total: number;
};

export const calculateTestCaseStatusCounts = (
  testCases: Array<{
    testCaseResult?: { testCaseStatus?: string };
  }>
): TestCaseCountByStatus => {
  return (testCases || []).reduce(
    (acc, testCase) => {
      const status = lowerCase(testCase.testCaseResult?.testCaseStatus);
      if (status) {
        switch (status) {
          case 'success':
            acc.success++;

            break;
          case 'failed':
            acc.failed++;

            break;
          case 'aborted':
            acc.aborted++;

            break;
        }
        acc.total++;
      }

      return acc;
    },
    { success: 0, failed: 0, aborted: 0, total: 0 }
  );
};

export const aggregateTestResultsByEntity = (
  data: Array<{
    document_count: string;
    entityFQN: string;
    'testCaseResult.testCaseStatus': string;
  }>
): Record<string, TestCaseCountByStatus> => {
  const overallTotal = {
    failed: 0,
    success: 0,
    aborted: 0,
    total: 0,
  };

  const entities = data.reduce((acc, item) => {
    const entity = item.entityFQN;
    const status = item['testCaseResult.testCaseStatus'];
    const count = parseInt(item.document_count, 10);

    if (!acc[entity]) {
      acc[entity] = {
        failed: 0,
        success: 0,
        aborted: 0,
        total: 0,
      };
    }

    // Tests without a displayed result status still contribute to the total.
    if (status === 'failed' || status === 'success' || status === 'aborted') {
      acc[entity][status] += count;
      overallTotal[status] += count;
    }

    acc[entity].total += count;
    overallTotal.total += count;

    return acc;
  }, {} as Record<string, Record<string, number>>);

  return {
    ...entities,
    total: overallTotal,
  };
};

export const getServiceTypeForTestDefinition = (
  table?: Table
): string | undefined => {
  return table?.serviceType;
};

export function getColumnFilterOptions(
  items: TestCase[]
): SearchDropdownOption[] {
  const withColumn = items.filter((tc) =>
    tc.entityLink?.includes(COLUMNS_ENTITY_LINK_SEGMENT)
  );
  const pairs = withColumn.map((tc) => {
    const tableFqn = getEntityFQN(tc.entityLink);
    const colName = getColumnNameFromEntityLink(tc.entityLink);

    return {
      key: `${tableFqn}::${colName ?? ''}`,
      label: colName ?? '--',
    };
  });
  const seen = new Set<string>();

  return pairs.filter((p) => {
    if (seen.has(p.key)) {
      return false;
    }

    seen.add(p.key);

    return true;
  });
}

export function getSelectedOptionsFromKeys(
  keys: string[],
  options: SearchDropdownOption[],
  getDefaultLabel: (key: string) => string
): SearchDropdownOption[] {
  return keys.map((key) => {
    const opt = options.find((o) => o.key === key);

    return opt ?? { key, label: getDefaultLabel(key) };
  });
}

export function filterTestCasesByTableAndColumn(
  items: TestCase[],
  filterTables: string[],
  filterColumns: string[]
): TestCase[] {
  let result = items;
  if (filterTables.length > 0) {
    const tableSet = new Set(filterTables);
    result = result.filter((tc) => tableSet.has(getEntityFQN(tc.entityLink)));
  }
  if (filterColumns.length > 0) {
    const columnSet = new Set(filterColumns);
    result = result.filter((tc) => {
      if (!tc.entityLink?.includes(COLUMNS_ENTITY_LINK_SEGMENT)) {
        return false;
      }

      const tableFqn = getEntityFQN(tc.entityLink);
      const colName = getColumnNameFromEntityLink(tc.entityLink);

      return columnSet.has(`${tableFqn}::${colName ?? ''}`);
    });
  }

  return result;
}

export const COLUMN_AGGREGATE_FIELD = 'columns.name.keyword';

export function getEntityLinkForColumnFilter(
  tableFqn: string,
  columnName: string
): string {
  return EntityLink.getTableEntityLink(tableFqn, columnName);
}

export function parseColumnAggregateBuckets(
  buckets: { key?: string }[],
  tableFqn?: string
): SearchDropdownOption[] {
  const seen = new Set<string>();

  return (buckets ?? []).reduce<SearchDropdownOption[]>((acc, b) => {
    const colKey = b.key ?? '';
    const key = tableFqn ? `${tableFqn}::${colKey}` : colKey;
    if (!key || seen.has(key)) {
      return acc;
    }
    seen.add(key);
    acc.push({ key, label: colKey });

    return acc;
  }, []);
}

export function getColumnFilterEntityLink(
  columnFilterKey: string
): string | undefined {
  if (
    !columnFilterKey.includes('::') ||
    columnFilterKey.includes(COLUMNS_ENTITY_LINK_SEGMENT) ||
    columnFilterKey.startsWith('<#E')
  ) {
    return undefined;
  }
  const lastSep = columnFilterKey.lastIndexOf('::');
  const tableFqn = columnFilterKey.slice(0, lastSep);
  const columnName = columnFilterKey.slice(lastSep + 2);

  return getEntityLinkForColumnFilter(tableFqn, columnName);
}

export function getColumnNameFromColumnFilterKey(
  columnFilterKey: string
): string | undefined {
  if (!columnFilterKey?.trim()) {
    return undefined;
  }

  return columnFilterKey.includes('::')
    ? columnFilterKey.slice(columnFilterKey.lastIndexOf('::') + 2)
    : columnFilterKey;
}

/**
 * Builds a test-case list link that preserves the dashboard slice represented
 * by the clicked card or chart segment. Dashboard timestamps are serialized as
 * lastRunRange because that is the date-filter shape consumed by the list page.
 */
export const getTestCaseListPath = (
  filters?: DataQualityDashboardChartFilters,
  overrides?: Partial<TestCaseSearchParams>
) => ({
  pathname: getDataQualityPagePath(DataQualityPageTabs.TEST_CASES),
  search: QueryString.stringify(
    {
      testCaseStatus: filters?.testCaseStatus,
      lastRunRange:
        filters?.startTs && filters.endTs
          ? {
              startTs: filters.startTs,
              endTs: filters.endTs,
              // Mark redirected timestamps as a custom range so the Test Cases
              // Last Run control displays the exact dashboard selection.
              key: CUSTOM_DATE_RANGE_KEY,
              title: `${formatDate(filters.startTs, true)} -> ${formatDate(
                filters.endTs,
                true
              )}`,
            }
          : undefined,
      tags: filters?.tags,
      tier: filters?.tier?.[0],
      dataProductFqn: filters?.dataProductFqns?.[0],
      tableFqn: filters?.entityFQN,
      serviceName: filters?.serviceName,
      testPlatforms: filters?.testPlatforms,
      dataQualityDimension: filters?.dataQualityDimension,
      testCaseType: filters?.testCaseType,
      ...overrides,
    },
    { arrayFormat: 'brackets' }
  ),
});

export const getTestCaseTabPath = (
  testCaseStatus: TestCaseStatus | TestCaseStatus[],
  filters?: DataQualityDashboardChartFilters
) => getTestCaseListPath(filters, { testCaseStatus });

export const transformToTestCaseStatusByDimension = (
  inputData: DataQualityReport['data']
): StatusData[] => {
  const result: { [key: string]: StatusData } = cloneDeep(
    DEFAULT_DIMENSIONS_DATA
  );

  inputData.forEach((item) => {
    // The report keys each row by the aggregated Elasticsearch field name, not by the
    // bucketName -- see SearchAggregation, which collects `field` into `dimensions`. The
    // sibling `testCaseResult.testCaseStatus` key is the same shape.
    const {
      document_count,
      'testCaseResult.testCaseStatus': status,
      [DATA_QUALITY_DIMENSION_INDEX_FIELD]:
        dataQualityDimension = DataQualityDimensions.NoDimension,
    } = item;
    const count = parseInt(document_count, 10);

    if (!result[dataQualityDimension]) {
      result[dataQualityDimension] = {
        title: dataQualityDimension,
        success: 0,
        failed: 0,
        aborted: 0,
        total: 0,
      };
    }

    if (status === 'success') {
      result[dataQualityDimension].success += count;
    } else if (status === 'failed') {
      result[dataQualityDimension].failed += count;
    } else if (status === 'aborted') {
      result[dataQualityDimension].aborted += count;
    }

    result[dataQualityDimension].total += count;
  });

  return Object.values(result);
};
