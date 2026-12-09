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
import { beforeEach, describe, expect, it, onTestFinished } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { DefaultAppMode } from '../../../generated/api/configuration/appConfiguration';
import { mountApp, serveShellChrome } from '../app-mode/appMode';
import { worker } from '../msw';
import { currentUrl } from '../renderWithApp';
import { closeToastsAfterEach, withToasts } from '../session';
import { scaled, suiteTimeout } from '../timeouts';
import {
  databaseServiceFor,
  makeMetadataPipeline,
  makeServiceSummary,
  makeSuccessfulRun,
  serveProgressStream,
  serviceAgentsHandlers,
  serviceDetailsHandlers,
} from './connections';

// The first wait in any test may pay the AI shell's cold load.
const firstRender = { timeout: scaled(60_000) };

// The stream client reads its token from the token service worker first. Here
// MSW's worker controls the page and never answers that message, so the first
// read in a file waits out SwMessenger's 15 s message timeout before falling
// back to memory; every later read is immediate.
const streamOpens = { timeout: scaled(30_000) };

const agentCard = (fqn: string) => page.getByTestId(`agent-card-${fqn}`);
const agentsTab = () => page.getByTestId('agents-tab');

/**
 * A database service with one deployed metadata agent, its details page open
 * on the Summary tab. Each test gets its own service: the page shares one
 * progress stream per service across mounts.
 */
const openService = async (name: string, i: number) => {
  const summary = makeServiceSummary(name, i);
  const service = databaseServiceFor(summary);
  // One finished run: the card offers run history only once an agent has run.
  const agent = makeMetadataPipeline(service, `${name}_metadata`, i, [
    makeSuccessfulRun(i),
  ]);
  const stream = serveProgressStream(service);

  worker.use(
    ...serviceDetailsHandlers(summary),
    ...serviceAgentsHandlers([agent]),
    stream.handler
  );
  await mountApp(
    `/connections/databaseServices/${encodeURIComponent(name)}`,
    DefaultAppMode.AI,
    withToasts()
  );

  await expect
    .element(page.getByTestId('service-details-scroll-container'), firstRender)
    .toBeVisible();

  return { agent, service, stream };
};

const openAgentsTab = async () => {
  await userEvent.click(page.getByRole('tab', { name: /agents/i }));

  await expect.element(page.getByTestId('connection-agents-tab')).toBeVisible();
};

beforeEach(serveShellChrome);

closeToastsAfterEach();

// Replaces the service details tests in Collate's ConnectionsPage.spec.ts
// (open-metadata/openmetadata-collate#9316).
describe('Connection service details: agents', suiteTimeout(90_000), () => {
  it('shows the service name in the header', async () => {
    const { service } = await openService('header-service', 1);

    await expect
      .element(page.getByTestId('entity-header-display-name'))
      .toHaveTextContent(service.name);
  });

  it('offers an Agents tab carrying the agent count', async () => {
    await openService('tab-service', 2);

    await expect
      .element(page.getByRole('tab', { name: /agents/i }))
      .toBeVisible();
    await expect.element(agentsTab()).toHaveTextContent('1');
  });

  it("lists the service's agent on the Agents tab", async () => {
    const { agent } = await openService('card-service', 3);

    await openAgentsTab();

    await expect
      .element(agentCard(agent.fullyQualifiedName ?? ''))
      .toHaveTextContent(agent.name);
  });

  it("opens an agent's run history from its card", async () => {
    const { agent } = await openService('history-service', 4);
    await openAgentsTab();

    await userEvent.click(
      agentCard(agent.fullyQualifiedName ?? '').getByTestId(
        'view-run-history-button'
      )
    );

    const drawer = page.getByTestId('run-history-drawer');

    await expect.element(drawer).toBeVisible();
    await expect.element(drawer).toHaveTextContent(agent.name);
  });

  it('runs an agent from its card', async () => {
    const { agent } = await openService('run-service', 7);
    const triggered: string[] = [];
    worker.use(
      http.post(
        '/api/v1/services/ingestionPipelines/trigger/:id',
        ({ params }) => {
          triggered.push(String(params.id));

          return HttpResponse.json(agent);
        }
      )
    );
    await openAgentsTab();

    await userEvent.click(
      agentCard(agent.fullyQualifiedName ?? '').getByTestId('run-agent-button')
    );

    await expect.poll(() => triggered).toEqual([agent.id]);
    await expect
      .element(page.getByText('Pipeline triggered successfully!'))
      .toBeVisible();
  });

  it('adds an agent through the in-app form, encoding a spaced name once', async () => {
    const name = 'escaped service';
    const serviceReads: string[] = [];
    const recordServiceRead = ({ request }: { request: Request }) => {
      if (request.url.includes('/api/v1/services/databaseServices/name/')) {
        serviceReads.push(new URL(request.url).pathname);
      }
    };
    worker.events.on('request:start', recordServiceRead);
    onTestFinished(() =>
      worker.events.removeListener('request:start', recordServiceRead)
    );
    await openService(name, 8);
    await openAgentsTab();

    await userEvent.click(page.getByRole('button', { name: /add agent/i }));
    await userEvent.click(
      page.getByRole('menuitem', { name: /add metadata agent/i })
    );

    await expect
      .poll(currentUrl)
      .toMatch(
        new RegExp(
          `^/connections/service/databaseServices/${encodeURIComponent(
            name
          )}/add-ingestion/`
        )
      );
    await expect
      .element(page.getByTestId('add-ingestion-container'), firstRender)
      .toBeVisible();
    expect(serviceReads.at(-1)).toBe(
      `/api/v1/services/databaseServices/name/${encodeURIComponent(name)}`
    );
  });

  it('edits an agent through the in-app form', async () => {
    const { agent, service } = await openService('edit-service', 9);
    worker.use(
      http.get('/api/v1/services/ingestionPipelines/name/:fqn', () =>
        HttpResponse.json(agent)
      )
    );
    await openAgentsTab();

    await userEvent.click(
      agentCard(agent.fullyQualifiedName ?? '').getByTestId('more-actions')
    );
    await userEvent.click(page.getByTestId('edit-button'));

    await expect
      .poll(currentUrl)
      .toMatch(
        new RegExp(
          `^/connections/service/databaseServices/${service.name}/edit-ingestion/`
        )
      );
    await expect
      .element(page.getByTestId('add-ingestion-container'), firstRender)
      .toBeVisible();
  });

  it('redirects a classic /service agents URL into Connections', async () => {
    const summary = makeServiceSummary('legacy-service', 10);
    const service = databaseServiceFor(summary);
    worker.use(
      ...serviceDetailsHandlers(summary),
      ...serviceAgentsHandlers([]),
      serveProgressStream(service).handler
    );

    await mountApp(
      `/service/databaseServices/${service.name}/agents/metadata`,
      DefaultAppMode.AI
    );

    await expect
      .poll(currentUrl, firstRender)
      .toMatch(
        new RegExp(`^/connections/databaseServices/${service.name}/agents`)
      );
  });

  it('shows an agent discovered on the stream, running, without a reload', async () => {
    const { service, stream } = await openService('stream-service', 5);
    await openAgentsTab();

    await expect.element(agentsTab()).toHaveTextContent('1');
    await expect.poll(stream.isOpen, streamOpens).toBe(true);

    const discovered = makeMetadataPipeline(service, 'discovered_agent', 50);
    stream.discover(discovered);

    const card = agentCard(discovered.fullyQualifiedName ?? '');

    await expect.element(card).toBeVisible();
    await expect
      .element(card.getByTestId('pipeline-status'))
      .toHaveTextContent(/running/i);
    await expect.element(agentsTab()).toHaveTextContent('2');
  });

  it('counts an agent discovered on the Summary tab, and lists it on the Agents tab', async () => {
    const { service, stream } = await openService('summary-service', 6);

    await expect.element(agentsTab()).toHaveTextContent('1');
    await expect.poll(stream.isOpen, streamOpens).toBe(true);

    const discovered = makeMetadataPipeline(service, 'discovered_agent', 60);
    stream.discover(discovered);

    await expect.element(agentsTab()).toHaveTextContent('2');

    await openAgentsTab();

    await expect
      .element(agentCard(discovered.fullyQualifiedName ?? ''))
      .toBeVisible();
  });
});
