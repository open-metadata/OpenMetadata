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
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { EntityType } from '../../../enums/entity.enum';
import { worker } from '../../../test/browser/msw';
import { renderWithApp } from '../../../test/browser/renderWithApp';
import { scaled } from '../../../test/browser/timeouts';
import EntityPopOverCard from './EntityPopOverCard';

const DAY = 24 * 60 * 60 * 1000;
const OWNER = {
  id: '7b2f0c2e-4b0e-4c55-9a51-1f0a8c2f0101',
  type: 'user',
  name: 'aaron',
  displayName: 'Aaron Johnson',
};
const ref = (index: number, type = 'entity', displayName?: string) => ({
  id: `7b2f0c2e-4b0e-4c55-9a51-${String(index).padStart(12, '0')}`,
  type,
  name: `ref_${index}`,
  fullyQualifiedName: `ref_${index}`,
  displayName,
});
const refs = (count: number) =>
  Array.from({ length: count }, (_, index) => ref(index + 1));
const relativeDays = (days: number) =>
  new Intl.RelativeTimeFormat(undefined, {
    numeric: 'auto',
    style: 'short',
  }).format(days, 'day');

interface Case {
  type: string;
  /** The GET-by-name route the card should call. */
  route: string;
  fqn: string;
  fields: string;
  entity: Record<string, unknown>;
  /** Text each slot should contain, by `context-card-*` test id. */
  shows: Record<string, string[]>;
  /** Where each linked chip leads, by its name. */
  links?: Record<string, string>;
}

const FULL: Case[] = [
  {
    type: EntityType.TOPIC,
    route: '/api/v1/topics/name/:fqn',
    fqn: 'sample_kafka.customer_events',
    fields: 'owners,tags',
    entity: { partitions: 12, retentionTime: 7 * DAY, replicationFactor: 3 },
    shows: { pills: ['Partitions:12', 'Retention:7d', 'Replicas:3'] },
  },
  {
    type: EntityType.DASHBOARD,
    route: '/api/v1/dashboards/name/:fqn',
    fqn: 'looker.sales_overview',
    fields: 'owners,tags,charts,dataModels',
    entity: { charts: refs(8), dataModels: refs(2) },
    shows: { pills: ['Charts:8', 'Data Models:2'] },
  },
  {
    type: EntityType.CHART,
    route: '/api/v1/charts/name/:fqn',
    fqn: 'looker.revenue_by_region',
    fields: 'owners,tags,dashboards',
    entity: { dashboards: refs(3) },
    shows: { pills: ['Dashboards:3'] },
  },
  {
    type: EntityType.DASHBOARD_DATA_MODEL,
    route: '/api/v1/dashboard/datamodels/name/:fqn',
    fqn: 'looker.model.orders_model',
    fields: 'owners,tags',
    entity: {
      columns: Array.from({ length: 18 }, (_, i) => ({
        name: `c${i}`,
        dataType: 'INT',
      })),
    },
    shows: { pills: ['Columns:18'] },
  },
  {
    type: EntityType.PIPELINE,
    route: '/api/v1/pipelines/name/:fqn',
    fqn: 'sample_airflow.customer_profiles',
    fields: 'owners,tags,tasks,pipelineStatus,scheduleInterval',
    entity: {
      scheduleInterval: '0 6 * * *',
      state: 'Active',
      tasks: refs(5),
      pipelineStatus: {
        executionStatus: 'Successful',
        timestamp: Date.now() - 2 * 60 * 60 * 1000,
      },
    },
    shows: {
      status: ['Last run succeeded'],
      pills: ['Schedule:At 06:00 AM', 'State:Active', 'Tasks:5'],
    },
  },
  {
    type: EntityType.MLMODEL,
    route: '/api/v1/mlmodels/name/:fqn',
    fqn: 'mlflow.churn_predictor',
    fields: 'owners,tags',
    entity: {
      algorithm: 'XGBoost',
      target: 'churned',
      mlFeatures: refs(24),
      mlStore: { storage: 's3://ml/churn' },
    },
    shows: {
      pills: ['Target:churned', 'Features:24'],
      'row-ml-store': ['s3://ml/churn'],
    },
  },
  {
    type: EntityType.CONTAINER,
    route: '/api/v1/containers/name/:fqn',
    fqn: 's3_datalake.raw_events',
    fields: 'owners,tags',
    entity: {
      service: ref(90, 'storageService'),
      numberOfObjects: 48_100,
      size: 1024 * 1024,
      prefix: 's3://lake/raw/events/',
    },
    shows: {
      pills: ['Objects:48.1K', 'Size:1.00 MB'],
      'row-prefix': ['s3://lake/raw/events/'],
    },
  },
  {
    type: EntityType.SEARCH_INDEX,
    route: '/api/v1/searchIndexes/name/:fqn',
    fqn: 'elasticsearch.customer_search',
    fields: 'owners,tags',
    entity: { fields: refs(36) },
    shows: { pills: ['Fields:36'] },
  },
  {
    type: EntityType.STORED_PROCEDURE,
    route: '/api/v1/storedProcedures/name/:fqn',
    fqn: 'svc.ecommerce_db.shopify.refresh_dim_address',
    fields: 'owners,tags',
    entity: {},
    shows: { path: ['svc', 'ecommerce_db', 'shopify'] },
  },
  {
    type: EntityType.API_COLLECTION,
    route: '/api/v1/apiCollections/name/:fqn',
    fqn: 'orders_service.orders',
    fields: 'owners,tags,apiEndpoints',
    entity: {
      endpointURL: 'https://api.example.com/orders',
      apiEndpoints: refs(14),
    },
    shows: {
      pills: ['Endpoints:14', 'Base URL:https://api.example.com/orders'],
    },
  },
  {
    type: EntityType.API_ENDPOINT,
    route: '/api/v1/apiEndpoints/name/:fqn',
    fqn: 'orders_service.orders.getOrder',
    fields: 'owners,tags',
    entity: {
      requestMethod: 'GET',
      endpointURL: 'https://api.example.com/orders/%7Bid%7D',
      requestSchema: { schemaFields: refs(2) },
      responseSchema: { schemaFields: refs(17) },
    },
    shows: {
      visual: ['GET', '/orders/{id}'],
      pills: ['Request fields:2', 'Response fields:17'],
    },
  },
  {
    type: EntityType.METRIC,
    route: '/api/v1/metrics/name/:fqn',
    fqn: 'average_order_value',
    fields: 'owners,tags,relatedMetrics',
    entity: {
      unitOfMeasurement: 'DOLLARS',
      granularity: 'MONTH',
      metricExpression: { language: 'SQL', code: 'SELECT 1' },
      relatedMetrics: [ref(40, 'metric', 'Revenue')],
    },
    shows: {
      pills: ['Unit:Dollars', 'Granularity:Month', 'Expression:SQL'],
      'row-related-metrics': ['Revenue'],
    },
    links: { Revenue: '/metric/ref_40' },
  },
  {
    type: EntityType.QUERY,
    route: '/api/v1/queries/name/:fqn',
    fqn: 'snowflake_prod.top_customers',
    fields: 'owners,tags',
    entity: {
      query: 'SELECT customer_id, SUM(total)\nFROM orders\nGROUP BY 1',
      duration: 2400,
      queryDate: Date.now() - DAY,
    },
    shows: {
      code: ['SELECT customer_id, SUM(total) FROM orders GROUP BY 1'],
      pills: ['Duration:2.4s', `Ran:${relativeDays(-1)}`],
    },
  },
  {
    type: EntityType.DIRECTORY,
    route: '/api/v1/drives/directories/name/:fqn',
    fqn: 'google_drive.finance_reports',
    fields: 'owners,tags,numberOfFiles,numberOfSubDirectories,totalSize',
    entity: {
      service: ref(91, 'driveService'),
      numberOfFiles: 124,
      numberOfSubDirectories: 8,
      totalSize: 1024 * 1024 * 1024,
    },
    shows: { pills: ['Files:124', 'Folders:8', 'Total:1.00 GB'] },
  },
  {
    type: EntityType.FILE,
    route: '/api/v1/drives/files/name/:fqn',
    fqn: 'google_drive.finance_reports.q3_forecast',
    fields: 'owners,tags',
    entity: {
      service: ref(91, 'driveService'),
      size: 2 * 1024 * 1024,
      modifiedTime: Date.now() - 3 * DAY,
      lastModifiedBy: { ...OWNER, id: ref(50).id, displayName: 'Laura Gómez' },
    },
    shows: {
      pills: ['Size:2.00 MB', `Modified:${relativeDays(-3)}`],
      'row-modified-by': ['Laura Gómez'],
    },
  },
  {
    type: EntityType.SPREADSHEET,
    route: '/api/v1/drives/spreadsheets/name/:fqn',
    fqn: 'google_drive.finance_reports.budget_2026',
    fields: 'owners,tags,worksheets,modifiedTime',
    entity: { service: ref(91, 'driveService'), worksheets: refs(6) },
    shows: { pills: ['Worksheets:6'] },
  },
  {
    type: EntityType.WORKSHEET,
    route: '/api/v1/drives/worksheets/name/:fqn',
    fqn: 'google_drive.finance_reports.budget_2026.q1_actuals',
    fields: 'owners,tags,rowCount',
    entity: {
      service: ref(91, 'driveService'),
      spreadsheet: ref(92, 'spreadsheet'),
      rowCount: 1240,
      columnCount: 18,
    },
    shows: { pills: ['Rows:1.2K', 'Columns:18'] },
  },
];

/** Serves one entity on its route, recording the fields each request asked for. */
const serve = (route: string, entity: Record<string, unknown>) => {
  const fields: string[] = [];

  worker.use(
    http.get(route, ({ request }) => {
      fields.push(new URL(request.url).searchParams.get('fields') ?? '');

      return HttpResponse.json(entity);
    })
  );

  return fields;
};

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

const nameOf = (fqn: string) => fqn.split('.').pop() ?? fqn;

describe('data asset hover cards', () => {
  test.each(FULL)(
    '$type: a full entity shows its facts and rows, and asks for $fields',
    async ({ type, route, fqn, fields, entity, shows, links = {} }) => {
      const requested = serve(route, {
        id: '7b2f0c2e-4b0e-4c55-9a51-1f0a8c2f0000',
        name: nameOf(fqn),
        fullyQualifiedName: fqn,
        owners: [OWNER],
        ...entity,
      });
      await openCard(type, fqn);

      await expect
        .element(page.getByTestId('context-card-row-owners'))
        .toHaveTextContent('Aaron Johnson');

      for (const [slot, texts] of Object.entries(shows)) {
        for (const text of texts) {
          await expect
            .element(page.getByTestId(`context-card-${slot}`))
            .toHaveTextContent(text);
        }
      }

      for (const [name, href] of Object.entries(links)) {
        await expect
          .element(page.getByRole('link', { name }))
          .toHaveAttribute('href', href);
      }

      expect(requested).toEqual([fields]);
    }
  );

  test.each(FULL)(
    '$type: a sparse entity shows its name, no facts and an empty Owner row',
    async ({ type, route, fqn }) => {
      const requested = serve(route, {
        id: '7b2f0c2e-4b0e-4c55-9a51-1f0a8c2f0000',
        name: nameOf(fqn),
        fullyQualifiedName: fqn,
        ...(type === EntityType.QUERY ? { query: '' } : {}),
      });
      await openCard(type, fqn);

      await expect
        .element(page.getByTestId('context-card-row-owners'))
        .toHaveTextContent('--');
      await expect
        .element(page.getByTestId('context-card-title'))
        .toHaveTextContent(nameOf(fqn));

      expect(page.getByTestId('context-card-pills').query()).toBeNull();
      expect(page.getByTestId('context-card-status').query()).toBeNull();
      expect(page.getByTestId('context-card-code').query()).toBeNull();
      expect(page.getByTestId('context-card-visual').query()).toBeNull();
      expect(requested).toHaveLength(1);
    }
  );

  test('a pipeline that last failed shows a red status line, not a success', async () => {
    serve('/api/v1/pipelines/name/:fqn', {
      id: '7b2f0c2e-4b0e-4c55-9a51-1f0a8c2f0000',
      name: 'customer_profiles',
      pipelineStatus: { executionStatus: 'Failed', timestamp: Date.now() },
    });
    await openCard(EntityType.PIPELINE, 'sample_airflow.customer_profiles');

    await expect
      .element(page.getByTestId('context-card-status'))
      .toHaveTextContent('Last run failed');
    await expect
      .element(page.getByTestId('context-card-status-dot'))
      .toHaveAttribute('data-status', 'error');
  });

  test('a query card offers no View more: a query has no page of its own', async () => {
    serve('/api/v1/queries/name/:fqn', {
      id: '7b2f0c2e-4b0e-4c55-9a51-1f0a8c2f0000',
      name: 'top_customers',
      description: 'A long description. '.repeat(20),
      query: 'SELECT 1',
    });
    await openCard(EntityType.QUERY, 'snowflake_prod.top_customers');

    await expect
      .element(page.getByTestId('context-card-description'))
      .toBeVisible();

    expect(page.getByTestId('context-card-view-more').query()).toBeNull();
  });
});
