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
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { renderHook, waitFor } from '@testing-library/react';
import { AxiosError } from 'axios';
import { ReactNode } from 'react';
import { Table } from '../../../generated/entity/data/table';
import {
  Severities,
  TestCaseResolutionStatusTypes,
} from '../../../generated/tests/testCaseResolutionStatus';
import { getContractByEntityId } from '../../../rest/contractAPI';
import { getListTestCaseIncidentStatus } from '../../../rest/incidentManagerAPI';
import { getIngestionPipelines } from '../../../rest/ingestionPipelineAPI';
import { getTestCaseExecutionSummary } from '../../../rest/testAPI';
import { t } from '../../../utils/i18next/LocalUtil';
import { OPEN_INCIDENT_STATUSES } from '../../DataQuality/DataQualityIndicator/DataQualityIndicator.utils';
import { AssetHealthTone } from './AssetHealthWidget.interface';
import { useAssetHealth } from './useAssetHealth';

jest.mock('../../../rest/contractAPI', () => ({
  getContractByEntityId: jest.fn().mockResolvedValue({}),
}));

jest.mock('../../../rest/incidentManagerAPI', () => ({
  getListTestCaseIncidentStatus: jest
    .fn()
    .mockResolvedValue({ data: [], paging: { total: 0 } }),
}));

jest.mock('../../../rest/ingestionPipelineAPI', () => ({
  getIngestionPipelines: jest.fn().mockResolvedValue({ data: [] }),
}));

jest.mock('../../../rest/testAPI', () => ({
  getTestCaseExecutionSummary: jest.fn().mockResolvedValue({}),
}));

const TABLE = {
  id: 'table-id',
  name: 'dim_address',
  fullyQualifiedName: 'sample_data.ecommerce_db.shopify.dim_address',
  testSuite: { id: 'test-suite-id', type: 'testSuite' },
  service: {
    id: 'service-id',
    type: 'databaseService',
    fullyQualifiedName: 'sample_data',
  },
} as Table;

const ASSET_HEALTH_APIS = [
  getContractByEntityId,
  getListTestCaseIncidentStatus,
  getIngestionPipelines,
  getTestCaseExecutionSummary,
];

const createWrapper = () => {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  });

  return ({ children }: { children: ReactNode }) => (
    <QueryClientProvider client={queryClient}>{children}</QueryClientProvider>
  );
};

describe('useAssetHealth', () => {
  beforeEach(() => {
    jest.clearAllMocks();
  });

  it('fetches every health signal for a real table', async () => {
    const { result } = renderHook(() => useAssetHealth(TABLE), {
      wrapper: createWrapper(),
    });

    await waitFor(() => expect(result.current.isLoading).toBe(false));

    ASSET_HEALTH_APIS.forEach((api) => expect(api).toHaveBeenCalled());
  });

  it('filters the incident listing to open statuses so resolved history cannot fill the page', async () => {
    const { result } = renderHook(() => useAssetHealth(TABLE), {
      wrapper: createWrapper(),
    });

    await waitFor(() => expect(result.current.isLoading).toBe(false));

    expect(getListTestCaseIncidentStatus).toHaveBeenCalledWith(
      expect.objectContaining({
        latest: true,
        originEntityFQN: TABLE.fullyQualifiedName,
        testCaseResolutionStatusType: OPEN_INCIDENT_STATUSES,
      })
    );
  });

  it('badges the data observability row with the open-incident count from paging.total', async () => {
    // paging.total (27) exceeds the single record on the fetched page: the badge must
    // show the true open count, not the page length, and never "No anomalies".
    (getListTestCaseIncidentStatus as jest.Mock).mockResolvedValueOnce({
      data: [
        {
          testCaseResolutionStatusType: TestCaseResolutionStatusTypes.New,
          severity: Severities.Severity4,
        },
      ],
      paging: { total: 27 },
    });

    const { result } = renderHook(() => useAssetHealth(TABLE), {
      wrapper: createWrapper(),
    });

    await waitFor(() => expect(result.current.isLoading).toBe(false));

    const observabilityRow = result.current.rows[2];

    expect(observabilityRow.tone).toBe(AssetHealthTone.Warning);
    expect(observabilityRow.badgeLabel).toBe(
      t('message.count-anomaly', { count: 27 })
    );
  });

  it('shows No anomalies only when paging.total reports zero open incidents', async () => {
    (getListTestCaseIncidentStatus as jest.Mock).mockResolvedValueOnce({
      data: [],
      paging: { total: 0 },
    });

    const { result } = renderHook(() => useAssetHealth(TABLE), {
      wrapper: createWrapper(),
    });

    await waitFor(() => expect(result.current.isLoading).toBe(false));

    const observabilityRow = result.current.rows[2];

    expect(observabilityRow.tone).toBe(AssetHealthTone.Success);
    expect(observabilityRow.badgeLabel).toBe(t('label.no-anomaly-plural'));
  });

  it('reads an asset without a contract as the create row, not an error', async () => {
    (getContractByEntityId as jest.Mock).mockRejectedValueOnce(
      new AxiosError('Not found', '404', undefined, undefined, {
        status: 404,
      } as AxiosError['response'])
    );

    const { result } = renderHook(() => useAssetHealth(TABLE), {
      wrapper: createWrapper(),
    });

    await waitFor(() => expect(result.current.isLoading).toBe(false));

    expect(result.current.isError).toBe(false);
  });

  it('keeps the other rows when the user may not read the contract', async () => {
    (getContractByEntityId as jest.Mock).mockRejectedValueOnce(
      new AxiosError('Forbidden', '403', undefined, undefined, {
        status: 403,
      } as AxiosError['response'])
    );

    const { result } = renderHook(() => useAssetHealth(TABLE), {
      wrapper: createWrapper(),
    });

    await waitFor(() => expect(result.current.isLoading).toBe(false));

    expect(result.current.isError).toBe(false);
    expect(result.current.rows).toHaveLength(4);
  });

  it('reports a contract that fails to load as an error, not as no contract', async () => {
    (getContractByEntityId as jest.Mock).mockRejectedValueOnce(
      new AxiosError('Server error', '500', undefined, undefined, {
        status: 500,
      } as AxiosError['response'])
    );

    const { result } = renderHook(() => useAssetHealth(TABLE), {
      wrapper: createWrapper(),
    });

    await waitFor(() => expect(result.current.isLoading).toBe(false));

    expect(result.current.isError).toBe(true);
  });
});
