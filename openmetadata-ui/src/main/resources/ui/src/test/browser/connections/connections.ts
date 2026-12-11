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
