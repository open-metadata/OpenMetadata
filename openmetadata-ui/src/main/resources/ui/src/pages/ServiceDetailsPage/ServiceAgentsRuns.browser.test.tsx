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
import { page, userEvent } from 'vitest/browser';
import { DefaultAppMode } from '../../generated/api/configuration/appConfiguration';
import { DatabaseService } from '../../generated/entity/services/databaseService';
import {
  ConfigType,
  IngestionPipeline,
  PipelineState,
  PipelineStatus,
  PipelineType,
  StepSummary,
} from '../../generated/entity/services/ingestionPipelines/ingestionPipeline';
import {
  ProgressUpdateType,
  ServiceProgressEvent,
} from '../../generated/entity/services/ingestionPipelines/serviceProgressEvent';
import {
  mountApp,
  serveShellChrome,
} from '../../test/browser/app-mode/appMode';
import { uid } from '../../test/browser/fixtures/entities';
import {
  agentCard,
  servePipelinePages,
} from '../../test/browser/fixtures/serviceAgents';
import { makeDatabaseService } from '../../test/browser/fixtures/services';
import { allowAll, worker } from '../../test/browser/msw';
import { networkIdle } from '../../test/browser/network';
import { renderApp } from '../../test/browser/renderWithApp';
import { scaled } from '../../test/browser/timeouts';

const firstRender = { timeout: scaled(60_000) };

const makeService = (i: number, name: string): DatabaseService => ({
  ...makeDatabaseService(),
  id: uid('5e7c1ce0', i),
  name,
  displayName: name,
  fullyQualifiedName: name,
});

const SERVICE = makeService(1, 'agents-runs-service');

const run = (
  pipelineState: PipelineState,
  timestamp: number,
  runId: string,
  steps: StepSummary[] = []
): PipelineStatus => ({
  runId,
  pipelineState,
  startDate: timestamp - 60_000,
  timestamp,
  endDate: timestamp,
  status: steps,
});

const makeAgent = (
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

/** The run-history drawer reads each agent's runs from its own endpoint, newest first. */
const serveRunHistory = (pipelines: IngestionPipeline[]) =>
  worker.use(
    http.get(
      '/api/v1/services/ingestionPipelines/:fqn/pipelineStatus',
      ({ params }) => {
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

const openAgents = async (pipelines: IngestionPipeline[]) => {
  const requests = servePipelinePages(SERVICE, pipelines);
  serveRunHistory(pipelines);

  await renderApp(`/service/databaseServices/${SERVICE.name}/agents`);

  await expect.element(agentCard(pipelines[0]), firstRender).toBeVisible();

  return requests;
};

const summaryStat = (testId: string, value: string) =>
  page.getByTestId(testId).getByText(value, { exact: true });

/**
 * The summary card's numbers are derived in the browser from `pipelineStatuses`; these runs are
 * the shapes no real ingestion produces on demand.
 */
describe('Service Agents deployment summary', () => {
  it('counts a run once when every step reports the same rows', async () => {
    await openAgents([
      makeAgent(1, SERVICE, [
        run(PipelineState.Success, 1_700_000_000_000, uid('7a000000', 1), [
          { name: 'Source', records: 120, errors: 0, warnings: 1 },
          { name: 'Sink', records: 120, errors: 2, warnings: 0 },
        ]),
      ]),
    ]);

    // 120 rows seen by both steps, not 240; failures are per step, so they still add up.
    await expect
      .element(summaryStat('summary-assets-ingested', '120'))
      .toBeVisible();
    await expect.element(summaryStat('summary-errors', '2')).toBeVisible();
  });

  it('does not treat a queued agent as complete', async () => {
    await openAgents([
      makeAgent(1, SERVICE, [
        run(PipelineState.Success, 1_700_000_000_000, uid('7a000000', 1), [
          { name: 'Source', records: 50 },
        ]),
      ]),
      makeAgent(2, SERVICE, [
        run(PipelineState.Queued, 1_700_000_400_000, uid('7a000000', 2)),
      ]),
    ]);

    // A queued agent once reported 100%, completing the deployment and pulling the average up.
    await expect
      .element(page.getByTestId('deployment-progress-bar'))
      .toHaveTextContent('50% complete');
    await expect
      .element(page.getByTestId('deployment-summary-title'))
      .not.toHaveTextContent('Deployment complete');
    await expect
      .element(summaryStat('summary-assets-ingested', '50'))
      .toBeVisible();
  });
});

/**
 * The card dots and the drawer's rail render whatever order they are handed, and the endpoints
 * return runs newest first, so a multi-run history is what catches a row reading right to left.
 */
describe('Service Agents recent run ordering', () => {
  const AGENT = makeAgent(1, SERVICE, [
    run(PipelineState.Failed, 1_700_007_200_000, uid('7a000000', 3)),
    run(PipelineState.Success, 1_700_003_600_000, uid('7a000000', 2)),
    run(PipelineState.PartialSuccess, 1_700_000_000_000, uid('7a000000', 1)),
  ]);

  beforeEach(() => openAgents([AGENT]), scaled(90_000));

  it('renders the card run dots oldest first with the latest one highlighted', async () => {
    const dots = agentCard(AGENT).getByTestId('agent-run-dot');

    await expect.poll(() => dots.elements().length).toBe(3);

    expect(
      dots.elements().map((dot) => dot.getAttribute('data-run-status'))
    ).toEqual(['partial', 'success', 'failed']);
    // Only the latest run is drawn at full opacity, and it is the rightmost dot.
    expect(dots.nth(2).element()).not.toHaveClass('tw:opacity-[0.55]');
    expect(dots.nth(0).element()).toHaveClass('tw:opacity-[0.55]');
  });

  it('opens the run history drawer oldest first with the newest run selected', async () => {
    await userEvent.click(
      agentCard(AGENT).getByTestId('view-run-history-button')
    );

    const items = page
      .getByTestId('run-history-drawer')
      .getByTestId('run-history-item');

    await expect.poll(() => items.elements().length).toBe(3);
    await expect.element(items.nth(0)).toHaveTextContent('Partial Success');
    await expect
      .element(items.nth(1))
      .toHaveTextContent(/^(?!Partial).*Success/);
    await expect.element(items.nth(2)).toHaveTextContent('Failed');
    await expect
      .element(items.nth(2))
      .toHaveClass('tw:border-utility-brand-600');
    await expect
      .element(items.nth(0))
      .not.toHaveClass('tw:border-utility-brand-600');
  });
});

describe('Service Agents refresh', () => {
  it('refetches the agents list and nothing else', async () => {
    const counts = { permissions: 0, service: 0, status: 0 };
    const count = (key: keyof typeof counts) => () => {
      counts[key]++;
    };
    const agent = makeAgent(1, SERVICE);
    const listRequests = servePipelinePages(SERVICE, [agent]);
    // Recorders only: returning nothing falls through to the handlers that answer.
    worker.use(
      http.get('/api/v1/permissions', count('permissions')),
      http.get('/api/v1/permissions/*', count('permissions')),
      http.get('/api/v1/services/databaseServices/name/:fqn', count('service')),
      http.get('/api/v1/services/ingestionPipelines/status', count('status'))
    );
    await renderApp(`/service/databaseServices/${SERVICE.name}/agents`);

    const refresh = page.getByTestId('agent-group-refresh');

    await expect.element(agentCard(agent), firstRender).toBeVisible();

    await networkIdle();

    const baseline = { ...counts, list: listRequests.length };

    await userEvent.click(refresh);

    await expect.poll(() => listRequests.length).toBe(baseline.list + 1);

    await networkIdle();

    expect(listRequests).toHaveLength(baseline.list + 1);
    expect(counts).toEqual({
      permissions: baseline.permissions,
      service: baseline.service,
      status: baseline.status,
    });
  });
});

describe('Service Agents live progress', () => {
  it('an agent discovered while on another tab updates the count and appears on the Agents tab', async () => {
    const discovered = makeAgent(1, SERVICE);
    const RUN_ID = uid('d15c0000', 1);
    const event: ServiceProgressEvent = {
      pipelineFqn: discovered.fullyQualifiedName ?? '',
      runId: RUN_ID,
      ingestionPipeline: discovered,
      event: {
        runId: RUN_ID,
        timestamp: Date.now(),
        updateType: ProgressUpdateType.Discovery,
      },
    };
    let release = () => undefined as void;
    const discoveryHeld = new Promise<void>((resolve) => {
      release = resolve;
    });
    let connections = 0;
    // The service's default tab loads the insights widgets the shell chrome serves.
    serveShellChrome();
    servePipelinePages(SERVICE, []);
    // The first connection waits until the page has shown its empty list, so the card and count
    // below can only come from the stream. Later reconnects carry nothing.
    worker.use(
      http.get(
        '/api/v1/services/ingestionPipelines/progress/service/:type/:fqn/stream',
        async () => {
          connections++;
          if (connections > 1) {
            return new HttpResponse(null, { status: 204 });
          }
          await discoveryHeld;

          return new HttpResponse(`data: ${JSON.stringify(event)}\n\n`, {
            headers: {
              'content-type': 'text/event-stream',
              'cache-control': 'no-cache',
            },
          });
        }
      ),
      http.get('/api/v1/permissions/ingestionPipeline/name/:fqn', () =>
        HttpResponse.json(allowAll('ingestionPipeline'))
      )
    );

    await renderApp(`/service/databaseServices/${SERVICE.name}`);

    const agentsCount = page.getByTestId('agents').getByTestId('count');

    // A stuck stream must not leave the request hanging for later tests.
    try {
      await expect.element(agentsCount, firstRender).toHaveTextContent('0');
      await expect.element(page.getByTestId('agents')).toBeVisible();

      release();

      await expect.element(agentsCount).toHaveTextContent('1');

      await userEvent.click(page.getByTestId('agents'));

      await expect.element(agentCard(discovered)).toBeVisible();
      await expect
        .element(agentCard(discovered).getByTestId('pipeline-status'))
        .toHaveTextContent('Running');
    } finally {
      release();
    }
  });
});

describe('AI-mode Service Agents tab while the agent list reloads', () => {
  const SERVICE_B = makeService(2, 'agents-runs-service-b');
  // A finished run is what puts an agent in the summary card.
  const finished = (i: number) => [
    run(PipelineState.Success, 1_700_000_000_000, uid('7a000000', i), [
      { name: 'Source', records: 10 },
    ]),
  ];
  const AGENT_A = makeAgent(1, SERVICE, finished(1));
  const AGENT_B = makeAgent(2, SERVICE_B, finished(2));
  const summaryCard = () => page.getByTestId('deployment-summary-card');
  const url = (service: DatabaseService) =>
    `/connections/databaseServices/${service.name}/agents`;

  /**
   * Serves each service its own agent. `holdNext` parks the next list request until `release`,
   * resolving `held` when it arrives.
   */
  const serveTwoServices = () => {
    servePipelinePages(SERVICE, [AGENT_A]);
    const gate = {
      armed: false,
      held: Promise.resolve(),
      release: () => undefined as void,
    };
    let markHeld = () => undefined as void;
    const holdNext = () => {
      gate.armed = true;
      const released = new Promise<void>((resolve) => {
        gate.release = resolve;
      });
      gate.held = new Promise<void>((resolve) => {
        markHeld = resolve;
      });

      return released;
    };
    let released = Promise.resolve();
    worker.use(
      http.get('/api/v1/services/databaseServices/name/:fqn', ({ params }) =>
        HttpResponse.json(params.fqn === SERVICE_B.name ? SERVICE_B : SERVICE)
      ),
      http.get('/api/v1/services/ingestionPipelines', async ({ request }) => {
        const service = new URL(request.url).searchParams.get('service');
        const data = service === SERVICE_B.name ? [AGENT_B] : [AGENT_A];
        if (gate.armed) {
          gate.armed = false;
          markHeld();
          await released;
        }

        return HttpResponse.json({ data, paging: { total: data.length } });
      })
    );

    return {
      gate,
      hold: () => {
        released = holdNext();
      },
    };
  };

  beforeEach(serveShellChrome);

  it('keeps the agents and the summary card on screen while the list refreshes', async () => {
    const { gate, hold } = serveTwoServices();

    await mountApp(url(SERVICE), DefaultAppMode.AI);

    await expect.element(agentCard(AGENT_A), firstRender).toBeVisible();
    await expect.element(summaryCard()).toBeVisible();

    try {
      hold();
      await userEvent.click(page.getByTestId('agent-group-refresh'));
      await gate.held;

      await expect
        .element(page.getByTestId('agent-group-refresh'))
        .toBeDisabled();
      await expect.element(agentCard(AGENT_A)).toBeVisible();
      await expect.element(summaryCard()).toBeVisible();
      await expect
        .element(page.getByTestId('agent-group-skeleton'))
        .not.toBeInTheDocument();

      gate.release();

      await expect
        .element(page.getByTestId('agent-group-refresh'))
        .toBeEnabled();
      await expect.element(agentCard(AGENT_A)).toBeVisible();
    } finally {
      gate.release();
    }
  });

  it("shows the loading state, not the previous service's agents, when the page moves to another service", async () => {
    const { gate, hold } = serveTwoServices();

    await mountApp(url(SERVICE), DefaultAppMode.AI);

    await expect.element(agentCard(AGENT_A), firstRender).toBeVisible();
    await expect.element(summaryCard()).toBeVisible();

    try {
      hold();
      // The page stays mounted across services, as when following a link from one to the other.
      globalThis.history.pushState({}, '', url(SERVICE_B));
      globalThis.dispatchEvent(new PopStateEvent('popstate'));
      await gate.held;

      await expect
        .element(page.getByTestId('agent-group-skeleton'))
        .toBeVisible();
      await expect.element(agentCard(AGENT_A)).not.toBeInTheDocument();
      await expect.element(summaryCard()).not.toBeInTheDocument();

      gate.release();

      await expect.element(agentCard(AGENT_B)).toBeVisible();
      await expect.element(summaryCard()).toBeVisible();
      await expect.element(agentCard(AGENT_A)).not.toBeInTheDocument();
    } finally {
      gate.release();
    }
  });
});
