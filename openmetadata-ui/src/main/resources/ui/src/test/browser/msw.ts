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
import { setupWorker } from 'msw/browser';
import { ResourceEntity } from '../../enums/permissions.enum';
import { ResourcePermissionsByNameRequest } from '../../generated/api/policies/resourcePermissionsByNameRequest';
import {
  LineageLayer,
  PipelineViewMode,
  type LineageSettings,
} from '../../generated/configuration/lineageSettings';
import { Operation } from '../../generated/entity/policies/policy';
import { SettingType } from '../../generated/settings/settings';
import { getEncodedFqn } from '../../utils/StringUtils';

/** What the server answers for an admin: every operation allowed. */
export const allowAll = (resource = 'all') => ({
  resource,
  permissions: Object.values(Operation).map((operation) => ({
    operation,
    access: 'allow',
  })),
});

/**
 * Baseline handlers every UI integration test gets for free. Tests add their
 * own with `worker.use(...)` for the endpoints they assert on. Anything not
 * handled fails loudly so a missing mock never silently hits the network.
 */
export const EMPTY_LIST = { data: [], paging: { total: 0 } };

export const defaultHandlers = [
  // The app-wide configuration either shell loads at start: no limits, and
  // the default lineage depths.
  http.get('/api/v1/limits/config', () => HttpResponse.json({ enable: false })),
  http.get('/api/v1/system/settings/lineageSettings', () =>
    HttpResponse.json({
      config_type: 'lineageSettings',
      config_value: {
        upstreamDepth: 2,
        downstreamDepth: 2,
        lineageLayer: 'EntityLineage',
      },
    })
  ),
  http.get('/api/v1/system/config/*', () => HttpResponse.json({})),
  http.get('/api/v1/system/settings/entityRulesSettings/*', () =>
    HttpResponse.json([])
  ),
  http.get('/api/v1/dataQuality/testSuites/executionSummary', () =>
    HttpResponse.json({ columnTestSummary: [] })
  ),
  // Test cases from search, such as a table summary panel's status counts:
  // none, as for an asset with no tests.
  http.get('/api/v1/dataQuality/testCases/search/list', () =>
    HttpResponse.json(EMPTY_LIST)
  ),
  http.get('/api/v1/permissions', () =>
    HttpResponse.json({ data: Object.values(ResourceEntity).map(allowAll) })
  ),
  http.get('/api/v1/permissions/*', () => HttpResponse.json(allowAll())),
  // useBulkEntityPermissions asks for a list's rows in one call. Each name is
  // answered by the per-name lookup, so whatever a test or persona serves for
  // `GET /permissions/:resource/name/:fqn` also decides the batched rows.
  http.post(
    '/api/v1/permissions/:resource/names',
    async ({ params, request }) => {
      const { names } =
        (await request.json()) as ResourcePermissionsByNameRequest;
      const data = await Promise.all(
        names.map(async (name) => {
          try {
            const response = await fetch(
              `/api/v1/permissions/${params.resource}/name/${getEncodedFqn(
                name
              )}`,
              { headers: request.headers }
            );

            return response.ok
              ? { name, permission: await response.json() }
              : { name, error: `HTTP ${response.status}` };
          } catch (error) {
            // The real endpoint answers per name; one failed lookup must not
            // fail the other rows.
            return { name, error: String(error) };
          }
        })
      );

      return HttpResponse.json({ data });
    }
  ),
  http.get('/api/v1/learning/resources', () =>
    HttpResponse.json({ data: [], paging: { total: 0 } })
  ),
  http.get('/api/v1/feed/count', () => HttpResponse.json([])),
  // Usage counts and facets; pages render fine with none.
  http.post('/api/v1/search/aggregate', () =>
    HttpResponse.json({
      hits: { total: { value: 0 }, hits: [] },
      aggregations: {},
    })
  ),
  // Entity-page chrome: activity, announcements, conversations, tasks and
  // contracts. Pages under test render with none of them.
  http.get('/api/v1/activity/*', () => HttpResponse.json(EMPTY_LIST)),
  http.get('/api/v1/announcements', () => HttpResponse.json(EMPTY_LIST)),
  http.get('/api/v1/conversations', () => HttpResponse.json(EMPTY_LIST)),
  http.get('/api/v1/contextCenter/pages', () => HttpResponse.json(EMPTY_LIST)),
  http.get('/api/v1/contextCenter/drive/files', () =>
    HttpResponse.json(EMPTY_LIST)
  ),
  http.get('/api/v1/tasks', () => HttpResponse.json(EMPTY_LIST)),
  http.get('/api/v1/tasks/count', () =>
    HttpResponse.json({ open: 0, completed: 0, total: 0 })
  ),
  http.get('/api/v1/dataContracts/entity', () =>
    HttpResponse.json({ code: 404, message: 'No contract' }, { status: 404 })
  ),
  // Domain colours and cover images for domain and data-product chips: none set.
  http.get('/api/v1/domains/styles', () => HttpResponse.json({ data: [] })),
  // Ontology concepts bound to the asset a page shows: none.
  http.get('/api/v1/ontologyConcepts/boundTo/*', () =>
    HttpResponse.json({ links: [] })
  ),
  // Both shells fetch configuration on mount, including isolated AI page tests.
  // Natural-language search is off, as on a server without it configured; a
  // test of NLQ turns it on with `worker.use`.
  http.get('/api/v1/system/search/nlq', () => HttpResponse.json(false)),
  http.get('/api/v1/limits/config', () => HttpResponse.json({ enable: false })),
  http.get('/api/v1/system/settings/lineageSettings', () =>
    HttpResponse.json({
      config_type: SettingType.LineageSettings,
      config_value: {
        upstreamDepth: 2,
        downstreamDepth: 2,
        lineageLayer: LineageLayer.EntityLineage,
        pipelineViewMode: PipelineViewMode.Node,
      } satisfies LineageSettings,
    })
  ),
  // App shell: installed apps, pipeline service health, agents.
  http.get('/api/v1/apps/installed', () => HttpResponse.json([])),
  http.get('/api/v1/services/ingestionPipelines/status', () =>
    HttpResponse.json({ code: 200, platform: 'airflow', version: '2.10' })
  ),
  http.get(
    '/api/v1/services/ingestionPipelines/progress/*',
    () => new HttpResponse(null, { status: 204 })
  ),
  http.get('/api/v1/services/ingestionPipelines/ip', () =>
    HttpResponse.json({ ip: '127.0.0.1' })
  ),
  http.get('/api/v1/services/ingestionPipelines', () =>
    HttpResponse.json(EMPTY_LIST)
  ),
  http.get('/api/v1/governance/workflowInstances', () =>
    HttpResponse.json(EMPTY_LIST)
  ),
  // OSS has no plan limits.
  http.get('/api/v1/limits/features/:resource', () =>
    HttpResponse.json({ featureLimitStatuses: [] })
  ),
  http.get('/api/v1/changeSummary/*', () =>
    HttpResponse.json({ changeSummary: {} })
  ),
  // Approval workflows: none enforced, no open change requests.
  http.get('/api/v1/metadata/types/workflows/approvalEnforcedEntityTypes', () =>
    HttpResponse.json([])
  ),
  http.get('/api/v1/changeRequests', () => HttpResponse.json(EMPTY_LIST)),
  // Lifecycle exits: no stage can be requested from the entity header.
  http.get(
    '/api/v1/metadata/types/lifecycleStages/:entityType/:id/requestableStages',
    () => HttpResponse.json([])
  ),
  http.get('/api/v1/metadata/types/name/:name', ({ params }) =>
    HttpResponse.json({ name: params.name, customProperties: [] })
  ),
];

export const worker = setupWorker(...defaultHandlers);
