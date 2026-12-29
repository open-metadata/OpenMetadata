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
import {
  APPLICATION_JSON_CONTENT_TYPE_HEADER,
  PAGE_SIZE,
} from '../constants/constants';
import { Dashboard } from '../generated/entity/data/dashboard';
import { EntityHistory } from '../generated/type/entityHistory';
import { EntityReference } from '../generated/type/entityReference';
import { Include } from '../generated/type/include';
import { Paging } from '../generated/type/paging';
import { ListParams } from '../interface/API.interface';
import { QueryVote } from '../interface/entity/vote.interface';
import { ServicePageData } from '../interface/platform/service.interface';
import type { NameSortParams } from '../utils/EntitySortUtils';
import { getEncodedFqn } from '../utils/StringUtils';
import APIClient from './axiosClient';

export type ListDataModelParams = {
  service?: string;
  fields?: string;
  after?: string;
  before?: string;
  include?: Include;
  limit?: number;
} & NameSortParams;

const BASE_URL = '/dashboards';

export const getDashboardVersions = async (id: string) => {
  const url = `${BASE_URL}/${id}/versions`;

  const response = await APIClient.get<EntityHistory>(url);

  return response.data;
};
export const getDashboardVersion = async (id: string, version?: string) => {
  const url = `${BASE_URL}/${id}/versions/${version}`;

  const response = await APIClient.get<Dashboard>(url);

  return response.data;
};

export const getDashboards = async (
  service: string,
  fields: string,
  paging?: PagingWithoutTotal & NameSortParams,
  include: Include = Include.NonDeleted,
  limit: number = PAGE_SIZE
) => {
  const response = await APIClient.get<{
    data: ServicePageData[];
    paging: Paging;
  }>(`${BASE_URL}`, {
    params: {
      service,
      fields,
      limit,
      ...paging,
      include,
    },
  });

  return response.data;
};

export const getDashboardByFqn = async (fqn: string, params?: ListParams) => {
  const response = await APIClient.get<Dashboard>(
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

export const addFollower = async (dashboardID: string, userId: string) => {
  const response = await APIClient.put<
    string,
    AxiosResponse<{
      changeDescription: { fieldsAdded: { newValue: EntityReference[] }[] };
    }>
  >(
    `${BASE_URL}/${dashboardID}/followers`,
    userId,
    APPLICATION_JSON_CONTENT_TYPE_HEADER
  );

  return response.data;
};

export const removeFollower = async (dashboardID: string, userId: string) => {
  const response = await APIClient.delete<{
    changeDescription: { fieldsDeleted: { oldValue: EntityReference[] }[] };
  }>(
    `${BASE_URL}/${dashboardID}/followers/${userId}`,
    APPLICATION_JSON_CONTENT_TYPE_HEADER
  );

  return response.data;
};

export const patchDashboardDetails = async (id: string, data: Operation[]) => {
  const response = await APIClient.patch<Operation[], AxiosResponse<Dashboard>>(
    `${BASE_URL}/${id}`,
    data
  );

  return response.data;
};

export const restoreDashboard = async (id: string) => {
  const response = await APIClient.put<
    RestoreRequestType,
    AxiosResponse<Dashboard>
  >(`${BASE_URL}/restore`, { id });

  return response.data;
};

export const getDataModels = async (params?: ListDataModelParams) => {
  const response = await APIClient.get<PagingResponse<ServicePageData[]>>(
    `/dashboard/datamodels`,
    {
      params,
    }
  );

  return response.data;
};

export const updateDashboardVotes = async (id: string, data: QueryVote) => {
  const response = await APIClient.put<QueryVote, AxiosResponse<Dashboard>>(
    `${BASE_URL}/${id}/vote`,
    data
  );

  return response.data;
};
