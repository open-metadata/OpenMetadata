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
import { AxiosRequestConfig, AxiosResponse } from 'axios';
import { PagingResponse } from 'Models';
import {
  Direction,
  MetricAssetDirection,
  MetricObservability,
} from '../generated/api/data/metricObservability';
import { EntityReference } from '../generated/entity/type';
import { BulkOperationResult } from '../generated/type/bulkOperationResult';
import { getEncodedFqn } from '../utils/StringUtils';
import APIClient from './axiosClient';

export interface MetricAssetsParams {
  direction?: Direction;
  entityType?: string;
  limit?: number;
  offset?: number;
  q?: string;
}

export const getMetricTabAssets = async (
  id: string,
  params?: MetricAssetsParams,
  config?: Pick<AxiosRequestConfig, 'signal'>
) => {
  const response = await APIClient.get<PagingResponse<MetricAssetDirection[]>>(
    `/metrics/${id}/assets`,
    { params, signal: config?.signal }
  );

  return response.data;
};

export const getMetricTabObservability = async (id: string) => {
  const response = await APIClient.get<MetricObservability>(
    `/metrics/${id}/observability`
  );

  return response.data;
};

export const addMetricTabAssets = async (
  metricFqn: string,
  assets: EntityReference[]
) => {
  const response = await APIClient.put<
    { assets: EntityReference[] },
    AxiosResponse<BulkOperationResult>
  >(`/metrics/${getEncodedFqn(metricFqn)}/assets/add`, { assets });

  return response.data;
};

export const removeMetricTabAssets = async (
  metricFqn: string,
  assets: EntityReference[]
) => {
  const response = await APIClient.put<
    { assets: EntityReference[] },
    AxiosResponse<BulkOperationResult>
  >(`/metrics/${getEncodedFqn(metricFqn)}/assets/remove`, { assets });

  return response.data;
};
