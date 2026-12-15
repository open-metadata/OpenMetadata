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
 * playwright/e2e/Features/Dashboards.spec.ts, beyond the Dashboards tab's
 * paging (ServiceDashboards.browser.test.tsx): a soft-deleted dashboard's
 * charts show only with Deleted on, and after a restore only with it off; a
 * tag on a flat data model column leaves no expand icon on its row; a data
 * model under a service whose name has dots is listed on the service's Data
 * Models tab and opens. Real pages; only the network is mocked. That deleting
 * a dashboard deletes its charts, and restoring it restores them, is
 * DashboardResourceIT's job.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { Chart } from '../../../generated/entity/data/chart';
import {
  DashboardDataModel,
  DataType as DataModelColumnType,
} from '../../../generated/entity/data/dashboardDataModel';
import {
  entityConfig,
  EntityLike,
  header,
  mountEntityPage,
  servePickers,
  toggleTag,
} from '../entity-matrix/entityMatrix';
import { makeDashboard, makeDashboardDataModel } from '../fixtures/dataAssets';
import { uid } from '../fixtures/entities';
import { serveEntity } from '../fixtures/entityPage';
import { ADMIN, servePersona } from '../fixtures/personas';
import { PERSONAL_DATA_PERSONAL } from '../fixtures/tags';
import { EMPTY_LIST, worker } from '../msw';
import { networkIdle } from '../network';
import { currentUrl, renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';

const DASHBOARD = entityConfig('Dashboard');
const DATA_MODEL = entityConfig('DashboardDataModel');

const CHART: Chart = {
  id: uid('chart', 1),
  name: 'pw_chart',
  displayName: 'PW Chart',
  fullyQualifiedName: 'pw_dashboard_service.pw_chart',
  service: makeDashboard().service,
  tags: [],
  deleted: false,
};

/**
 * `GET /charts/{id}` as the server answers it: `include=deleted` finds only a
 * deleted chart, `include=non-deleted` only a live one, and a miss is a 404
 * the charts table drops. Returns a switch for the chart's deleted state.
 */
const serveChart = () => {
  let deleted = false;
  worker.use(
    http.get('/api/v1/charts/:id', ({ request }) => {
      const include = new URL(request.url).searchParams.get('include');
      const found = include === 'all' || (include === 'deleted') === deleted;

      return found
        ? HttpResponse.json({ ...CHART, deleted })
        : HttpResponse.json({ code: 404 }, { status: 404 });
    })
  );

  return (next: boolean) => {
    deleted = next;
  };
};

const chartsTable = () => page.getByTestId('charts-table');
const chartRow = () => chartsTable().getByText(CHART.displayName ?? '');
const noCharts = () => chartsTable().getByTestId('no-data-placeholder');
const manageMenu = () => page.getByTestId('manage-dropdown-list-container');

describe(
  'Dashboard charts and the Deleted toggle',
  suiteTimeout(120_000),
  () => {
    test('a deleted dashboard shows its deleted charts only with Deleted on, and a restored one only with it off', async () => {
      const setChartDeleted = serveChart();
      const config = {
        ...DASHBOARD,
        make: () => ({
          ...makeDashboard(),
          charts: [{ id: CHART.id, type: 'chart', name: CHART.name }],
        }),
      };
      const entity = await mountEntityPage(config, ADMIN);
      // A browser reload keeps the URL, and with it the Deleted filter the
      // charts table writes there; remount at the current URL, as it would.
      const reload = () => {
        config.url = currentUrl();

        return entity.reload();
      };

      await expect.element(chartRow()).toBeVisible();

      await userEvent.click(page.getByTestId('manage-button'));
      await userEvent.click(manageMenu().getByTestId('delete-button'));
      const deleteModal = page.getByTestId('delete-modal');

      await expect.element(deleteModal).toBeVisible();

      await userEvent.click(deleteModal.getByTestId('confirm-button'));

      await expect
        .poll(() => entity.server.deletes)
        .toEqual(['?hardDelete=false&recursive=true']);

      // The server soft-deletes the chart with its dashboard.
      setChartDeleted(true);
      await reload();

      await expect
        .element(page.getByTestId('deleted-badge'))
        .toHaveTextContent('Deleted');
      await expect.element(noCharts()).toBeVisible();

      await userEvent.click(page.getByTestId('show-deleted'));

      await expect.element(chartRow()).toBeVisible();
      await expect.element(noCharts()).not.toBeInTheDocument();

      await userEvent.click(page.getByTestId('manage-button'));
      await userEvent.click(manageMenu().getByTestId('restore-button'));
      await userEvent.click(page.getByRole('button', { name: 'Restore' }));

      await expect.poll(() => entity.server.current().deleted).toBe(false);

      // And restores it with its dashboard.
      setChartDeleted(false);
      await reload();

      await expect.element(noCharts()).toBeVisible();

      await userEvent.click(page.getByTestId('show-deleted'));

      await expect.element(chartRow()).toBeVisible();
    });
  }
);

const NESTED_FQN = 'pw_dashboard_service.model.pw_data_model.revenue';
const FLAT_FQN =
  'pw_dashboard_service.model.pw_data_model.revenue_metrics_0001';

const NESTED_MODEL = (): DashboardDataModel => ({
  ...makeDashboardDataModel(),
  columns: [
    {
      name: 'revenue',
      dataType: DataModelColumnType.Struct,
      fullyQualifiedName: NESTED_FQN,
      tags: [],
      children: [
        {
          name: 'amount',
          dataType: DataModelColumnType.Int,
          fullyQualifiedName: `${NESTED_FQN}.amount`,
          tags: [],
          children: [],
        },
      ],
    },
    {
      name: 'revenue_metrics_0001',
      dataType: DataModelColumnType.Int,
      fullyQualifiedName: FLAT_FQN,
      tags: [],
      // The server sends every column a children list, empty on a leaf: the
      // page must not read an empty one as something to expand (#22790).
      children: [],
    },
  ],
});

const row = (fqn: string) => page.getByCSS(`[data-row-key="${fqn}"]`);

describe('Data model columns', suiteTimeout(120_000), () => {
  test('tagging a flat column leaves no expand icon on its row; the nested column keeps its own', async () => {
    const tag = PERSONAL_DATA_PERSONAL.fullyQualifiedName ?? '';
    const entity = await mountEntityPage(
      { ...DATA_MODEL, make: NESTED_MODEL },
      ADMIN
    );

    await expect.element(row(FLAT_FQN)).toBeVisible();
    await expect
      .element(row(NESTED_FQN).getByTestId('expand-icon'))
      .toBeVisible();

    await toggleTag(row(FLAT_FQN), tag, true);

    await expect
      .poll(() =>
        (entity.server.current() as DashboardDataModel).columns
          .find((column) => column.fullyQualifiedName === FLAT_FQN)
          ?.tags?.map((label) => label.tagFQN)
      )
      .toEqual([tag]);
    await expect.element(row(FLAT_FQN).getByTestId(`tag-${tag}`)).toBeVisible();

    // Let the PATCH response's re-render land before reading the row.
    await networkIdle();

    expect(row(FLAT_FQN).getByTestId('expand-icon').query()).toBeNull();
    await expect
      .element(row(NESTED_FQN).getByTestId('expand-icon'))
      .toBeVisible();
  });
});

const DOTTED_SERVICE_NAME = 'pw.dashboard.service';
const DOTTED_SERVICE_FQN = `"${DOTTED_SERVICE_NAME}"`;
const DOTTED_MODEL: DashboardDataModel = {
  ...makeDashboardDataModel(),
  name: 'pw-data-model',
  displayName: 'pw-data-model',
  fullyQualifiedName: `${DOTTED_SERVICE_FQN}.model.pw-data-model`,
  service: {
    id: uid('dashboard-service', 1),
    type: 'dashboardService',
    name: DOTTED_SERVICE_NAME,
    fullyQualifiedName: DOTTED_SERVICE_FQN,
  },
};

describe(
  'Data model under a service whose name has dots',
  suiteTimeout(120_000),
  () => {
    test('the Data Models tab lists it by the dotted service name and its link opens it', async () => {
      const listed: URL[] = [];
      servePersona(ADMIN);
      servePickers();
      serveEntity('services/dashboardServices', {
        id: uid('dashboard-service', 1),
        name: DOTTED_SERVICE_NAME,
        fullyQualifiedName: DOTTED_SERVICE_FQN,
        serviceType: 'PowerBI',
      });
      DATA_MODEL.serveExtras(
        serveEntity<EntityLike>('dashboard/datamodels', DOTTED_MODEL)
      );
      worker.use(
        http.get('/api/v1/dashboards', () => HttpResponse.json(EMPTY_LIST)),
        http.get('/api/v1/dashboard/datamodels', ({ request }) => {
          listed.push(new URL(request.url));

          return HttpResponse.json({
            data: [DOTTED_MODEL],
            paging: { total: 1 },
          });
        }),
        http.get(
          '/api/v1/analytics/dataInsights/system/charts/listChartData',
          () => HttpResponse.json({})
        )
      );
      await renderApp(
        `/service/dashboardServices/${encodeURIComponent(
          DOTTED_SERVICE_NAME
        )}/data-model`
      );

      const link = page.getByTestId(`data-model-${DOTTED_MODEL.name}`);

      await expect
        .element(link, { timeout: scaled(60_000) })
        .toHaveTextContent(DOTTED_MODEL.name);

      await networkIdle();

      // The tab lists by the service as its URL names it, dots and all.
      expect(
        new Set(listed.map((url) => url.searchParams.get('service')))
      ).toEqual(new Set([DOTTED_SERVICE_NAME]));

      await userEvent.click(link);

      await expect
        .poll(currentUrl)
        .toContain(
          `/dashboardDataModel/${encodeURIComponent(
            DOTTED_MODEL.fullyQualifiedName ?? ''
          )}`
        );
      await expect
        .element(page.getByTestId('entity-header-name'), {
          timeout: scaled(60_000),
        })
        .toHaveTextContent(DOTTED_MODEL.name);
      await expect.element(header()).toBeVisible();
    });
  }
);
