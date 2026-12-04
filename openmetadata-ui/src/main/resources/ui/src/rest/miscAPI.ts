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
import { isEmpty } from 'lodash';
import { WILD_CARD_CHAR } from '../constants/char.constants';
import { PAGE_SIZE } from '../constants/constants';
import { SearchIndex } from '../enums/search.enum';
import { AuthenticationConfiguration } from '../generated/configuration/authenticationConfiguration';
import { AuthorizerConfiguration } from '../generated/configuration/authorizerConfiguration';
import { AggregationRequest } from '../generated/search/aggregationRequest';
import { ValidationResponse } from '../generated/system/validationResponse';
import { Paging } from '../generated/type/paging';
import { ExploreSearchIndex } from '../interface/discovery/explore.interface';
import { AsyncDeleteJob } from '../interface/entity/asyncDelete.interface';
import { Edge } from '../interface/lineage.interface';
import { SearchResponse } from '../interface/search.interface';
import {
  escapeESReservedCharacters,
  getEncodedFqn,
} from '../utils/StringUtils';
import APIClient from './axiosClient';

export const getSearchAPIQueryParams = (
  queryString: string,
  from: number,
  size: number,
  filters: string,
  sortField: string,
  sortOrder: string,
  searchIndex: SearchIndex | SearchIndex[],
  onlyDeleted = false,
  trackTotalHits = false,
  wildcard = true
): Record<string, string | boolean | number | string[]> => {
  const start = (from - 1) * size;

  const encodedQueryString = queryString
    ? getEncodedFqn(escapeESReservedCharacters(queryString))
    : '';

  const query =
    wildcard && encodedQueryString !== WILD_CARD_CHAR
      ? `*${encodedQueryString}*`
      : encodedQueryString;

  const params: Record<string, string | boolean | number | string[]> = {
    q: query + (filters ? ` AND ${filters}` : ''),
    from: start,
    size,
    index: searchIndex,
    deleted: onlyDeleted,
  };

  if (!isEmpty(sortField)) {
    params.sort_field = sortField;
  }

  if (!isEmpty(sortOrder)) {
    params.sort_order = sortOrder;
  }

  if (trackTotalHits) {
    params.track_total_hits = trackTotalHits;
  }

  return params;
};

export const searchData = <SI extends SearchIndex>(
  queryString: string,
  from: number,
  size: number,
  filters: string,
  sortField: string,
  sortOrder: string,
  searchIndex: SI | SI[],
  onlyDeleted = false,
  trackTotalHits = false,
  wildcard = true
) => {
  const { q, ...params } = getSearchAPIQueryParams(
    queryString,
    from,
    size,
    filters,
    sortField,
    sortOrder,
    searchIndex,
    onlyDeleted,
    trackTotalHits,
    wildcard
  );

  return APIClient.get<SearchResponse<SI>>(`/search/query?q=${q}`, {
    params,
  });
};

export const fetchAuthenticationConfig = async () => {
  const response = await APIClient.get<AuthenticationConfiguration>(
    '/system/config/auth'
  );

  return response.data;
};

export const fetchAuthorizerConfig = async () => {
  const response = await APIClient.get<AuthorizerConfiguration>(
    '/system/config/authorizer'
  );

  return response.data;
};

export const getVersion = async () => {
  const response = await APIClient.get<{ version: string }>('/system/version');

  return response.data;
};

export const postSamlLogout = async () => {
  const response = await APIClient.get(`/saml/logout`);

  return response.data;
};

export const addLineage = (data: Edge): Promise<AxiosResponse> => {
  return APIClient.put(`/lineage`, data);
};

export const deleteLineageEdge = (
  fromEntity: string,
  fromId: string,
  toEntity: string,
  toId: string
): Promise<AxiosResponse> => {
  return APIClient.delete(
    `/lineage/${fromEntity}/${fromId}/${toEntity}/${toId}`
  );
};

export const getUserAndTeamSearch = (
  term: string,
  userOnly = false,
  size = PAGE_SIZE
) => {
  return searchData(
    term ?? '',
    1,
    size,
    '',
    '',
    '',
    userOnly ? SearchIndex.USER : [SearchIndex.USER, SearchIndex.TEAM]
  );
};

export const deleteEntity = async (
  entityType: string,
  entityId: string,
  isRecursive: boolean,
  isHardDelete = true
) => {
  const params = {
    hardDelete: isHardDelete,
    recursive: isRecursive,
  };

  return APIClient.delete<{ version?: number }>(`/${entityType}/${entityId}`, {
    params,
  });
};

export const deleteAsyncEntity = async (
  entityType: string,
  entityId: string,
  isRecursive: boolean,
  isHardDelete = true
) => {
  const params = {
    hardDelete: isHardDelete,
    recursive: isRecursive,
  };

  const response = await APIClient.delete<AsyncDeleteJob>(
    `/${entityType}/async/${entityId}`,
    {
      params,
    }
  );

  return response.data;
};

/**
 * Retrieves the aggregate field options based on the provided parameters.
 *
 * @param {SearchIndex | SearchIndex[]} index - The search index or array of search indexes.
 * @param {string} field - The field to aggregate on. Example owner.displayName.keyword
 * @param {string} value - The value to filter the aggregation on.
 * @param {string} q - The search query.
 * @return {Promise<SearchResponse<ExploreSearchIndex>>} A promise that resolves to the search response
 * containing the aggregate field options.
 */
export const getAggregateFieldOptions = (
  index: SearchIndex | SearchIndex[],
  field: string,
  value: string,
  q: string,
  sourceFields?: string,
  deleted = false,
  isNLPEnabled = false,
  queryText?: string,
  size?: number
) => {
  // The server escapes Lucene regexp metacharacters in the inner term (see
  // SearchUtils.escapeLuceneRegexp / buildBestMatchIncludePatterns) so quick-filter
  // values like "Pii.Phone (mobile)" or "C++" are matched literally. Pre-escaping
  // client-side would double-escape the backslashes the server adds, so the value
  // is sent raw inside the .*….* wrapper that selects the best-match path.
  const withWildCardValue = value ? `.*${value}.*` : '.*';
  const params = {
    index,
    field,
    value: withWildCardValue,
    q,
    sourceFields,
    deleted,
    ...(queryText ? { queryText } : {}),
    ...(size ? { size } : {}),
  };

  return APIClient.get<SearchResponse<ExploreSearchIndex>>(
    isNLPEnabled ? `/hybrid/nlq/search/aggregate` : `/search/aggregate`,
    {
      params,
    }
  );
};

/**
 * Posts aggregate field options request with parameters in the body.
 * @param {AggregationRequest} body - The aggregation request body containing the parameters.
 * @return {Promise<SearchResponse<ExploreSearchIndex>>} A promise that resolves to the search response
 * containing the aggregate field options.
 */
export const postAggregateFieldOptions = ({
  fieldValue,
  ...rest
}: AggregationRequest) => {
  // See getAggregateFieldOptions: the server owns Lucene regexp escaping, so
  // fieldValue is sent raw inside the .*….* wrapper.
  const withWildCardValue = fieldValue ? `.*${fieldValue}.*` : '.*';
  const body: AggregationRequest = {
    fieldValue: withWildCardValue,
    ...rest,
  };

  return APIClient.post<SearchResponse<ExploreSearchIndex>>(
    `/search/aggregate`,
    body
  );
};

/** Posts the body as given — no `.*` wrapping, which would break an alternation of exact terms. */
export const postExactAggregateFieldOptions = (
  body: AggregationRequest,
  signal?: AbortSignal
) =>
  APIClient.post<SearchResponse<ExploreSearchIndex>>(
    '/search/aggregate',
    body,
    { signal }
  );

export const getEntityCount = async (
  path: string,
  database?: string
): Promise<{ paging: Paging }> => {
  const params = { database, limit: 0 };

  const response = await APIClient.get(`/${path}`, { params });

  return response.data;
};

export const fetchMarkdownFile = async (filePath: string) => {
  let baseURL;

  try {
    const url = new URL(filePath);
    baseURL = `${url.origin}/`;
  } catch (error) {
    // eslint-disable-next-line no-console
    console.info(
      'Error while fetching markdown file, using default baseURL',
      error
    );
    baseURL = '/';
  }

  const response = await APIClient.get<string>(`/locales/${filePath}`, {
    baseURL,
    headers: {
      'Content-Type': 'text/markdown',
      Accept: 'text/markdown',
    },
  });

  return response.data;
};

export const fetchOMStatus = async () => {
  const response = await APIClient.get<ValidationResponse>('/system/status');

  return response.data;
};
