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
import { LineageDirection } from '../generated/api/lineage/searchLineageRequest';
import { PipelineViewMode } from '../generated/configuration/lineageSettings';
import APIClient from './index';
import {
  exportLineageByEntityCountAsync,
  getLineageByEntityCount,
  getLineageDataByFQN,
  getLineagePagingData,
  postLineageAggregateFieldOptions,
  searchLineageNodes,
} from './lineageAPI';

jest.mock('./index', () => ({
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
        type: undefined,
        entityType: EntityType.TABLE,
        upstreamDepth: 2,
        downstreamDepth: 5,
        query_filter: 'deleted:false',
      },
    });
  });

  it('getLineageDataByFQN uses directional endpoint when direction is provided', async () => {
    await getLineageDataByFQN({
      fqn: 'service.db.schema.table',
      entityType: EntityType.TABLE,
      direction: LineageDirection.Downstream,
      config: {
        upstreamDepth: 0,
        downstreamDepth: 3,
        nodesPerLayer: 50,
        pipelineViewMode: PipelineViewMode.Node,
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

  it('getLineageDataByFQN pages a node of a filtered lineage with parent_fqn', async () => {
    await getLineageDataByFQN({
      fqn: 'svc.root',
      entityType: EntityType.TABLE,
      parentFqn: 'svc.hub',
      from: 2,
      direction: LineageDirection.Downstream,
    });

    expect(mockGet).toHaveBeenCalledWith(
      expect.stringContaining('lineage/getLineage'),
      expect.objectContaining({
        params: expect.objectContaining({
          fqn: 'svc.root',
          parent_fqn: 'svc.hub',
          from: 2,
        }),
      })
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
