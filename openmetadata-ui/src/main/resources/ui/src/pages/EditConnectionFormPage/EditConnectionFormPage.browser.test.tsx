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
 * Editing a saved connection keeps its stored secret masked. The server returns secrets as
 * `*********`; the form must show that value in a password input. One connector per shape the
 * form reads a stored secret from: an `authType` oneOf, a flat field the form folds into a
 * synthesized `authType`, a top-level field, a non-database service, and a oneOf whose
 * branches share a top-level key (Datalake's Azure/GCS/S3 `securityConfig`).
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  ConfigType,
  IngestionPipeline,
  PipelineType,
} from '../../generated/entity/services/ingestionPipelines/ingestionPipeline';
import { serveEntity } from '../../test/browser/fixtures/entityPage';
import {
  makeDashboardService,
  makeDatabaseService,
  makeMessagingService,
} from '../../test/browser/fixtures/services';
import { EMPTY_LIST, worker } from '../../test/browser/msw';
import { networkIdle } from '../../test/browser/network';
import { currentUrl, renderApp } from '../../test/browser/renderWithApp';
import {
  closeToastsAfterEach,
  renderWithToasts,
} from '../../test/browser/session';
import { scaled, suiteTimeout } from '../../test/browser/timeouts';

// What the server returns for a stored secret to every non-bot user.
const MASKED = '*********';

interface ConnectorCase {
  serviceType: string;
  category: 'databaseServices' | 'dashboardServices' | 'messagingServices';
  service: { id: string; name: string };
  secretFieldId: string;
  config: Record<string, unknown>;
}

const CONNECTORS: ConnectorCase[] = [
  {
    serviceType: 'Redshift',
    category: 'databaseServices',
    service: makeDatabaseService(),
    secretFieldId: 'root/authType/password',
    config: {
      type: 'Redshift',
      username: 'pw_user',
      hostPort: 'pw-redshift.example.com:5439',
      database: 'dev',
      authType: { password: MASKED },
    },
  },
  {
    serviceType: 'Snowflake',
    category: 'databaseServices',
    service: makeDatabaseService(),
    // Stored flat, but the form synthesizes an `authType` oneOf for the Password / Key pair tabs.
    secretFieldId: 'root/authType/password',
    config: {
      type: 'Snowflake',
      username: 'pw_user',
      account: 'pw-account',
      warehouse: 'COMPUTE_WH',
      password: MASKED,
    },
  },
  {
    serviceType: 'Datalake',
    category: 'databaseServices',
    service: makeDatabaseService(),
    secretFieldId: 'root/configSource/securityConfig/awsSecretAccessKey',
    config: {
      type: 'Datalake',
      configSource: {
        securityConfig: {
          awsAccessKeyId: 'pw-access-key-id',
          awsSecretAccessKey: MASKED,
          awsRegion: 'us-east-1',
        },
      },
    },
  },
  {
    serviceType: 'Tableau',
    category: 'dashboardServices',
    service: makeDashboardService(),
    secretFieldId: 'root/authType/password',
    config: {
      type: 'Tableau',
      hostPort: 'http://localhost:8080',
      authType: { username: 'pw_user', password: MASKED },
    },
  },
  {
    serviceType: 'Kafka',
    category: 'messagingServices',
    service: makeMessagingService(),
    secretFieldId: 'root/saslPassword',
    config: {
      type: 'Kafka',
      bootstrapServers: 'localhost:9092',
      saslUsername: 'pw_user',
      saslPassword: MASKED,
    },
  },
];

const secretInput = (id: string) =>
  document.getElementById(id) as HTMLInputElement | null;

describe('Edit connection form secret masking', () => {
  test.each(CONNECTORS)(
    '$serviceType: the stored secret stays masked',
    async ({ serviceType, category, service, secretFieldId, config }) => {
      serveEntity(`services/${category}`, {
        ...service,
        serviceType,
        connection: { config },
      });

      await renderApp(
        `/service/${category}/${service.name}/connection/edit-connection`
      );

      await expect
        .poll(() => secretInput(secretFieldId)?.value, {
          timeout: scaled(60_000),
        })
        .toBe(MASKED);

      expect(secretInput(secretFieldId)?.type).toBe('password');
      await expect
        .element(page.getByTestId('test-connection-btn'))
        .toBeVisible();
    }
  );
});

/**
 * Saving filters on the second step writes them to the connection; only the pipelines the user
 * opts in and picks get them too, each filter written whole
 * (ADR:2026-12-16-connection-filters-reach-pipelines-only-by-opt-in).
 */
describe(
  'Edit connection: applying filters to pipelines',
  suiteTimeout(180_000),
  () => {
    closeToastsAfterEach();

    const SERVICE = makeDatabaseService();
    const SERVICE_URL = `/service/databaseServices/${SERVICE.name}`;
    const EMPTY_FILTER = { includes: [], excludes: [] };

    const pipeline = (n: number, name: string): IngestionPipeline => ({
      id: `5e6f7a8b-0000-4000-8000-${String(n).padStart(12, '0')}`,
      name,
      displayName: name,
      fullyQualifiedName: `${SERVICE.name}.${name}`,
      pipelineType: PipelineType.Metadata,
      sourceConfig: {
        config: {
          type: ConfigType.DatabaseMetadata,
          tableFilterPattern: EMPTY_FILTER,
        },
      },
      airflowConfig: {},
      enabled: true,
      deployed: false,
    });

    const ORDERS = pipeline(1, 'metadata_orders');
    const FINANCE = pipeline(2, 'metadata_finance');

    /** The stored service, its two pipelines, and the service page Save returns to. */
    const serve = ({ failPipelinePatch = false } = {}) => {
      const pipelinePatches: { id: string; ops: unknown[] }[] = [];
      worker.use(
        http.get('/api/v1/services/ingestionPipelines', () =>
          HttpResponse.json({ data: [ORDERS, FINANCE], paging: { total: 2 } })
        ),
        http.patch(
          '/api/v1/services/ingestionPipelines/:id',
          async ({ params, request }) => {
            pipelinePatches.push({
              id: String(params.id),
              ops: (await request.json()) as unknown[],
            });

            return failPipelinePatch
              ? HttpResponse.json(
                  { code: 500, message: 'runner unavailable' },
                  { status: 500 }
                )
              : HttpResponse.json(params.id === ORDERS.id ? ORDERS : FINANCE);
          }
        ),
        http.get('/api/v1/services/ingestionPipelines/status', () =>
          HttpResponse.json({ code: 200, platform: 'airflow' })
        ),
        http.get('/api/v1/databases', () => HttpResponse.json(EMPTY_LIST)),
        http.get(
          '/api/v1/analytics/dataInsights/system/charts/listChartData',
          () => HttpResponse.json({})
        ),
        http.get('/api/v1/search/query', () =>
          HttpResponse.json({
            hits: { total: { value: 0 }, hits: [] },
            aggregations: {},
          })
        )
      );

      const service = serveEntity('services/databaseServices', {
        ...SERVICE,
        connection: {
          config: {
            type: 'Mysql',
            scheme: 'mysql+pymysql',
            username: 'pw_user',
            hostPort: 'mysql:3306',
            authType: { password: MASKED },
            tableFilterPattern: EMPTY_FILTER,
          },
        },
      });

      return { service, pipelinePatches };
    };

    const optIn = () =>
      page.getByRole('checkbox', {
        name: /Apply Filters to Ingestion Pipelines/,
      });

    const pipelineOption = (name: string) =>
      page.getByRole('checkbox', { name: new RegExp(`^${name}`) });

    // The checkbox input is visually hidden; a user clicks its label.
    const tickOptIn = () =>
      userEvent.click(page.getByTestId('apply-filters-to-pipelines-checkbox'));

    const tickPipeline = (name: string) =>
      userEvent.click(page.getByTestId(`apply-filters-pipeline-${name}`));

    /** Opens the form, moves to the filters step and adds the table exclude `tmp_`. */
    const excludeTmpTables = async () => {
      await renderWithToasts(`${SERVICE_URL}/connection/edit-connection`);

      // The connection form is ready once it shows the stored host.
      await expect
        .poll(() => secretInput('root/hostPort')?.value, {
          timeout: scaled(60_000),
        })
        .toBe('mysql:3306');

      await userEvent.click(page.getByTestId('next-button'));

      const tables = page.getByTestId('filter-section-tableFilterPattern');

      await expect
        .element(tables, { timeout: scaled(30_000) })
        .toBeInTheDocument();

      await userEvent.click(tables.getByText('Tables', { exact: true }));
      await userEvent.fill(
        tables.getByTestId('exclude-filter-input').getByRole('textbox'),
        'tmp_'
      );
      await userEvent.click(tables.getByTestId('exclude-add-button'));
    };

    const save = async () => {
      await userEvent.click(page.getByTestId('next-button'));

      await expect.poll(currentUrl).not.toMatch(/edit-connection/);

      await networkIdle();
    };

    test('leaves every pipeline alone unless the user opts in', async () => {
      const { service, pipelinePatches } = serve();
      await excludeTmpTables();

      await expect.element(optIn()).not.toBeChecked();
      await expect.element(pipelineOption(ORDERS.name)).not.toBeInTheDocument();

      await save();

      expect(service.patches).toHaveLength(1);
      expect(pipelinePatches).toHaveLength(0);
    });

    test('writes the whole filter to the picked pipeline only', async () => {
      const { service, pipelinePatches } = serve();
      await excludeTmpTables();

      await tickOptIn();

      await expect.element(pipelineOption(ORDERS.name)).not.toBeChecked();
      await expect.element(pipelineOption(FINANCE.name)).not.toBeChecked();

      await tickPipeline(ORDERS.name);

      await save();

      const savedConfig = service.current().connection?.config as Record<
        string,
        unknown
      >;

      expect(savedConfig.tableFilterPattern).toEqual({
        includes: [],
        excludes: ['^tmp_'],
      });
      expect(pipelinePatches.map(({ id }) => id)).toEqual([ORDERS.id]);

      const [{ ops }] = pipelinePatches;

      // The databases filter is left empty on the form, so it never overwrites the pipeline's.
      expect(ops).not.toContainEqual(
        expect.objectContaining({
          path: '/sourceConfig/config/databaseFilterPattern',
        })
      );
      // Every filter the connection sets is written whole, as an `add` of that field.
      expect(ops).toContainEqual({
        op: 'add',
        path: '/sourceConfig/config/tableFilterPattern',
        value: savedConfig.tableFilterPattern,
      });

      ops.forEach((op) => {
        const field =
          String((op as { path: string }).path)
            .split('/')
            .pop() ?? '';

        expect(op).toEqual({
          op: 'add',
          path: `/sourceConfig/config/${field}`,
          value: savedConfig[field],
        });
        expect(field).toMatch(/FilterPattern$/);
      });
    });

    test('reports a pipeline that could not be updated and still leaves the form', async () => {
      const { service, pipelinePatches } = serve({ failPipelinePatch: true });
      await excludeTmpTables();

      await tickOptIn();
      await tickPipeline(ORDERS.name);
      await save();

      expect(service.patches).toHaveLength(1);
      expect(pipelinePatches).toHaveLength(1);
      await expect
        .element(page.getByText('runner unavailable').first())
        .toBeVisible();
    });
  }
);
