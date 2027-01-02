/*
 *  Copyright 2022 Collate.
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

import { AxiosResponse } from 'axios';
import { Operation } from 'fast-json-patch';
import { PagingResponse, RestoreRequestType } from 'Models';
import { SORT_ORDER } from '../enums/common.enum';
import { DataQualityDimensions } from '../enums/DataQuality.enum';
import { TestCaseType, TestSuiteType } from '../enums/TestSuite.enum';
import {
  BundleSuiteBulkAddRequestClass,
  Filter as BundleSuiteBulkAddFilter,
  Mode as BundleSuiteBulkAddMode,
} from '../generated/api/tests/bundleSuiteBulkAddRequest';
import type { BundleSuiteBulkRemoveRequest } from '../generated/api/tests/bundleSuiteBulkRemoveRequest';
import { CreateTestCase } from '../generated/api/tests/createTestCase';
import { CreateTestDefinition } from '../generated/api/tests/createTestDefinition';
import { CreateTestSuite } from '../generated/api/tests/createTestSuite';
import { DataQualityReport } from '../generated/tests/dataQualityReport';
import { DataQualityReportBatchRequest } from '../generated/tests/dataQualityReportBatchRequest';
import { DataQualityReportBatchResponse } from '../generated/tests/dataQualityReportBatchResponse';
import {
  TableData,
  TestCase,
  TestCaseDimensionResult,
  TestCaseResult,
  TestCaseStatus,
} from '../generated/tests/testCase';
import {
  EntityType,
  TestDefinition,
  TestPlatform,
} from '../generated/tests/testDefinition';
import { TestSuite, TestSummary } from '../generated/tests/testSuite';
import { EntityHistory } from '../generated/type/entityHistory';
import { Include } from '../generated/type/include';
import { Paging } from '../generated/type/paging';
import { ListParams } from '../interface/API.interface';
import { CSVImportAsyncResponse } from '../interface/entity/csv.interface';
import { getEncodedFqn } from '../utils/StringUtils';
import APIClient from './axiosClient';

export type ListTestSuitePrams = ListParams & {
  testSuiteType?: TestSuiteType;
  includeEmptyTestSuites?: boolean;
};
export type ListTestSuitePramsBySearch = ListTestSuitePrams & {
  q?: string;
  sortType?: SORT_ORDER;
  sortNestedMode?: string[];
  sortNestedPath?: string;
  sortField?: string;
  owner?: string;
  offset?: number;
};

export type ListTestCaseParams = ListParams & {
  entityLink?: string;
  entityFQN?: string;
  columnName?: string;
  testSuiteId?: string;
  includeAllTests?: boolean;
  testCaseStatus?: TestCaseStatus;
  testCaseType?: TestCaseType;
};
export type ListTestCaseParamsBySearch = Omit<
  ListTestCaseParams,
  'testCaseStatus'
> & {
  q?: string;
  sortType?: SORT_ORDER;
  sortField?: string;
  startTimestamp?: number;
  endTimestamp?: number;
  testPlatforms?: TestPlatform[];
  offset?: number;
  owner?: string;
  tags?: string;
  tier?: string;
  serviceName?: string;
  dataQualityDimension?: string;
  followedBy?: string;
  dataProductFqn?: string;
  testDefinition?: string;
  includePermissions?: boolean;
  testCaseStatus?: TestCaseStatus | TestCaseStatus[];
};

/**
 * The test case list filters that `/name/{name}/export` and `/exportAsync`
 * accept, so an export selects the rows the user filtered the list to.
 */
export type TestCaseExportFilters = Pick<
  ListTestCaseParamsBySearch,
  | 'testCaseStatus'
  | 'testCaseType'
  | 'entityLink'
  | 'tags'
  | 'tier'
  | 'owner'
  | 'q'
  | 'testPlatforms'
  | 'dataQualityDimension'
  | 'serviceName'
  | 'dataProductFqn'
  | 'startTimestamp'
  | 'endTimestamp'
>;

export type ListTestDefinitionsParams = ListParams & {
  entityType?: EntityType;
  testPlatform?: TestPlatform;
  supportedDataType?: string;
  enabled?: boolean;
  supportedService?: string;
  /** Free-text match against the test definition name and display name. */
  q?: string;
  /** One of `displayName`, `entityType`, `testPlatforms`. */
  sortField?: string;
  sortOrder?: 'asc' | 'desc';
  /** Also return each listed definition's permissions in `entityPermissions`, keyed by id. */
  includePermissions?: boolean;
};

export type ListTestCaseResultsParams = Omit<
  ListParams,
  'fields' | 'include'
> & {
  startTs?: number;
  endTs?: number;
};

export type ListTestCaseSearchResultsParams = {
  q?: string;
  startTimestamp?: number;
  endTimestamp?: number;
  offset?: number;
  limit?: number;
  fields?: string[];
  testCaseStatus?: TestCaseStatus;
  testCaseFQN?: string;
  testSuiteId?: string;
  latest?: boolean;
  testCaseType?: TestCaseType;
  dataQualityDimension?: DataQualityDimensions;
};

export type AddTestCaseToLogicalTestSuiteType = {
  testCaseIds: string[];
  testSuiteId: string;
};

export type DataQualityReportParamsType = {
  q?: string;
  aggregationQuery: string;
  index: string;
  domain?: string;
};

export type TestCaseDimensionResultParams = {
  dimensionalityKey?: string;
  startTs?: number;
  endTs?: number;
  dimensionName?: string;
};

const testCaseUrl = '/dataQuality/testCases';
const testSuiteUrl = '/dataQuality/testSuites';
const testDefinitionUrl = '/dataQuality/testDefinitions';

// testCase section
export const getListTestCaseBySearch = async (
  params?: ListTestCaseParamsBySearch,
  config?: { signal?: AbortSignal }
) => {
  // The search endpoint accepts comma-separated statuses, while Axios' default
  // array format uses brackets that the JAX-RS query parameter does not bind.
  const serializedParams = Array.isArray(params?.testCaseStatus)
    ? {
        ...params,
        testCaseStatus: params.testCaseStatus.length
          ? params.testCaseStatus.join(',')
          : undefined,
      }
    : params;
  const response = await APIClient.get<PagingResponse<TestCase[]>>(
    `${testCaseUrl}/search/list`,
    {
      params: serializedParams,
      ...(config?.signal && { signal: config.signal }),
    }
  );

  return response.data;
};

export const getListTestCaseResults = async (
  fqn: string,
  params?: ListTestCaseResultsParams
) => {
  const url = `${testCaseUrl}/testCaseResults/${getEncodedFqn(fqn)}`;
  const response = await APIClient.get<{
    data: TestCaseResult[];
    paging: Paging;
  }>(url, {
    params,
  });

  return response.data;
};

export const getTestCaseByFqn = async (
  fqn: string,
  params?: { fields?: string[]; include?: Include }
) => {
  const response = await APIClient.get<TestCase>(
    `/dataQuality/testCases/name/${getEncodedFqn(fqn)}`,
    {
      params,
    }
  );

  return response.data;
};

export const restoreTestCase = async (id: string) => {
  const response = await APIClient.put<
    RestoreRequestType,
    AxiosResponse<TestCase>
  >(`${testCaseUrl}/restore`, { id });

  return response.data;
};

export const restoreTestSuite = async (id: string) => {
  const response = await APIClient.put<
    RestoreRequestType,
    AxiosResponse<TestSuite>
  >(`${testSuiteUrl}/restore`, { id });

  return response.data;
};

export const createTestCase = async (data: CreateTestCase) => {
  const response = await APIClient.post<
    CreateTestCase,
    AxiosResponse<TestCase>
  >(testCaseUrl, data);

  return response.data;
};

export const updateTestCaseById = async (id: string, data: Operation[]) => {
  const response = await APIClient.patch<Operation[], AxiosResponse<TestCase>>(
    `${testCaseUrl}/${id}`,
    data
  );

  return response.data;
};

export const getTestCaseExecutionSummary = async (testSuiteId?: string) => {
  const response = await APIClient.get<TestSummary>(
    `${testSuiteUrl}/executionSummary`,
    { params: { testSuiteId } }
  );

  return response.data;
};

export const addTestCaseToLogicalTestSuite = async (
  data: AddTestCaseToLogicalTestSuiteType
) => {
  const response = await APIClient.put<
    AddTestCaseToLogicalTestSuiteType,
    AxiosResponse<TestSuite>
  >(`${testCaseUrl}/logicalTestCases`, data);

  return response.data;
};

export type AddTestCaseListFilter = Omit<
  BundleSuiteBulkAddFilter,
  'excludeIds'
>;

export type AddTestCaseListSubmitPayload = {
  selectAll: boolean;
  includeIds: string[];
  excludeIds: string[];
  // Active search/filter carried with a `selectAll` request so the backend
  // resolves "all" to the filtered subset shown in the UI, not every test case.
  filter?: AddTestCaseListFilter;
};

export const addTestCasesToLogicalTestSuiteBulk = async (
  testSuiteId: string,
  payload: AddTestCaseListSubmitPayload
): Promise<TestSuite> => {
  const request: BundleSuiteBulkAddRequestClass = {
    testSuiteId,
    mode: payload.selectAll
      ? BundleSuiteBulkAddMode.All
      : BundleSuiteBulkAddMode.IDS,
    selection: payload.selectAll
      ? { filter: { excludeIds: payload.excludeIds, ...payload.filter } }
      : { ids: payload.includeIds },
  };
  const response = await APIClient.put<
    BundleSuiteBulkAddRequestClass,
    AxiosResponse<TestSuite>
  >(`${testCaseUrl}/logicalTestCases/bulk`, request);

  return response.data;
};

export const removeTestCaseFromTestSuite = async (
  testCaseId: string,
  testSuiteId: string
) => {
  const response = await APIClient.delete<
    AddTestCaseToLogicalTestSuiteType,
    AxiosResponse<TestCase>
  >(`${testCaseUrl}/logicalTestCases/${testSuiteId}/${testCaseId}`);

  return response.data;
};

export const removeTestCasesFromTestSuiteBulk = async (
  testSuiteId: string,
  testCaseIds: string[]
): Promise<TestSuite> => {
  const request: BundleSuiteBulkRemoveRequest = { testSuiteId, testCaseIds };
  const response = await APIClient.post<
    BundleSuiteBulkRemoveRequest,
    AxiosResponse<TestSuite>
  >(`${testCaseUrl}/logicalTestCases/bulk/remove`, request);

  return response.data;
};

export const getTestCaseVersionList = async (id: string) => {
  const url = `${testCaseUrl}/${id}/versions`;

  const response = await APIClient.get<EntityHistory>(url);

  return response.data;
};

export const getTestCaseVersionDetails = async (
  id: string,
  version: string
) => {
  const url = `${testCaseUrl}/${id}/versions/${version}`;

  const response = await APIClient.get(url);

  return response.data;
};

// Test case dimensionality results
export const getTestCaseDimensionResultsByFqn = async (
  fqn: string,
  params?: TestCaseDimensionResultParams
) => {
  const response = await APIClient.get<
    PagingResponse<TestCaseDimensionResult[]>
  >(`${testCaseUrl}/dimensionResults/${getEncodedFqn(fqn)}`, {
    params,
  });

  return response.data;
};

// testDefinition Section
export const getListTestDefinitions = async (
  params?: ListTestDefinitionsParams
) => {
  const response = await APIClient.get<PagingResponse<TestDefinition[]>>(
    testDefinitionUrl,
    { params }
  );

  return response.data;
};
export const getTestDefinitionByName = async (
  name: string,
  params?: Pick<ListParams, 'fields' | 'include'>
) => {
  const response = await APIClient.get<TestDefinition>(
    `${testDefinitionUrl}/name/${getEncodedFqn(name)}`,
    { params }
  );

  return response.data;
};

export const getTestDefinitionById = async (
  id: string,
  params?: Pick<ListParams, 'fields' | 'include'>
) => {
  const response = await APIClient.get<TestDefinition>(
    `${testDefinitionUrl}/${id}`,
    {
      params,
    }
  );

  return response.data;
};

export const createTestDefinition = async (data: CreateTestDefinition) => {
  const response = await APIClient.post<TestDefinition>(
    testDefinitionUrl,
    data
  );

  return response.data;
};

export const updateTestDefinition = async (data: TestDefinition) => {
  const response = await APIClient.put<TestDefinition>(testDefinitionUrl, data);

  return response.data;
};

export const patchTestDefinition = async (id: string, patch: Operation[]) => {
  const response = await APIClient.patch<TestDefinition>(
    `${testDefinitionUrl}/${id}`,
    patch
  );

  return response.data;
};

export const deleteTestDefinitionByFqn = async (
  fqn: string,
  paramsValue?: { hardDelete?: boolean; recursive?: boolean }
) => {
  const params = {
    hardDelete: true,
    recursive: true,
    ...paramsValue,
  };
  const response = await APIClient.delete<TestDefinition>(
    `${testDefinitionUrl}/name/${fqn}`,
    {
      params,
    }
  );

  return response.data;
};

// testSuite Section
export const getListTestSuites = async (params?: ListTestSuitePrams) => {
  const response = await APIClient.get<{
    data: TestSuite[];
    paging: Paging;
  }>(testSuiteUrl, {
    params,
  });

  return response.data;
};

export const getListTestSuitesBySearch = async (
  params?: ListTestSuitePramsBySearch
) => {
  const response = await APIClient.get<PagingResponse<TestSuite[]>>(
    `${testSuiteUrl}/search/list`,
    {
      params,
    }
  );

  return response.data;
};

export const createTestSuites = async (data: CreateTestSuite) => {
  const response = await APIClient.post<
    CreateTestSuite,
    AxiosResponse<TestSuite>
  >(testSuiteUrl, data);

  return response.data;
};

export const createExecutableTestSuite = async (data: CreateTestSuite) => {
  const response = await APIClient.post<
    CreateTestSuite,
    AxiosResponse<TestSuite>
  >(`${testSuiteUrl}/basic`, data);

  return response.data;
};

export const getTestSuiteByName = async (
  name: string,
  params?: ListTestCaseParams,
  config?: { signal?: AbortSignal }
) => {
  const response = await APIClient.get<TestSuite>(
    `${testSuiteUrl}/name/${getEncodedFqn(name)}`,
    {
      // Resolve owners/experts as non-deleted (consistent with data-asset detail pages), so a
      // soft-deleted owner is not surfaced and the owner-edit diff stays aligned with the server's
      // NON_DELETED PATCH base - otherwise a positional patch throws "array item index out of
      // range". See issue #30117.
      params: {
        ...params,
        includeRelations:
          params?.includeRelations ?? 'owners:non-deleted,experts:non-deleted',
      },
      ...(config?.signal && { signal: config.signal }),
    }
  );

  return response.data;
};

export const updateTestSuiteById = async (id: string, data: Operation[]) => {
  const response = await APIClient.patch<Operation[], AxiosResponse<TestSuite>>(
    `${testSuiteUrl}/${id}`,
    data
  );

  return response.data;
};

export const getDataQualityReport = async (
  params: DataQualityReportParamsType
) => {
  const response = await APIClient.get<DataQualityReport>(
    `${testSuiteUrl}/dataQualityReport`,
    { params }
  );

  return response.data;
};

export const getDataQualityReportBatch = async (
  data: DataQualityReportBatchRequest
): Promise<DataQualityReportBatchResponse> => {
  const response = await APIClient.post<
    DataQualityReportBatchRequest,
    AxiosResponse<DataQualityReportBatchResponse>
  >(`${testSuiteUrl}/dataQualityReport/batch`, data);

  return response.data;
};

interface ListTestCasesParams {
  includeAllTests?: boolean;
  limit?: number;
  fields?: string[];
  before?: string;
  after?: string;
  entityFQN?: string;
  entityLink?: string;
  columnName?: string;
  testSuiteId?: string;
  include?: Include;
  testCaseStatus?: TestCaseStatus;
  testCaseType?: TestCaseType;
  createdBy?: string;
}

export const listTestCases = async (params: ListTestCasesParams) => {
  const response = await APIClient.get<PagingResponse<TestCase[]>>(
    testCaseUrl,
    {
      params,
    }
  );

  return response.data;
};

export const exportTestCasesInCSV = async (
  name: string,
  params?: { recursive?: boolean } & TestCaseExportFilters
): Promise<CSVImportAsyncResponse> => {
  const response = await APIClient.get(
    `/dataQuality/testCases/name/${getEncodedFqn(name)}/exportAsync`,
    { params }
  );

  return response.data;
};

export const getTestCaseFailedSampleData = async (
  id: string
): Promise<TableData> => {
  const response = await APIClient.get<TableData>(
    `${testCaseUrl}/${id}/failedRowsSample`
  );

  return response.data;
};

export const deleteTestCaseFailedSampleData = async (id: string) => {
  const response = await APIClient.delete(
    `${testCaseUrl}/${id}/failedRowsSample`
  );

  return response.data;
};
