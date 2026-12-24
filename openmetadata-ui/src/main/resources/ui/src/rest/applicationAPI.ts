/*
 *  Copyright 2023 Collate.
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
import { AgentType, App } from '../generated/entity/applications/app';
import { AppRunRecord } from '../generated/entity/applications/appRunRecord';
import { CreateAppRequest } from '../generated/entity/applications/createAppRequest';
import {
  PipelineState,
  PipelineStatus,
  ProviderType,
} from '../generated/entity/services/ingestionPipelines/ingestionPipeline';
import { EntityReference } from '../generated/entity/type';
import { ListParams } from '../interface/API.interface';
import { DataInsightLatestRun } from '../interface/platform/application.interface';
import { getEncodedFqn } from '../utils/StringUtils';
import APIClient from './axiosClient';

const BASE_URL = '/apps';
const ALL_AI_AUTOMATIONS_PAGE_SIZE = 100;

type AppListParams = ListParams & {
  agentType?: AgentType[];
  offset?: number;
  startTs?: number;
  endTs?: number;
};

/**
 * AutoPilot's Collate agents are AI Automations instantiated per service. Only the
 * identity fields are needed here, so this is kept independent of the full entity
 * schema, which is not part of the OSS build.
 */
export interface CollateAgentAutomation {
  id: string;
  name: string;
  fullyQualifiedName?: string;
}

/** A single run of an AI Automation's backing ingestion pipeline. */
export interface AutomationPipelineRun {
  pipelineState?: PipelineState;
  startDate?: number;
  endDate?: number;
  timestamp?: number;
  runId?: string;
  status?: Array<{
    records?: number;
    updated_records?: number;
    warnings?: number;
    errors?: number;
  }>;
}

export const getApplicationList = async (params?: AppListParams) => {
  const response = await APIClient.get<PagingResponse<App[]>>(BASE_URL, {
    params,
  });

  return response.data;
};

export const getInstalledApplicationList = async () => {
  const response = await APIClient.get<EntityReference[]>(
    `${BASE_URL}/installed`
  );

  return response.data;
};

export const installApplication = (
  data: CreateAppRequest
): Promise<AxiosResponse> => {
  return APIClient.post(`${BASE_URL}`, data);
};

export const getApplicationByName = async (
  appName: string,
  params?: AppListParams
) => {
  const response = await APIClient.get<App>(
    `${BASE_URL}/name/${getEncodedFqn(appName)}`,
    {
      params,
    }
  );

  return response.data;
};

export const getApplicationRuns = async (
  appName: string,
  params?: AppListParams
) => {
  const response = await APIClient.get<PagingResponse<AppRunRecord[]>>(
    `${BASE_URL}/name/${getEncodedFqn(appName)}/status`,
    {
      params,
    }
  );

  return response.data;
};

export const getExternalApplicationRuns = async (
  appName: string,
  params?: AppListParams
) => {
  const response = await APIClient.get<PagingResponse<PipelineStatus[]>>(
    `${BASE_URL}/name/${getEncodedFqn(appName)}/status`,
    {
      params,
    }
  );

  return response.data;
};

export const getLatestApplicationRuns = async (
  appName: string,
  runId?: string
) => {
  const response = await APIClient.get<DataInsightLatestRun>(
    `${BASE_URL}/name/${getEncodedFqn(appName)}/logs`,
    {
      params: runId ? { runId } : undefined,
    }
  );

  return response.data;
};

export const uninstallApp = (appName: string, hardDelete = false) => {
  return APIClient.delete(`${BASE_URL}/name/${getEncodedFqn(appName)}`, {
    params: { hardDelete },
  });
};

export const patchApplication = async (id: string, patch: Operation[]) => {
  const response = await APIClient.patch<Operation[], AxiosResponse<App>>(
    `${BASE_URL}/${id}`,
    patch
  );

  return response.data;
};

export const triggerOnDemandApp = (
  appName: string,
  data?: Record<string, unknown>
): Promise<AxiosResponse> => {
  return APIClient.post(`${BASE_URL}/trigger/${getEncodedFqn(appName)}`, data);
};

export const deployApp = (appName: string): Promise<AxiosResponse> => {
  return APIClient.post(`${BASE_URL}/deploy/${getEncodedFqn(appName)}`);
};

export const configureApp = (
  appName: string,
  data: Record<string, unknown>
): Promise<AxiosResponse> => {
  return APIClient.post(
    `${BASE_URL}/configure/${getEncodedFqn(appName)}`,
    data
  );
};

export const restoreApp = async (id: string) => {
  const response = await APIClient.put<RestoreRequestType, AxiosResponse<App>>(
    `${BASE_URL}/restore`,
    { id }
  );

  return response.data;
};

export const stopApp = async (name: string, runId?: string) => {
  return await APIClient.post(
    `${BASE_URL}/stop/${getEncodedFqn(name)}`,
    undefined,
    {
      params: runId ? { runId } : undefined,
    }
  );
};

export const getApplicationLogs = (
  appName: string,
  after?: string,
  runId?: string
) => {
  return APIClient.get(`${BASE_URL}/name/${appName}/logs`, {
    params: {
      after,
      ...(runId && { runId }),
    },
  });
};

/** Lists the AI Automations AutoPilot runs for a service, in template order. */
export const getAiAutomationsByService = async (
  serviceFqn: string,
  serviceType: string
) => {
  const automations: CollateAgentAutomation[] = [];
  let after: string | undefined;

  // The endpoint pages at 10 by default and the Collate AI tab lists the whole set, so follow the
  // cursor rather than rely on the template count staying under one page
  // (ADR:2026-12-09-the-service-agents-tab-reads-every-agent-100-per-request).
  do {
    const response = await APIClient.get<
      PagingResponse<CollateAgentAutomation[]>
    >('/ai/automations', {
      // The list endpoint defaults to provider=user when omitted, which filters
      // out AutoPilot's provider=automation entries; request them explicitly.
      // Service names are unique only within a service type, so the type is sent
      // too: without it, a name two types share is rejected
      // (ADR:openmetadata-collate/2026-10-15-an-autopilot-automation-name-carries-its-service-type-on-a-clash).
      params: {
        service: serviceFqn,
        serviceType,
        isTemplate: false,
        provider: ProviderType.Automation,
        limit: ALL_AI_AUTOMATIONS_PAGE_SIZE,
        after,
      },
    });
    automations.push(...(response.data.data ?? []));
    after = response.data.paging?.after;
  } while (after);

  return { data: automations };
};

export const getAiAutomationRuns = async (
  id: string,
  startTs?: number,
  endTs?: number
) => {
  const response = await APIClient.get<AutomationPipelineRun[]>(
    `/ai/automations/${id}/runs`,
    { params: { startTs, endTs } }
  );

  return response.data;
};

export interface SearchIndexRetryRecord {
  entityId: string;
  entityFqn: string;
  failureReason: string;
  status: string;
  entityType: string;
  retryCount: number;
  claimedAt: string | null;
}

export const getLiveIndexingQueue = async (
  appName: string,
  params?: { limit?: number; offset?: number }
) => {
  const response = await APIClient.get<
    PagingResponse<SearchIndexRetryRecord[]>
  >(`${BASE_URL}/name/${getEncodedFqn(appName)}/live-indexing-queue`, {
    params,
  });

  return response.data;
};
