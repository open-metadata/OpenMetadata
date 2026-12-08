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
import { http, HttpResponse, JsonBodyType } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { EntityType } from '../../../enums/entity.enum';
import { worker } from '../../../test/browser/msw';
import { renderWithApp } from '../../../test/browser/renderWithApp';
import { scaled } from '../../../test/browser/timeouts';
import EntityPopOverCard from './EntityPopOverCard';

const DAY = 24 * 60 * 60 * 1000;
const ID = '7b2f0c2e-4b0e-4c55-9a51-1f0a8c2f0000';
const OWNER = {
  id: '7b2f0c2e-4b0e-4c55-9a51-1f0a8c2f0101',
  type: 'user',
  name: 'aaron',
  displayName: 'Aaron Johnson',
};
const RUNNER = {
  id: '7b2f0c2e-4b0e-4c55-9a51-1f0a8c2f0102',
  type: 'ingestionRunner',
  name: 'collate-runner-1',
};
const SERVICE_FQN = 'snowflake_prod';
const PIPELINE_FQN = 'snowflake_prod.snowflake_prod_metadata';
const relativeDays = (days: number) =>
  new Intl.RelativeTimeFormat(undefined, {
    numeric: 'auto',
    style: 'short',
  }).format(days, 'day');

/** Serves JSON on a route and records each request's query string. */
const serve = (route: string, body: JsonBodyType, status = 200) => {
  const requests: URLSearchParams[] = [];

  worker.use(
    http.get(route, ({ request }) => {
      requests.push(new URL(request.url).searchParams);

      return HttpResponse.json(body, { status });
    })
  );

  return requests;
};

const servePipelineList = (runs: number[], total = runs.length, status = 200) =>
  serve(
    '/api/v1/services/ingestionPipelines',
    {
      data: runs.map((timestamp, index) => ({
        id: `7b2f0c2e-4b0e-4c55-9a51-${String(index).padStart(12, '0')}`,
        name: `pipeline_${index}`,
        pipelineType: 'metadata',
        pipelineStatuses: [{ pipelineState: 'success', timestamp }],
      })),
      paging: { total },
    },
    status
  );

const openCard = async (type: string, fqn: string) => {
  renderWithApp(
    <EntityPopOverCard entityFQN={fqn} entityType={type}>
      <a href="#entity">{fqn}</a>
    </EntityPopOverCard>,
    { url: '/', path: '/' }
  );
  await userEvent.hover(page.getByRole('link', { name: fqn }));

  await expect
    .element(page.getByTestId('context-card'), { timeout: scaled(5_000) })
    .toBeVisible();
};

const expectPills = async (texts: string[]) => {
  for (const text of texts) {
    await expect
      .element(page.getByTestId('context-card-pills'))
      .toHaveTextContent(text);
  }
};

describe('service and hierarchy hover cards', () => {
  test('a database service shows its connection test, logo, runner, pipelines and last run', async () => {
    const requested = serve('/api/v1/services/databaseServices/name/:fqn', {
      id: ID,
      name: SERVICE_FQN,
      serviceType: 'Snowflake',
      owners: [OWNER],
      ingestionRunner: RUNNER,
      testConnectionResult: {
        status: 'Successful',
        lastUpdatedAt: Date.now() - DAY,
        steps: [],
      },
    });
    const listed = servePipelineList(
      [Date.now() - 4 * DAY, Date.now() - 2 * DAY],
      4
    );
    await openCard(EntityType.DATABASE_SERVICE, SERVICE_FQN);

    await expect
      .element(page.getByTestId('context-card-status'))
      .toHaveTextContent('Connection OK');
    await expect
      .element(page.getByTestId('context-card-status-dot'))
      .toHaveAttribute('data-status', 'success');

    await expectPills([
      'Runner:collate-runner-1',
      'Ingestion:4 pipelines',
      `Last Run:${relativeDays(-2)}`,
    ]);

    await expect
      .element(page.getByTestId('context-card-icon-logo'))
      .toBeInTheDocument();
    await expect
      .element(page.getByTestId('context-card-row-owners'))
      .toHaveTextContent('Aaron Johnson');

    expect(requested.map((params) => params.get('fields'))).toEqual([
      'owners,tags',
    ]);
    expect(
      listed.map((params) => ({
        service: params.get('service'),
        serviceType: params.get('serviceType'),
        fields: params.get('fields'),
        include: params.get('include'),
        limit: params.get('limit'),
      }))
    ).toEqual([
      {
        service: SERVICE_FQN,
        serviceType: EntityType.DATABASE_SERVICE,
        fields: 'pipelineStatuses',
        include: 'non-deleted',
        limit: '50',
      },
    ]);
  });

  test('a run with only a start date is still the last run', async () => {
    serve('/api/v1/services/databaseServices/name/:fqn', {
      id: ID,
      name: SERVICE_FQN,
    });
    serve('/api/v1/services/ingestionPipelines', {
      data: [
        {
          id: '7b2f0c2e-4b0e-4c55-9a51-000000000000',
          name: 'pipeline_0',
          pipelineType: 'metadata',
          pipelineStatuses: [
            { pipelineState: 'running', startDate: Date.now() - 2 * DAY },
          ],
        },
      ],
      paging: { total: 1 },
    });
    await openCard(EntityType.DATABASE_SERVICE, SERVICE_FQN);

    await expectPills(['Ingestion:1 pipeline', `Last Run:${relativeDays(-2)}`]);
  });

  test('a service with only a name: no status, no logo, 0 pipelines and an empty Owner row', async () => {
    serve('/api/v1/services/dashboardServices/name/:fqn', {
      id: ID,
      name: 'looker',
    });
    servePipelineList([]);
    await openCard(EntityType.DASHBOARD_SERVICE, 'looker');

    await expectPills(['Ingestion:0 pipelines']);

    await expect
      .element(page.getByTestId('context-card-row-owners'))
      .toHaveTextContent('--');

    expect(page.getByTestId('context-card-status').query()).toBeNull();
    expect(page.getByTestId('context-card-icon-logo').query()).toBeNull();
    expect(
      page.getByTestId('context-card-pills').element()
    ).not.toHaveTextContent('Last Run');
  });

  test('a failed connection test is a red status line', async () => {
    serve('/api/v1/services/databaseServices/name/:fqn', {
      id: ID,
      name: SERVICE_FQN,
      testConnectionResult: {
        status: 'Failed',
        lastUpdatedAt: Date.now(),
        steps: [],
      },
    });
    servePipelineList([]);
    await openCard(EntityType.DATABASE_SERVICE, SERVICE_FQN);

    await expect
      .element(page.getByTestId('context-card-status'))
      .toHaveTextContent('Connection failed');
    await expect
      .element(page.getByTestId('context-card-status-dot'))
      .toHaveAttribute('data-status', 'error');
  });

  test('pipelines the user may not list show "--", not 0', async () => {
    serve('/api/v1/services/databaseServices/name/:fqn', {
      id: ID,
      name: SERVICE_FQN,
    });
    servePipelineList([], 0, 403);
    await openCard(EntityType.DATABASE_SERVICE, SERVICE_FQN);

    await expectPills(['Ingestion:--', 'Last Run:--']);
  });

  test('a database counts its schemas without listing them', async () => {
    const requested = serve('/api/v1/databases/name/:fqn', {
      id: ID,
      name: 'ecommerce_db',
      owners: [OWNER],
    });
    const counted = serve('/api/v1/databaseSchemas', {
      data: [],
      paging: { total: 6 },
    });
    await openCard(EntityType.DATABASE, 'snowflake_prod.ecommerce_db');

    await expectPills(['Schemas:6']);

    await expect
      .element(page.getByTestId('context-card-path'))
      .toHaveTextContent('snowflake_prod');
    await expect
      .element(page.getByTestId('context-card-row-owners'))
      .toHaveTextContent('Aaron Johnson');

    expect(requested.map((params) => params.get('fields'))).toEqual([
      'owners,tags',
    ]);
    expect(
      counted.map((params) => [params.get('database'), params.get('limit')])
    ).toEqual([['snowflake_prod.ecommerce_db', '0']]);
  });

  test('a database schema counts its tables without listing them', async () => {
    serve('/api/v1/databaseSchemas/name/:fqn', { id: ID, name: 'shopify' });
    const counted = serve('/api/v1/tables', {
      data: [],
      paging: { total: 42 },
    });
    await openCard(
      EntityType.DATABASE_SCHEMA,
      'snowflake_prod.ecommerce_db.shopify'
    );

    await expectPills(['Tables:42']);

    await expect
      .element(page.getByTestId('context-card-row-owners'))
      .toHaveTextContent('--');

    expect(
      counted.map((params) => [
        params.get('databaseSchema'),
        params.get('limit'),
      ])
    ).toEqual([['snowflake_prod.ecommerce_db.shopify', '0']]);
  });

  test('a soft-deleted schema shows as Deleted, not as unavailable', async () => {
    const requested = serve('/api/v1/databaseSchemas/name/:fqn', {
      id: ID,
      name: 'shopify',
      deleted: true,
      updatedAt: Date.now(),
    });
    const counted = serve('/api/v1/tables', {
      data: [],
      paging: { total: 3 },
    });
    await openCard(
      EntityType.DATABASE_SCHEMA,
      'snowflake_prod.ecommerce_db.shopify'
    );

    await expect
      .element(page.getByTestId('context-card-status'))
      .toHaveTextContent('Deleted');

    // Its tables were soft-deleted with it, so those are what it counts.
    await expectPills(['Tables:3']);

    expect(requested.map((params) => params.get('include'))).toEqual(['all']);
    expect(counted.map((params) => params.get('include'))).toEqual(['deleted']);
  });

  test('a soft-deleted service shows as Deleted and counts its deleted pipelines', async () => {
    const requested = serve('/api/v1/services/databaseServices/name/:fqn', {
      id: ID,
      name: SERVICE_FQN,
      deleted: true,
      updatedAt: Date.now(),
    });
    const listed = servePipelineList([Date.now() - 2 * DAY], 2);
    await openCard(EntityType.DATABASE_SERVICE, SERVICE_FQN);

    await expect
      .element(page.getByTestId('context-card-status'))
      .toHaveTextContent('Deleted');

    await expectPills([
      'Ingestion:2 pipelines',
      `Last Run:${relativeDays(-2)}`,
    ]);

    expect(requested.map((params) => params.get('include'))).toEqual(['all']);
    expect(listed.map((params) => params.get('include'))).toEqual(['deleted']);
  });

  test('an ingestion pipeline shows its last run, schedule, state, runner and service', async () => {
    const requested = serve('/api/v1/services/ingestionPipelines/name/:fqn', {
      id: ID,
      name: 'snowflake_prod_metadata',
      pipelineType: 'metadata',
      description: 'Pulls the Snowflake catalog. '.repeat(20),
      airflowConfig: { scheduleInterval: '0 5 * * *' },
      enabled: true,
      deployed: true,
      ingestionRunner: RUNNER,
      service: { id: ID, type: 'databaseService', name: SERVICE_FQN },
      pipelineStatuses: [{ pipelineState: 'failed', timestamp: Date.now() }],
    });
    await openCard(EntityType.INGESTION_PIPELINE, PIPELINE_FQN);

    await expect
      .element(page.getByTestId('context-card-status'))
      .toHaveTextContent('Last run failed');
    await expect
      .element(page.getByTestId('context-card-status-dot'))
      .toHaveAttribute('data-status', 'error');

    await expectPills([
      'Schedule:At 05:00 AM',
      'State:Enabled, deployed',
      'Runner:collate-runner-1',
    ]);

    await expect
      .element(page.getByTestId('context-card-row-service'))
      .toHaveTextContent(SERVICE_FQN);
    await expect
      .element(page.getByTestId('context-card-description'))
      .toBeVisible();

    // Its page is the service's Agents tab, and the FQN does not say which
    // kind of service that is.
    expect(page.getByTestId('context-card-view-more').query()).toBeNull();
    expect(page.getByTestId('context-card-row-owners').query()).toBeNull();
    expect(requested.map((params) => params.get('fields'))).toEqual([
      'pipelineStatuses',
    ]);
  });

  test('an ingestion pipeline with only a name shows its name and nothing else', async () => {
    serve('/api/v1/services/ingestionPipelines/name/:fqn', {
      id: ID,
      name: 'snowflake_prod_metadata',
      pipelineType: 'metadata',
    });
    await openCard(EntityType.INGESTION_PIPELINE, PIPELINE_FQN);

    // The title shows from the FQN at once; the loading pills go once the
    // entity has loaded.
    await expect
      .element(page.getByTestId('context-card-pills'))
      .not.toBeInTheDocument();
    await expect
      .element(page.getByTestId('context-card-title'))
      .toHaveTextContent('snowflake_prod_metadata');

    expect(page.getByTestId('context-card-status').query()).toBeNull();
    expect(page.getByTestId('context-card-row-service').query()).toBeNull();
  });
});
