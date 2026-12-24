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

import { EntityType } from '../enums/entity.enum';
import { AddLineage } from '../generated/api/lineage/addLineage';
import { HydrateLineageRequest } from '../generated/api/lineage/hydrateLineageRequest';
import { HydrateLineageResponse } from '../generated/api/lineage/hydrateLineageResponse';
import { ImpactOwners } from '../generated/api/lineage/impactOwners';
import { LineageAggregationRequest } from '../generated/api/lineage/lineageAggregationRequest';
import { LineageAnswer } from '../generated/api/lineage/lineageAnswer';
import { LineageBisection } from '../generated/api/lineage/lineageBisection';
import { LineageBisectRequest } from '../generated/api/lineage/lineageBisectRequest';
import { LineageCompareRequest } from '../generated/api/lineage/lineageCompareRequest';
import { LineageComparison } from '../generated/api/lineage/lineageComparison';
import { LineagePaths } from '../generated/api/lineage/lineagePaths';
import { LineagePathsRequest } from '../generated/api/lineage/lineagePathsRequest';
import { LineageQuery } from '../generated/api/lineage/lineageQuery';
import {
  LineageBand,
  LineageLens,
  LineageScene,
} from '../generated/api/lineage/lineageScene';
import { SavedLineageAnalyses } from '../generated/api/lineage/savedLineageAnalyses';
import { SavedLineageAnalysis } from '../generated/api/lineage/savedLineageAnalysis';
import { UnusedAssets } from '../generated/api/lineage/unusedAssets';
import { UnusedAssetsRequest } from '../generated/api/lineage/unusedAssetsRequest';
import { SaveLineageAnalysis } from '../generated/api/lineage/saveLineageAnalysis';
import { LineageDirection } from '../generated/api/lineage/searchLineageRequest';
import { AggregationRequest } from '../generated/search/aggregationRequest';
import { LineageDetails } from '../generated/type/entityLineage';
import { ExploreSearchIndex } from '../interface/discovery/explore.interface';
import { CSVExportResponse } from '../interface/entity/csv.interface';
import {
  EdgeDetails,
  EntityLineageResponse,
  LineageConfig,
  LineageData,
  LineageNodeData,
  LineagePagingInfo,
} from '../interface/lineage.interface';
import { SearchResponse } from '../interface/search.interface';
import {
  getLineageSearchMatches,
  getLineageSearchQuery,
} from '../utils/Lineage/LineageQuery.utils';
import APIClient from './axiosClient';
import { getWildcardAggregationRequest } from './miscAPI';

export const updateLineageEdge = async (edge: AddLineage) => {
  const response = await APIClient.put<AddLineage>(`/lineage`, edge);

  return response.data;
};

export const exportLineageAsync = async (
  fqn: string,
  entityType?: string,
  config?: LineageConfig,
  queryFilter?: string,
  startTime?: number,
  endTime?: number
) => {
  const { upstreamDepth = 1, downstreamDepth = 1 } = config ?? {};
  const response = await APIClient.get<CSVExportResponse>(
    `/lineage/exportAsync`,
    {
      params: {
        fqn,
        type: entityType,
        upstreamDepth,
        downstreamDepth,
        query_filter: queryFilter,
        includeDeleted: false,
        startTime,
        endTime,
      },
    }
  );

  return response.data;
};

export const exportColumnImpactAsync = async ({
  fqn,
  entityType,
  direction,
  depth,
  queryFilter,
  columnFilter,
  startTime,
  endTime,
}: {
  fqn: string;
  entityType: string;
  direction: LineageDirection;
  depth: number;
  queryFilter?: string;
  columnFilter?: string;
  startTime?: number;
  endTime?: number;
}) => {
  const response = await APIClient.get<CSVExportResponse>(
    '/lineage/exportColumnImpactAsync',
    {
      params: {
        fqn,
        type: entityType,
        direction,
        depth,
        query_filter: queryFilter,
        column_filter: columnFilter,
        startTime,
        endTime,
      },
    }
  );

  return response.data;
};

/**
 * A filter's options over the whole lineage within the given depths, rather than
 * over the nodes already drawn. Same response shape as `/search/aggregate`.
 */
export const postLineageAggregateFieldOptions = (
  scope: Omit<LineageAggregationRequest, 'aggregation'>,
  aggregation: AggregationRequest,
  signal?: AbortSignal
) => {
  const body: LineageAggregationRequest = {
    ...scope,
    aggregation: getWildcardAggregationRequest(aggregation),
  };

  return signal
    ? APIClient.post<SearchResponse<ExploreSearchIndex>>(
        '/lineage/aggregate',
        body,
        { signal }
      )
    : APIClient.post<SearchResponse<ExploreSearchIndex>>(
        '/lineage/aggregate',
        body
      );
};

const LINEAGE_SEARCH_SOURCE_FIELDS = [
  'id',
  'name',
  'displayName',
  'fullyQualifiedName',
  'entityType',
  'serviceType',
];
const LINEAGE_SEARCH_SIZE = 20;

/**
 * Nodes of the whole lineage whose name or display name contains `text` and
 * that match `query` (the graph's own filter), found on the server rather than
 * among the nodes already drawn. One request per search: a terms aggregation on
 * the FQN, narrowed by a query matching either field.
 */
export const searchLineageNodes = async (
  scope: Omit<LineageAggregationRequest, 'aggregation'>,
  text: string,
  query?: string,
  signal?: AbortSignal
) => {
  const response = await postLineageAggregateFieldOptions(
    scope,
    {
      index: 'all',
      fieldName: 'fullyQualifiedName',
      fieldValue: '',
      query: getLineageSearchQuery(text, query),
      size: LINEAGE_SEARCH_SIZE,
      sourceFields: LINEAGE_SEARCH_SOURCE_FIELDS,
      topHits: { size: 1 },
    },
    signal
  );

  return getLineageSearchMatches([response.data.aggregations]);
};

export const getLineageDataByFQN = async ({
  fqn,
  entityType,
  config,
  queryFilter,
  columnFilter,
  from,
  parentFqn,
  direction,
  startTime,
  endTime,
}: {
  fqn: string;
  entityType: string;
  config?: LineageConfig;
  queryFilter?: string;
  columnFilter?: string;
  from?: number;
  /** Pages this node's children, out of the lineage walked from `fqn`. */
  parentFqn?: string;
  direction?: LineageDirection;
  startTime?: number;
  endTime?: number;
}) => {
  const { upstreamDepth = 1, downstreamDepth = 1 } = config ?? {};
  const API_PATH = direction
    ? `lineage/getLineage/${direction}`
    : 'lineage/getLineage';
  const response = await APIClient.get<LineageData>(API_PATH, {
    params: {
      fqn,
      type: entityType,
      // upstreamDepth depth in BE is n+1 rather than exactly n, so we need to subtract 1 to get the correct depth
      // and we don't want to pass the negative value
      upstreamDepth: upstreamDepth === 0 ? 0 : upstreamDepth,
      downstreamDepth,
      query_filter: queryFilter,
      column_filter: columnFilter,
      includeDeleted: false,
      size: config?.nodesPerLayer,
      from,
      parent_fqn: parentFqn,
      startTime,
      endTime,
    },
  });

  return response.data;
};

export type LineageSceneFocus =
  | {
      focusFqn: string;
      // Not EntityType: this round-trips the scene response's `originEntityType` /
      // `focusEntityType`, which the JSON Schema types as a plain string, and the
      // /lineage/scene endpoint takes it as an unvalidated String. Custom entity
      // types are legal, so narrowing to the enum would misstate the contract.
      entityType: string;
    }
  | {
      focusFqn?: never;
      entityType?: never;
    };

export type LineageSceneRequest = LineageSceneFocus & {
  lens: LineageLens;
  band: LineageBand;
  config?: LineageConfig;
  queryFilter?: string;
};

export const getLineageScene = async ({
  focusFqn,
  entityType,
  lens,
  band,
  config,
  queryFilter,
}: LineageSceneRequest) => {
  const {
    upstreamDepth = 1,
    downstreamDepth = 1,
    nodesPerLayer = 200,
  } = config ?? {};
  const response = await APIClient.get<LineageScene>('lineage/scene', {
    params: {
      focusFqn,
      entityType,
      lens,
      band,
      upstreamDepth,
      downstreamDepth,
      query_filter: queryFilter,
      includeDeleted: false,
      size: nodesPerLayer,
    },
  });

  return response.data;
};

export const getLineageEdgeDetails = async (
  fromId: string,
  toId: string
): Promise<LineageDetails> => {
  const encodedFromId = encodeURIComponent(fromId);
  const encodedToId = encodeURIComponent(toId);
  const response = await APIClient.get<{ edge: LineageDetails }>(
    `lineage/getLineageEdge/${encodedFromId}/${encodedToId}`
  );

  return response.data.edge;
};

export const getPlatformLineage = async ({
  config,
  queryFilter,
  view,
}: {
  config?: LineageConfig;
  queryFilter?: string;
  view: string;
}) => {
  const { upstreamDepth = 1, downstreamDepth = 1 } = config ?? {};
  const API_PATH = `lineage/getPlatformLineage`;

  const response = await APIClient.get<LineageData>(API_PATH, {
    params: {
      view,
      upstreamDepth,
      downstreamDepth,
      query_filter: queryFilter,
      includeDeleted: false,
      size: config?.nodesPerLayer,
    },
  });

  return response.data;
};

// `type` names the root's entity type, since entities of different types can share an FQN.
export const getDataQualityLineage = async (
  fqn: string,
  config?: Partial<LineageConfig> & { type?: string },
  queryFilter?: string,
  startTime?: number,
  endTime?: number
) => {
  const { upstreamDepth = 1, type } = config ?? {};
  const response = await APIClient.get<EntityLineageResponse>(
    `lineage/getDataQualityLineage`,
    {
      params: {
        fqn,
        type,
        upstreamDepth,
        includeDeleted: false,
        query_filter: queryFilter,
        startTime,
        endTime,
      },
    }
  );

  return response.data;
};

export const getLineageByEntityCount = async (params: {
  fqn: string;
  type?: EntityType;
  entityType?: EntityType;
  direction: LineageDirection;
  nodeDepth: number;
  maxDepth?: number;
  upstreamDepth?: number;
  downstreamDepth?: number;
  from: number;
  size: number;
  query_filter?: string;
  column_filter?: string;
  include_pagination_info?: boolean;
  startTime?: number;
  endTime?: number;
}) => {
  const response = await APIClient.get<{
    nodes: Record<string, LineageNodeData>;
    upstreamEdges: Record<string, EdgeDetails>;
    downstreamEdges: Record<string, EdgeDetails>;
    paginationInfo?: {
      downstreamDepthInfo: { depth: number; entityCount: number }[];
      upstreamDepthInfo: { depth: number; entityCount: number }[];
      maxDownstreamDepth: number;
      maxUpstreamDepth: number;
      totalDownstreamEntities: number;
      totalUpstreamEntities: number;
    };
  }>(`lineage/getLineageByEntityCount`, {
    params: {
      ...params,
      entityType: params.entityType ?? params.type,
      maxDepth: params.maxDepth ?? params.nodeDepth,
      type: undefined,
    },
  });

  return response.data;
};

export const exportLineageByEntityCountAsync = async (params: {
  fqn: string;
  type?: EntityType;
  entityType?: EntityType;
  direction: LineageDirection;
  nodeDepth: number;
  maxDepth?: number;
  from?: number;
  size?: number;
  query_filter?: string;
  startTime?: number;
  endTime?: number;
}) => {
  const response = await APIClient.get<CSVExportResponse>(
    `lineage/exportByEntityCountAsync`,
    {
      params: {
        ...params,
        entityType: params.entityType ?? params.type,
        maxDepth: params.maxDepth ?? params.nodeDepth,
        type: undefined,
      },
    }
  );

  return response.data;
};

/**
 * Batch-hydrate a set of lineage nodes (entityType + id pairs) into full entity objects in a
 * single round-trip. Server replies with {@link HydrateLineageResponse} — an
 * `entitiesByType` map keyed by entityType plus a `droppedCount` of entries the caller could
 * not see.
 *
 * Use this in place of N parallel `GET /:type/:id` calls when rendering a graph that needs
 * fully-hydrated node detail (tags, owners, domains, etc.). Entities the caller cannot read
 * are silently dropped from `entitiesByType` and counted in `droppedCount` so the UI can
 * surface "N items hidden by permissions" if it wants.
 *
 * Treat each map value as `unknown[]` because the server returns heterogeneous full entity
 * objects (Table, Dashboard, Container, Pipeline, …) keyed by `entityType` and OpenMetadata
 * does not have a discriminated-union JSON schema for `EntityInterface`. Callers should narrow
 * per-type at the call-site — e.g. `entitiesByType.table as Table[]` — once they know which key
 * they're consuming.
 */
export const hydrateLineageEntities = async (
  params: HydrateLineageRequest
): Promise<HydrateLineageResponse> => {
  const response = await APIClient.post<HydrateLineageResponse>(
    `/lineage/hydrate`,
    params
  );

  return response.data;
};

export const getLineagePagingData = async (params: {
  fqn: string;
  upstreamDepth?: number;
  downstreamDepth?: number;
  type?: EntityType;
  entityType?: EntityType;
  query_filter?: string;
  startTime?: number;
  endTime?: number;
}) => {
  const response = await APIClient.get<LineagePagingInfo>(
    `lineage/getPaginationInfo`,
    {
      params: {
        ...params,
        type: params.type ?? params.entityType,
        entityType: undefined,
      },
    }
  );

  return response.data;
};

const IMPACT_URL = '/lineage/impact';

export const getLineageImpact = async (query: LineageQuery) => {
  const response = await APIClient.post<LineageAnswer>(IMPACT_URL, query);

  return response.data;
};

export const getLineageImpactCSV = async (query: LineageQuery) => {
  const response = await APIClient.post<string>(`${IMPACT_URL}/csv`, query, {
    responseType: 'text',
  });

  return response.data;
};

export const getLineagePaths = async (request: LineagePathsRequest) => {
  const response = await APIClient.post<LineagePaths>(
    `${IMPACT_URL}/paths`,
    request
  );

  return response.data;
};

/** Which asset upstream of a broken one to check next, from what was found so far. */
export const bisectLineage = async (request: LineageBisectRequest) => {
  const response = await APIClient.post<LineageBisection>(
    `${IMPACT_URL}/bisect`,
    request
  );

  return response.data;
};

export const compareLineage = async (request: LineageCompareRequest) => {
  const response = await APIClient.post<LineageComparison>(
    `${IMPACT_URL}/compare`,
    request
  );

  return response.data;
};

export const getLineageImpactOwners = async (query: LineageQuery) => {
  const response = await APIClient.post<ImpactOwners>(
    `${IMPACT_URL}/owners`,
    query
  );

  return response.data;
};

/** Assets with nothing downstream and no recent use, inside a schema, database or service. */
export const getUnusedAssets = async (request: UnusedAssetsRequest) => {
  const response = await APIClient.post<UnusedAssets>(
    `${IMPACT_URL}/unused`,
    request
  );

  return response.data;
};

export const getSavedLineageAnalyses = async () => {
  const response = await APIClient.get<SavedLineageAnalyses>(
    `${IMPACT_URL}/saved`
  );

  return response.data.data;
};

export const saveLineageAnalysis = async (analysis: SaveLineageAnalysis) => {
  const response = await APIClient.post<SavedLineageAnalysis>(
    `${IMPACT_URL}/saved`,
    analysis
  );

  return response.data;
};

export const markLineageAnalysisSeen = (id: string) =>
  APIClient.put(`${IMPACT_URL}/saved/${id}/seen`);

export const deleteSavedLineageAnalysis = (id: string) =>
  APIClient.delete(`${IMPACT_URL}/saved/${id}`);
