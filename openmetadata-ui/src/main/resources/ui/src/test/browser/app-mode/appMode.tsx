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
import { http, HttpResponse, ws } from 'msw';
import AppRouter from '../../../components/AppRouter/AppRouter';
import { DefaultAppMode } from '../../../generated/api/configuration/appConfiguration';
import { DataQualityReportBatchRequest } from '../../../generated/tests/dataQualityReportBatchRequest';
import {
  CONFIG_MODE_TO_RUNTIME,
  useAppModeStore,
} from '../../../hooks/useAppMode';
import { ADMIN_USER } from '../fixtures/user';
import { EMPTY_LIST, worker } from '../msw';
import { renderApp, RenderAppOptions } from '../renderWithApp';

const NO_HITS = { hits: { total: { value: 0 }, hits: [] }, aggregations: {} };

const FEED_SOCKET = ws.link(/\/api\/v1\/push\/feed\//);

/**
 * What either shell's chrome (sidebar, profile card, search, landing page)
 * and AuthenticatedApp ask for on every page. Register it in `beforeEach`,
 * before a test's own handlers: `worker.use` puts the newest handler first, so
 * a test can override any of these endpoints.
 */
export const serveShellChrome = () =>
  worker.use(
    http.get('/api/v1/system/version', () =>
      HttpResponse.json({ version: '1.12.0' })
    ),
    http.get('/api/v1/users/name/admin', () => HttpResponse.json(ADMIN_USER)),
    http.get('/api/v1/tasks/visible', () => HttpResponse.json(EMPTY_LIST)),
    http.get('/api/v1/tasks/assigned', () => HttpResponse.json(EMPTY_LIST)),
    http.get('/api/v1/search/query', () => HttpResponse.json(NO_HITS)),
    http.get('/api/v1/system/search/nlq', () => HttpResponse.json(false)),
    http.get('/api/v1/metadata/types/customProperties', () =>
      HttpResponse.json({})
    ),
    // The landing page's widgets, all empty.
    http.get('/api/v1/limits/config', () =>
      HttpResponse.json({ enable: false })
    ),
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
    http.get('/api/v1/domains/hierarchy', () => HttpResponse.json(EMPTY_LIST)),
    http.get('/api/v1/domains/assets/counts', () => HttpResponse.json({})),
    http.get('/api/v1/dataProducts/assets/counts', () => HttpResponse.json({})),
    http.get('/api/v1/kpi', () => HttpResponse.json(EMPTY_LIST)),
    http.get('/api/v1/services/overview', () =>
      HttpResponse.json({
        counts: {},
        data: [],
        healthCounts: {},
        paging: { total: 0 },
        total: 0,
      })
    ),
    http.get('/api/v1/analytics/dataInsights/system/charts/listChartData', () =>
      HttpResponse.json({ results: {} })
    ),
    // AuthenticatedApp's page-view tracking and feed socket (WebSocketProvider
    // forces the websocket transport); neither is under test, so the socket
    // connects and stays silent.
    http.put('/api/v1/analytics/web/events/collect', () =>
      HttpResponse.json({})
    ),
    FEED_SOCKET.addEventListener('connection', () => undefined)
  );

/**
 * Mounts the signed-in app through the real AppRouter, which picks the AI
 * shell or the classic one from the stored app mode. Stand-in: in the product
 * `AuthProvider` resolves and writes the mode at sign-in; here the store is set
 * directly, so the boot resolver is not under test. Expects
 * `serveShellChrome` to be registered.
 */
export const mountApp = (
  url: string,
  mode: DefaultAppMode,
  options: RenderAppOptions = {}
) => {
  useAppModeStore.setState({ currentMode: CONFIG_MODE_TO_RUNTIME[mode] });

  return renderApp(url, ADMIN_USER, { ...options, router: <AppRouter /> });
};

/**
 * What the observability pages load: no reports, no incident groups, no
 * glossaries.
 */
export const serveObservability = () => {
  // Every dataQualityReport request, GET or the POST batch.
  const reportRequests: string[] = [];
  worker.use(
    http.all(
      '/api/v1/dataQuality/testSuites/dataQualityReport*',
      ({ request }) => {
        reportRequests.push(`${request.method} ${request.url}`);
      }
    ),
    http.get('/api/v1/dataQuality/testSuites/dataQualityReport', () =>
      HttpResponse.json({ data: [], metadata: {} })
    ),
    http.post(
      '/api/v1/dataQuality/testSuites/dataQualityReport/batch',
      async ({ request }) => {
        const batch = (await request.json()) as DataQualityReportBatchRequest;

        return HttpResponse.json({
          results: batch.requests.map(({ key }) => ({
            key,
            report: { data: [], metadata: {} },
          })),
        });
      }
    ),
    http.get(
      '/api/v1/dataQuality/testCases/testCaseIncidentStatus/incidentGroups',
      () => HttpResponse.json(EMPTY_LIST)
    ),
    http.get('/api/v1/glossaries', () => HttpResponse.json(EMPTY_LIST))
  );

  return reportRequests;
};
