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
  IngestionPipeline,
  PipelineState,
} from '../../../generated/entity/services/ingestionPipelines/ingestionPipeline';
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
import {
  AssetHealthCTAType,
  AssetHealthTone,
} from './AssetHealthWidget.interface';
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

  it('fetches a bounded page of metadata pipelines, not a single one', async () => {
    const { result } = renderHook(() => useAssetHealth(TABLE), {
      wrapper: createWrapper(),
    });

    await waitFor(() => expect(result.current.isLoading).toBe(false));

    expect(getIngestionPipelines).toHaveBeenCalledWith(
      expect.objectContaining({ limit: 50 })
    );
  });

  it('surfaces a failing metadata pipeline even when a healthy one sorts first', async () => {
    // Regression: the old code read only data[0] (alphabetically-first pipeline).
    // A service whose second metadata pipeline fails must not show "Healthy".
    (getIngestionPipelines as jest.Mock).mockResolvedValueOnce({
      data: [
        {
          name: 'a_metadata',
          pipelineStatuses: [
            { startDate: 100, pipelineState: PipelineState.Success },
          ],
        },
        {
          name: 'b_metadata',
          pipelineStatuses: [
            { startDate: 200, pipelineState: PipelineState.Failed },
          ],
        },
      ] as IngestionPipeline[],
    });

    const { result } = renderHook(() => useAssetHealth(TABLE), {
      wrapper: createWrapper(),
    });

    await waitFor(() => expect(result.current.isLoading).toBe(false));

    const pipelineRow = result.current.rows[0];

    expect(pipelineRow.tone).toBe(AssetHealthTone.Error);
    expect(pipelineRow.badgeLabel).toBe(t('label.failed'));
    expect(pipelineRow.cta).toBeUndefined();
  });

  it('does not render the Link pipeline setup row when a pipeline exists but the first has never run', async () => {
    // Regression: the old code read only data[0]; if that pipeline had no
    // statuses the widget showed the Link pipeline setup row even though a
    // second metadata pipeline was failing.
    (getIngestionPipelines as jest.Mock).mockResolvedValueOnce({
      data: [
        { name: 'a_metadata', pipelineStatuses: [] },
        {
          name: 'b_metadata',
          pipelineStatuses: [
            { startDate: 200, pipelineState: PipelineState.Failed },
          ],
        },
      ] as IngestionPipeline[],
    });

    const { result } = renderHook(() => useAssetHealth(TABLE), {
      wrapper: createWrapper(),
    });

    await waitFor(() => expect(result.current.isLoading).toBe(false));

    const pipelineRow = result.current.rows[0];

    expect(pipelineRow.tone).toBe(AssetHealthTone.Error);
    expect(pipelineRow.cta).toBeUndefined();
  });

  it('renders Not run yet, not Link pipeline, when pipelines exist but none has run', async () => {
    (getIngestionPipelines as jest.Mock).mockResolvedValueOnce({
      data: [
        { name: 'a_metadata', pipelineStatuses: [] },
        { name: 'b_metadata' },
      ] as IngestionPipeline[],
    });

    const { result } = renderHook(() => useAssetHealth(TABLE), {
      wrapper: createWrapper(),
    });

    await waitFor(() => expect(result.current.isLoading).toBe(false));

    const pipelineRow = result.current.rows[0];

    expect(pipelineRow.tone).toBe(AssetHealthTone.Neutral);
    expect(pipelineRow.cta).toBeUndefined();
    expect(pipelineRow.badgeLabel).toBe(t('label.not-run-yet'));
  });

  it('renders the Link pipeline setup row when no metadata pipelines exist', async () => {
    // No regression in the empty-list path.
    const { result } = renderHook(() => useAssetHealth(TABLE), {
      wrapper: createWrapper(),
    });

    await waitFor(() => expect(result.current.isLoading).toBe(false));

    const pipelineRow = result.current.rows[0];

    expect(pipelineRow.cta?.type).toBe(AssetHealthCTAType.LinkPipeline);
  });
});
