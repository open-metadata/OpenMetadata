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
import { PipelineViewMode } from '../../generated/configuration/lineageSettings';
import { queryClient } from '../../queryClient';
import { getDataQualityLineage, getLineageDataByFQN } from '../lineageAPI';
import {
  dataQualityLineageQuery,
  invalidateLineageQueries,
  lineageGraphQuery,
} from './lineageQuery';

jest.mock('../lineageAPI', () => ({
  getLineageDataByFQN: jest.fn().mockResolvedValue({ nodes: {} }),
  getDataQualityLineage: jest.fn().mockResolvedValue({ nodes: [] }),
  getLineageByEntityCount: jest.fn(),
  getLineagePagingData: jest.fn(),
}));

const graphParams = {
  fqn: 'svc.db.schema.orders',
  entityType: 'table',
  config: {
    upstreamDepth: 2,
    downstreamDepth: 2,
    nodesPerLayer: 50,
    pipelineViewMode: PipelineViewMode.Node,
  },
};

describe('lineageQuery', () => {
  beforeEach(() => {
    jest.clearAllMocks();
  });

  it('serves a repeat request for the same graph from the cache', async () => {
    await queryClient.fetchQuery(lineageGraphQuery(graphParams));
    await queryClient.fetchQuery(lineageGraphQuery({ ...graphParams }));

    expect(getLineageDataByFQN).toHaveBeenCalledTimes(1);
  });

  it('fetches again when a request parameter differs', async () => {
    await queryClient.fetchQuery(lineageGraphQuery(graphParams));
    await queryClient.fetchQuery(
      lineageGraphQuery({ ...graphParams, queryFilter: '{"q":1}' })
    );

    expect(getLineageDataByFQN).toHaveBeenCalledTimes(2);
  });

  it('fetches again after a lineage write invalidates the cache', async () => {
    await queryClient.fetchQuery(lineageGraphQuery(graphParams));
    await invalidateLineageQueries();
    await queryClient.fetchQuery(lineageGraphQuery(graphParams));

    expect(getLineageDataByFQN).toHaveBeenCalledTimes(2);
  });

  it('shares one data quality request between callers sending the same params', async () => {
    await Promise.all([
      queryClient.fetchQuery(
        dataQualityLineageQuery({
          fqn: 'svc.db.schema.orders',
          type: 'table',
          upstreamDepth: 1,
        })
      ),
      queryClient.fetchQuery(
        dataQualityLineageQuery({ fqn: 'svc.db.schema.orders', type: 'table' })
      ),
    ]);

    expect(getDataQualityLineage).toHaveBeenCalledTimes(1);
    expect(getDataQualityLineage).toHaveBeenCalledWith(
      'svc.db.schema.orders',
      { upstreamDepth: 1, type: 'table' },
      undefined,
      undefined,
      undefined
    );
  });
});
