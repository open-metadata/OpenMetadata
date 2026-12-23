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
import type { EntityHistory } from '../generated/type/entityHistory';
import type { QueryVote } from '../interface/entity/vote.interface';

import {
  APPLICATION_JSON_CONTENT_TYPE_HEADER,
  PAGE_SIZE_MEDIUM,
} from '../constants/constants';
import { SearchIndex } from '../enums/search.enum';
import type { EntityReference } from '../generated/type/entityReference';
import { getDomainFqnsWithAncestors } from '../utils/DomainFilterUtils';
import { buildDomainFilter } from '../utils/elasticsearchQueryBuilder';
import { getTermQuery } from '../utils/SearchPureUtils';
import { searchQuery } from './searchAPI';

import { isAxiosError } from 'axios';
import type { Operation } from 'fast-json-patch';
import type { AIApplication } from '../generated/entity/ai/aiApplication';
import type { AISkill } from '../generated/entity/ai/aiSkill';
import type { LlmModel } from '../generated/entity/ai/llmModel';
import type { MCPServer } from '../generated/entity/ai/mcpServer';
import type { PromptTemplate } from '../generated/entity/ai/promptTemplate';
import { getEncodedFqn } from '../utils/StringUtils';
import APIClient from './axiosClient';

interface RegistryEntities {
  aiApplication: AIApplication;
  aiSkill: AISkill;
  llmModel: LlmModel;
  mcpServer: MCPServer;
  promptTemplate: PromptTemplate;
}

export type RegistryAssetType = keyof RegistryEntities;
export type RegistryAsset = RegistryEntities[RegistryAssetType];

const collections: Record<RegistryAssetType, string> = {
  aiApplication: '/aiApplications',
  aiSkill: '/aiSkills',
  llmModel: '/llmModels',
  mcpServer: '/mcpServers',
  promptTemplate: '/promptTemplates',
};

export const getRegistryAsset = async <T extends RegistryAssetType>(
  type: T,
  fqn: string,
  fields = '*',
  signal?: AbortSignal
) => {
  const { data } = await APIClient.get<RegistryEntities[T]>(
    `${collections[type]}/name/${getEncodedFqn(fqn)}`,
    { params: { fields }, signal }
  );

  return data;
};

const basicRegistryFields =
  'owners,reviewers,domains,dataProducts,tags,extension,followers,votes';

const basicDetailFields: Record<RegistryAssetType, string> = {
  aiApplication: basicRegistryFields,
  aiSkill: `${basicRegistryFields},usedByAgents,dataSources,trigger,runtime,allowedTools,source`,
  llmModel: `${basicRegistryFields},usedByAgents`,
  mcpServer: `${basicRegistryFields},usedByApplications`,
  promptTemplate: `${basicRegistryFields},usedByAgents`,
};

export const getRegistryAssetDetail = async (
  type: RegistryAssetType,
  fqn: string,
  signal: AbortSignal
) => {
  try {
    const asset = await getRegistryAsset(type, fqn, '*', signal);

    return { asset, metadataOnly: false };
  } catch (error) {
    if (!isAxiosError(error) || error.response?.status !== 403) {
      throw error;
    }

    const asset = await getRegistryAsset(
      type,
      fqn,
      basicDetailFields[type],
      signal
    );

    return { asset, metadataOnly: true };
  }
};

export const createRegistryAsset = async <T extends RegistryAssetType>(
  type: T,
  payload: Record<string, unknown>
) => {
  const { data } = await APIClient.post<RegistryEntities[T]>(
    collections[type],
    payload,
    {
      params: {
        asDraft:
          ['aiApplication', 'llmModel', 'mcpServer'].includes(type) ||
          undefined,
      },
    }
  );

  return data;
};

const registryVersionETag = (version: number) =>
  `W/"${Number.isInteger(version) ? version.toFixed(1) : version}"`;

export const patchRegistryAsset = async <T extends RegistryAssetType>(
  type: T,
  id: string,
  patch: Operation[],
  version?: number
) => {
  const { data } = await APIClient.patch<RegistryEntities[T]>(
    `${collections[type]}/${id}`,
    patch,
    {
      headers: {
        'Content-Type': 'application/json-patch+json',
        ...(version !== undefined && {
          'If-Match': registryVersionETag(version),
        }),
      },
    }
  );

  return data;
};

export const transitionRegistryAsset = async <T extends RegistryAssetType>(
  type: T,
  id: string,
  action: 'submitForReview',
  note?: string,
  version?: number
) => {
  const { data } = await APIClient.post<RegistryEntities[T]>(
    `/aiGovernance/${type}/${id}/${action}`,
    note?.trim() ? { comment: note } : undefined,
    version === undefined
      ? undefined
      : { headers: { 'If-Match': registryVersionETag(version) } }
  );

  return data;
};

const registryReferenceFilter = (indices: SearchIndex[]) => {
  if (indices.includes(SearchIndex.USER)) {
    return getTermQuery({ isBot: false, teamType: 'Group' }, 'should', 1);
  }
  if (indices.includes(SearchIndex.AI_APPLICATION)) {
    return getTermQuery(
      { 'aiGovernance.registrationStatus': 'Unregistered' },
      'must_not'
    );
  }
  if (indices.includes(SearchIndex.DATA_ASSET)) {
    return getTermQuery({ entityType: SearchIndex.COLUMN }, 'must_not');
  }

  return undefined;
};

export const searchRegistryReferences = async (
  indices: SearchIndex[],
  query: string,
  signal: AbortSignal,
  domainFqns?: string[]
): Promise<EntityReference[]> => {
  const response = await searchQuery({
    searchIndex: indices,
    query,
    pageSize: PAGE_SIZE_MEDIUM,
    fetchSource: true,
    includeFields: [
      'id',
      'name',
      'displayName',
      'fullyQualifiedName',
      'entityType',
    ],
    // A data product also accepts assets from the subdomains of its own domain,
    // which the header's active domain filter would hide.
    skipDomainFilter: Boolean(domainFqns),
    queryFilter: domainFqns
      ? buildDomainFilter(getDomainFqnsWithAncestors(domainFqns))
      : registryReferenceFilter(indices),
    signal,
  });

  return response.hits.hits.flatMap(({ _source }) => {
    if (
      !('id' in _source && 'fullyQualifiedName' in _source && 'name' in _source)
    ) {
      return [];
    }
    const { id, name, displayName, fullyQualifiedName, entityType } = _source;

    return id && entityType && fullyQualifiedName
      ? [{ id, name, displayName, fullyQualifiedName, type: entityType }]
      : [];
  });
};

export const getRegistryAssetVersions = async (
  type: RegistryAssetType,
  id: string
) => {
  const { data } = await APIClient.get<EntityHistory>(
    `${collections[type]}/${id}/versions`
  );

  return data;
};

export const getRegistryAssetVersion = async <T extends RegistryAssetType>(
  type: T,
  id: string,
  version: string
) => {
  const { data } = await APIClient.get<RegistryEntities[T]>(
    `${collections[type]}/${id}/versions/${encodeURIComponent(version)}`
  );

  return data;
};

export async function setRegistryFollowing(
  type: RegistryAssetType,
  id: string,
  userId: string,
  follow: boolean
) {
  const url = `${collections[type]}/${id}/followers`;
  if (follow) {
    await APIClient.put(url, userId, APPLICATION_JSON_CONTENT_TYPE_HEADER);
  } else {
    await APIClient.delete(`${url}/${userId}`);
  }
}

export const voteOnRegistryAsset = (
  type: RegistryAssetType,
  id: string,
  vote: QueryVote
) => APIClient.put(`${collections[type]}/${id}/vote`, vote);
