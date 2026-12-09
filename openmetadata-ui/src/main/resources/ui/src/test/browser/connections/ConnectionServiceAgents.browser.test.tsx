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
import { DefaultAppMode } from '../../../generated/api/configuration/appConfiguration';
import { mountApp, serveShellChrome } from '../app-mode/appMode';
import { worker } from '../msw';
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
  await mountApp(`/connections/databaseServices/${name}`, DefaultAppMode.AI);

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
