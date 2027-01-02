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
import { useQuery } from '@tanstack/react-query';
import { useMemo } from 'react';
import { EntityType } from '../../../enums/entity.enum';
import { Table } from '../../../generated/entity/data/table';
import { PipelineType } from '../../../generated/entity/services/ingestionPipelines/ingestionPipeline';
import {
  isContractForbidden,
  useEntityDataContract,
} from '../../../hooks/governance/dataContract/useEntityDataContract';
import { getListTestCaseIncidentStatus } from '../../../rest/incidentManagerAPI';
import { getIngestionPipelines } from '../../../rest/ingestionPipelineAPI';
import { getTestCaseExecutionSummary } from '../../../rest/testAPI';
import { OPEN_INCIDENT_STATUSES } from '../../DataQuality/DataQualityIndicator/DataQualityIndicator.utils';
import {
  AssetHealthRow,
  UseAssetHealthResult,
} from './AssetHealthWidget.interface';
import {
  getContractHealthRow,
  getDataObservabilityHealthRow,
  getDataQualityHealthRow,
  getPipelinesHealthRow,
} from './AssetHealthWidget.utils';

const INCIDENT_LIMIT = 50;
// A service may carry several metadata pipelines — the backend has no
// uniqueness constraint on (service, pipelineType) and the UI allows creating
// more than one. Fetch a bounded page and aggregate worst-state across all of
// them so a failing pipeline is never hidden behind a healthy first one.
const PIPELINE_LOOKUP_LIMIT = 50;
const ASSET_HEALTH_QUERY_KEY = 'asset-health';

export const useAssetHealth = (table?: Table): UseAssetHealthResult => {
  const tableId = table?.id;
  const testSuiteId = table?.testSuite?.id;
  const serviceFqn = table?.service?.fullyQualifiedName;
  const tableFqn = table?.fullyQualifiedName;

  const summaryQuery = useQuery({
    queryKey: [ASSET_HEALTH_QUERY_KEY, 'test-summary', testSuiteId],
    queryFn: () => getTestCaseExecutionSummary(testSuiteId),
    enabled: Boolean(testSuiteId),
  });

  const incidentsQuery = useQuery({
    queryKey: [ASSET_HEALTH_QUERY_KEY, 'incidents', tableFqn],
    queryFn: () =>
      getListTestCaseIncidentStatus({
        latest: true,
        limit: INCIDENT_LIMIT,
        originEntityFQN: tableFqn,
        // Filter to open statuses server-side: the server ranks each test case's latest
        // record (row_num = 1) before applying this outer filter, so resolved history can't
        // fill the page and paging.total is the true open-incident count.
        testCaseResolutionStatusType: OPEN_INCIDENT_STATUSES,
      }),
    enabled: Boolean(testSuiteId),
  });

  // The header and the Contract tab read this same query, so a run's status stays in step across them.
  const contractQuery = useEntityDataContract(tableId, EntityType.TABLE);

  const pipelineQuery = useQuery({
    queryKey: [ASSET_HEALTH_QUERY_KEY, 'pipeline', serviceFqn],
    queryFn: () =>
      getIngestionPipelines({
        arrQueryFields: ['pipelineStatuses'],
        limit: PIPELINE_LOOKUP_LIMIT,
        pipelineType: [PipelineType.Metadata],
        serviceFilter: serviceFqn,
      }),
    enabled: Boolean(serviceFqn),
  });

  const rows = useMemo<AssetHealthRow[]>(
    () => [
      getPipelinesHealthRow(pipelineQuery.data?.data),
      getDataQualityHealthRow(Boolean(testSuiteId), summaryQuery.data),
      getDataObservabilityHealthRow(
        Boolean(testSuiteId),
        incidentsQuery.data?.data ?? [],
        incidentsQuery.data?.paging?.total
      ),
      getContractHealthRow(contractQuery.data ?? undefined),
    ],
    [
      pipelineQuery.data,
      summaryQuery.data,
      incidentsQuery.data,
      contractQuery.data,
      testSuiteId,
    ]
  );

  const isLoading =
    summaryQuery.isLoading ||
    incidentsQuery.isLoading ||
    contractQuery.isLoading ||
    pipelineQuery.isLoading;

  // An asset without a contract is not an error: its query resolves to null
  // and the contract row offers to create one. Nor is a contract the user may
  // not read; the other rows still show.
  const isContractError =
    contractQuery.isError && !isContractForbidden(contractQuery.error);
  const isError =
    pipelineQuery.isError ||
    summaryQuery.isError ||
    incidentsQuery.isError ||
    isContractError;

  return { rows, isLoading, isError };
};
