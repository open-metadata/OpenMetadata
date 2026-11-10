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
import { BusinessProcessDraft } from '../generated/api/data/businessProcessDraft';
import { BusinessProcessLinkChange } from '../generated/api/data/businessProcessLinkChange';
import { BusinessProcessLinks } from '../generated/api/data/businessProcessLinks';
import { BusinessProcessUsageList } from '../generated/api/data/businessProcessUsageList';
import { CreateBusinessProcess } from '../generated/api/data/createBusinessProcess';
import { BusinessProcess } from '../generated/entity/data/businessProcess';
import { EntityReference } from '../generated/entity/type';
import { EntityHistory } from '../generated/type/entityHistory';
import { Include } from '../generated/type/include';
import { ListParams } from '../interface/API.interface';
import type { QueryVote } from '../interface/entity/vote.interface';
import { decodeBpmnBytes } from '../utils/BpmnDocumentUtils';
import { getEncodedFqn } from '../utils/StringUtils';
import { getApiBaseUrl } from './apiBaseUrl';
import APIClient from './axiosClient';

const BASE_URL = '/businessProcesses';
const BPMN_CONTENT_TYPE = 'application/xml';

export const getBusinessProcessByFqn = async (
  fqn: string,
  params?: ListParams
) => {
  const response = await APIClient.get<BusinessProcess>(
    `${BASE_URL}/name/${getEncodedFqn(fqn)}`,
    { params: { ...params, include: params?.include ?? Include.All } }
  );

  return response.data;
};

export const getBusinessProcessVersions = async (id: string) => {
  const response = await APIClient.get<EntityHistory>(
    `${BASE_URL}/${id}/versions`
  );

  return response.data;
};

export const getBusinessProcessVersion = async (
  id: string,
  version?: string
) => {
  const response = await APIClient.get<BusinessProcess>(
    `${BASE_URL}/${id}/versions/${version}`
  );

  return response.data;
};

export const createBusinessProcess = async (data: CreateBusinessProcess) => {
  const response = await APIClient.post<
    CreateBusinessProcess,
    AxiosResponse<BusinessProcess>
  >(BASE_URL, data);

  return response.data;
};

export const patchBusinessProcess = async (id: string, data: Operation[]) => {
  const response = await APIClient.patch<
    Operation[],
    AxiosResponse<BusinessProcess>
  >(`${BASE_URL}/${id}`, data);

  return response.data;
};

export const restoreBusinessProcess = async (id: string) => {
  const response = await APIClient.put<
    RestoreRequestType,
    AxiosResponse<BusinessProcess>
  >(`${BASE_URL}/restore`, { id });

  return response.data;
};

export const updateBusinessProcessVote = async (
  id: string,
  data: QueryVote
) => {
  const response = await APIClient.put<
    QueryVote,
    AxiosResponse<BusinessProcess>
  >(`${BASE_URL}/${id}/vote`, data);

  return response.data;
};

export const addBusinessProcessFollower = async (
  id: string,
  userId: string
) => {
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

export const removeBusinessProcessFollower = async (
  id: string,
  userId: string
) => {
  const response = await APIClient.delete(
    `${BASE_URL}/${id}/followers/${userId}`,
    APPLICATION_JSON_CONTENT_TYPE_HEADER
  );

  return response.data;
};

/** The published document, decoded by the encoding it declares (`responseType: 'text'` would always read UTF-8). */
export const getBusinessProcessDocument = async (
  id: string,
  version?: string
) => {
  const response = await APIClient.get<ArrayBuffer>(
    `${BASE_URL}/${id}/document`,
    {
      headers: { Accept: BPMN_CONTENT_TYPE },
      params: { version },
      responseType: 'arraybuffer',
    }
  );

  return decodeBpmnBytes(response.data);
};

export const getBusinessProcessDraft = async (id: string) => {
  const response = await APIClient.get<BusinessProcessDraft>(
    `${BASE_URL}/${id}/draft`
  );

  return response.data;
};

export const deleteBusinessProcess = async (id: string, hardDelete = false) => {
  const response = await APIClient.delete(`${BASE_URL}/${id}`, {
    params: { hardDelete },
  });

  return response.data;
};

const ifMatch = (sha256?: string): Record<string, string> =>
  sha256 ? { 'If-Match': `"${sha256}"` } : {};

/**
 * `body` goes out as UTF-8, so it declares UTF-8 or no encoding. `sha256` is the current draft's hash:
 * 428 when missing once a draft exists, 412 when stale.
 */
export const putBusinessProcessDraft = async (
  id: string,
  body: string,
  sha256?: string
) => {
  const response = await APIClient.put<
    string,
    AxiosResponse<BusinessProcessDraft>
  >(`${BASE_URL}/${id}/draft`, body, {
    headers: { 'Content-Type': BPMN_CONTENT_TYPE, ...ifMatch(sha256) },
  });

  return response.data;
};

/**
 * Saves while the page unloads: an XHR is cancelled then, a keepalive request is not. The token is
 * passed in because awaiting it here would defer `fetch` past the point where the browser stops running scripts.
 */
export const putBusinessProcessDraftOnExit = (
  id: string,
  body: string,
  sha256?: string,
  token?: string
) =>
  fetch(`${getApiBaseUrl()}${BASE_URL}/${id}/draft`, {
    body,
    headers: {
      'Content-Type': BPMN_CONTENT_TYPE,
      ...(token ? { Authorization: `Bearer ${token}` } : {}),
      ...ifMatch(sha256),
    },
    keepalive: true,
    method: 'PUT',
  });

/**
 * `sha256` is the draft being published and `linksRevision` the revision of the draft links the caller
 * shows: 412 when either moved on, 400 with the issues when the draft has errors.
 */
export const publishBusinessProcess = async (
  id: string,
  sha256: string,
  linksRevision?: number
) => {
  const response = await APIClient.put<
    undefined,
    AxiosResponse<BusinessProcess>
  >(`${BASE_URL}/${id}/publish`, undefined, {
    headers: ifMatch(sha256),
    params: { linksRevision },
  });

  return response.data;
};

/** `draft` is what editors work on; `published` is what everyone else sees. */
export const getBusinessProcessLinks = async (
  id: string,
  scope: 'draft' | 'published' = 'published'
) => {
  const response = await APIClient.get<BusinessProcessLinks>(
    `${BASE_URL}/${id}/links`,
    { params: { scope } }
  );

  return response.data;
};

export const patchBusinessProcessLinks = async (
  id: string,
  change: BusinessProcessLinkChange
) => {
  const response = await APIClient.patch<
    BusinessProcessLinkChange,
    AxiosResponse<BusinessProcessLinks>
  >(`${BASE_URL}/${id}/links`, change, {
    ...APPLICATION_JSON_CONTENT_TYPE_HEADER,
    params: { scope: 'draft' },
  });

  return response.data;
};

export const getBusinessProcessesLinkedTo = async (
  entityType: string,
  id: string,
  limit = 25
) => {
  const response = await APIClient.get<BusinessProcessUsageList>(
    `${BASE_URL}/linkedTo/${entityType}/${id}`,
    { params: { limit } }
  );

  return response.data;
};
