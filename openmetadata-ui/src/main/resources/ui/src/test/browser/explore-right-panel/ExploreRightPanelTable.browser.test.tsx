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
 * The single-table scenarios of playwright/e2e/Pages/ExplorePageRightPanel.spec.ts:
 * empty states, lineage and data quality with data, switching hits, the owner
 * restriction on an owned asset, and the ViewBasic guard in the column panel.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { Operation } from '../../../generated/entity/policies/policy';
import { TestCase, TestCaseStatus } from '../../../generated/tests/testCase';
import {
  TestCaseResolutionStatus,
  TestCaseResolutionStatusTypes,
} from '../../../generated/tests/testCaseResolutionStatus';
import { openPanel as openColumnPanel } from '../entity-matrix/entityColumnPanel.contract';
import {
  childRow,
  entityConfig,
  mountEntityPage,
  servePickers,
  USERS,
} from '../entity-matrix/entityMatrix';
import { makeDashboard } from '../fixtures/dataAssets';
import { serveEntity } from '../fixtures/entityPage';
import { ADMIN, DATA_CONSUMER, Persona } from '../fixtures/personas';
import { EMPTY_LIST, worker } from '../msw';
import { renderApp } from '../renderWithApp';
import { suiteTimeout } from '../timeouts';
import {
  DATA_QUALITY,
  forgetPermissions,
  LINEAGE,
  LineageNodeDoc,
  openPanel,
  openTab,
  panel,
  PANEL_ENTITIES,
  selectHit,
  serveLineageTab,
} from './exploreRightPanel.contract';

const TABLE = PANEL_ENTITIES.Table;
const FQN = TABLE.make().fullyQualifiedName ?? '';

const section = (name: string) => panel().getByCSS(`.${name}`);
const dq = () => section('data-quality-tab-container');
const cards = () => dq().getByCSS('.test-case-cards-section .test-case-card');
const statCard = (status: string) =>
  dq().getByTestId(`data-quality-stat-card-${status}`);

const lineageDoc = (n: number, name: string): LineageNodeDoc => ({
  id: `9d4e5f60-0000-4000-8000-0000000003${String(n).padStart(2, '0')}`,
  name,
  displayName: name,
  fullyQualifiedName: `sample_data.ecommerce_db.shopify.${name}`,
  entityType: 'table',
});

// Each test case needs its own id, as on a real server: the list keys its
// cards by id, so two cards sharing one could hide a stale-card bug.
const testCase = (
  n: number,
  name: string,
  status: TestCaseStatus
): TestCase => ({
  id: `9d4e5f60-0000-4000-8000-${String(400 + n).padStart(12, '0')}`,
  name,
  fullyQualifiedName: `${FQN}.${name}`,
  entityLink: `<#E::table::${FQN}>`,
  entityFQN: FQN,
  testDefinition: {
    id: '9d4e5f60-0000-4000-8000-000000000501',
    type: 'testDefinition',
    name: 'tableRowCountToBeBetween',
    fullyQualifiedName: 'tableRowCountToBeBetween',
  },
  testSuite: {
    id: '9d4e5f60-0000-4000-8000-000000000502',
    type: 'testSuite',
    name: `${FQN}.testSuite`,
    fullyQualifiedName: `${FQN}.testSuite`,
  },
  testCaseResult: {
    timestamp: Date.now(),
    testCaseStatus: status,
    result: `${status} result`,
  },
  deleted: false,
});

/**
 * `GET /dataQuality/testCases/search/list` over `cases`, as the search-backed
 * list answers it: narrowed by `testCaseStatus` and `q`, with the total of
 * every match. Returns each query.
 */
const serveTestCases = (cases: TestCase[]) => {
  const queries: URLSearchParams[] = [];

  worker.use(
    http.get('/api/v1/dataQuality/testCases/search/list', ({ request }) => {
      const params = new URL(request.url).searchParams;
      queries.push(params);
      const status = params.get('testCaseStatus');
      const q = (params.get('q') ?? '').replace(/\*/g, '').toLowerCase();
      const matches = cases.filter(
        (c) =>
          (!status || c.testCaseResult?.testCaseStatus === status) &&
          c.name.toLowerCase().includes(q)
      );

      return HttpResponse.json({
        data: matches.slice(0, Number(params.get('limit') ?? 10)),
        paging: { total: matches.length },
      });
    })
  );

  return queries;
};

describe('Table in the Explore right panel', suiteTimeout(150_000), () => {
  test('an untouched table shows each overview section empty, no lineage and no test cases', async () => {
    await openPanel(TABLE);

    await expect
      .element(section('owners-section').getByTestId(USERS[0].displayName))
      .not.toBeInTheDocument();
    await expect
      .element(section('owners-section').getByTestId('user-tag'))
      .not.toBeInTheDocument();
    await expect
      .element(section('tags-section'))
      .toHaveTextContent('No Tags assigned');
    await expect
      .element(section('tier-section'))
      .toHaveTextContent('No Tier assigned');
    await expect
      .element(section('domains-section'))
      .toHaveTextContent('No Domains assigned');
    await expect
      .element(
        panel()
          .getByTestId('glossary-container')
          .getByText('No Glossary Terms assigned')
      )
      .toBeVisible();

    await openTab(LINEAGE);

    await expect
      .element(
        section('lineage-tab-content').getByTestId('upstream-button-text')
      )
      .toBeVisible();

    expect(
      section('lineage-tab-content').getByCSS('.lineage-item-card').elements()
    ).toHaveLength(0);

    await openTab(DATA_QUALITY);

    await expect
      .element(dq().getByTestId('no-data-placeholder').first())
      .toBeVisible();

    expect(cards().elements()).toHaveLength(0);
  });

  test('lineage tab lists the downstream asset first and the upstream one after switching', async () => {
    const upstream = lineageDoc(1, 'pw_raw_orders');
    const downstream = lineageDoc(2, 'pw_orders_report');
    await openPanel(TABLE, ADMIN, TABLE.make(), {
      upstream: [upstream],
      downstream: [downstream],
    });
    await openTab(LINEAGE);
    const content = section('lineage-tab-content');
    const card = () => content.getByCSS('.lineage-item-card');

    await expect.element(card()).toHaveTextContent(downstream.name);

    await userEvent.click(content.getByTestId('upstream-button-text'));

    await expect.element(card()).toHaveTextContent(upstream.name);
    await expect
      .element(content.getByText(downstream.name))
      .not.toBeInTheDocument();
  });

  test('data quality stat cards count each status and filter the cards to it', async () => {
    const success = testCase(1, 'pw_dq_success', TestCaseStatus.Success);
    const failed = testCase(2, 'pw_dq_failed', TestCaseStatus.Failed);
    const aborted = testCase(3, 'pw_dq_aborted', TestCaseStatus.Aborted);
    serveTestCases([success, failed, aborted]);
    await openPanel(TABLE);
    await openTab(DATA_QUALITY);

    for (const status of ['success', 'failed', 'aborted']) {
      await expect.element(statCard(status)).toHaveTextContent('1');
    }

    for (const [status, label, badge, tc] of [
      ['success', 'Success', 'success', success],
      ['aborted', 'Aborted', 'aborted', aborted],
      ['failed', 'Failed', 'failure', failed],
    ] as const) {
      await userEvent.click(statCard(status));

      await expect
        .element(cards().getByCSS('.status-badge-label'))
        .toHaveTextContent(label);

      expect(cards().elements()).toHaveLength(1);
      await expect
        .element(cards().getByCSS('.status-badge-label'))
        .toHaveClass(badge);
      await expect
        .element(cards().getByTestId(`test-case-${tc.name}`))
        .toHaveAttribute(
          'href',
          expect.stringContaining(tc.fullyQualifiedName ?? '')
        );
    }
  });

  test('data quality search sends q and keeps the match, clearing restores both, no match shows the empty state', async () => {
    const target = testCase(4, 'pw_dq_search_target', TestCaseStatus.Success);
    const noise = testCase(5, 'pw_dq_search_noise', TestCaseStatus.Success);
    const queries = serveTestCases([target, noise]);
    await openPanel(TABLE);
    await openTab(DATA_QUALITY);
    const search = dq().getByTestId('searchbar');
    const listed = (name: string) => cards().getByTestId(`test-case-${name}`);

    await expect.element(listed(noise.name)).toBeVisible();
    expect(cards().elements()).toHaveLength(2);

    await userEvent.fill(search, 'search_target');

    await expect.element(listed(noise.name)).not.toBeInTheDocument();
    await expect.element(listed(target.name)).toBeVisible();
    expect(queries.some((q) => q.get('q') === 'search_target')).toBe(true);

    await userEvent.clear(search);

    await expect.element(listed(noise.name)).toBeVisible();
    await expect.element(listed(target.name)).toBeVisible();

    await userEvent.fill(search, 'zzz_non_existent_search');

    await expect
      .element(dq().getByTestId('no-data-placeholder').first())
      .toBeVisible();
    expect(cards().elements()).toHaveLength(0);
    expect(queries.at(-1)?.get('q')).toBe('zzz_non_existent_search');
  });

  test('incidents tab lists the failed test case incident as new, with no assignee', async () => {
    const failed = testCase(6, 'pw_incident', TestCaseStatus.Failed);
    serveTestCases([failed]);
    await openPanel(TABLE);
    const incident: TestCaseResolutionStatus = {
      id: '9d4e5f60-0000-4000-8000-000000000601',
      stateId: '9d4e5f60-0000-4000-8000-000000000602',
      timestamp: Date.now(),
      testCaseResolutionStatusType: TestCaseResolutionStatusTypes.New,
      testCaseReference: {
        id: failed.id ?? '',
        type: 'testCase',
        name: failed.name,
        fullyQualifiedName: failed.fullyQualifiedName,
      },
    };
    const incidentQueries: URLSearchParams[] = [];
    worker.use(
      http.get(
        '/api/v1/dataQuality/testCases/testCaseIncidentStatus',
        ({ request }) => {
          incidentQueries.push(new URL(request.url).searchParams);

          return HttpResponse.json({ data: [incident], paging: { total: 1 } });
        }
      )
    );
    await openTab(DATA_QUALITY);
    await userEvent.click(dq().getByRole('tab', { name: /incident/i }));
    const content = dq().getByCSS('.incidents-tab-content');

    await expect
      .element(content.getByCSS('.incidents-stats-container'))
      .toBeVisible();

    const card = content.getByCSS('.test-case-card');

    await expect
      .element(card.getByCSS('.status-badge-label'))
      .toHaveTextContent('New');
    await expect
      .element(
        card
          .getByCSS('.test-case-detail-item')
          .filter({ hasText: /assignee/i })
          .getByTestId('no-owner-icon')
      )
      .toBeVisible();
    expect(
      incidentQueries.some(
        (q) => q.get('originEntityFQN') === FQN && q.get('latest') === 'true'
      )
    ).toBe(true);
  });

  test('selecting another hit reloads the panel with it', async () => {
    forgetPermissions();
    const table = { ...TABLE.make(), entityType: 'table' };
    const dashboard = { ...makeDashboard(), entityType: 'dashboard' };
    servePickers({
      table: [table],
      dashboard: [dashboard],
      dataAsset: [table, dashboard],
    });
    serveEntity('tables', table);
    serveEntity('dashboards', dashboard);
    serveLineageTab(table);
    worker.use(
      http.get('/api/v1/metadata/types/customProperties', () =>
        HttpResponse.json({})
      ),
      http.get('/api/v1/dataQuality/testCases/testCaseIncidentStatus', () =>
        HttpResponse.json(EMPTY_LIST)
      )
    );
    // The whole data estate lists both hits.
    await renderApp('/explore');
    await selectHit(table.fullyQualifiedName ?? '', table.name);
    await selectHit(dashboard.fullyQualifiedName ?? '', dashboard.name);

    await expect
      .element(
        panel()
          .getByTestId('entity-link')
          .getByText(table.name, { exact: true })
      )
      .not.toBeInTheDocument();
    // The panel's overview is the dashboard's, read from its own endpoint.
    await expect
      .element(panel().getByTestId('DashboardSummary'))
      .toBeInTheDocument();
  });

  test('Data Consumer gets no owner control on an asset someone else owns', async () => {
    await openPanel(TABLE, DATA_CONSUMER, {
      ...TABLE.make(),
      owners: [{ ...USERS[0], type: 'user' }],
    });

    await expect
      .element(section('owners-section').getByTestId(USERS[0].displayName))
      .toBeVisible();
    await expect.element(panel().getByTestId('edit-icon-tags')).toBeVisible();
    await expect
      .element(panel().getByTestId('edit-owners'))
      .not.toBeInTheDocument();
  });
});

/** A user whose only policy allows ViewBasic on every resource. */
const VIEW_BASIC: Persona = {
  user: {
    id: '0a8f0c1e-0000-4000-8000-0000000000b5',
    name: 'pw_view_basic',
    displayName: 'PW View Basic',
    fullyQualifiedName: 'pw_view_basic',
    email: 'pw_view_basic@open-metadata.org',
    isAdmin: false,
    isBot: false,
    teams: [],
    roles: [],
  },
  allowed: [Operation.ViewBasic],
};

describe(
  'Column detail panel for a ViewBasic-only user',
  suiteTimeout(150_000),
  () => {
    test('the data quality tab shows the permission placeholder, and nothing the server would refuse is requested', async () => {
      const config = entityConfig('Table');
      // What the server answers this user with 403: the column type's custom
      // properties and the test cases.
      const refused: string[] = [];
      const record = ({ request }: { request: Request }) => {
        const { pathname } = new URL(request.url);
        if (
          pathname.endsWith('/metadata/types/name/tableColumn') ||
          pathname.includes('/testCases')
        ) {
          refused.push(pathname);
        }
      };
      worker.events.on('request:start', record);

      try {
        forgetPermissions();
        await mountEntityPage(config, VIEW_BASIC);
        await userEvent.click(page.getByTestId(config.children?.tabId ?? ''));
        await openColumnPanel(childRow(config), 'column-name');
        const columnPanel = page.getByCSS('.column-detail-panel');
        await userEvent.click(columnPanel.getByTestId('data-quality-tab'));

        await expect
          .element(columnPanel.getByTestId('permission-error-placeholder'))
          .toBeVisible();
        expect(refused).toEqual([]);
      } finally {
        worker.events.removeListener('request:start', record);
      }
    });
  }
);
