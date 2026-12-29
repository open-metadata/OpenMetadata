/* eslint-disable max-len */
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
import { omit } from 'lodash';
import { DATA_QUALITY_DIMENSION_INDEX_FIELD } from '../constants/DataQualityDimension.constants';
import {
  MAX_COUNTED_EMPTY_TEST_SUITES,
  MAX_LINKED_TEST_SUITES,
} from '../constants/profiler.constant';
import { IncidentTimeMetricsType } from '../enums/DataQuality.enum';
import { SearchIndex } from '../enums/search.enum';
import { TestCaseStatus } from '../generated/tests/testCase';
import { TestCaseResolutionStatusTypes } from '../generated/tests/testCaseResolutionStatus';
import { DataQualityDashboardChartFilters } from '../interface/observability/dataQuality.interface';
import {
  buildDataQualityDashboardFilters,
  buildDataQualityTableFilters,
  buildMustEsFilterForDataProducts,
  buildMustEsFilterForOwner,
  buildMustEsFilterForTags,
  buildMustEsFilterForTier,
  getTableHasTestsClause,
} from '../utils/DataQuality/DataQualityPureUtils';
import { batchedDataQualityReport } from './dataQualityReportBatcher';
import { searchQuery } from './searchAPI';
import { DataQualityReportParamsType, getDataQualityReport } from './testAPI';

export const fetchEntityCoveredWithDQ = (
  filters?: DataQualityDashboardChartFilters,
  unhealthy = false
) => {
  // The selected status filters test-case charts, but must not redefine the
  // Healthy (Success + Queued) and Unhealthy (Failed + Aborted) asset groups.
  const assetFilters = filters ? omit(filters, 'testCaseStatus') : undefined;
  const mustFilter = buildDataQualityDashboardFilters({
    filters: assetFilters,
    unhealthy,
  });

  return batchedDataQualityReport({
    q: JSON.stringify({
      query: {
        bool: {
          must: mustFilter,
        },
      },
    }),
    index: 'testCase',
    aggregationQuery: `bucketName=entityWithTests:aggType=cardinality:field=originEntityFQN`,
    domain: filters?.domainFqn,
  });
};

const fetchTableCount = (mustFilter: object[], domain?: string) =>
  batchedDataQualityReport({
    q: JSON.stringify({
      query: {
        bool: {
          must: mustFilter,
        },
      },
    }),
    index: 'table',
    aggregationQuery: `bucketName=count:aggType=value_count:field=fullyQualifiedName`,
    domain,
  });

export const fetchTotalEntityCount = (
  filters?: DataQualityDashboardChartFilters
) =>
  // The table index does not contain test-case-only fields such as entityLink,
  // result status, dimension, platform, or last-run timestamp.
  fetchTableCount(buildDataQualityTableFilters(filters), filters?.domainFqn);

export const fetchTableCountWithTests = (
  filters?: DataQualityDashboardChartFilters,
  emptyTestSuiteIds: string[] = []
) =>
  fetchTableCount(
    [
      ...buildDataQualityTableFilters(filters),
      getTableHasTestsClause(emptyTestSuiteIds),
    ],
    filters?.domainFqn
  );

const fetchTableTestSuiteIds = async (
  pageSize: number,
  must: object[],
  mustNot: object[] = []
): Promise<string[]> => {
  const response = await searchQuery({
    searchIndex: SearchIndex.TEST_SUITE,
    pageNumber: 1,
    pageSize,
    queryFilter: {
      query: {
        bool: {
          must: [{ term: { basic: true } }, ...must],
          must_not: mustNot,
        },
      },
    },
    fetchSource: true,
    includeFields: ['id'],
    includeAggregations: false,
    skipDomainFilter: true,
    trackTotalHits: false,
  });

  return response.hits.hits.map((hit) => hit._source.id ?? '').filter(Boolean);
};

/** Table test suites whose test cases have all been deleted. */
export const fetchEmptyTableTestSuiteIds = () =>
  fetchTableTestSuiteIds(
    MAX_COUNTED_EMPTY_TEST_SUITES,
    [],
    [{ exists: { field: 'tests.id' } }]
  );

/**
 * Table test suites that have tests, none of which ran since `startTs`. Asks for
 * one more than a link can carry, so callers can tell the list was cut.
 */
export const fetchStaleTableTestSuiteIds = (startTs = 1) =>
  fetchTableTestSuiteIds(MAX_LINKED_TEST_SUITES + 1, [
    { exists: { field: 'tests.id' } },
    { range: { lastResultTimestamp: { lt: startTs } } },
  ]);

export const fetchTableCountInTestSuites = (
  filters: DataQualityDashboardChartFilters | undefined,
  testSuiteIds: string[]
) =>
  fetchTableCount(
    [
      ...buildDataQualityTableFilters(filters),
      { terms: { 'testSuite.id.keyword': testSuiteIds } },
    ],
    filters?.domainFqn
  );

export const fetchTestCaseSummary = (
  filters?: DataQualityDashboardChartFilters
) => {
  const mustFilter = buildDataQualityDashboardFilters({ filters });

  return batchedDataQualityReport({
    q: JSON.stringify({
      query: {
        bool: {
          must: mustFilter,
        },
      },
    }),
    index: 'testCase',
    aggregationQuery:
      'bucketName=status:aggType=terms:field=testCaseResult.testCaseStatus',
    domain: filters?.domainFqn,
  });
};

export const fetchTestCaseSummaryByDimension = (
  filters?: DataQualityDashboardChartFilters
) => {
  const mustFilter = buildDataQualityDashboardFilters({ filters });

  return batchedDataQualityReport({
    q: JSON.stringify({
      query: {
        bool: {
          must: mustFilter,
        },
      },
    }),
    index: 'testCase',
    aggregationQuery: `bucketName=dimension:aggType=terms:field=${DATA_QUALITY_DIMENSION_INDEX_FIELD},bucketName=status:aggType=terms:field=testCaseResult.testCaseStatus`,
    domain: filters?.domainFqn,
  });
};

export const fetchTestCaseSummaryByNoDimension = (
  filters?: DataQualityDashboardChartFilters
) => {
  // Apply every active test-case filter except dimension, then select documents
  // where the dimension field is absent for the dedicated No Dimension card.
  const mustFilter = buildDataQualityDashboardFilters({
    filters: filters ? omit(filters, 'dataQualityDimension') : undefined,
  });

  return batchedDataQualityReport({
    q: JSON.stringify({
      query: {
        bool: {
          must: mustFilter,
          must_not: [{ exists: { field: DATA_QUALITY_DIMENSION_INDEX_FIELD } }],
        },
      },
    }),
    index: 'testCase',
    aggregationQuery:
      'bucketName=status:aggType=terms:field=testCaseResult.testCaseStatus',
    domain: filters?.domainFqn,
  });
};

export const fetchCountOfIncidentStatusTypeByDays = (
  statuses: TestCaseResolutionStatusTypes[],
  filters?: DataQualityDashboardChartFilters
) => {
  const mustFilter = [];
  if (filters?.ownerFqn) {
    mustFilter.push(buildMustEsFilterForOwner(filters.ownerFqn, true));
  }
  if (filters?.tags && filters.tags.length > 0) {
    mustFilter.push(buildMustEsFilterForTags(filters.tags, true));
  }
  if (filters?.tier && filters.tier.length > 0) {
    mustFilter.push(buildMustEsFilterForTier(filters.tier, true));
  }
  if (filters?.dataProductFqns && filters.dataProductFqns.length > 0) {
    mustFilter.push(
      buildMustEsFilterForDataProducts(filters.dataProductFqns, 'testCase.')
    );
  }

  return batchedDataQualityReport({
    q: JSON.stringify({
      query: {
        bool: {
          must: [
            { terms: { testCaseResolutionStatusType: statuses } },
            {
              range: {
                timestamp: {
                  lte: filters?.endTs,
                  gte: filters?.startTs,
                },
              },
            },
            ...mustFilter,
          ],
        },
      },
    }),
    index: 'testCaseResolutionStatus',
    aggregationQuery:
      'bucketName=byDay:aggType=date_histogram:field=timestamp&calendar_interval=day,bucketName=newIncidents:aggType=cardinality:field=stateId',
    domain: filters?.domainFqn,
  });
};

export const fetchIncidentTimeMetrics = (
  type: IncidentTimeMetricsType,
  filters?: DataQualityDashboardChartFilters
) => {
  const mustFilter = [];
  if (filters?.ownerFqn) {
    mustFilter.push(buildMustEsFilterForOwner(filters.ownerFqn, true));
  }
  if (filters?.tags && filters.tags.length > 0) {
    mustFilter.push(buildMustEsFilterForTags(filters.tags, true));
  }
  if (filters?.tier && filters.tier.length > 0) {
    mustFilter.push(buildMustEsFilterForTier(filters.tier, true));
  }
  if (filters?.dataProductFqns && filters.dataProductFqns.length > 0) {
    mustFilter.push(
      buildMustEsFilterForDataProducts(filters.dataProductFqns, 'testCase.')
    );
  }

  return batchedDataQualityReport({
    q: JSON.stringify({
      query: {
        bool: {
          must: [
            {
              range: {
                timestamp: {
                  lte: filters?.endTs,
                  gte: filters?.startTs,
                },
              },
            },
            {
              nested: {
                path: 'metrics',
                query: {
                  bool: {
                    must: [{ match: { 'metrics.name.keyword': type } }],
                  },
                },
              },
            },
            ...mustFilter,
          ],
        },
      },
    }),
    index: 'testCaseResolutionStatus',
    aggregationQuery:
      'bucketName=byDay:aggType=date_histogram:field=timestamp&calendar_interval=day,bucketName=metrics:aggType=nested:path=metrics,bucketName=byName:aggType=terms:field=metrics.name.keyword,bucketName=avgValue:aggType=avg:field=metrics.value',
    domain: filters?.domainFqn,
  });
};

export const fetchTestCaseStatusMetricsByDays = (
  status: TestCaseStatus,
  filters?: DataQualityDashboardChartFilters
) => {
  const mustFilter = [];
  if (filters?.ownerFqn) {
    mustFilter.push(buildMustEsFilterForOwner(filters.ownerFqn, true));
  }
  if (filters?.tags && filters.tags.length > 0) {
    mustFilter.push(buildMustEsFilterForTags(filters.tags, true));
  }
  if (filters?.tier && filters.tier.length > 0) {
    mustFilter.push(buildMustEsFilterForTier(filters.tier, true));
  }
  if (filters?.dataProductFqns && filters.dataProductFqns.length > 0) {
    mustFilter.push(
      buildMustEsFilterForDataProducts(filters.dataProductFqns, 'testCase.')
    );
  }
  if (filters?.entityFQN) {
    mustFilter.push({
      term: {
        [filters.entityType
          ? `${filters.entityType}.fullyQualifiedName.keyword`
          : 'testCase.entityFQN']: filters.entityFQN,
      },
    });
  }

  return batchedDataQualityReport({
    q: JSON.stringify({
      query: {
        bool: {
          must: [
            { term: { testCaseStatus: status } },
            {
              range: {
                timestamp: {
                  lte: filters?.endTs,
                  gte: filters?.startTs,
                },
              },
            },
            ...mustFilter,
          ],
        },
      },
    }),
    index: 'testCaseResult',
    aggregationQuery:
      'bucketName=byDay:aggType=date_histogram:field=timestamp&calendar_interval=day,bucketName=newIncidents:aggType=cardinality:field=testCase.fullyQualifiedName',
    domain: filters?.domainFqn,
  });
};

// Upper bound on distinct entities (the table plus its columns) in one suite summary.
// Matches the backend's EntityBuilderConstant.MAX_AGGREGATE_SIZE.
export const TEST_CASE_SUMMARY_ENTITY_BUCKET_SIZE = 10000;
// Bucket key for tests that have never produced a result.
export const TEST_CASE_SUMMARY_NO_RESULT_KEY = 'notrun';

export const fetchTestCaseResultByTestSuiteId = (
  testSuiteId: string,
  status?: TestCaseStatus
) => {
  const params: DataQualityReportParamsType = {
    q: JSON.stringify({
      query: {
        bool: {
          must: [
            {
              bool: {
                should: [
                  {
                    nested: {
                      path: 'testSuites',
                      query: {
                        term: {
                          'testSuites.id': testSuiteId,
                        },
                      },
                    },
                  },
                  {
                    term: {
                      'testSuite.id': testSuiteId,
                    },
                  },
                ],
              },
            },
            {
              term: {
                deleted: false,
              },
            },
            ...(status
              ? [
                  {
                    term: {
                      'testCaseResult.testCaseStatus': status,
                    },
                  },
                ]
              : []),
          ],
        },
      },
    }),
    // The entity bucket needs an explicit size: terms aggregations default to 10
    // buckets, which drops tests on any column past the tenth. `missing` keeps
    // tests that have no result yet, so the total matches the test case list.
    aggregationQuery: `bucketName=entityLinks:aggType=terms:field=entityFQN&size=${TEST_CASE_SUMMARY_ENTITY_BUCKET_SIZE},bucketName=status_counts:aggType=terms:field=testCaseResult.testCaseStatus&missing=${TEST_CASE_SUMMARY_NO_RESULT_KEY}`,
    index: 'testCase',
  };

  return getDataQualityReport(params);
};
