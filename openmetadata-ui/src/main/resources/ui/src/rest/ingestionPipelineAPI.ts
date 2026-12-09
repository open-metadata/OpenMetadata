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
import { PagingResponse } from 'Models';
import { SORT_ORDER } from '../enums/common.enum';
import {
  CreateIngestionPipeline,
  PipelineType,
} from '../generated/api/services/ingestionPipelines/createIngestionPipeline';
import { RunIngestionPipelineForEntity } from '../generated/api/services/ingestionPipelines/runIngestionPipelineForEntity';
import { AgentType } from '../generated/entity/services/ingestionPipelines/agentType';
import {
  IngestionPipeline,
  PipelineStatus,
  ProviderType,
} from '../generated/entity/services/ingestionPipelines/ingestionPipeline';
import { PipelineServiceClientResponse } from '../generated/entity/services/ingestionPipelines/pipelineServiceClientResponse';
import { Include } from '../generated/type/include';
import { Paging } from '../generated/type/paging';
import { ListParams } from '../interface/API.interface';
import { IngestionPipelineLogByIdInterface } from '../interface/IngestionPipelineLogs.interface';
import { getEncodedFqn } from '../utils/StringUtils';
import APIClient from './axiosClient';

export const addIngestionPipeline = async (data: CreateIngestionPipeline) => {
  const response = await APIClient.post<
    CreateIngestionPipeline,
    AxiosResponse<IngestionPipeline>
  >('/services/ingestionPipelines', data);

  return response.data;
};

export const getIngestionPipelineByFqn = async (
  fqn: string,
  params?: ListParams
) => {
  const response = await APIClient.get<IngestionPipeline>(
    `/services/ingestionPipelines/name/${getEncodedFqn(fqn)}`,
    { params }
  );

  return response.data;
};

export const getIngestionPipelines = async (data: {
  arrQueryFields: Array<string>;
  serviceFilter?: string;
  paging?: Omit<Paging, 'total'>;
  pipelineType?: PipelineType[];
  agentType?: AgentType;
  provider?: ProviderType;
  testSuite?: string;
  serviceType?: string;
  limit?: number;
  applicationType?: PipelineType;
  include?: Include;
  // Order by the effective display name (`displayName` falling back to `name`) — the value the
  // Name column renders — instead of the endpoint's default `name` order.
  sortField?: 'displayName';
  sortOrder?: SORT_ORDER;
}) => {
  const { arrQueryFields, serviceFilter, paging, pipelineType, ...rest } = data;

  const params = {
    fields: arrQueryFields.join(','),
    service: serviceFilter,
    pipelineType: pipelineType?.length ? pipelineType.join(',') : undefined,
    ...paging,
    ...rest,
  };

  const response = await APIClient.get<{
    data: IngestionPipeline[];
    paging: Paging;
  }>(`/services/ingestionPipelines`, { params });

  return response.data;
};

const ALL_INGESTION_PIPELINES_PAGE_SIZE = 100;

/**
 * Follows the `after` cursor to the end, for views that render every pipeline with no pager
 * (ADR:2026-12-09-the-service-agents-tab-reads-every-agent-100-per-request).
 */
export const getAllIngestionPipelines = async (
  data: Omit<Parameters<typeof getIngestionPipelines>[0], 'paging' | 'limit'>
) => {
  const pipelines: IngestionPipeline[] = [];
  let after: string | undefined;

  do {
    const response = await getIngestionPipelines({
      ...data,
      paging: after ? { after } : undefined,
      limit: ALL_INGESTION_PIPELINES_PAGE_SIZE,
    });
    pipelines.push(...(response.data ?? []));
    after = response.paging?.after;
  } while (after);

  return pipelines;
};

export const triggerIngestionPipelineById = async (id: string) => {
  const response = await APIClient.post<
    unknown,
    AxiosResponse<IngestionPipeline>
  >(`/services/ingestionPipelines/trigger/${id}`);

  return response.data;
};

/** Runs the pipeline of a type that owns an entity, scoped to that entity alone. */
export const runIngestionPipelineForEntity = async (
  data: RunIngestionPipelineForEntity
) => {
  const response = await APIClient.post<
    RunIngestionPipelineForEntity,
    AxiosResponse<PipelineServiceClientResponse>
  >('/services/ingestionPipelines/run', data);

  return response.data;
};

export const deployIngestionPipelineById = (
  id: string
): Promise<AxiosResponse> => {
  return APIClient.post(`/services/ingestionPipelines/deploy/${id}`);
};

export const enableDisableIngestionPipelineById = (id: string) => {
  return APIClient.post<unknown, AxiosResponse<IngestionPipeline>>(
    `/services/ingestionPipelines/toggleIngestion/${id}`
  );
};

export const deleteIngestionPipelineById = (
  id: string
): Promise<AxiosResponse> => {
  return APIClient.delete(`/services/ingestionPipelines/${id}?hardDelete=true`);
};

export const updateIngestionPipeline = async (
  id: string,
  data: Operation[]
) => {
  const response = await APIClient.patch<
    Operation[],
    AxiosResponse<IngestionPipeline>
  >(`/services/ingestionPipelines/${id}`, data);

  return response.data;
};

export const getAirflowStatus = async () => {
  const response = await APIClient.get<PipelineServiceClientResponse>(
    '/services/ingestionPipelines/status'
  );

  return response.data;
};

export const getPipelineServiceHostIp = async () => {
  const response = await APIClient.get<{ ip?: string }>(
    '/services/ingestionPipelines/ip'
  );

  return response;
};

// `idOrFqn` may be the pipeline Id or its fullyQualifiedName — the endpoint accepts both. Encoding
// is a no-op for a UUID and safely escapes an fqn's separators.
export const getIngestionPipelineLogById = (
  idOrFqn: string,
  after?: string,
  runId?: string
) => {
  return APIClient.get<IngestionPipelineLogByIdInterface>(
    `/services/ingestionPipelines/logs/${getEncodedFqn(idOrFqn)}/${
      runId ? encodeURIComponent(runId) : 'last'
    }`,
    {
      params: {
        after,
      },
    }
  );
};

export const postKillIngestionPipelineById = (
  id: string
): Promise<AxiosResponse> => {
  return APIClient.post(`/services/ingestionPipelines/kill/${id}`);
};

export const getRunHistoryForPipeline = async (
  fqn: string,
  params?: {
    startTs?: number;
    endTs?: number;
    limit?: number;
  }
) => {
  const response = await APIClient.get<PagingResponse<PipelineStatus[]>>(
    `/services/ingestionPipelines/${getEncodedFqn(fqn)}/pipelineStatus`,
    {
      params,
    }
  );

  return response.data;
};

export const downloadIngestionPipelineLogsById = (idOrFqn: string) => {
  return APIClient.get(
    `/services/ingestionPipelines/logs/${getEncodedFqn(idOrFqn)}/last/download`,
    {
      responseType: 'blob',
    }
  );
};
