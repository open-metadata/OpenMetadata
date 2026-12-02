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
import { isArray, isNil } from 'lodash';
import { SKIP_DOMAIN_FILTER_HEADER } from '../constants/constants';
import { SearchIndex } from '../enums/search.enum';
import { PreviewSearchRequest } from '../generated/api/search/previewSearchRequest';
import {
  Aggregations,
  SearchIndexSearchSourceMapping,
  SearchIndexValue,
  SearchRequest,
  SearchResponse,
  SearchSourceFields,
} from '../interface/search.interface';
import { omitDeep } from '../utils/APIUtils';
import { getQueryWithSlash } from '../utils/StringUtils';
import APIClient from './axiosClient';

const getSearchIndexParam: (
  si: SearchIndex | SearchIndex[] | undefined
) => string | undefined = (si) => {
  if (isNil(si)) {
    return undefined;
  }

  if (isArray(si)) {
    return si.join(',');
  }

  return si;
};

/**
 * Formats a response from {@link rawSearchQuery}
 *
 * Warning: avoid this pattern unless applying custom transformation to the raw response!
 * ```ts
 * const response = await rawSearchQuery(req);
 * const data = formatSearchQueryResponse(response.data);
 * ```
 *
 * Instead use the shorthand {@link searchQuery}
 * ```ts
 * const data = searchQuery(req);
 * ```
 *
 * @param data
 */
export const formatSearchQueryResponse = <
  SI extends SearchIndex | SearchIndex[],
  TIncludeFields extends SearchSourceFields<SI>
>(
  data: SearchResponse<SearchIndexValue<SI>, TIncludeFields>
): SearchResponse<SearchIndexValue<SI>, TIncludeFields> => {
  let _data = {} as SearchResponse<SearchIndexValue<SI>, TIncludeFields>;

  _data = data;

  /* Elasticsearch responses use 'null' for missing values, we want undefined
       omitDeep is untyped, so this will return unknown, which is not necessarily bad
       since we need to do some more transformations to the response */
  _data = omitDeep<SearchResponse<SearchIndexValue<SI>, TIncludeFields>>(
    _data,
    isNil
  );

  /* Elasticsearch objects use `entityType` to track their type, but the EntityReference interface uses `type`
      This copies `entityType` into `type` (if `entityType` exists) so responses implement EntityReference */
  _data = {
    ..._data,
    hits: {
      ..._data.hits,
      hits: isArray(_data.hits.hits)
        ? _data.hits.hits.map((hit) => {
            if (!('_source' in hit)) {
              return hit;
            }
            if (!('entityType' in hit._source)) {
              return hit;
            }

            return {
              ...hit,
              _source: {
                ...(hit._source as SearchIndexSearchSourceMapping[SearchIndexValue<SI>]),
                type: (
                  hit._source as SearchIndexSearchSourceMapping[SearchIndexValue<SI>]
                ).entityType,
              },
            };
          })
        : [],
    },
  };

  /* Aggregation key start with 'sterms#' - this is caused by the serialization of the ElasticsearchResponse
      Java object. For usability this prefix is removed from keys.  */
  _data = {
    ..._data,
    aggregations:
      _data.aggregations &&
      (Object.fromEntries(
        Object.entries(_data.aggregations).map(([key, value]) => [
          key.replace('sterms#', ''),
          value,
        ])
      ) as Aggregations),
  };

  return _data;
};

/**
 * Executes a request to /search/query, returning the raw response.
 * Warning: Only call this function directly in special cases. Otherwise use {@link searchQuery}
 *
 * @param req Request object
 */
export const rawSearchQuery = <
  SI extends SearchIndex | SearchIndex[],
  TIncludeFields extends SearchSourceFields<SI>
>(
  req: SearchRequest<SI, TIncludeFields>
): Promise<
  AxiosResponse<SearchResponse<SearchIndexValue<SI>, TIncludeFields>>
> => {
  const {
    query,
    pageNumber = 1,
    pageSize = 10,
    queryFilter,
    sortField,
    sortOrder,
    searchIndex,
    trackTotalHits,
    postFilter,
    fetchSource,
    filters,
    explain,
  } = req;

  const queryWithSlash = getQueryWithSlash(query || '');
  const includeDeletedParam =
    'includeDeleted' in req ? req.includeDeleted : false;

  const filteredQuery = filters ? `${queryWithSlash} AND ` : queryWithSlash;
  const apiQuery = query && query !== '**' ? filteredQuery : '';

  const apiUrl = `/search/query?q=${apiQuery}${filters ?? ''}`;

  return APIClient.get<SearchResponse<SearchIndexValue<SI>, TIncludeFields>>(
    apiUrl,
    {
      signal: req.signal,
      params: {
        index: getSearchIndexParam(searchIndex),
        from: (Math.max(1, pageNumber) - 1) * pageSize,
        size: pageSize,
        deleted: includeDeletedParam,
        query_filter: JSON.stringify(queryFilter),
        post_filter: JSON.stringify(postFilter),
        sort_field: sortField,
        sort_order: sortOrder,
        track_total_hits: trackTotalHits,
        explain,
        fetch_source: fetchSource,
        include_source_fields: req.fetchSource ? req.includeFields : undefined,
        exclude_source_fields: req.excludeSourceFields,
      },
      paramsSerializer: {
        indexes: null,
      },
      ...(req.skipDomainFilter && {
        headers: { [SKIP_DOMAIN_FILTER_HEADER]: 'true' },
      }),
    }
  );
};

/**
 * Access point for the Search API.
 * Executes a request to /search/query, returning a formatted response.
 *
 * @param req Request object
 */
export const searchQuery = async <
  SI extends SearchIndex | SearchIndex[],
  TIncludeFields extends SearchSourceFields<SI>
>(
  req: SearchRequest<SI, TIncludeFields>
): Promise<SearchResponse<SearchIndexValue<SI>, TIncludeFields>> => {
  const res = await rawSearchQuery<SI, TIncludeFields>(req);

  return formatSearchQueryResponse<SI, TIncludeFields>(res.data);
};

/**
 * Search-response data type returned by {@link rawSearchQueryPost}. Pulled into a type
 * alias so the call site uses at most two `>` after `APIClient.post<...>`; SWC's TSX-mode
 * parser mis-reads a triple `>>>` after a method-call generic as comparison operators.
 */
type RawSearchPostData<
  SI extends SearchIndex | SearchIndex[],
  TIncludeFields extends SearchSourceFields<SI>
> = SearchResponse<SearchIndexValue<SI>, TIncludeFields>;

/**
 * Executes a POST-body request to /search/query. Same inputs and same response shape as
 * {@link rawSearchQuery}, but carries the `queryFilter` / `postFilter` in the JSON body
 * instead of the request line. Use this whenever the serialized filter could overflow the
 * server's request-header limit — e.g. the metric Assets tab and Add-Assets modal, whose
 * `ids` filter enumerates every linked asset id of a metric that can hold thousands of assets.
 * A GET with that filter fails with HTTP 414 / 400 / 431 once the URL exceeds the 8 KiB
 * request-line limit (about 140-170 UUIDs). The POST endpoint accepts the same SearchRequest
 * payload in its body, which the server never sizes against the request line.
 *
 * @param req Request object
 */
export const rawSearchQueryPost = <
  SI extends SearchIndex | SearchIndex[],
  TIncludeFields extends SearchSourceFields<SI>
>(
  req: SearchRequest<SI, TIncludeFields>
): Promise<AxiosResponse<RawSearchPostData<SI, TIncludeFields>>> => {
  const {
    query,
    pageNumber = 1,
    pageSize = 10,
    queryFilter,
    sortField,
    sortOrder,
    searchIndex,
    trackTotalHits,
    postFilter,
    fetchSource,
    explain,
    excludeSourceFields,
  } = req;

  const includeDeletedParam =
    'includeDeleted' in req ? req.includeDeleted : false;
  const queryWithSlash = getQueryWithSlash(query || '');
  const apiQuery = query && query !== '**' ? queryWithSlash : '';

  // The SearchRequest pojo stores queryFilter / postFilter as Strings (the JSON-serialized
  // filter), matching the GET path which round-trips the same strings through query params.
  return APIClient.post<RawSearchPostData<SI, TIncludeFields>>(
    '/search/query',
    {
      query: apiQuery,
      index: getSearchIndexParam(searchIndex),
      from: (Math.max(1, pageNumber) - 1) * pageSize,
      size: pageSize,
      deleted: includeDeletedParam,
      queryFilter: queryFilter ? JSON.stringify(queryFilter) : undefined,
      postFilter: postFilter ? JSON.stringify(postFilter) : undefined,
      sortFieldParam: sortField,
      sortOrder,
      trackTotalHits,
      explain,
      fetchSource,
      includeSourceFields: req.fetchSource ? req.includeFields : undefined,
      excludeSourceFields,
    },
    {
      signal: req.signal,
      ...(req.skipDomainFilter && {
        headers: { [SKIP_DOMAIN_FILTER_HEADER]: 'true' },
      }),
    }
  );
};

/**
 * POST-body variant of {@link searchQuery}. Calls {@link rawSearchQueryPost} and applies
 * {@link formatSearchQueryResponse} so both paths return the same shape.
 *
 * @param req Request object
 */
export const searchQueryPost = async <
  SI extends SearchIndex | SearchIndex[],
  TIncludeFields extends SearchSourceFields<SI>
>(
  req: SearchRequest<SI, TIncludeFields>
): Promise<SearchResponse<SearchIndexValue<SI>, TIncludeFields>> => {
  const res = await rawSearchQueryPost<SI, TIncludeFields>(req);

  return formatSearchQueryResponse<SI, TIncludeFields>(res.data);
};

export const searchPreview = async (payload: PreviewSearchRequest) => {
  const response = await APIClient.post<SearchResponse<SearchIndex>>(
    '/search/preview',
    payload
  );

  return response.data;
};

export const searchEntityTypeCounts = async (
  request: Pick<
    SearchRequest<SearchIndex[]>,
    'query' | 'searchIndex' | 'queryFilter' | 'postFilter' | 'includeDeleted'
  > & { includeTopHit?: boolean; signal?: AbortSignal }
) => {
  const response = await APIClient.get<SearchResponse<SearchIndex>>(
    '/search/entityTypeCounts',
    {
      signal: request.signal,
      params: {
        q: request.query,
        index: request.searchIndex?.join(','),
        query_filter: JSON.stringify(request.queryFilter),
        post_filter: JSON.stringify(request.postFilter),
        deleted: request.includeDeleted,
        include_top_hit: request.includeTopHit,
      },
    }
  );

  return formatSearchQueryResponse(response.data);
};

/** An NLQ search that timed out or lost shards and returned no hits at all. */
export class IncompleteSearchResultsError extends Error {
  constructor() {
    super('NLQ search was incomplete and returned no results');
    this.name = 'IncompleteSearchResultsError';
  }
}

const isIncompleteSearchResponse = (data: {
  timed_out?: boolean;
  partial_results?: boolean;
  _shards?: { failed?: number };
}) =>
  Boolean(data.timed_out) ||
  Boolean(data.partial_results) ||
  (data._shards?.failed ?? 0) > 0;

export const nlqSearch = async <
  SI extends SearchIndex,
  TIncludeFields extends SearchSourceFields<SI>
>(
  payload: SearchRequest<SI, TIncludeFields>
): Promise<SearchResponse<SearchIndexValue<SI>, TIncludeFields>> => {
  const {
    pageNumber = 1,
    pageSize = 10,
    query,
    searchIndex,
    sortField,
    sortOrder,
    queryFilter,
  } = payload;
  const includeDeletedParam =
    'includeDeleted' in payload ? payload.includeDeleted : false;

  const response = await APIClient.get<
    SearchResponse<SearchIndexValue<SI>, TIncludeFields>
  >('/hybrid/nlq/search', {
    params: {
      q: query,
      index: searchIndex,
      size: pageSize,
      from: (Math.max(1, pageNumber) - 1) * pageSize,
      deleted: includeDeletedParam,
      sort_field: sortField,
      sort_order: sortOrder,
      query_filter: JSON.stringify(queryFilter),
    },
  });

  const isIncomplete = isIncompleteSearchResponse(response.data);
  // The server keeps a partial answer as a 200 so surviving hits stay usable. Only an
  // incomplete answer with no hits is a failure: it cannot be told apart from "no matches".
  if (isIncomplete && response.data.hits.total.value === 0) {
    throw new IncompleteSearchResultsError();
  }

  return {
    ...formatSearchQueryResponse<SI, TIncludeFields>(response.data),
    isIncomplete,
  };
};

export const getNLPEnabledStatus = async () => {
  const response = await APIClient.get<boolean>('/system/search/nlq');

  return response.data;
};

export interface SearchIndexFailureRecord {
  id: string;
  jobId: string;
  runId: string;
  entityType: string;
  entityId?: string;
  entityFqn?: string;
  failureStage: string;
  errorMessage?: string;
  stackTrace?: string;
  timestamp: number;
}

export interface ReindexFailuresResponse {
  data: SearchIndexFailureRecord[];
  total: number;
  offset: number;
  limit: number;
}

export interface GetReindexFailuresParams {
  offset?: number;
  limit?: number;
  entityType?: string;
}

export const getReindexFailures = async (
  params: GetReindexFailuresParams = {}
): Promise<ReindexFailuresResponse> => {
  const { offset = 0, limit = 50, entityType } = params;

  const response = await APIClient.get<ReindexFailuresResponse>(
    '/search/reindex/failures',
    {
      params: {
        offset,
        limit,
        entityType: entityType || undefined,
      },
    }
  );

  return response.data;
};

export interface IndexStats {
  name: string;
  documents: number;
  primaryShards: number;
  replicaShards: number;
  sizeInBytes: number;
  sizeFormatted: string;
  health: string;
  aliases: string[];
}

export interface OrphanIndex {
  name: string;
  sizeInBytes: number;
  sizeFormatted: string;
}

export interface SearchStatsResponse {
  clusterHealth: string;
  totalIndexes: number;
  totalDocuments: number;
  totalSizeInBytes: number;
  totalSizeFormatted: string;
  totalPrimaryShards: number;
  totalReplicaShards: number;
  indexes: IndexStats[];
  orphanIndexes: OrphanIndex[];
}

export interface OrphanCleanupResponse {
  deletedIndexes: string[];
  deletedCount: number;
}

export const getSearchStats = async (): Promise<SearchStatsResponse> => {
  const response: AxiosResponse<SearchStatsResponse> = await APIClient.get(
    '/search/stats'
  );

  return response.data;
};

// Entity types that have a search index in this deployment, sorted. Server-driven so the
// entity picker also lists distribution-specific (e.g. Collate-only) entity types.
export const getSearchEntityTypes = async (): Promise<string[]> => {
  const response: AxiosResponse<string[]> = await APIClient.get(
    '/search/entityTypes'
  );

  return response.data;
};

export const cleanOrphanIndexes = async (): Promise<OrphanCleanupResponse> => {
  const response: AxiosResponse<OrphanCleanupResponse> = await APIClient.delete(
    '/search/stats/orphan'
  );

  return response.data;
};

export interface SearchExportAsyncResponse {
  jobId: string;
  message: string;
}

// Queues the export as a background job; the CSV is downloaded from
// /csvAsyncJobs/{jobId}/result via the Background jobs tray when it completes.
export const exportSearchResultsAsync = async (params: {
  q?: string;
  index?: string;
  deleted?: boolean;
  query_filter?: string;
  post_filter?: string;
  sort_field?: string;
  sort_order?: string;
  size?: number;
  from?: number;
}): Promise<SearchExportAsyncResponse> => {
  const response = await APIClient.get<SearchExportAsyncResponse>(
    '/search/export/async',
    { params }
  );

  return response.data;
};

export const exportSearchResultsCsvStream = async (params: {
  q?: string;
  index?: string;
  deleted?: boolean;
  query_filter?: string;
  post_filter?: string;
  sort_field?: string;
  sort_order?: string;
  size?: number;
  from?: number;
}): Promise<Blob> => {
  const response = await APIClient.get<Blob>('/search/export', {
    params,
    responseType: 'blob',
  });

  return response.data;
};
