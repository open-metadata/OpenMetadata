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
import { http, HttpResponse } from 'msw';
import { page } from 'vitest/browser';
import { DatabaseService } from '../../../generated/entity/services/databaseService';
import {
  ConfigType,
  IngestionPipeline,
  PipelineStatus,
  PipelineType,
} from '../../../generated/entity/services/ingestionPipelines/ingestionPipeline';
import { EMPTY_LIST, worker } from '../msw';
import { uid } from './entities';
import { makeDatabaseService } from './services';

export const makeService = (i: number, name: string): DatabaseService => ({
  ...makeDatabaseService(),
  id: uid('5e7c1ce0', i),
  name,
  displayName: name,
  fullyQualifiedName: name,
});

export const makeAgent = (
  i: number,
  service: DatabaseService,
  runs: PipelineStatus[] = []
): IngestionPipeline => ({
  id: uid('a6e17000', i),
  name: `agent-${i}`,
  fullyQualifiedName: `${service.fullyQualifiedName}.agent-${i}`,
  pipelineType: PipelineType.Metadata,
  sourceConfig: { config: { type: ConfigType.DatabaseMetadata } },
  airflowConfig: { scheduleInterval: '0 0 * * *' },
  enabled: true,
  deployed: true,
  owners: [],
  service: {
    id: service.id,
    type: 'databaseService',
    name: service.name,
  },
  pipelineStatuses: runs,
});

/** A server-sent-events response carrying `body`. */
export const sse = (body: BodyInit) =>
  new HttpResponse(body, {
    headers: {
      'content-type': 'text/event-stream',
      'cache-control': 'no-cache',
    },
  });

export const agentCard = (pipeline: IngestionPipeline) =>
  page.getByTestId(`agent-card-${pipeline.fullyQualifiedName}`);

/**
 * What a database service's Agents tab reads. The pipeline list pages by the requested `limit` and
 * hands back an `after` cursor while rows remain, the way `/services/ingestionPipelines` does.
 * Records each list request it serves.
 */
export const servePipelinePages = (
  service: DatabaseService,
  pipelines: IngestionPipeline[]
) => {
  const requests: URL[] = [];
  worker.use(
    http.get('/api/v1/services/ingestionPipelines', ({ request }) => {
      const url = new URL(request.url);
      requests.push(url);
      const limit = Number(url.searchParams.get('limit') ?? 10);
      const start = Number(url.searchParams.get('after') ?? 0);
      const end = Math.min(start + limit, pipelines.length);

      return HttpResponse.json({
        data: pipelines.slice(start, end),
        paging: {
          total: pipelines.length,
          ...(end < pipelines.length && { after: String(end) }),
        },
      });
    }),
    http.get('/api/v1/services/ingestionPipelines/status', () =>
      HttpResponse.json({ code: 200, platform: 'airflow' })
    ),
    http.get(
      '/api/v1/services/ingestionPipelines/progress/service/:type/:fqn/stream',
      () => new HttpResponse(null, { status: 204 })
    ),
    http.get('/api/v1/governance/workflowInstances', () =>
      HttpResponse.json(EMPTY_LIST)
    ),
    http.get('/api/v1/services/databaseServices/name/:fqn', () =>
      HttpResponse.json(service)
    ),
    http.get('/api/v1/databases', () => HttpResponse.json(EMPTY_LIST))
  );

  return requests;
};

/**
 * The run-history drawer reads each agent's runs from its own endpoint, newest first. Records each
 * read it serves.
 */
export const serveRunHistory = (pipelines: IngestionPipeline[]) => {
  const requests: URL[] = [];
  worker.use(
    http.get(
      '/api/v1/services/ingestionPipelines/:fqn/pipelineStatus',
      ({ params, request }) => {
        requests.push(new URL(request.url));
        const runs =
          pipelines.find(
            (pipeline) => pipeline.fullyQualifiedName === params.fqn
          )?.pipelineStatuses ?? [];

        return HttpResponse.json({
          data: runs,
          paging: { total: runs.length },
        });
      }
    )
  );

  return requests;
};
