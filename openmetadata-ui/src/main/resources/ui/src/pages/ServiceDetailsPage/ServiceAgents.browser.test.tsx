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
import { beforeEach, describe, expect, it } from 'vitest';
import { Locator, page } from 'vitest/browser';
import { DefaultAppMode } from '../../generated/api/configuration/appConfiguration';
import {
  IngestionPipeline,
  PipelineType,
} from '../../generated/entity/services/ingestionPipelines/ingestionPipeline';
import {
  mountApp,
  serveShellChrome,
} from '../../test/browser/app-mode/appMode';
import {
  makeServiceSummary,
  serviceDetailsHandlers,
} from '../../test/browser/connections/connections';
import { many, uid } from '../../test/browser/fixtures/entities';
import { EMPTY_LIST, worker } from '../../test/browser/msw';
import { networkIdle } from '../../test/browser/network';
import { renderApp } from '../../test/browser/renderWithApp';
import { scaled } from '../../test/browser/timeouts';

// ADR:2026-12-09-the-service-agents-tab-reads-every-agent-100-per-request. The tab has no pager,
// so it must read past the first page: more agents than one 100-row request, and far more than
// the 15 the tab used to show.
const AGENT_COUNT = 105;
const SERVICE = makeServiceSummary('agents-paging-service', 0);

const PIPELINES = many(
  AGENT_COUNT,
  (i): IngestionPipeline => ({
    id: uid('agent', i),
    name: `agent-${String(i).padStart(3, '0')}`,
    fullyQualifiedName: `${SERVICE.fullyQualifiedName}.agent-${String(
      i
    ).padStart(3, '0')}`,
    pipelineType: PipelineType.Metadata,
    sourceConfig: { config: {} },
    airflowConfig: {},
    enabled: true,
    deployed: true,
    owners: [],
    pipelineStatuses: undefined,
  })
);

const firstRender = { timeout: scaled(60_000) };

const agentCard = (pipeline: IngestionPipeline) =>
  page.getByTestId(`agent-card-${pipeline.fullyQualifiedName}`);

/**
 * The pipeline list pages by the requested `limit` and hands back an `after` cursor while rows
 * remain, the way `/services/ingestionPipelines` does. Records each request it serves.
 */
const servePipelinePages = () => {
  const requests: URL[] = [];
  worker.use(
    http.get('/api/v1/services/ingestionPipelines', ({ request }) => {
      const url = new URL(request.url);
      requests.push(url);
      const limit = Number(url.searchParams.get('limit') ?? 10);
      const start = Number(url.searchParams.get('after') ?? 0);
      const end = Math.min(start + limit, PIPELINES.length);

      return HttpResponse.json({
        data: PIPELINES.slice(start, end),
        paging: {
          total: PIPELINES.length,
          ...(end < PIPELINES.length && { after: String(end) }),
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
    ...serviceDetailsHandlers(SERVICE)
  );

  return requests;
};

/**
 * Every card renders, the Agents tab badge counts them all, and the list was read in two
 * requests: the second picks up from the first one's cursor.
 */
const expectEveryAgentListed = async (
  requests: URL[],
  agentsBadge: Locator
) => {
  await expect.element(agentCard(PIPELINES[0]), firstRender).toBeVisible();
  await expect.element(agentCard(PIPELINES[AGENT_COUNT - 1])).toBeVisible();
  await expect
    .poll(() => page.getByTestId(/^agent-card-/).elements().length)
    .toBe(AGENT_COUNT);
  await expect.element(agentsBadge).toHaveTextContent(String(AGENT_COUNT));

  await networkIdle();

  expect(requests.map((url) => url.searchParams.get('after'))).toEqual([
    null,
    '100',
  ]);
  expect(requests.map((url) => url.searchParams.get('limit'))).toEqual([
    '100',
    '100',
  ]);
};

describe('Service Agents tab lists every agent across pages', () => {
  it('classic service page', async () => {
    const requests = servePipelinePages();

    await renderApp(`/service/databaseServices/${SERVICE.name}/agents`);

    await expectEveryAgentListed(
      requests,
      page.getByTestId('agents').getByTestId('count')
    );
  });

  describe('AI-mode service page', () => {
    beforeEach(serveShellChrome);

    it('lists every agent', async () => {
      const requests = servePipelinePages();

      await mountApp(
        `/connections/databaseServices/${SERVICE.name}/agents`,
        DefaultAppMode.AI
      );

      await expectEveryAgentListed(requests, page.getByTestId('agents-tab'));
    });
  });
});
