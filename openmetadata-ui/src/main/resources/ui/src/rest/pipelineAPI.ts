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
import { PagingResponse, PagingWithoutTotal, RestoreRequestType } from 'Models';
import { APPLICATION_JSON_CONTENT_TYPE_HEADER } from '../constants/constants';
import { MAX_PIPELINE_STATUS_PAGE_SIZE } from '../constants/pipeline.constants';
import { Pipeline, PipelineStatus } from '../generated/entity/data/pipeline';
import { EntityHistory } from '../generated/type/entityHistory';
import { EntityReference } from '../generated/type/entityReference';
import { Include } from '../generated/type/include';
import { Paging } from '../generated/type/paging';
import {
  LastRunStatus,
  PipelineSummary,
} from '../generated/type/pipelineSummary';
import { ListParams } from '../interface/API.interface';
import { QueryVote } from '../interface/entity/vote.interface';
import { ServicePageData } from '../interface/platform/service.interface';
import type { NameSortParams } from '../utils/EntitySortUtils';
import { getEncodedFqn } from '../utils/StringUtils';
import APIClient from './axiosClient';
import { ListTestCaseResultsParams } from './testAPI';

const BASE_URL = '/pipelines';

export const getPipelineVersions = async (id: string) => {
  const url = `${BASE_URL}/${id}/versions`;

  const response = await APIClient.get<EntityHistory>(url);

  return response.data;
};
export const getPipelineVersion = async (id: string, version?: string) => {
  const url = `${BASE_URL}/${id}/versions/${version}`;

  const response = await APIClient.get<Pipeline>(url);

  return response.data;
};

export const getPipelines = async (
  service: string,
  fields: string,
  paging?: PagingWithoutTotal & NameSortParams,
  include: Include = Include.NonDeleted
) => {
  const response = await APIClient.get<{
    data: ServicePageData[];
    paging: Paging;
  }>(`${BASE_URL}`, {
    params: {
      service,
      fields,
      ...paging,
      include,
    },
  });

  return response.data;
};

export const getPipelineByFqn = async (fqn: string, params?: ListParams) => {
  const response = await APIClient.get<Pipeline>(
    `${BASE_URL}/name/${getEncodedFqn(fqn)}`,
    {
      params: {
        ...params,
        include: params?.include ?? Include.All,
        includeRelations:
          params?.includeRelations ?? 'owners:non-deleted,experts:non-deleted',
      },
    }
  );

  return response.data;
};

export const addFollower = async (pipelineID: string, userId: string) => {
  const response = await APIClient.put<
    string,
    AxiosResponse<{
      changeDescription: { fieldsAdded: { newValue: EntityReference[] }[] };
    }>
  >(
    `${BASE_URL}/${pipelineID}/followers`,
    userId,
    APPLICATION_JSON_CONTENT_TYPE_HEADER
  );

  return response.data;
};

export const removeFollower = async (pipelineID: string, userId: string) => {
  const response = await APIClient.delete<
    string,
    AxiosResponse<{
      changeDescription: { fieldsDeleted: { oldValue: EntityReference[] }[] };
    }>
  >(
    `${BASE_URL}/${pipelineID}/followers/${userId}`,
    APPLICATION_JSON_CONTENT_TYPE_HEADER
  );

  return response.data;
};

export const patchPipelineDetails = async (id: string, data: Operation[]) => {
  const response = await APIClient.patch<Operation[], AxiosResponse<Pipeline>>(
    `${BASE_URL}/${id}`,
    data
  );

  return response.data;
};

export type ListPipelineStatusParams = ListTestCaseResultsParams & {
  /** Keeps runs with a task whose name contains it, narrowed to those tasks. */
  search?: string;
  /** Comma-separated task statuses; narrows each run's tasks the same way. */
  taskStatus?: string;
};

export const getPipelineStatus = async (
  fqn: string,
  params?: ListPipelineStatusParams,
  signal?: AbortSignal
) => {
  const url = `${BASE_URL}/${getEncodedFqn(fqn)}/status`;

  const response = await APIClient.get<PagingResponse<Array<PipelineStatus>>>(
    url,
    { params, signal }
  );

  return response.data;
};

/**
 * Every status between `startTs` and `endTs`, newest first. The API returns at
 * most one page per request, so this follows the `after` cursor.
 */
export const getAllPipelineStatuses = async (
  fqn: string,
  params: Pick<ListTestCaseResultsParams, 'startTs' | 'endTs'>,
  signal?: AbortSignal
) => {
  const statuses: PipelineStatus[] = [];
  let after: string | undefined;
  let pageLength: number;

  do {
    const { data, paging } = await getPipelineStatus(
      fqn,
      { ...params, after, limit: MAX_PIPELINE_STATUS_PAGE_SIZE },
      signal
    );
    statuses.push(...data);
    after = paging.after;
    pageLength = data.length;
  } while (after && pageLength === MAX_PIPELINE_STATUS_PAGE_SIZE);

  return statuses;
};

export interface ListPipelineSummariesParams {
  /** Latest-run status to keep. Pipelines that have never run match none. */
  status?: LastRunStatus;
  service?: string;
  search?: string;
  domain?: string;
  owner?: string;
  tier?: string;
  limit?: number;
  before?: string;
  after?: string;
}

/**
 * Each pipeline with its latest run, ordered by name. `paging.total` honours
 * the filters, so a `limit: 1` call counts a status bucket.
 */
export const listPipelineSummaries = async (
  params?: ListPipelineSummariesParams
) => {
  const response = await APIClient.get<PagingResponse<PipelineSummary[]>>(
    `${BASE_URL}/summary`,
    { params }
  );

  return response.data;
};

export const restorePipeline = async (id: string) => {
  const response = await APIClient.put<
    RestoreRequestType,
    AxiosResponse<Pipeline>
  >(`${BASE_URL}/restore`, {
    id,
  });

  return response.data;
};

export const updatePipelinesVotes = async (id: string, data: QueryVote) => {
  const response = await APIClient.put<QueryVote, AxiosResponse<Pipeline>>(
    `${BASE_URL}/${id}/vote`,
    data
  );

  return response.data;
};
