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
import { PagingResponse } from 'Models';
import { SearchIndex } from '../enums/search.enum';
import { EntityReference } from '../generated/entity/type';
import { EntityHistory } from '../generated/type/entityHistory';
import { ListParams } from '../interface/API.interface';
import { VotingDataProps } from '../interface/entity/vote.interface';
import {
  CreateKnowledgePage,
  KnowledgePage,
  KnowledgePageHierarchyResponse,
  KnowledgePagePutResponse,
  PageHierarchy,
  PageType,
} from '../interface/knowledge-center.interface';
import {
  getArticlesScopeFilter,
  PageLevelScope,
} from '../utils/ContextCenterMenuUtils';
import APIClient from './axiosClient';
import { postAggregateFieldOptions } from './miscAPI';
import { searchQuery } from './searchAPI';

const CONTEXT_CENTER_PAGES_PATH = '/contextCenter/pages';
const PAGE_DOMAIN_FIELD = 'domains.fullyQualifiedName';

export interface KnowledgePageHierarchyParams {
  parent?: string;
  pageType?: PageType;
  offset: number;
  limit: number;
}

export type KnowledgePageListParams = ListParams & {
  pageType?: PageType;
  entityType?: string;
  entityId?: string;
  tagFQN?: string;
  sortBy?: string;
  sortOrder?: 'asc' | 'desc';
  offset?: number;
};

export const getListKnowledgePages = async (
  params?: KnowledgePageListParams
) => {
  const response = await APIClient.get<PagingResponse<KnowledgePage[]>>(
    CONTEXT_CENTER_PAGES_PATH,
    { params }
  );

  return response.data;
};

export const getKnowledgePageByFqn = async (
  pageName: string,
  params?: ListParams
) => {
  const response = await APIClient.get<KnowledgePage>(
    `/contextCenter/pages/name/${pageName}`,
    {
      params,
    }
  );

  return response.data;
};

export const deleteKnowledgePage = async (
  id: string,
  recursive = true,
  hardDelete = false
): Promise<void> => {
  await APIClient.delete(`/contextCenter/pages/${id}`, {
    params: { recursive, hardDelete },
  });
};

export const restoreKnowledgePage = async (
  id: string
): Promise<KnowledgePage> => {
  const response = await APIClient.put<
    { id: string },
    AxiosResponse<KnowledgePage>
  >('/contextCenter/pages/restore', { id });

  return response.data;
};

export const postKnowledgePage = async (data: CreateKnowledgePage) => {
  const response = await APIClient.post<
    CreateKnowledgePage,
    AxiosResponse<KnowledgePage>
  >(CONTEXT_CENTER_PAGES_PATH, data);

  return response.data;
};

export const putKnowledgePage = async (data: CreateKnowledgePage) => {
  const response = await APIClient.put<
    CreateKnowledgePage,
    AxiosResponse<KnowledgePage>
  >(CONTEXT_CENTER_PAGES_PATH, data);

  return response.data;
};

export const patchKnowledgePage = async (id: string, data: Operation[]) => {
  const configOptions = {
    headers: { 'Content-type': 'application/json-patch+json' },
  };

  const response = await APIClient.patch<
    Operation[],
    AxiosResponse<KnowledgePage>
  >(`/contextCenter/pages/${id}`, data, configOptions);

  return response.data;
};

export const addKnowledgePageUsage = async (
  id: string,
  entities: EntityReference[]
) => {
  const response = await APIClient.put<
    EntityReference[],
    AxiosResponse<KnowledgePage>
  >(`${CONTEXT_CENTER_PAGES_PATH}/${id}/usage`, entities);

  return response.data;
};

export const removeKnowledgePageUsage = async (
  id: string,
  entities: EntityReference[]
) => {
  const response = await APIClient.delete<KnowledgePage>(
    `${CONTEXT_CENTER_PAGES_PATH}/${id}/usage`,
    { data: entities }
  );

  return response.data;
};

/** Extracts or retries an article's memories; the article it returns reads Queued. */
export const extractPageMemories = async (
  id: string
): Promise<KnowledgePage> => {
  const response = await APIClient.post<KnowledgePage>(
    `${CONTEXT_CENTER_PAGES_PATH}/${id}/extract`
  );

  return response.data;
};

export const updateKnowledgePageVote = async (
  id: string,
  data: VotingDataProps
) => {
  const response = await APIClient.put<
    VotingDataProps,
    AxiosResponse<KnowledgePagePutResponse>
  >(`/contextCenter/pages/${id}/vote`, data);

  return response.data;
};

export const followKnowledgePage = async (
  KnowledgePageId: string,
  userId: string
) => {
  const configOptions = {
    headers: { 'Content-type': 'application/json' },
  };

  const response = await APIClient.put<
    string,
    AxiosResponse<{
      changeDescription: { fieldsAdded: { newValue: EntityReference[] }[] };
    }>
  >(`/contextCenter/pages/${KnowledgePageId}/followers`, userId, configOptions);

  return response.data;
};

export const unFollowKnowledgePage = async (
  KnowledgePageId: string,
  userId: string
) => {
  const configOptions = {
    headers: { 'Content-type': 'application/json' },
  };

  const response = await APIClient.delete<
    string,
    AxiosResponse<{
      changeDescription: {
        fieldsDeleted: { oldValue: EntityReference[] }[];
      };
    }>
  >(
    `/contextCenter/pages/${KnowledgePageId}/followers/${userId}`,
    configOptions
  );

  return response.data;
};

export const getKnowledgePageVersionsList = async (id: string) => {
  const url = `contextCenter/pages/${id}/versions`;
  const response = await APIClient.get<EntityHistory>(url);

  return response.data;
};

export const getKnowledgePageVersionData = async (
  id: string,
  version: string
) => {
  const url = `contextCenter/pages/${id}/versions/${version}`;
  const response = await APIClient.get<KnowledgePage>(url);

  return response.data;
};

export const getPageHierarchy = async (
  pageType: PageType = PageType.ARTICLE
) => {
  const url = `contextCenter/pages/hierarchy`;
  const response = await APIClient.get<PagingResponse<PageHierarchy[]>>(url, {
    params: { pageType },
  });

  return response.data;
};

export interface PageTreeLevelParams {
  /** Fully qualified name of the page whose children are listed. */
  parent?: string;
  /** Lists the top-level pages of this domain. */
  domain?: string;
  /** Lists the top-level pages that have no domain. */
  withoutDomain?: boolean;
  pageType?: PageType;
  offset?: number;
  limit?: number;
  activeFqn?: string;
}

/** One level of the page tree: the server returns only pages the caller may read. */
export const getPageTreeLevel = async ({
  offset = 0,
  limit = 100,
  ...scope
}: PageTreeLevelParams = {}) => {
  const response = await APIClient.get<KnowledgePageHierarchyResponse>(
    `contextCenter/pages/search/hierarchy`,
    { params: { ...scope, offset, limit } }
  );

  return response.data;
};

export const getPageHierarchyFromES = (
  parent?: string,
  pageType?: PageType,
  offset = 0,
  limit = 100,
  activeFqn?: string
) => getPageTreeLevel({ parent, pageType, offset, limit, activeFqn });

// A person rarely holds more domains than this; the tree lists the first ones and the list page
// filters by any other.
export const PAGE_DOMAIN_AGGREGATION_SIZE = 100;

/** How many articles and quick links a level of the menu leads to, counting nested ones. */
export const getArticleCount = async (
  scope: PageLevelScope
): Promise<number> => {
  const { hits } = await searchQuery({
    query: '',
    pageNumber: 1,
    pageSize: 0,
    queryFilter: getArticlesScopeFilter(scope),
    searchIndex: SearchIndex.KNOWLEDGE_PAGE_INDEX,
    trackTotalHits: true,
  });

  return hits.total.value;
};

/** Fully qualified names of the domains that hold at least one page the caller may read. */
export const getPageDomainFqns = async (): Promise<string[]> => {
  const response = await postAggregateFieldOptions({
    index: SearchIndex.KNOWLEDGE_PAGE_INDEX,
    fieldName: PAGE_DOMAIN_FIELD,
    fieldValue: '',
    size: PAGE_DOMAIN_AGGREGATION_SIZE,
  });
  const buckets: { key: string }[] =
    response.data.aggregations?.[`sterms#${PAGE_DOMAIN_FIELD}`]?.buckets ?? [];

  return buckets.map((bucket) => bucket.key).sort((a, b) => a.localeCompare(b));
};
