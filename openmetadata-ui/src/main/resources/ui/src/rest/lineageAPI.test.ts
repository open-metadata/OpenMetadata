/*
 *  Copyright 2025 Collate.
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
import {
  LineageBand,
  LineageLens,
} from '../generated/api/lineage/lineageScene';
import { LineageDirection } from '../generated/api/lineage/searchLineageRequest';
import { PipelineViewMode } from '../generated/configuration/lineageSettings';
import APIClient from './axiosClient';
import {
  exportColumnImpactAsync,
  exportLineageAsync,
  exportLineageByEntityCountAsync,
  getDataQualityLineage,
  getLineageByEntityCount,
  getLineageDataByFQN,
  getLineageEdgeDetails,
  getLineagePagingData,
  getLineageScene,
  postLineageAggregateFieldOptions,
  searchLineageNodes,
} from './lineageAPI';

jest.mock('./axiosClient', () => ({
  get: jest.fn().mockResolvedValue({ data: {} }),
  post: jest.fn().mockResolvedValue({ data: {} }),
}));

const mockGet = APIClient.get as jest.MockedFunction<typeof APIClient.get>;
const mockPost = APIClient.post as jest.MockedFunction<typeof APIClient.post>;

describe('lineageAPI', () => {
  beforeEach(() => {
    jest.clearAllMocks();
  });

  it('getLineageByEntityCount sends entityType and maxDepth params', async () => {
    await getLineageByEntityCount({
      fqn: 'service.db.schema.table',
      entityType: EntityType.TABLE,
      direction: LineageDirection.Upstream,
      nodeDepth: 4,
      upstreamDepth: 4,
      downstreamDepth: 2,
      from: 10,
      size: 25,
      query_filter: 'name:orders',
      include_pagination_info: true,
    });

    expect(mockGet).toHaveBeenCalledWith('lineage/getLineageByEntityCount', {
      params: {
        fqn: 'service.db.schema.table',
        entityType: EntityType.TABLE,
        direction: LineageDirection.Upstream,
        nodeDepth: 4,
        maxDepth: 4,
        upstreamDepth: 4,
        downstreamDepth: 2,
        from: 10,
        size: 25,
        query_filter: 'name:orders',
        include_pagination_info: true,
        type: undefined,
      },
    });
  });

  it('sends one depth and the column filter to the Column Impact endpoint', async () => {
    await exportColumnImpactAsync({
      fqn: 'service.db.schema.table',
      entityType: EntityType.TABLE,
      direction: LineageDirection.Downstream,
      depth: 2,
      startTime: 100,
      endTime: 200,
      columnFilter: 'columnName:email',
    });

    expect(mockGet).toHaveBeenCalledWith('/lineage/exportColumnImpactAsync', {
      params: {
        fqn: 'service.db.schema.table',
        type: EntityType.TABLE,
        direction: LineageDirection.Downstream,
        depth: 2,
        query_filter: undefined,
        startTime: 100,
        endTime: 200,
        column_filter: 'columnName:email',
      },
    });
  });

  it('preserves the graph CSV route and paired depths', async () => {
    await exportLineageAsync('service.db.schema.table', EntityType.TABLE, {
      downstreamDepth: 2,
      nodesPerLayer: 50,
      pipelineViewMode: PipelineViewMode.Node,
      upstreamDepth: 1,
    });

    expect(mockGet).toHaveBeenCalledWith('/lineage/exportAsync', {
      params: {
        fqn: 'service.db.schema.table',
        type: EntityType.TABLE,
        upstreamDepth: 1,
        downstreamDepth: 2,
        query_filter: undefined,
        includeDeleted: false,
        startTime: undefined,
        endTime: undefined,
      },
    });
  });

  it('exportLineageByEntityCountAsync sends entityType and maxDepth params', async () => {
    await exportLineageByEntityCountAsync({
      fqn: 'service.db.schema.table',
      type: EntityType.TABLE,
      direction: LineageDirection.Downstream,
      nodeDepth: 3,
      query_filter: 'tags.tagFQN:Tier.Tier1',
    });

    expect(mockGet).toHaveBeenCalledWith('lineage/exportByEntityCountAsync', {
      params: {
        fqn: 'service.db.schema.table',
        type: undefined,
        entityType: EntityType.TABLE,
        direction: LineageDirection.Downstream,
        nodeDepth: 3,
        maxDepth: 3,
        query_filter: 'tags.tagFQN:Tier.Tier1',
      },
    });
  });

  it('getLineagePagingData sends explicit directional depths', async () => {
    await getLineagePagingData({
      fqn: 'service.db.schema.table',
      type: EntityType.TABLE,
      upstreamDepth: 2,
      downstreamDepth: 5,
      query_filter: 'deleted:false',
    });

    expect(mockGet).toHaveBeenCalledWith('lineage/getPaginationInfo', {
      params: {
        fqn: 'service.db.schema.table',
        type: EntityType.TABLE,
        entityType: undefined,
        upstreamDepth: 2,
        downstreamDepth: 5,
        query_filter: 'deleted:false',
      },
    });
  });

  it('getDataQualityLineage sends the root entity type', async () => {
    await getDataQualityLineage('svc.dashboard', {
      upstreamDepth: 2,
      type: EntityType.DASHBOARD,
    });

    expect(mockGet).toHaveBeenCalledWith('lineage/getDataQualityLineage', {
      params: {
        fqn: 'svc.dashboard',
        type: EntityType.DASHBOARD,
        upstreamDepth: 2,
        includeDeleted: false,
        query_filter: undefined,
        startTime: undefined,
        endTime: undefined,
      },
    });
  });

  it('getLineageDataByFQN uses directional endpoint when direction is provided', async () => {
    await getLineageDataByFQN({
      fqn: 'service.db.schema.table',
      entityType: EntityType.TABLE,
      direction: LineageDirection.Downstream,
      config: {
        downstreamDepth: 3,
        nodesPerLayer: 50,
        pipelineViewMode: PipelineViewMode.Node,
        upstreamDepth: 0,
      },
      queryFilter: 'name:orders',
      columnFilter: 'columnName:customer_id',
    });

    expect(mockGet).toHaveBeenCalledWith('lineage/getLineage/Downstream', {
      params: {
        fqn: 'service.db.schema.table',
        type: EntityType.TABLE,
        upstreamDepth: 0,
        downstreamDepth: 3,
        query_filter: 'name:orders',
        column_filter: 'columnName:customer_id',
        includeDeleted: false,
        size: 50,
        from: undefined,
        startTime: undefined,
        endTime: undefined,
      },
    });
  });

  it('getLineageScene sends semantic scene params', async () => {
    await getLineageScene({
      focusFqn: 'sample_data',
      entityType: EntityType.DATABASE_SERVICE,
      lens: LineageLens.Service,
      band: LineageBand.Asset,
      config: {
        downstreamDepth: 2,
        nodesPerLayer: 50,
        pipelineViewMode: PipelineViewMode.Node,
        upstreamDepth: 1,
      },
      queryFilter: 'name:orders',
    });

    expect(mockGet).toHaveBeenCalledWith('lineage/scene', {
      params: {
        focusFqn: 'sample_data',
        entityType: EntityType.DATABASE_SERVICE,
        lens: LineageLens.Service,
        band: LineageBand.Asset,
        upstreamDepth: 1,
        downstreamDepth: 2,
        query_filter: 'name:orders',
        includeDeleted: false,
        size: 50,
      },
    });
  });

  it('getLineageEdgeDetails encodes entity IDs as URL path segments', async () => {
    await getLineageEdgeDetails('source/id?version=1', 'target#id');

    expect(mockGet).toHaveBeenCalledWith(
      'lineage/getLineageEdge/source%2Fid%3Fversion%3D1/target%23id'
    );
  });

  it('postLineageAggregateFieldOptions scopes the aggregation to the lineage', async () => {
    await postLineageAggregateFieldOptions(
      {
        fqn: 'service.db.schema.table',
        type: EntityType.TABLE,
        upstreamDepth: 2,
        downstreamDepth: 3,
      },
      { index: 'all', fieldName: 'serviceType', fieldValue: 'look', size: 10 }
    );

    expect(mockPost).toHaveBeenCalledWith('/lineage/aggregate', {
      fqn: 'service.db.schema.table',
      type: EntityType.TABLE,
      upstreamDepth: 2,
      downstreamDepth: 3,
      aggregation: {
        index: 'all',
        fieldName: 'serviceType',
        fieldValue: '.*look.*',
        size: 10,
      },
    });
  });

  it('searchLineageNodes searches names and display names over the lineage', async () => {
    const source = { fullyQualifiedName: 'svc.view', name: 'view' };
    mockPost.mockResolvedValue({
      data: {
        aggregations: {
          'sterms#fullyQualifiedName': {
            buckets: [
              {
                key: 'svc.view',
                doc_count: 1,
                'top_hits#top': { hits: { hits: [{ _source: source }] } },
              },
            ],
          },
        },
      },
    });
    const scope = { fqn: 'svc.root', upstreamDepth: 1, downstreamDepth: 2 };

    const matches = await searchLineageNodes(scope, 'view', '{"query":{}}');

    expect(matches).toEqual([source]);
    expect(mockPost).toHaveBeenCalledTimes(1);
    expect(mockPost).toHaveBeenCalledWith('/lineage/aggregate', {
      ...scope,
      aggregation: expect.objectContaining({
        index: 'all',
        fieldName: 'fullyQualifiedName',
        fieldValue: '.*',
        query: expect.stringContaining('*view*'),
        topHits: { size: 1 },
      }),
    });
  });

  it('searchLineageNodes forwards an AbortSignal when provided', async () => {
    mockPost.mockResolvedValue({ data: { aggregations: {} } });
    const controller = new AbortController();
    const scope = { fqn: 'svc.root', upstreamDepth: 1, downstreamDepth: 2 };

    await searchLineageNodes(scope, 'view', undefined, controller.signal);

    expect(mockPost).toHaveBeenCalledWith(
      '/lineage/aggregate',
      expect.any(Object),
      { signal: controller.signal }
    );
  });
});
