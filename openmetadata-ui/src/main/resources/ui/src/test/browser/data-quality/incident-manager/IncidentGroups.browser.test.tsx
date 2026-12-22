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
 * The AI-mode Incident Manager's grouped listing
 * (`/observability/incident-manager`). Which incidents fall in which group is
 * the server's job; these tests check what the page asks for, from the URL
 * and the user's clicks, and how it shows the groups it gets back.
 */
import { http, HttpResponse } from 'msw';
import { beforeEach, describe, expect, test } from 'vitest';
import { cleanup } from 'vitest-browser-react';
import { page, userEvent } from 'vitest/browser';
import {
  IncidentGroupBy,
  IncidentTrendDirection,
  Severities,
  TestCaseResolutionStatusTypes as GroupStatusTypes,
} from '../../../../generated/tests/testCaseIncidentGroup';
import {
  Severities as IncidentSeverities,
  TestCaseResolutionStatusTypes,
} from '../../../../generated/tests/testCaseResolutionStatus';
import { queryClient } from '../../../../queryClient';
import { serveObservability } from '../../app-mode/appMode';
import {
  makeIncident,
  makeIncidentGroup,
  makeTestCase,
  serveIncidentGroups,
} from '../../fixtures/dataQuality';
import { uid } from '../../fixtures/entities';
import { ADMIN, servePersona } from '../../fixtures/personas';
import { TABLE_FQN } from '../../fixtures/table';
import { EMPTY_LIST, worker } from '../../msw';
import { networkIdle } from '../../network';
import { currentUrl, renderAiApp } from '../../renderWithApp';
import { scaled, suiteTimeout } from '../../timeouts';

const ROUTE = '/observability/incident-manager';
const ROW_COUNT_TYPE = 'Table Row Count To Be Between';
const COLUMN_COUNT_TYPE = 'Table Column Count To Be Between';
const TABLE_NAME = 'Orders';

const ROW_COUNT_DEFINITION = {
  id: uid('7e5d0000', 1),
  name: 'tableRowCountToBeBetween',
  fullyQualifiedName: 'tableRowCountToBeBetween',
  displayName: ROW_COUNT_TYPE,
};
const COLUMN_COUNT_DEFINITION = {
  id: uid('7e5d0000', 2),
  name: 'tableColumnCountToBeBetween',
  fullyQualifiedName: 'tableColumnCountToBeBetween',
  displayName: COLUMN_COUNT_TYPE,
};

const ROW_COUNT_CASE = makeTestCase(1, {
  testDefinition: { ...ROW_COUNT_DEFINITION, type: 'testDefinition' },
});
const COLUMN_COUNT_CASE = makeTestCase(2, {
  testDefinition: { ...COLUMN_COUNT_DEFINITION, type: 'testDefinition' },
});

// Both assigned; only the row count incident carries a severity.
const INCIDENTS = [
  makeIncident(ROW_COUNT_CASE, TestCaseResolutionStatusTypes.Assigned, {
    severity: IncidentSeverities.Severity4,
  }),
  makeIncident(COLUMN_COUNT_CASE, TestCaseResolutionStatusTypes.Assigned, {
    severity: undefined,
  }),
];

const TREND_START = Date.UTC(2026, 11, 1);
const TREND_END = Date.UTC(2026, 11, 15);

const GROUPS = [
  makeIncidentGroup(IncidentGroupBy.TestDefinition, ROW_COUNT_DEFINITION, {
    severity: Severities.Severity4,
  }),
  makeIncidentGroup(IncidentGroupBy.TestDefinition, COLUMN_COUNT_DEFINITION),
  makeIncidentGroup(
    IncidentGroupBy.Table,
    {
      id: '8f6b4c2e-1d1a-4c55-9a43-2f4f0f2d9a11',
      name: 'orders',
      fullyQualifiedName: TABLE_FQN,
      displayName: TABLE_NAME,
    },
    {
      incidentCount: 2,
      severity: Severities.Severity4,
      statusCounts: [{ status: GroupStatusTypes.Assigned, count: 2 }],
      trend: [0, 2],
      trendDirection: IncidentTrendDirection.Rising,
      trendStart: TREND_START,
      trendEnd: TREND_END,
    }
  ),
];

const groupsTable = () => page.getByTestId('incident-groups-table');
const groupRow = (name: string) =>
  groupsTable().getByRole('row').filter({ hasText: name });
const rowHeader = (name: string) =>
  groupsTable().getByRole('rowheader', { name });
const drawer = () => page.getByRole('dialog', { name: 'Incident group' });
const incidentRows = () => page.getByTestId(/^incident-row-/);

let server: ReturnType<typeof serveIncidentGroups>;

const lastGroupsParams = () => server.groupRequests.at(-1)?.searchParams;

const openGroups = async (params: Record<string, string>) => {
  await renderAiApp(`${ROUTE}?${new URLSearchParams(params)}`);

  await expect
    .element(page.getByTestId('incident-groups'), { timeout: scaled(60_000) })
    .toBeVisible();
};

/**
 * A reload: the app unmounts and mounts again on the same URL, with nothing
 * cached, so the page reads its state from the URL alone.
 */
const reload = async () => {
  const url = currentUrl();
  await cleanup();
  queryClient.clear();
  await openGroups(Object.fromEntries(new URLSearchParams(url.split('?')[1])));
};

describe(
  'AI mode Incident Manager — grouped incidents',
  suiteTimeout(180_000),
  () => {
    beforeEach(() => {
      servePersona(ADMIN);
      serveObservability();
      // The sidebar's task count.
      worker.use(
        http.get('/api/v1/tasks/visible', () => HttpResponse.json(EMPTY_LIST))
      );
      server = serveIncidentGroups(GROUPS, INCIDENTS, [
        ROW_COUNT_CASE,
        COLUMN_COUNT_CASE,
      ]);
    });

    test('groups the incidents by test case type', async () => {
      await openGroups({});

      await expect
        .element(page.getByTestId('incident-groups-count'))
        .toHaveTextContent('2 groups');
      await expect.element(rowHeader(ROW_COUNT_TYPE)).toBeVisible();
      await expect.element(rowHeader(COLUMN_COUNT_TYPE)).toBeVisible();

      expect(lastGroupsParams()?.get('groupBy')).toBe(
        IncidentGroupBy.TestDefinition
      );
    });

    test('shows the open incident count rising', async () => {
      await openGroups({ groupBy: IncidentGroupBy.Table });

      await expect
        .element(
          groupsTable().getByRole('img', {
            name: /^Open incidents: 0 on .+, 2 on .+\.$/,
          })
        )
        .toBeVisible();
      await expect
        .element(groupsTable().getByTestId('incident-trend-direction'))
        .toHaveTextContent('Rising');
      await expect
        .element(page.getByTestId('incident-groups-rising-count'))
        .toHaveTextContent('Rising groups: 1');

      expect(lastGroupsParams()?.get('groupBy')).toBe(IncidentGroupBy.Table);
    });

    test('hides the groups a status filter rules out', async () => {
      await openGroups({ status: 'New' });

      // Filtered down to nothing, which offers to clear the filters.
      await expect
        .element(page.getByTestId('incident-groups-no-match'))
        .toBeVisible();

      expect(lastGroupsParams()?.getAll('status')).toEqual(['New']);
    });

    test('previews a table group in the drawer and drills into it', async () => {
      await openGroups({ groupBy: IncidentGroupBy.Table });

      await expect.element(rowHeader(TABLE_NAME)).toBeVisible();
      await expect
        .element(page.getByTestId('incident-groups-count'))
        .toHaveTextContent('1 group');

      await userEvent.click(rowHeader(TABLE_NAME));

      await expect
        .element(drawer().getByTestId('incident-group-drawer-name'))
        .toHaveTextContent(TABLE_NAME);
      // The drawer counts and lists the same incidents the group row counts.
      await expect
        .element(drawer().getByTestId('incident-group-stat-count'))
        .toHaveTextContent('2');
      await expect
        .poll(() =>
          drawer()
            .getByTestId(/^incident-row-/)
            .all()
        )
        .toHaveLength(2);

      // The drawer lists the table's incidents in the statuses a group counts.
      const incidentsParams = server.incidentRequests.at(-1)?.searchParams;

      expect(incidentsParams?.get('originEntityFQN')).toBe(TABLE_FQN);
      expect(incidentsParams?.get('latest')).toBe('true');
      expect(incidentsParams?.get('testCaseResolutionStatusType')).toBe(
        'New,Ack,Assigned'
      );

      await userEvent.click(drawer().getByTestId('incident-group-view-all'));

      await expect.element(drawer()).not.toBeInTheDocument();
      await expect
        .element(page.getByTestId('incident-group-detail-heading'))
        .toHaveTextContent(TABLE_NAME);
      await expect.poll(() => incidentRows().all()).toHaveLength(2);

      await userEvent.click(page.getByTestId('incident-group-back'));

      await expect.element(rowHeader(TABLE_NAME)).toBeVisible();
      expect(currentUrl()).not.toMatch(/[?&]group=/);
    });

    // The row count incident has Severity 4; the column count one has none.
    test('narrows the groups to the severities picked', async () => {
      await openGroups({
        groupBy: IncidentGroupBy.TestDefinition,
        severity: Severities.Severity4,
      });

      await expect.element(rowHeader(ROW_COUNT_TYPE)).toBeVisible();
      await expect
        .element(rowHeader(COLUMN_COUNT_TYPE))
        .not.toBeInTheDocument();
      await expect
        .element(page.getByTestId('incident-groups-count'))
        .toHaveTextContent('1 group');

      expect(lastGroupsParams()?.getAll('severity')).toEqual([
        Severities.Severity4,
      ]);

      await cleanup();
      queryClient.clear();
      await openGroups({
        groupBy: IncidentGroupBy.TestDefinition,
        severity: Severities.Severity1,
      });

      await expect
        .element(page.getByTestId('incident-groups-no-match'))
        .toBeVisible();

      expect(lastGroupsParams()?.getAll('severity')).toEqual([
        Severities.Severity1,
      ]);
    });

    test('keeps the drill-down in the URL across a reload and Back', async () => {
      await openGroups({ groupBy: IncidentGroupBy.Table });

      await userEvent.click(
        groupRow(TABLE_NAME).getByRole('button', { name: `View ${TABLE_NAME}` })
      );

      await expect.poll(currentUrl).toMatch(/[?&]group=/);
      await expect
        .element(page.getByTestId('incident-group-detail-heading'))
        .toHaveTextContent(TABLE_NAME);
      // The chevron's press stays with it: the row does not also preview.
      expect(drawer().query()).toBeNull();

      await reload();

      await expect
        .element(page.getByTestId('incident-group-detail-heading'))
        .toHaveTextContent(TABLE_NAME);
      await expect.poll(() => incidentRows().all()).toHaveLength(2);
      // The reloaded page reads the one group the URL names.
      expect(
        server.groupRequests.some(
          (url) => url.searchParams.get('group') === TABLE_FQN
        )
      ).toBe(true);

      history.back();

      await expect.element(rowHeader(TABLE_NAME)).toBeVisible();
      expect(currentUrl()).not.toMatch(/[?&]group=/);
    });

    test('keeps the sort in the URL across a reload', async () => {
      await openGroups({});

      const severityHeader = groupsTable().getByRole('columnheader', {
        name: 'Severity',
      });

      await expect.element(rowHeader(ROW_COUNT_TYPE)).toBeVisible();

      await userEvent.click(severityHeader);

      await expect
        .poll(() => lastGroupsParams()?.get('sortField'))
        .toBe('severity');
      expect(lastGroupsParams()?.get('sortType')).toBe('desc');
      expect(currentUrl()).toMatch(/sortField=severity&sortType=desc/);

      await reload();
      await networkIdle();

      await expect
        .element(severityHeader)
        .toHaveAttribute('aria-sort', 'descending');
      expect(currentUrl()).toMatch(/sortField=severity&sortType=desc/);
      expect(lastGroupsParams()?.get('sortField')).toBe('severity');
      expect(lastGroupsParams()?.get('sortType')).toBe('desc');
    });

    test('previews a row pressed while another group is selected', async () => {
      await openGroups({ groupBy: IncidentGroupBy.TestDefinition });

      await userEvent.click(
        groupsTable().getByTestId(`group-select-${ROW_COUNT_DEFINITION.id}`)
      );

      await expect
        .element(page.getByTestId('incident-groups-selected-count'))
        .toHaveTextContent('1 group selected');
      // The checkbox's press stays with it: the row does not also preview.
      expect(drawer().query()).toBeNull();

      await userEvent.click(rowHeader(COLUMN_COUNT_TYPE));

      await expect
        .element(drawer().getByTestId('incident-group-drawer-name'))
        .toHaveTextContent(COLUMN_COUNT_TYPE);
      await expect
        .element(page.getByTestId('incident-groups-selected-count'))
        .toHaveTextContent('1 group selected');
    });
  }
);
