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
import { Locator, page, userEvent } from 'vitest/browser';
import { DefaultAppMode } from '../../generated/api/configuration/appConfiguration';
import {
  IngestionPipeline,
  PipelineState,
  PipelineStatus,
  PipelineType,
} from '../../generated/entity/services/ingestionPipelines/ingestionPipeline';
import {
  mountApp,
  serveShellChrome,
} from '../../test/browser/app-mode/appMode';
import { many, uid } from '../../test/browser/fixtures/entities';
import { makeDatabaseService } from '../../test/browser/fixtures/services';
import { EMPTY_LIST, worker } from '../../test/browser/msw';
import { networkIdle } from '../../test/browser/network';
import { renderApp } from '../../test/browser/renderWithApp';
import { scaled } from '../../test/browser/timeouts';

// ADR:2026-12-09-the-service-agents-tab-reads-every-agent-100-per-request. The tab reads the whole
// list and pages it on screen: more agents than one 100-row request, and far more than one page.
const AGENT_COUNT = 105;
const PAGE_SIZE = 15;
const SERVICE = {
  ...makeDatabaseService(),
  name: 'agents-paging-service',
  displayName: 'agents-paging-service',
  fullyQualifiedName: 'agents-paging-service',
};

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
const servePipelinePages = (pipelines: IngestionPipeline[] = PIPELINES) => {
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
      HttpResponse.json(SERVICE)
    ),
    http.get('/api/v1/databases', () => HttpResponse.json(EMPTY_LIST))
  );

  return requests;
};

/**
 * The badge counts every agent, the list was read in two requests (the second picks up from the
 * first one's cursor), and the cards are paged, and re-cut to a new page size, on screen without
 * asking the server again.
 */
const expectEveryAgentPaged = async (requests: URL[], agentsBadge: Locator) => {
  const lastPage = Math.ceil(AGENT_COUNT / PAGE_SIZE);

  await expect.element(agentCard(PIPELINES[0]), firstRender).toBeVisible();
  await expect.element(agentsBadge).toHaveTextContent(String(AGENT_COUNT));
  await expect
    .poll(() => page.getByTestId(/^agent-card-/).elements().length)
    .toBe(PAGE_SIZE);
  await expect
    .element(page.getByTestId('page-indicator'))
    .toHaveTextContent(`1 of ${lastPage}`);

  await networkIdle();

  expect(requests.map((url) => url.searchParams.get('after'))).toEqual([
    null,
    '100',
  ]);
  expect(requests.map((url) => url.searchParams.get('limit'))).toEqual([
    '100',
    '100',
  ]);

  await userEvent.click(page.getByTestId('next'));

  await expect.element(agentCard(PIPELINES[PAGE_SIZE])).toBeVisible();
  await expect.element(agentCard(PIPELINES[0])).not.toBeInTheDocument();
  await expect
    .element(page.getByTestId('page-indicator'))
    .toHaveTextContent(`2 of ${lastPage}`);

  await userEvent.click(page.getByTestId('page-size-selection-dropdown'));
  await userEvent.click(page.getByRole('menuitem', { name: '25 / Page' }));

  await expect
    .poll(() => page.getByTestId(/^agent-card-/).elements().length)
    .toBe(25);
  await expect
    .element(page.getByTestId('page-indicator'))
    .toHaveTextContent(`1 of ${Math.ceil(AGENT_COUNT / 25)}`);

  await networkIdle();

  // Neither the page change nor the page-size change reads the list again.
  expect(requests).toHaveLength(2);
};

describe('Service Agents tab reads every agent and pages them on screen', () => {
  it('classic service page', async () => {
    const requests = servePipelinePages();

    await renderApp(`/service/databaseServices/${SERVICE.name}/agents`);

    await expectEveryAgentPaged(
      requests,
      page.getByTestId('agents').getByTestId('count')
    );
  });

  describe('AI-mode service page', () => {
    beforeEach(serveShellChrome);

    it('pages every agent', async () => {
      const requests = servePipelinePages();

      await mountApp(
        `/connections/databaseServices/${SERVICE.name}/agents`,
        DefaultAppMode.AI
      );

      await expectEveryAgentPaged(requests, page.getByTestId('agents-tab'));
    });
  });
});

// AgentsStatusDegradation.spec.ts (Collate): `/ingestionPipelines/status` says whether the
// pipeline service is reachable. It gates the agents' actions, never the list or the run history,
// which are read from OpenMetadata's own tables.
describe('Service Agents tab when the pipeline-service status degrades', () => {
  const RUN: PipelineStatus = {
    runId: uid('a9e7c0de', 1),
    pipelineState: PipelineState.Success,
    startDate: Date.now() - 60_000,
    timestamp: Date.now() - 60_000,
    endDate: Date.now(),
  };
  const AGENT: IngestionPipeline = {
    ...PIPELINES[0],
    pipelineStatuses: [RUN],
  };
  const STATUS_API = '/api/v1/services/ingestionPipelines/status';
  const card = () => agentCard(AGENT);

  const serveAgent = () => {
    servePipelinePages([AGENT]);
    const runReads: URL[] = [];
    worker.use(
      http.get(
        '/api/v1/services/ingestionPipelines/:fqn/pipelineStatus',
        ({ request }) => {
          runReads.push(new URL(request.url));

          return HttpResponse.json({ data: [RUN], paging: { total: 1 } });
        }
      )
    );

    return runReads;
  };

  const failStatus = () =>
    worker.use(
      http.get(STATUS_API, () =>
        HttpResponse.json(
          {
            code: 503,
            reason: 'Airflow is not reachable from this deployment.',
          },
          { status: 503 }
        )
      )
    );

  const openAgents = () =>
    renderApp(`/service/databaseServices/${SERVICE.name}/agents`);

  it('lists the agents while the status call is in flight', async () => {
    serveAgent();
    let release = () => undefined as void;
    const held = new Promise<void>((resolve) => {
      release = resolve;
    });
    worker.use(
      http.get(STATUS_API, async () => {
        await held;

        return HttpResponse.json({ code: 200, platform: 'Airflow' });
      })
    );

    await openAgents();

    // A failed assertion must not leave the request hanging for later tests.
    try {
      await expect.element(card(), firstRender).toBeVisible();
      await expect
        .element(card().getByTestId('agent-card-actions-skeleton'))
        .toBeVisible();
      await expect
        .element(page.getByTestId('add-agent-skeleton'))
        .toBeVisible();
      await expect
        .element(card().getByTestId('logs-button'))
        .not.toBeInTheDocument();
      await expect
        .element(card().getByTestId('more-actions'))
        .not.toBeInTheDocument();

      release();

      await expect.element(card().getByTestId('logs-button')).toBeEnabled();
      await expect.element(card().getByTestId('more-actions')).toBeEnabled();
      await expect
        .element(page.getByTestId('add-new-ingestion-button'))
        .toBeEnabled();
      await expect
        .element(card().getByTestId('agent-card-actions-skeleton'))
        .not.toBeInTheDocument();
    } finally {
      release();
    }
  });

  it('lists the agents with their actions disabled when the status call fails', async () => {
    serveAgent();
    failStatus();

    await openAgents();

    await expect.element(card(), firstRender).toBeVisible();
    // A 503's body never reaches the banner, so it always explains itself.
    await expect
      .element(page.getByTestId('no-airflow-placeholder'))
      .toHaveTextContent('The pipeline service cannot be reached.');
    await expect.element(card().getByTestId('logs-button')).toBeDisabled();
    await expect.element(card().getByTestId('more-actions')).toBeDisabled();
    await expect
      .element(page.getByTestId('add-new-ingestion-button'))
      .toBeDisabled();
  });

  it('keeps the run history reachable when the status call fails', async () => {
    const runReads = serveAgent();
    failStatus();

    await openAgents();

    // Disabled logs mean the failed status has settled, not that it is pending.
    await expect
      .element(card().getByTestId('logs-button'), firstRender)
      .toBeDisabled();

    await userEvent.click(card().getByTestId('view-run-history-button'));

    const drawer = page.getByTestId('run-history-drawer');

    await expect.element(drawer).toBeVisible();
    await expect.element(drawer.getByTestId('run-history-item')).toBeVisible();
    await expect.element(drawer.getByTestId('raw-logs-button')).toBeDisabled();
    await expect
      .poll(() => runReads.map((url) => decodeURIComponent(url.pathname)))
      .toContain(
        `/api/v1/services/ingestionPipelines/${AGENT.fullyQualifiedName}/pipelineStatus`
      );
  });

  describe('AI-mode service page', () => {
    beforeEach(serveShellChrome);

    it('disables AutoPilot with the agent actions when the status call fails', async () => {
      serveAgent();
      failStatus();

      await mountApp(
        `/connections/databaseServices/${SERVICE.name}/agents`,
        DefaultAppMode.AI
      );

      await expect.element(card(), firstRender).toBeVisible();
      await expect.element(card().getByTestId('logs-button')).toBeDisabled();
      await expect
        .element(page.getByTestId('trigger-auto-pilot-application-button'))
        .toBeDisabled();
    });
  });
});
