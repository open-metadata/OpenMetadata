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
 * The Incidents tab of a table's profiler (`/table/<fqn>/profiler/incidents`):
 * the table's incidents, its date range filter, the empty state of a filter that
 * matches nothing, and the lineage node flyout that counts them and links back
 * to the tab.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { TestCaseResolutionStatusTypes } from '../../../../generated/tests/testCaseResolutionStatus';
import {
  makeIncident,
  makeTestCase,
  serveDataQualityReport,
  serveIncidents,
  serveTableProfile,
} from '../../fixtures/dataQuality';
import { many } from '../../fixtures/entities';
import { serveEntity } from '../../fixtures/entityPage';
import { LineageDoc, serveLineage } from '../../fixtures/lineage';
import { makeTable, TABLE_FQN } from '../../fixtures/table';
import { worker } from '../../msw';
import { networkIdle } from '../../network';
import { currentUrl, renderApp } from '../../renderWithApp';
import { scaled, suiteTimeout } from '../../timeouts';

const TABLE = makeTable();
const TABLE_NODE: LineageDoc = {
  id: TABLE.id,
  type: 'table',
  name: TABLE.name,
  displayName: TABLE.name,
  fullyQualifiedName: TABLE_FQN,
  serviceType: 'Mysql',
  service: { name: 'sample_data', type: 'databaseService' },
  columns: [],
};
const TEST_CASES = many(3, (i) => makeTestCase(i));
const INCIDENTS = TEST_CASES.map((testCase) => makeIncident(testCase));
const INCIDENTS_URL = `/table/${TABLE_FQN}/profiler/incidents`;

const incidentRow = (name: string) => page.getByTestId(`test-case-${name}`);
const dateRangeTrigger = () =>
  page
    .getByRole('group', { name: 'Date Range', exact: true })
    .getByRole('button');

const serveTablePage = () => {
  // Registered first: the table handlers below answer the page's own reads.
  serveLineage({ root: TABLE_NODE });
  serveEntity('tables', TABLE);
  serveTableProfile(TABLE);
  serveDataQualityReport();
  const list = serveIncidents(INCIDENTS);
  const counts: URL[] = [];
  worker.use(
    http.get(
      '/api/v1/dataQuality/testCases/testCaseIncidentStatus',
      ({ request }) => {
        counts.push(new URL(request.url));

        return HttpResponse.json({
          data: [],
          paging: { total: INCIDENTS.length },
        });
      }
    )
  );

  return {
    counts,
    sent: () => list.at(-1)?.searchParams ?? new URLSearchParams(),
  };
};

const expectAllIncidents = async () => {
  for (const testCase of TEST_CASES) {
    await expect.element(incidentRow(testCase.name)).toBeVisible();
  }
};

const openIncidentsTab = async () => {
  const server = serveTablePage();
  const screen = await renderApp(INCIDENTS_URL);

  await expect
    .element(incidentRow(TEST_CASES[0].name), { timeout: scaled(60_000) })
    .toBeVisible();

  await networkIdle();

  return { ...server, screen };
};

/** Applies the "Today" preset; returns the range the page should send. */
const applyToday = async () => {
  const start = new Date();
  start.setHours(0, 0, 0, 0);
  const end = new Date(start);
  end.setDate(end.getDate() + 1);

  await userEvent.click(dateRangeTrigger());
  const dialog = page.getByRole('dialog');
  await userEvent.click(
    dialog.getByRole('button', { name: 'Today', exact: true })
  );
  await userEvent.click(
    dialog.getByRole('button', { name: 'Apply', exact: true })
  );

  await expect.element(dialog).not.toBeInTheDocument();

  return {
    startTs: String(start.getTime()),
    endTs: String(end.getTime() - 1),
  };
};

const urlParam = (name: string) =>
  new URL(location.href).searchParams.get(name);

describe('Table Incidents tab', suiteTimeout(120_000), () => {
  test('lists the table incidents, and a cleared date range leaves the request and URL', async () => {
    const { sent } = await openIncidentsTab();

    await expectAllIncidents();

    expect(sent().get('originEntityFQN')).toBe(TABLE_FQN);
    await expect.element(dateRangeTrigger()).toHaveTextContent('Select dates');

    const range = await applyToday();

    await expect.poll(() => sent().get('startTs')).toBe(range.startTs);
    expect(sent().get('endTs')).toBe(range.endTs);
    expect(sent().get('originEntityFQN')).toBe(TABLE_FQN);
    expect(urlParam('startTs')).toBe(range.startTs);

    await userEvent.click(page.getByTestId('incident-clear-filters'));

    await expect.poll(() => sent().has('startTs')).toBe(false);
    expect(sent().has('endTs')).toBe(false);
    expect(urlParam('startTs')).toBeNull();
    expect(urlParam('endTs')).toBeNull();
    await expect.element(dateRangeTrigger()).toHaveTextContent('Select dates');
    await expect
      .element(page.getByTestId('incident-clear-filters'))
      .not.toBeInTheDocument();
  });

  test('a status no incident has says so, and its Clear Filters brings the incidents back', async () => {
    const { sent } = await openIncidentsTab();

    await userEvent.click(page.getByTestId('status-select'));
    await userEvent.click(
      page.getByTestId(TestCaseResolutionStatusTypes.Resolved)
    );

    const placeholder = page.getByTestId('empty-placeholder');

    await expect
      .element(placeholder)
      .toHaveTextContent('No results for these filters');
    await expect
      .element(placeholder)
      .not.toHaveTextContent('No active incidents');

    expect(sent().get('testCaseResolutionStatusType')).toBe('Resolved');

    await userEvent.click(
      placeholder.getByRole('button', { name: 'Clear Filters', exact: true })
    );

    await expectAllIncidents();

    expect(sent().has('testCaseResolutionStatusType')).toBe(false);
    expect(urlParam('testCaseResolutionStatusType')).toBeNull();
  });

  test('a date range survives a reload of the tab', async () => {
    const { screen } = await openIncidentsTab();
    const range = await applyToday();

    await expect
      .element(dateRangeTrigger())
      .not.toHaveTextContent('Select dates');

    const label = dateRangeTrigger().element().textContent;
    const at = currentUrl();
    await networkIdle();
    await screen.unmount();
    const { sent } = serveTablePage();
    await renderApp(at);

    await expect
      .element(incidentRow(TEST_CASES[0].name), { timeout: scaled(60_000) })
      .toBeVisible();
    await expect.element(dateRangeTrigger()).toHaveTextContent(label ?? '');
    expect(sent().get('startTs')).toBe(range.startTs);
    expect(sent().get('endTs')).toBe(range.endTs);
    expect(urlParam('startTs')).toBe(range.startTs);
    expect(urlParam('endTs')).toBe(range.endTs);
  });

  test('the lineage node flyout counts the incidents and links back to the tab', async () => {
    const { counts, sent } = await openIncidentsTab();

    await userEvent.click(page.getByTestId('lineage'));

    await expect
      .poll(() => location.pathname)
      .toBe(`/table/${TABLE_FQN}/lineage`);

    await userEvent.click(page.getByTestId(`lineage-node-${TABLE_FQN}`));

    await expect.element(page.getByTestId('Incidents-label')).toBeVisible();
    await expect
      .element(page.getByTestId('Incidents-value'))
      .toHaveTextContent(String(INCIDENTS.length));

    const count = counts.at(-1)?.searchParams;

    expect(count?.get('originEntityFQN')).toBe(TABLE_FQN);
    expect(count?.get('limit')).toBe('0');

    await userEvent.click(
      page.getByTestId('Incidents-value').getByRole('link')
    );

    await expect.poll(() => location.pathname).toBe(INCIDENTS_URL);

    await expectAllIncidents();

    expect(sent().get('originEntityFQN')).toBe(TABLE_FQN);
  });
});
