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
import { AxiosResponse } from 'axios';
import { Operation } from 'fast-json-patch';
import { RestoreRequestType } from 'Models';
import { APPLICATION_JSON_CONTENT_TYPE_HEADER } from '../constants/constants';
import { CreateProcessModel } from '../generated/api/data/createProcessModel';
import { ProcessModelLinkChange } from '../generated/api/data/processModelLinkChange';
import { ProcessModelLinks } from '../generated/api/data/processModelLinks';
import { ProcessModelUsageList } from '../generated/api/data/processModelUsageList';
import { ProcessModel } from '../generated/entity/data/processModel';
import { EntityReference } from '../generated/entity/type';
import { EntityHistory } from '../generated/type/entityHistory';
import { Include } from '../generated/type/include';
import { ListParams } from '../interface/API.interface';
import type { QueryVote } from '../interface/entity/vote.interface';
import { getEncodedFqn } from '../utils/StringUtils';
import APIClient from './axiosClient';

const BASE_URL = '/processModels';
const BPMN_CONTENT_TYPE = 'application/xml';

export const getProcessModelByFqn = async (
  fqn: string,
  params?: ListParams
) => {
  const response = await APIClient.get<ProcessModel>(
    `${BASE_URL}/name/${getEncodedFqn(fqn)}`,
    { params: { ...params, include: params?.include ?? Include.All } }
  );

  return response.data;
};

export const getProcessModelVersions = async (id: string) => {
  const response = await APIClient.get<EntityHistory>(
    `${BASE_URL}/${id}/versions`
  );

  return response.data;
};

export const getProcessModelVersion = async (id: string, version?: string) => {
  const response = await APIClient.get<ProcessModel>(
    `${BASE_URL}/${id}/versions/${version}`
  );

  return response.data;
};

export const createProcessModel = async (data: CreateProcessModel) => {
  const response = await APIClient.post<
    CreateProcessModel,
    AxiosResponse<ProcessModel>
  >(BASE_URL, data);

  return response.data;
};

export const patchProcessModel = async (id: string, data: Operation[]) => {
  const response = await APIClient.patch<
    Operation[],
    AxiosResponse<ProcessModel>
  >(`${BASE_URL}/${id}`, data);

  return response.data;
};

export const restoreProcessModel = async (id: string) => {
  const response = await APIClient.put<
    RestoreRequestType,
    AxiosResponse<ProcessModel>
  >(`${BASE_URL}/restore`, { id });

  return response.data;
};

export const updateProcessModelVote = async (id: string, data: QueryVote) => {
  const response = await APIClient.put<QueryVote, AxiosResponse<ProcessModel>>(
    `${BASE_URL}/${id}/vote`,
    data
  );

  return response.data;
};

export const addProcessModelFollower = async (id: string, userId: string) => {
  const response = await APIClient.put<
    string,
    AxiosResponse<{ changeDescription: { fieldsAdded: EntityReference[] } }>
  >(
    `${BASE_URL}/${id}/followers`,
    userId,
    APPLICATION_JSON_CONTENT_TYPE_HEADER
  );

  return response.data;
};

export const removeProcessModelFollower = async (
  id: string,
  userId: string
) => {
  const response = await APIClient.delete(
    `${BASE_URL}/${id}/followers/${userId}`,
    APPLICATION_JSON_CONTENT_TYPE_HEADER
  );

  return response.data;
};

export const getProcessModelDocument = async (id: string, version?: string) => {
  const response = await APIClient.get<string>(`${BASE_URL}/${id}/document`, {
    headers: { Accept: BPMN_CONTENT_TYPE },
    params: { version },
    responseType: 'text',
  });

  return response.data;
};

/**
 * `body` is the editor's UTF-8 string, or the uploaded `File` itself so the stored bytes and their
 * SHA-256 are the file's. `sha256` is the current document's hash: 428 when missing once a document
 * exists, 412 when stale.
 */
export const putProcessModelDocument = async (
  id: string,
  body: string | Blob,
  sha256?: string
) => {
  const response = await APIClient.put<
    string | Blob,
    AxiosResponse<ProcessModel>
  >(`${BASE_URL}/${id}/document`, body, {
    headers: {
      'Content-Type': BPMN_CONTENT_TYPE,
      ...(sha256 && { 'If-Match': `"${sha256}"` }),
    },
  });

  return response.data;
};

export const getProcessModelLinks = async (id: string) => {
  const response = await APIClient.get<ProcessModelLinks>(
    `${BASE_URL}/${id}/links`
  );

  return response.data;
};

export const patchProcessModelLinks = async (
  id: string,
  change: ProcessModelLinkChange
) => {
  const response = await APIClient.patch<
    ProcessModelLinkChange,
    AxiosResponse<ProcessModelLinks>
  >(`${BASE_URL}/${id}/links`, change, APPLICATION_JSON_CONTENT_TYPE_HEADER);

  return response.data;
};

export const getProcessModelsLinkedTo = async (
  entityType: string,
  id: string,
  limit = 25
) => {
  const response = await APIClient.get<ProcessModelUsageList>(
    `${BASE_URL}/linkedTo/${entityType}/${id}`,
    { params: { limit } }
  );

  return response.data;
};
