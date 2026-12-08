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
 * Incident list paging is offset based (testCaseIncidentStatus/search/list),
 * so it does not use the shared cursor contract. A page change must send one
 * request, and the rows must stay those of the page the pager shows even when
 * an earlier request answers last (issue 38927).
 */
import { delay, http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { PAGE_SIZE_BASE } from '../../constants/constants';
import { EntityType } from '../../enums/entity.enum';
import { SearchIndex } from '../../enums/search.enum';
import { TestCase } from '../../generated/tests/testCase';
import {
  Severities,
  TestCaseResolutionStatus,
  TestCaseResolutionStatusTypes,
} from '../../generated/tests/testCaseResolutionStatus';
import { EntityReference } from '../../generated/type/entityReference';
import {
  makeIncident,
  makeTestCase,
  serveIncidentAssignees,
  serveIncidents as serveIncidentStatuses,
} from '../../test/browser/fixtures/dataQuality';
import { many, named, uid } from '../../test/browser/fixtures/entities';
import { serveSearch } from '../../test/browser/fixtures/search';
import { worker } from '../../test/browser/msw';
import { networkIdle } from '../../test/browser/network';
import { renderApp } from '../../test/browser/renderWithApp';
import { scaled } from '../../test/browser/timeouts';

const TOTAL = 35;
const TABLE_FQN = 'pw_service.pw_db.pw_schema.pw_table';
const SLOW_RESPONSE_MS = 1_000;

const incidents: TestCaseResolutionStatus[] = many(TOTAL, (i) => {
  const testCase = named('incident', i, TABLE_FQN);

  return {
    id: testCase.id,
    stateId: testCase.id,
    timestamp: 1_700_000_000_000 - i,
    updatedAt: 1_700_000_000_000 - i,
    severity: Severities.Severity1,
    testCaseResolutionStatusType: TestCaseResolutionStatusTypes.New,
    testCaseReference: { ...testCase, type: 'testCase' },
  };
});

const rowLabel = (i: number) => named('incident', i).displayName;

/**
 * Serves the incident list by offset and records every list request and its
 * offset. While `slowFirstPage` is set, page 1 answers after the others, the
 * order that left page-1 rows under a "Page 3 of 3" pager.
 */
const serveIncidents = () => {
  const offsets: number[] = [];
  const calls: URL[] = [];
  const control = { offsets, calls, slowFirstPage: false };
  worker.use(
    http.get(
      '/api/v1/dataQuality/testCases/testCaseIncidentStatus/search/list',
      async ({ request }) => {
        const url = new URL(request.url);
        const offset = Number(url.searchParams.get('offset') ?? 0);
        const limit = Number(url.searchParams.get('limit') ?? PAGE_SIZE_BASE);
        offsets.push(offset);
        calls.push(url);
        if (control.slowFirstPage && offset === 0) {
          await delay(SLOW_RESPONSE_MS);
        }

        return HttpResponse.json({
          data: incidents.slice(offset, offset + limit),
          paging: { offset, limit, total: TOTAL },
        });
      }
    )
  );

  return control;
};

const expectPage = async (first: number, pageNumber: number) => {
  await expect
    .element(page.getByText(rowLabel(first), { exact: true }))
    .toBeVisible();
  await expect
    .element(page.getByTestId('page-indicator'))
    .toHaveTextContent(new RegExp(`${pageNumber}\\s*of\\s*3`));
};

describe('Incident Manager pagination', () => {
  test(
    'Next sends one request per page and keeps that page when page 1 answers late',
    async () => {
      const list = serveIncidents();
      await renderApp('/incident-manager');

      await expect
        .element(page.getByText(rowLabel(1), { exact: true }), {
          timeout: scaled(60_000),
        })
        .toBeVisible();

      await networkIdle();
      list.offsets.length = 0;
      list.slowFirstPage = true;

      await userEvent.click(page.getByTestId('next'));
      await expectPage(PAGE_SIZE_BASE + 1, 2);
      await userEvent.click(page.getByTestId('next'));
      await expectPage(2 * PAGE_SIZE_BASE + 1, 3);
      // networkIdle waits for every request in flight, so a page-1 request,
      // if one was sent, has answered before the rows are checked again.
      await networkIdle();

      expect(list.offsets).toEqual([PAGE_SIZE_BASE, 2 * PAGE_SIZE_BASE]);

      await expectPage(2 * PAGE_SIZE_BASE + 1, 3);

      expect(page.getByText(rowLabel(1), { exact: true }).query()).toBeNull();
      expect(new URL(location.href).searchParams.get('currentPage')).toBe('3');
    },
    scaled(90_000)
  );

  test(
    'a reload on page 3 fetches page 3, and Previous fetches page 2 once',
    async () => {
      const list = serveIncidents();
      await renderApp('/incident-manager?currentPage=3');

      await expectPage(2 * PAGE_SIZE_BASE + 1, 3);
      await networkIdle();

      expect(list.offsets).toEqual([2 * PAGE_SIZE_BASE]);

      list.offsets.length = 0;
      await userEvent.click(page.getByTestId('previous'));
      await expectPage(PAGE_SIZE_BASE + 1, 2);
      await networkIdle();

      expect(list.offsets).toEqual([PAGE_SIZE_BASE]);
    },
    scaled(90_000)
  );

  test(
    'a page size change sends the new limit and goes back to page 1',
    async () => {
      const list = serveIncidents();
      await renderApp('/incident-manager?currentPage=2');

      await expectPage(PAGE_SIZE_BASE + 1, 2);
      await networkIdle();
      list.calls.length = 0;

      await userEvent.click(page.getByTestId('page-size-selection-dropdown'));
      await userEvent.click(page.getByRole('menuitem', { name: '25 / Page' }));

      await expect
        .element(page.getByTestId('page-indicator'))
        .toHaveTextContent(/1\s*of\s*2/);
      await expect
        .element(page.getByTestId('page-size-selection-dropdown'))
        .toHaveTextContent('25 / Page');
      await expect
        .element(page.getByText(rowLabel(25), { exact: true }))
        .toBeVisible();

      await networkIdle();

      expect(
        list.calls.map(({ searchParams }) => [
          searchParams.get('offset'),
          searchParams.get('limit'),
        ])
      ).toEqual([['0', '25']]);
    },
    scaled(90_000)
  );
});

describe('Incident Manager incident list', () => {
  test(
    'lists each incident once, at its latest status',
    async () => {
      const acknowledged = makeTestCase(1);
      const open = makeTestCase(2);
      const calls = serveIncidentStatuses([
        makeIncident(acknowledged),
        makeIncident(acknowledged, TestCaseResolutionStatusTypes.ACK, {
          id: named('ack', 1).id,
          timestamp: 1_800_000_000_000,
        }),
        makeIncident(open),
      ]);
      await renderApp('/incident-manager');

      await expect
        .element(page.getByRole('link', { name: open.name }), {
          timeout: scaled(60_000),
        })
        .toBeVisible();

      await networkIdle();

      expect(calls.at(-1)?.searchParams.get('latest')).toBe('true');
      expect(
        page.getByRole('link', { name: acknowledged.name }).all()
      ).toHaveLength(1);
      await expect
        .element(page.getByText('Ack', { exact: true }))
        .toBeVisible();
      await expect
        .element(page.getByText('New', { exact: true }))
        .toBeVisible();
    },
    scaled(90_000)
  );
});

const ASSIGNEE: EntityReference = {
  id: uid('0a5519ee', 1),
  type: EntityType.USER,
  name: 'pw_incident_assignee',
  displayName: 'PW Incident Assignee',
  fullyQualifiedName: 'pw_incident_assignee',
};
const [NEW_CASE, ACK_CASE, ASSIGNED_CASE] = many(3, (i) => makeTestCase(i));
const FILTER_INCIDENTS = [
  makeIncident(NEW_CASE),
  makeIncident(ACK_CASE, TestCaseResolutionStatusTypes.ACK),
  makeIncident(ASSIGNED_CASE, TestCaseResolutionStatusTypes.Assigned, {
    testCaseResolutionStatusDetails: { assignee: ASSIGNEE },
  }),
];
const FILTER_PARAMS = [
  'assignee',
  'testCaseFQN',
  'testCaseResolutionStatusType',
  'startTs',
  'endTs',
  'dateField',
];

const incidentRow = (testCase: TestCase) =>
  page.getByTestId(`test-case-${testCase.name}`);
const dateFieldTrigger = () => page.getByTestId('sort-field-dropdown-trigger');
const dateRangeTrigger = () =>
  page
    .getByRole('group', { name: 'Date Range', exact: true })
    .getByRole('button');
const clearAll = () => page.getByTestId('incident-clear-filters');
const menu = () => page.getByTestId('drop-down-menu');

const openFilteredList = async () => {
  const calls = serveIncidentStatuses(FILTER_INCIDENTS);
  serveIncidentAssignees([ASSIGNEE]);
  const searches = serveSearch({
    [SearchIndex.TEST_CASE]: [NEW_CASE, ACK_CASE, ASSIGNED_CASE],
  });
  await renderApp('/incident-manager');

  await expect
    .element(incidentRow(NEW_CASE), { timeout: scaled(60_000) })
    .toBeVisible();

  await networkIdle();

  return {
    searches,
    /** The params of the latest list request. */
    sent: () => calls.at(-1)?.searchParams ?? new URLSearchParams(),
    calls,
  };
};

const expectRows = async (shown: TestCase[]) => {
  for (const testCase of shown) {
    await expect.element(incidentRow(testCase)).toBeVisible();
  }
  for (const testCase of [NEW_CASE, ACK_CASE, ASSIGNED_CASE]) {
    if (!shown.includes(testCase)) {
      await expect.element(incidentRow(testCase)).not.toBeInTheDocument();
    }
  }
};

const urlParam = (name: string) =>
  new URL(location.href).searchParams.get(name);

const chooseDateField = async (field: 'timestamp' | 'updatedAt') => {
  await userEvent.click(dateFieldTrigger());
  await userEvent.click(menu().getByTestId(field));

  await expect.element(menu()).not.toBeInTheDocument();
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

  return { startTs: String(start.getTime()), endTs: String(end.getTime() - 1) };
};

describe('Incident Manager date filters', () => {
  test(
    'the date field defaults to Created at and lists Created at and Updated at',
    async () => {
      const { sent } = await openFilteredList();

      await expect.element(dateFieldTrigger()).toHaveTextContent('Created at');
      expect(sent().has('dateField')).toBe(false);

      await userEvent.click(dateFieldTrigger());

      await expect
        .element(menu().getByTestId('timestamp'))
        .toHaveTextContent('Created at');
      await expect
        .element(menu().getByTestId('updatedAt'))
        .toHaveTextContent('Updated at');
    },
    scaled(90_000)
  );

  test(
    'Updated at, then Created at, each send their dateField, close the menu and stay in the URL',
    async () => {
      const { sent } = await openFilteredList();

      await chooseDateField('updatedAt');

      await expect.poll(() => sent().get('dateField')).toBe('updatedAt');
      await expect.element(dateFieldTrigger()).toHaveTextContent('Updated at');
      expect(urlParam('dateField')).toBe('updatedAt');

      await chooseDateField('timestamp');

      await expect.poll(() => sent().get('dateField')).toBe('timestamp');
      await expect.element(dateFieldTrigger()).toHaveTextContent('Created at');
      expect(urlParam('dateField')).toBe('timestamp');
    },
    scaled(90_000)
  );

  test(
    'a date range is sent and kept in the URL, and Clear all removes it',
    async () => {
      const { sent } = await openFilteredList();

      await expect
        .element(dateRangeTrigger())
        .toHaveTextContent('Select dates');
      await expect.element(clearAll()).not.toBeInTheDocument();

      const range = await applyToday();

      await expect.poll(() => sent().get('startTs')).toBe(range.startTs);
      expect(sent().get('endTs')).toBe(range.endTs);
      expect(urlParam('startTs')).toBe(range.startTs);
      expect(urlParam('endTs')).toBe(range.endTs);
      await expect
        .element(dateRangeTrigger())
        .not.toHaveTextContent('Select dates');

      await userEvent.click(clearAll());

      await expect.poll(() => sent().has('startTs')).toBe(false);
      expect(sent().has('endTs')).toBe(false);
      expect(urlParam('startTs')).toBeNull();
      expect(urlParam('endTs')).toBeNull();
      await expect
        .element(dateRangeTrigger())
        .toHaveTextContent('Select dates');
      await expect.element(clearAll()).not.toBeInTheDocument();
    },
    scaled(90_000)
  );
});

describe('Incident Manager filters', () => {
  test(
    'assignee, status, test case and date filters each reach the request, and Clear all drops them',
    async () => {
      const { sent, searches } = await openFilteredList();

      await userEvent.click(page.getByTestId('select-assignee'));
      await userEvent.click(
        page
          .getByTestId('select-owner-tabs')
          .getByRole('tab', { name: /Users/ })
      );
      await userEvent.fill(
        page.getByTestId('owner-select-users-search-bar'),
        ASSIGNEE.displayName ?? ''
      );
      await userEvent.click(
        page
          .getByTestId('owner-select-users-panel')
          .getByTestId('owner-option')
          .filter({ hasText: ASSIGNEE.displayName })
      );

      await expect.poll(() => sent().get('assignee')).toBe(ASSIGNEE.name);

      await expectRows([ASSIGNED_CASE]);

      await expect
        .element(page.getByTestId('select-assignee'))
        .toHaveTextContent(ASSIGNEE.displayName ?? '');

      await userEvent.click(page.getByTestId('select-assignee'));
      await userEvent.click(
        page.getByTestId('owner-select-users-panel').getByTestId('remove-owner')
      );

      await expect.poll(() => sent().has('assignee')).toBe(false);

      await expectRows([NEW_CASE, ACK_CASE, ASSIGNED_CASE]);

      await userEvent.click(page.getByTestId('status-select'));
      await userEvent.click(menu().getByTestId('Assigned'));

      await expect
        .poll(() => sent().get('testCaseResolutionStatusType'))
        .toBe(TestCaseResolutionStatusTypes.Assigned);

      await expectRows([ASSIGNED_CASE]);

      await userEvent.click(clearAll());

      await expect
        .poll(() => sent().has('testCaseResolutionStatusType'))
        .toBe(false);

      await expectRows([NEW_CASE, ACK_CASE, ASSIGNED_CASE]);

      await userEvent.click(page.getByTestId('test-case-select'));
      await userEvent.fill(menu().getByTestId('search-input'), NEW_CASE.name);

      // The picker searches 300 ms after typing and replaces its options; wait
      // for the filtered list so the click lands on an option that stays.
      await expect
        .element(menu().getByTestId(ACK_CASE.fullyQualifiedName ?? ''))
        .not.toBeInTheDocument();

      await userEvent.click(
        menu().getByTestId(NEW_CASE.fullyQualifiedName ?? '')
      );

      await expect
        .poll(() => sent().get('testCaseFQN'))
        .toBe(NEW_CASE.fullyQualifiedName);

      await expectRows([NEW_CASE]);

      expect(
        searches.some(
          (params) =>
            params.get('index') === SearchIndex.TEST_CASE &&
            params.get('q')?.includes(NEW_CASE.name)
        )
      ).toBe(true);

      await userEvent.click(clearAll());

      await expect.poll(() => sent().has('testCaseFQN')).toBe(false);

      await chooseDateField('updatedAt');
      const range = await applyToday();

      await expect.poll(() => sent().get('startTs')).toBe(range.startTs);
      expect(sent().get('endTs')).toBe(range.endTs);
      expect(sent().get('dateField')).toBe('updatedAt');

      await expectRows([NEW_CASE, ACK_CASE, ASSIGNED_CASE]);

      await userEvent.click(clearAll());

      await expect
        .poll(() => FILTER_PARAMS.filter((name) => sent().has(name)))
        .toEqual([]);
      await expect.element(clearAll()).not.toBeInTheDocument();
      expect(FILTER_PARAMS.filter((name) => urlParam(name) !== null)).toEqual(
        []
      );
    },
    scaled(120_000)
  );
});
