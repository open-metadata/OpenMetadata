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
/**
 * The service Agents tab says when the configuration it shows is not the one
 * that runs (#28465): an agent that was never deployed, and an agent whose
 * filters a later connection edit left behind
 * (ADR:2026-12-18-an-agent-drifts-from-its-connection-only-on-filters-the-connection-sets).
 * Real page and components; only the network is mocked.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  ConfigType,
  IngestionPipeline,
  PipelineType,
} from '../../generated/entity/services/ingestionPipelines/ingestionPipeline';
import { mountEntityPage } from '../../test/browser/entity-matrix/entityMatrix';
import { serviceConfigOf } from '../../test/browser/entity-matrix/serviceEntity.contract';
import { uid } from '../../test/browser/fixtures/entities';
import { ADMIN } from '../../test/browser/fixtures/personas';
import { makeDatabaseService } from '../../test/browser/fixtures/services';
import { EMPTY_LIST, worker } from '../../test/browser/msw';
import { networkIdle } from '../../test/browser/network';
import { scaled, suiteTimeout } from '../../test/browser/timeouts';

const SERVICE = makeDatabaseService();
const OLD_TABLE_FILTER = { includes: [], excludes: ['^tmp_.*', '^bak_.*'] };
const NEW_TABLE_FILTER = { includes: [], excludes: ['^tmp_.*'] };

const makePipeline = (
  overrides: Partial<IngestionPipeline> = {}
): IngestionPipeline => ({
  id: uid('ingestion-pipeline', 1),
  name: 'metadata-agent',
  fullyQualifiedName: `${SERVICE.name}.metadata-agent`,
  pipelineType: PipelineType.Metadata,
  sourceConfig: {
    config: {
      type: ConfigType.DatabaseMetadata,
      tableFilterPattern: OLD_TABLE_FILTER,
    },
  },
  airflowConfig: {},
  enabled: true,
  deployed: true,
  service: { id: SERVICE.id, type: 'databaseService', name: SERVICE.name },
  ...overrides,
});

interface AgentRequests {
  deployed: string[];
  patches: { id: string; body: unknown }[];
}

/** Serves the service's one agent, and records every deploy and patch the tab sends. */
const servePipeline = (
  pipeline: IngestionPipeline,
  platform: string
): AgentRequests => {
  const requests: AgentRequests = { deployed: [], patches: [] };
  worker.use(
    http.get('/api/v1/services/ingestionPipelines', () =>
      HttpResponse.json({ data: [pipeline], paging: { total: 1 } })
    ),
    http.get('/api/v1/services/ingestionPipelines/status', () =>
      HttpResponse.json({ code: 200, platform })
    ),
    http.get(
      '/api/v1/services/ingestionPipelines/progress/service/:type/:fqn/stream',
      () => new HttpResponse(null, { status: 204 })
    ),
    http.get('/api/v1/governance/workflowInstances', () =>
      HttpResponse.json(EMPTY_LIST)
    ),
    http.post(
      '/api/v1/services/ingestionPipelines/deploy/:id',
      ({ params }) => {
        requests.deployed.push(String(params.id));

        return HttpResponse.json({ code: 200 });
      }
    ),
    http.patch(
      '/api/v1/services/ingestionPipelines/:id',
      async ({ params, request }) => {
        requests.patches.push({
          id: String(params.id),
          body: await request.json(),
        });

        return HttpResponse.json(pipeline);
      }
    )
  );

  return requests;
};

const agentCard = (pipeline: IngestionPipeline) =>
  page.getByTestId(`agent-card-${pipeline.fullyQualifiedName}`);

const actions = () => page.getByTestId('actions-dropdown');

/** Opens the Agents tab of a service whose connection sets `connectionConfig`. */
const openAgents = async (
  pipeline: IngestionPipeline,
  connectionConfig: Record<string, unknown> = {},
  platform = 'Airflow'
) => {
  const requests = servePipeline(pipeline, platform);
  await mountEntityPage(
    {
      ...serviceConfigOf('DatabaseService'),
      make: () => ({
        ...SERVICE,
        connection: {
          config: {
            type: 'Mysql',
            hostPort: 'localhost:3306',
            ...connectionConfig,
          },
        },
      }),
      afterMount: () => userEvent.click(page.getByTestId('agents')),
    },
    ADMIN
  );

  await expect
    .element(agentCard(pipeline), { timeout: scaled(30_000) })
    .toBeVisible();

  await networkIdle();

  return requests;
};

describe('Agents tab configuration state', suiteTimeout(120_000), () => {
  test('an agent that was never deployed shows Not deployed, and Deploy deploys it in place of Run', async () => {
    const pipeline = makePipeline({ deployed: false });
    const requests = await openAgents(pipeline);
    const card = agentCard(pipeline);

    await expect
      .element(card.getByTestId('agent-not-deployed-badge'))
      .toHaveTextContent('Not deployed');
    await expect
      .element(card.getByTestId('run-agent-button'))
      .not.toBeInTheDocument();

    await userEvent.click(card.getByTestId('deploy-agent-button'));

    await expect.poll(() => requests.deployed).toEqual([pipeline.id]);
  });

  test('on Kubernetes an undeployed agent keeps Run, since a run does not need a deploy there', async () => {
    const pipeline = makePipeline({ deployed: false });
    await openAgents(pipeline, {}, 'Kubernetes');
    const card = agentCard(pipeline);

    await expect.element(card.getByTestId('run-agent-button')).toBeVisible();
    await expect
      .element(card.getByTestId('agent-not-deployed-badge'))
      .not.toBeInTheDocument();
    await expect
      .element(card.getByTestId('deploy-agent-button'))
      .not.toBeInTheDocument();
  });

  test('a deployed agent shows Run and no Not deployed badge', async () => {
    const pipeline = makePipeline();
    await openAgents(pipeline);
    const card = agentCard(pipeline);

    // Run and the badge render from the same agent in one pass.
    await expect.element(card.getByTestId('run-agent-button')).toBeVisible();
    await expect
      .element(card.getByTestId('agent-not-deployed-badge'))
      .not.toBeInTheDocument();
    await expect
      .element(card.getByTestId('deploy-agent-button'))
      .not.toBeInTheDocument();
  });

  test('an agent behind its connection filters is marked, and applying them patches only the differing field', async () => {
    const pipeline = makePipeline();
    const requests = await openAgents(pipeline, {
      tableFilterPattern: NEW_TABLE_FILTER,
      // Left empty on the connection, so never drift and never patched.
      schemaFilterPattern: { includes: [], excludes: [] },
    });
    const card = agentCard(pipeline);

    await expect
      .element(card.getByTestId('agent-filters-differ-badge'))
      .toHaveTextContent('Filters differ from connection');

    await userEvent.click(card.getByTestId('more-actions'));
    await userEvent.click(
      actions().getByTestId('apply-connection-filters-button')
    );

    await expect
      .poll(() => requests.patches)
      .toEqual([
        {
          id: pipeline.id,
          body: [
            {
              op: 'add',
              path: '/sourceConfig/config/tableFilterPattern',
              value: NEW_TABLE_FILTER,
            },
          ],
        },
      ]);
  });

  test('an agent whose filters match the connection, in any order, is not marked', async () => {
    const pipeline = makePipeline();
    await openAgents(pipeline, {
      tableFilterPattern: {
        excludes: [...OLD_TABLE_FILTER.excludes].reverse(),
      },
    });
    const card = agentCard(pipeline);

    // The badge and Run render from the same agent in one pass.
    await expect.element(card.getByTestId('run-agent-button')).toBeVisible();
    await expect
      .element(card.getByTestId('agent-filters-differ-badge'))
      .not.toBeInTheDocument();

    await userEvent.click(card.getByTestId('more-actions'));

    await expect.element(actions().getByTestId('edit-button')).toBeVisible();
    await expect
      .element(actions().getByTestId('apply-connection-filters-button'))
      .not.toBeInTheDocument();
  });
});
