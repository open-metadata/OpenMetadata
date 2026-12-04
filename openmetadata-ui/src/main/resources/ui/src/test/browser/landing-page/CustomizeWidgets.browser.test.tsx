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
 * playwright/e2e/Flow/CustomizeWidgets.spec.ts: each landing-page card names
 * itself, links out from its footer, shows what it read, and can be taken out
 * of the persona's layout and put back. Real page and editor; only the network
 * is mocked, and the persona's document is kept in memory.
 */
import { http, HttpResponse } from 'msw';
import { Route, Routes } from 'react-router-dom';
import { afterEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { ActivityEventType } from '../../../generated/entity/activity/activityEvent';
import { TestCaseStatus } from '../../../generated/tests/testCase';
import MyDataPage from '../../../pages/MyDataPage/MyDataPage.component';
import {
  PERSONA_USER,
  saveLayout,
  serveDocStore,
  switchToPersonaUser,
} from '../customize-page/customizePage';
import { closeToasts } from '../session';
import { uid } from '../fixtures/entities';
import { searchPage } from '../fixtures/paging';
import { worker } from '../msw';
import { currentUrl } from '../renderWithApp';
import { suiteTimeout } from '../timeouts';
import {
  addWidget,
  CHARTS_PATH,
  DAY_MS,
  openLandingPage,
  openLandingPageEditor,
  pickFilter,
  removeWidget,
  serveLandingPage,
  serveWidgetCatalog,
  widgetCell,
  windowDays,
} from './landingPage';

const USER = PERSONA_USER;

/**
 * Only the home page is routed: a footer link's destination is another page,
 * not under test here, so it lands on an empty route the test can see.
 */
const HOME_ONLY = (
  <Routes>
    <Route element={<MyDataPage />} path="/my-data" />
    <Route element={<output data-testid="left-home" />} path="*" />
  </Routes>
);

const openHome = () => openLandingPage(USER, { router: HOME_ONLY });

const footerAction = (key: string) =>
  widgetCell(key).getByCSS('[data-testid^="topic-action-"]');

const TABLE = {
  id: uid('7ab1e000', 1),
  type: 'table',
  name: 'orders',
  fullyQualifiedName: 'svc.db.schema.orders',
};

const DOMAINS = [
  { id: uid('d0ma1000', 1), name: 'Finance', fullyQualifiedName: 'Finance' },
  {
    id: uid('d0ma1000', 2),
    name: 'Marketing',
    fullyQualifiedName: 'Marketing',
  },
].map((domain) => ({
  ...domain,
  displayName: domain.name,
  entityType: 'domain',
}));

// Most assets first is Zeta, Mid, Alpha; alphabetical is the reverse.
const DATA_PRODUCTS = [
  ['Zeta Product', 9],
  ['Alpha Product', 2],
  ['Mid Product', 5],
].map(([name, assets], i) => ({
  id: uid('da7a9000', i + 1),
  name: String(name),
  displayName: String(name),
  fullyQualifiedName: String(name),
  entityType: 'dataProduct',
  domains: [{ ...DOMAINS[0], type: 'domain' }],
  assets: Number(assets),
}));

const serveDomainsAndProducts = () =>
  worker.use(
    http.get('/api/v1/search/query', ({ request }) => {
      const url = new URL(request.url);
      const index = url.searchParams.get('index');
      const docs = { domain: DOMAINS, dataProduct: DATA_PRODUCTS }[index ?? ''];

      return docs ? HttpResponse.json(searchPage(docs, url)) : undefined;
    }),
    http.get('/api/v1/domains/assets/counts', () =>
      HttpResponse.json({ Finance: 3, Marketing: 1 })
    ),
    http.get('/api/v1/dataProducts/assets/counts', () =>
      HttpResponse.json(
        Object.fromEntries(
          DATA_PRODUCTS.map((p) => [p.fullyQualifiedName, p.assets])
        )
      )
    )
  );

const ACTIVITY_EVENT = {
  id: uid('ac71e000', 1),
  eventType: ActivityEventType.DescriptionUpdated,
  entity: TABLE,
  about: `<#E::table::${TABLE.fullyQualifiedName}>`,
  actor: { id: uid('05e70000', 2), type: 'user', name: 'jane' },
  summary: 'Customize widgets activity',
  timestamp: Date.now() - 60_000,
};

const KPI = {
  id: uid('c0ffee00', 1),
  name: 'owner_coverage',
  displayName: 'Widget Owner KPI',
  fullyQualifiedName: 'owner_coverage',
  startDate: Date.now() - 10 * DAY_MS,
  endDate: Date.now() + 20 * DAY_MS,
  targetValue: 60,
  metricType: 'PERCENTAGE',
  dataInsightChart: { id: uid('c4a27000', 1), type: 'dataInsightCustomChart' },
};

interface WidgetData {
  feeds: URL[];
  kpiLists: URL[];
  kpiResults: URL[];
}

/**
 * Something for each card to show, so each renders its body and footer
 * rather than its empty state: an event on the viewer's table, a KPI with two
 * days of results, assets in the totals chart, domains and data products.
 */
const serveWidgetData = (): WidgetData => {
  const data: WidgetData = { feeds: [], kpiLists: [], kpiResults: [] };
  serveDomainsAndProducts();
  worker.use(
    http.get('/api/v1/activity/my-feed', ({ request }) => {
      data.feeds.push(new URL(request.url));

      return HttpResponse.json({ data: [ACTIVITY_EVENT], paging: {} });
    }),
    http.get('/api/v1/kpi', ({ request }) => {
      data.kpiLists.push(new URL(request.url));

      return HttpResponse.json({ data: [KPI], paging: { total: 1 } });
    }),
    http.get('/api/v1/kpi/:fqn/kpiResult', ({ request }) => {
      data.kpiResults.push(new URL(request.url));

      return HttpResponse.json({
        results: [
          { day: Date.now() - DAY_MS, count: 40 },
          { day: Date.now(), count: 45 },
        ],
      });
    }),
    http.get(CHARTS_PATH, () =>
      HttpResponse.json({
        total_data_assets: {
          results: [
            { day: Date.now(), group: 'table', term: 'table', count: 7 },
          ],
        },
        percentage_of_data_asset_with_description: { results: [] },
      })
    )
  );

  return data;
};

describe('Landing page widgets', suiteTimeout(150_000), () => {
  afterEach(closeToasts);

  test.each([
    [
      'KnowledgePanel.ActivityFeed',
      'Team Activity',
      `/users/${USER.name}/activity_feed`,
    ],
    ['KnowledgePanel.KPI', 'Key Performance Indicators', '/data-insights/kpi'],
    ['KnowledgePanel.Domains', 'Domains', '/domain'],
    ['KnowledgePanel.DataProducts', 'Data Products', '/dataProduct'],
    ['KnowledgePanel.TotalAssets', 'Total Data Assets', '/explore'],
  ])('%s is titled and its footer links out', async (key, title, path) => {
    serveLandingPage(USER);
    serveWidgetData();
    await openHome();

    await expect.element(widgetCell(key)).toHaveTextContent(title);

    await userEvent.click(footerAction(key));

    await expect.element(page.getByTestId('left-home')).toBeInTheDocument();
    expect(currentUrl()).toContain(path);
  });

  test('Team Activity lists the activity on the viewer’s assets', async () => {
    serveLandingPage(USER);
    const { feeds } = serveWidgetData();
    await openHome();

    await expect
      .element(
        widgetCell('KnowledgePanel.ActivityFeed')
          .getByTestId('team-activity-rows')
          .getByText(TABLE.name)
      )
      .toBeVisible();
    expect(feeds[0]?.searchParams.get('days')).toBe('7');
  });

  test('KPI lists each KPI and re-reads its results over a new range', async () => {
    serveLandingPage(USER);
    const { kpiLists: lists, kpiResults: results } = serveWidgetData();
    await openHome();
    const card = widgetCell('KnowledgePanel.KPI');

    await expect
      .element(card.getByTestId(`kpi-${KPI.id}`))
      .toHaveTextContent(KPI.displayName);
    expect(lists[0]?.searchParams.get('fields')).toBe('dataInsightChart');
    expect(results[0]?.pathname).toBe(
      `/api/v1/kpi/${KPI.fullyQualifiedName}/kpiResult`
    );

    await pickFilter(card, 'kpi-window-filter', '90');

    await expect
      .poll(() =>
        results.some((url) => windowDays(url, 'startTs', 'endTs') === 90)
      )
      .toBe(true);
    await expect
      .element(card.getByTestId('kpi-window-filter'))
      .toHaveTextContent('Last 90 days');
    await expect.element(card.getByTestId(`kpi-${KPI.id}`)).toBeVisible();
  });

  test('Domains lists the domains it read', async () => {
    serveLandingPage(USER);
    serveDomainsAndProducts();
    await openHome();
    const card = widgetCell('KnowledgePanel.Domains');

    await expect.element(card.getByTestId('domain-rows')).toBeVisible();
    await expect
      .element(card.getByTestId(`domain-card-${DOMAINS[0].id}`))
      .toHaveTextContent('Finance');
  });

  test('Data Products sorts the rows it holds alphabetically', async () => {
    serveLandingPage(USER);
    serveDomainsAndProducts();
    await openHome();
    const card = widgetCell('KnowledgePanel.DataProducts');
    const names = () =>
      card
        .getByTestId('data-product-name')
        .elements()
        .map((el) => el.textContent);

    await expect
      .poll(names)
      .toEqual(['Zeta Product', 'Mid Product', 'Alpha Product']);

    await pickFilter(card, 'data-product-sort-filter', 'alphabetical');

    await expect
      .poll(names)
      .toEqual(['Alpha Product', 'Mid Product', 'Zeta Product']);
  });

  test('Data Quality scopes to my data, keeps the scope over a new range and opens a test', async () => {
    serveLandingPage(USER);
    const testCase = {
      id: uid('7e57ca5e', 1),
      name: 'orders_row_count',
      fullyQualifiedName: `${TABLE.fullyQualifiedName}.orders_row_count`,
      entityLink: `<#E::table::${TABLE.fullyQualifiedName}>`,
      entityFQN: TABLE.fullyQualifiedName,
      testDefinition: { id: uid('7e57def0', 1), type: 'testDefinition' },
      testCaseStatus: TestCaseStatus.Failed,
      testCaseResult: {
        timestamp: Date.now() - 60_000,
        testCaseStatus: TestCaseStatus.Failed,
        result: 'Failed (landing page widget fixture)',
      },
    };
    const failing: URL[] = [];
    worker.use(
      http.get('/api/v1/dataQuality/testCases/search/list', ({ request }) => {
        const url = new URL(request.url);
        const status = url.searchParams.get('testCaseStatus');
        const owner = url.searchParams.get('owner');
        if (status === TestCaseStatus.Failed) {
          failing.push(url);
        }
        // The one test is failing and owned by the viewer, so it answers
        // every query whose filters it meets, the "any test" count included.
        const data =
          (!status || status === TestCaseStatus.Failed) &&
          (!owner || owner === USER.name)
            ? [testCase]
            : [];

        return HttpResponse.json({ data, paging: { total: data.length } });
      }),
      // Per-table counts for the group headers: the one failure.
      http.get('/api/v1/dataQuality/testSuites/dataQualityReport', () =>
        HttpResponse.json({
          data: [
            {
              originEntityFQN: TABLE.fullyQualifiedName,
              'testCaseResult.testCaseStatus': TestCaseStatus.Failed,
              document_count: '1',
            },
          ],
          metadata: {
            dimensions: ['originEntityFQN', 'testCaseResult.testCaseStatus'],
          },
        })
      )
    );
    await openHome();
    const card = widgetCell('KnowledgePanel.DataQuality');

    await pickFilter(card, 'dq-scope-filter', 'mine');

    await expect
      .poll(() =>
        failing.some((url) => url.searchParams.get('owner') === USER.name)
      )
      .toBe(true);
    await expect
      .element(card.getByTestId('dq-scope-filter'))
      .toHaveTextContent('My Data');
    await expect
      .element(card.getByTestId(`dq-test-${testCase.id}`))
      .toHaveTextContent(testCase.name);

    await pickFilter(card, 'dq-range-filter', '90');

    await expect
      .poll(() =>
        failing.find(
          (url) => windowDays(url, 'startTimestamp', 'endTimestamp') === 90
        )
      )
      .toBeDefined();

    const ninety = failing.find(
      (url) => windowDays(url, 'startTimestamp', 'endTimestamp') === 90
    );

    expect(ninety?.searchParams.get('owner')).toBe(USER.name);
    expect(
      Math.abs(Number(ninety?.searchParams.get('endTimestamp')) - Date.now())
    ).toBeLessThan(5 * 60 * 1000);
    await expect
      .element(card.getByTestId('dq-range-filter'))
      .toHaveTextContent('Last 90 days');

    await userEvent.click(card.getByTestId(`dq-view-test-${testCase.id}`));

    await expect.element(page.getByTestId('left-home')).toBeInTheDocument();
    expect(decodeURIComponent(currentUrl())).toContain(
      `/test-case/${testCase.fullyQualifiedName}`
    );
  });

  test.each([
    'KnowledgePanel.ActivityFeed',
    'KnowledgePanel.KPI',
    'KnowledgePanel.Domains',
    'KnowledgePanel.DataProducts',
    'KnowledgePanel.KnowledgeCenter',
    'KnowledgePanel.TotalAssets',
    'KnowledgePanel.MyTask',
    'KnowledgePanel.PipelineStatus',
    'KnowledgePanel.DataQuality',
  ])('%s can be taken out of the persona layout and put back', async (key) => {
    serveLandingPage(USER);
    serveWidgetCatalog();
    serveDocStore();

    await openLandingPageEditor();
    await removeWidget(key);
    await saveLayout('created');

    await switchToPersonaUser();
    await openLandingPage(USER);

    await expect
      .element(widgetCell('KnowledgePanel.PlatformHealth'))
      .toBeVisible();
    await expect.element(widgetCell(key)).not.toBeInTheDocument();

    await switchToPersonaUser();
    await openLandingPageEditor();
    await addWidget(key);
    await saveLayout('updated');

    await switchToPersonaUser();
    await openLandingPage(USER);

    await expect.element(widgetCell(key)).toBeVisible();
  });
});
