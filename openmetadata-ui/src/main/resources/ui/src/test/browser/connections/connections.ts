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
import {
  ServicesOverview,
  ServiceSummary,
} from '../../../generated/api/services/servicesOverview';
import { DatabaseService } from '../../../generated/entity/services/databaseService';
import {
  IngestionPipeline,
  PipelineState,
  PipelineStatus,
  PipelineType,
} from '../../../generated/entity/services/ingestionPipelines/ingestionPipeline';
import {
  ProgressUpdateType,
  ServiceProgressEvent,
} from '../../../generated/entity/services/ingestionPipelines/serviceProgressEvent';
import { Include } from '../../../generated/type/include';
import { uid } from '../fixtures/entities';
import { makeDatabaseService } from '../fixtures/services';
import { EMPTY_LIST } from '../msw';

const DATABASE_SERVICE = 'databaseService';

export const makeServiceSummary = (
  name: string,
  i: number,
  overrides: Partial<ServiceSummary> = {}
): ServiceSummary =>
  ({
    id: uid('svc', i),
    name,
    displayName: name,
    fullyQualifiedName: name,
    entityType: DATABASE_SERVICE,
    serviceType: 'Mysql',
    health: 'success',
    deleted: false,
    updatedAt: 0,
    ...overrides,
  } as ServiceSummary);

// Filters this fixture does not model; a request using one throws, so a test
// cannot assert on an answer the server would not give.
const UNSUPPORTED_FILTERS = [
  'listEntityType',
  'serviceType',
  'health',
  'domain',
];

const matchesInclude = (include: string, deleted = false) =>
  include === Include.All || deleted === (include === Include.Deleted);

/**
 * `/services/overview` for these services: counts per entity type and
 * connector, health tallies, and one name-sorted page. Narrows by `q` (name
 * contains, case-insensitive), `entityType` and `include` as the server does.
 * `excludeProvider=system` drops nothing, since every service here is
 * user-created.
 */
export const servicesOverview = (
  estate: ServiceSummary[],
  url: URL
): ServicesOverview => {
  const excludeProvider = url.searchParams.get('excludeProvider');
  const unsupported = UNSUPPORTED_FILTERS.filter((key) =>
    url.searchParams.has(key)
  ).concat(
    excludeProvider === null || excludeProvider === 'system'
      ? []
      : [`excludeProvider=${excludeProvider}`]
  );

  if (unsupported.length > 0) {
    throw new Error(
      `servicesOverview fixture does not filter by ${unsupported.join(', ')}`
    );
  }

  const limit = Number(url.searchParams.get('limit') ?? '500');
  const query = (url.searchParams.get('q') ?? '').toLowerCase();
  const entityTypes = url.searchParams.getAll('entityType');
  const include = url.searchParams.get('include') ?? Include.NonDeleted;
  const services = estate.filter(
    ({ name, entityType = DATABASE_SERVICE, deleted }) =>
      name.toLowerCase().includes(query) &&
      (entityTypes.length === 0 || entityTypes.includes(entityType)) &&
      matchesInclude(include, deleted)
  );
  const counts: Record<string, number> = {};
  const healthCounts: Record<string, Record<string, number>> = {};
  const serviceTypeCounts: Record<string, Record<string, number>> = {};

  services.forEach(({ entityType = DATABASE_SERVICE, health, serviceType }) => {
    const state = health ?? 'success';
    const connector = String(serviceType);
    counts[entityType] = (counts[entityType] ?? 0) + 1;
    healthCounts[entityType] ??= {};
    healthCounts[entityType][state] =
      (healthCounts[entityType][state] ?? 0) + 1;
    serviceTypeCounts[entityType] ??= {};
    serviceTypeCounts[entityType][connector] =
      (serviceTypeCounts[entityType][connector] ?? 0) + 1;
  });

  const sorted = [...services].sort((a, b) => a.name.localeCompare(b.name));

  return {
    counts,
    data: limit === 0 ? [] : sorted.slice(0, limit),
    healthCounts,
    paging: { total: services.length },
    serviceTypeCounts,
    total: services.length,
  };
};

export interface ConnectionsWorkspace {
  /** `/services/overview` requests served, in order. */
  overviewCalls: URL[];
}

/** The Connections page's estate, recording each overview request. */
export const connectionsHandlers = (services: ServiceSummary[]) => {
  const workspace: ConnectionsWorkspace = { overviewCalls: [] };
  const handlers = [
    http.get('/api/v1/services/overview', ({ request }) => {
      const url = new URL(request.url);
      workspace.overviewCalls.push(url);

      return HttpResponse.json(servicesOverview(services, url));
    }),
  ];

  return { handlers, workspace };
};

/** The database service a summary row stands for, as its details page reads it. */
export const databaseServiceFor = ({
  id,
  name,
  fullyQualifiedName,
}: ServiceSummary): DatabaseService => ({
  ...makeDatabaseService(),
  id,
  name,
  displayName: name,
  fullyQualifiedName,
});

/** A database service's details page: the service, and no databases under it. */
export const serviceDetailsHandlers = (summary: ServiceSummary) => {
  const service = databaseServiceFor(summary);

  return [
    http.get('/api/v1/services/databaseServices/name/:fqn', () =>
      HttpResponse.json(service)
    ),
    http.get('/api/v1/databases', () => HttpResponse.json(EMPTY_LIST)),
  ];
};

/** A finished, successful run of an agent. */
export const makeSuccessfulRun = (i: number): PipelineStatus => ({
  runId: uid('2a110000', i),
  pipelineState: PipelineState.Success,
  startDate: 1_700_000_000_000,
  endDate: 1_700_000_060_000,
  timestamp: 1_700_000_000_000,
});

/** A deployed metadata agent of the service, with the runs given (newest first). */
export const makeMetadataPipeline = (
  service: DatabaseService,
  name: string,
  i: number,
  pipelineStatuses: PipelineStatus[] = []
): IngestionPipeline => ({
  id: uid('a9e70000', i),
  name,
  displayName: name,
  fullyQualifiedName: `${service.fullyQualifiedName}.${name}`,
  pipelineType: PipelineType.Metadata,
  enabled: true,
  deployed: true,
  airflowConfig: {},
  sourceConfig: { config: {} },
  service: {
    id: service.id,
    type: 'databaseService',
    name: service.name,
    fullyQualifiedName: service.fullyQualifiedName,
  },
  pipelineStatuses,
});

/** The service's agents, as `/services/ingestionPipelines` lists them, and each one's run history. */
export const serviceAgentsHandlers = (pipelines: IngestionPipeline[]) => [
  http.get('/api/v1/services/ingestionPipelines', () =>
    HttpResponse.json({ data: pipelines, paging: { total: pipelines.length } })
  ),
  http.get(
    '/api/v1/services/ingestionPipelines/:fqn/pipelineStatus',
    ({ params }) => {
      const runs =
        pipelines.find(
          ({ fullyQualifiedName }) => fullyQualifiedName === params.fqn
        )?.pipelineStatuses ?? [];

      return HttpResponse.json({ data: runs, paging: { total: runs.length } });
    }
  ),
];

/**
 * A database service's progress stream, held open so the test decides when a
 * frame arrives. `discover` pushes the DISCOVERY frame the server sends for an
 * agent created after the page loaded; it carries the pipeline entity.
 *
 * Matches only this service's stream: a page an earlier test mounted can still
 * connect late, and must not be taken for this test's page. A connection the
 * page aborts (StrictMode mounts the page twice) leaves the set, so a frame
 * only goes to the stream the page is reading.
 */
export const serveProgressStream = (service: DatabaseService) => {
  const encoder = new TextEncoder();
  const open = new Set<ReadableStreamDefaultController<Uint8Array>>();
  const handler = http.get(
    `/api/v1/services/ingestionPipelines/progress/service/databaseService/${encodeURIComponent(
      service.fullyQualifiedName ?? service.name
    )}/stream`,
    () => {
      let stream: ReadableStreamDefaultController<Uint8Array>;

      return new HttpResponse(
        new ReadableStream<Uint8Array>({
          start: (controller) => {
            stream = controller;
            open.add(controller);
          },
          cancel: () => {
            open.delete(stream);
          },
        }),
        { headers: { 'Content-Type': 'text/event-stream' } }
      );
    }
  );

  const discover = (pipeline: IngestionPipeline) => {
    const runId = uid('5e0f0000', 1);
    const frame: ServiceProgressEvent = {
      event: {
        runId,
        timestamp: Date.now(),
        updateType: ProgressUpdateType.Discovery,
      },
      ingestionPipeline: pipeline,
      pipelineFqn: pipeline.fullyQualifiedName ?? pipeline.name,
      runId,
    };
    open.forEach((controller) =>
      controller.enqueue(encoder.encode(`data: ${JSON.stringify(frame)}\n\n`))
    );
  };

  return { discover, handler, isOpen: () => open.size > 0 };
};
