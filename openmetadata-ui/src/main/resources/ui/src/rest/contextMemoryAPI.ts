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
import { ApproveExtractedMemories } from '../generated/api/context/approveExtractedMemories';
import { CreateContextMemory } from '../generated/api/context/createContextMemory';
import { ExtractedMemoryApproval } from '../generated/api/context/extractedMemoryApproval';
import { ExtractionAvailability } from '../generated/api/context/extractionAvailability';
import { ContextMemory } from '../generated/entity/context/contextMemory';
import { MemoryDerivation } from '../generated/entity/context/memoryDerivation';
import { EntityHistory } from '../generated/type/entityHistory';
import { ListParams } from '../interface/API.interface';
import { PagingResponse } from '../interface/common/paging.interface';
import Fqn from '../utils/Fqn';
import APIClient from './axiosClient';

const BASE_URL = '/contextCenter/memories';

export type ContextMemoryListParams = ListParams & {
  sourceFileId?: string;
  sourceEntityId?: string;
  q?: string;
  assets?: string;
  author?: string;
  pinned?: boolean;
  sortBy?: 'updatedAt' | 'appliedCount' | 'usageCount' | 'updatedBy';
  sortOrder?: 'asc' | 'desc';
  offset?: number;
  statuses?: string;
};

export const getListContextMemories = async (
  params?: ContextMemoryListParams
) => {
  const response = await APIClient.get<PagingResponse<ContextMemory[]>>(
    BASE_URL,
    { params }
  );

  return response.data;
};

export const createContextMemory = async (data: CreateContextMemory) => {
  const response = await APIClient.post<ContextMemory>(BASE_URL, data);

  return response.data;
};

export const updateContextMemory = async (id: string, patch: Operation[]) => {
  const response = await APIClient.patch<
    Operation[],
    AxiosResponse<ContextMemory>
  >(`${BASE_URL}/${id}`, patch, {
    headers: { 'Content-type': 'application/json-patch+json' },
  });

  return response.data;
};

export const deleteContextMemory = async (id: string, hardDelete = false) => {
  await APIClient.delete(`${BASE_URL}/${id}`, { params: { hardDelete } });
};

/** Brings back an archived memory, so agents use it again. */
export const restoreContextMemory = async (
  id: string
): Promise<ContextMemory> => {
  const response = await APIClient.put<
    { id: string },
    AxiosResponse<ContextMemory>
  >(`${BASE_URL}/restore`, { id });

  return response.data;
};

export const pinContextMemory = async (id: string) => {
  const response = await APIClient.put<ContextMemory>(`${BASE_URL}/${id}/pin`);

  return response.data;
};

export const unpinContextMemory = async (id: string) => {
  const response = await APIClient.delete<ContextMemory>(
    `${BASE_URL}/${id}/pin`
  );

  return response.data;
};

export const getContextMemoryById = async (
  id: string,
  fields?: string
): Promise<ContextMemory> => {
  const response = await APIClient.get<ContextMemory>(`${BASE_URL}/${id}`, {
    params: fields ? { fields } : undefined,
  });

  return response.data;
};

/** Every version of a memory, each listing only the Query evidence the caller may view. */
export const getContextMemoryVersions = async (
  id: string
): Promise<EntityHistory> => {
  const response = await APIClient.get<EntityHistory>(
    `${BASE_URL}/${id}/versions`
  );

  return response.data;
};

export const getContextMemoryByName = async (
  name: string,
  fields?: string
): Promise<ContextMemory> => {
  const response = await APIClient.get<ContextMemory>(
    `${BASE_URL}/name/${encodeURIComponent(Fqn.quoteName(name))}`,
    {
      params: fields ? { fields } : undefined,
    }
  );

  return response.data;
};

/** What approving a document's Unprocessed extracted memories would do; writes nothing. */
export const getExtractedMemoryApproval = async (
  sourceId: string,
  sourceType: string
): Promise<ExtractedMemoryApproval> => {
  const response = await APIClient.get<ExtractedMemoryApproval>(
    `${BASE_URL}/extractedApproval`,
    { params: { sourceId, sourceType } }
  );

  return response.data;
};

/** Approves a document's Unprocessed extracted memories; contested ones stay pending. */
export const approveExtractedMemories = async (
  request: ApproveExtractedMemories
): Promise<ExtractedMemoryApproval> => {
  const response = await APIClient.put<
    ApproveExtractedMemories,
    AxiosResponse<ExtractedMemoryApproval>
  >(`${BASE_URL}/extractedApproval`, request);

  return response.data;
};

/** Whether memories can be extracted now, and why not; any signed-in user may read it. */
export const getExtractionAvailability =
  async (): Promise<ExtractionAvailability> => {
    const response = await APIClient.get<ExtractionAvailability>(
      `${BASE_URL}/extractionAvailability`
    );

    return response.data;
  };

/** The server reads at most this many derived entities per request. */
export const MAX_DERIVATION_ENTITIES = 100;

/**
 * Why an AI agent derived each of these entities from a memory: the memory and the agent's
 * confidence and reasons. Entities whose memory the caller may not see are left out.
 */
export const getMemoryDerivations = async (
  entityType: string,
  entityIds: string[]
): Promise<MemoryDerivation[]> => {
  if (entityIds.length === 0) {
    return [];
  }
  const response = await APIClient.get<PagingResponse<MemoryDerivation[]>>(
    `${BASE_URL}/derivations`,
    {
      params: {
        entityType,
        entityIds: entityIds.slice(0, MAX_DERIVATION_ENTITIES).join(','),
      },
    }
  );

  return response.data.data;
};
