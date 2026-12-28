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
 * The AI-mode test case page's breadcrumb leads with where the user came
 * from. The listing hands its trail over as react-router navigation state
 * (`location.state.breadcrumbData`); the asset trail (service > database >
 * schema > table) is only the fallback for a deep link.
 */
import { http, HttpResponse } from 'msw';
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { TestCase, TestCaseStatus } from '../../../../generated/tests/testCase';
import { IncidentGroupBy } from '../../../../generated/tests/testCaseIncidentGroup';
// Registers the `getByCSS` locator.
import { serveObservability } from '../../app-mode/appMode';
import '../../entity-matrix/entityMatrix';
import {
  makeIncident,
  makeIncidentGroup,
  makeTestCase,
  makeTestCaseResult,
  remount,
  serveIncidentGroups,
  serveTestCasePage,
  serveTestCases,
} from '../../fixtures/dataQuality';
import { ADMIN, servePersona } from '../../fixtures/personas';
import { makeTable } from '../../fixtures/table';
import { worker } from '../../msw';
import { currentUrl, renderAiApp } from '../../renderWithApp';
import { scaled, suiteTimeout } from '../../timeouts';

const TEST_CASE = makeTestCase(1);
const INCIDENT_TEST_CASE = makeTestCase(2, {
  status: TestCaseStatus.Failed,
  testCaseResult: makeTestCaseResult(Date.now(), TestCaseStatus.Failed),
});
const INCIDENT = makeIncident(INCIDENT_TEST_CASE);
const TABLE = makeTable();
const TABLE_GROUP = makeIncidentGroup(IncidentGroupBy.Table, {
  id: TABLE.id,
  name: TABLE.name,
  fullyQualifiedName: TABLE.fullyQualifiedName,
});

/**
 * Scoped to the detail header: the page shell renders a `breadcrumb` of its
 * own.
 */
const detailBreadcrumb = () =>
  page.getByTestId('test-case-header-container').getByTestId('breadcrumb');

/**
 * The module crumb always heads the trail, so the origin the trail leads with
 * is the second link. Links, not text: the collapse "..." is a button.
 */
const trailLink = (index: number) =>
  detailBreadcrumb().getByRole('link').nth(index);

const currentCrumb = () => detailBreadcrumb().getByCSS('[aria-current="page"]');

const expectDetailPage = async () => {
  await expect
    .element(page.getByTestId('test-case-detail-page'), {
      timeout: scaled(60_000),
    })
    .toBeVisible();
  await expect.element(detailBreadcrumb()).toBeVisible();
};

/**
 * Records each read of a test case by FQN; the request falls through to the
 * handler `serveTestCasePage` registered, so register this after it.
 */
const recordTestCaseReads = () => {
  const reads: URL[] = [];
  worker.use(
    http.get('/api/v1/dataQuality/testCases/name/:fqn', ({ request }) => {
      reads.push(new URL(request.url));
    })
  );

  return reads;
};

/** The detail page read `testCase` by its FQN, with what its header shows. */
const expectReadByFqn = (reads: URL[], testCase: TestCase) => {
  const read = reads.at(-1);

  expect(decodeURIComponent(read?.pathname ?? '')).toBe(
    `/api/v1/dataQuality/testCases/name/${testCase.fullyQualifiedName}`
  );
  expect(read?.searchParams.get('fields')?.split(',')).toEqual(
    expect.arrayContaining(['testDefinition', 'testSuite', 'owners'])
  );
};

const openFromDataQualityList = async (testCase: TestCase) => {
  await renderAiApp('/observability/data-quality/test-cases');

  const link = page.getByTestId(testCase.name).getByRole('link');

  await expect.element(link, { timeout: scaled(60_000) }).toBeVisible();

  await userEvent.click(link);
  await expectDetailPage();
};

/**
 * A reload: the app mounts again on the same URL with nothing cached. The
 * browser keeps `history.state` on the session-history entry, so it is put
 * back once `renderAiApp` has set the URL, before the router reads it.
 */
const reload = async () => {
  const url = currentUrl();
  const state: unknown = history.state;
  await remount(() =>
    renderAiApp(url, ADMIN.user, {
      wrap: (app) => {
        history.replaceState(state, '', url);

        return app;
      },
    })
  );
  await expectDetailPage();
};

describe(
  'AI Observability — test case detail breadcrumb origin',
  suiteTimeout(180_000),
  () => {
    beforeEach(() => {
      servePersona(ADMIN);
      serveObservability();
      // The test cases list's table and tag filters list their options.
      worker.use(
        http.get('/api/v1/search/query', () =>
          HttpResponse.json({ hits: { total: { value: 0 }, hits: [] } })
        )
      );
    });

    test('leads with Data Quality when opened from the test cases tab', async () => {
      serveTestCases([TEST_CASE]);
      serveTestCasePage(TEST_CASE);
      const reads = recordTestCaseReads();
      await openFromDataQualityList(TEST_CASE);

      await expect.element(trailLink(1)).toHaveAccessibleName('Data Quality');
      await expect.element(currentCrumb()).toHaveTextContent(TEST_CASE.name);

      expectReadByFqn(reads, TEST_CASE);
    });

    test('keeps the Data Quality origin when switching tabs on the detail page', async () => {
      serveTestCases([TEST_CASE]);
      serveTestCasePage(TEST_CASE);
      const reads = recordTestCaseReads();
      await openFromDataQualityList(TEST_CASE);

      await expect.element(trailLink(1)).toHaveAccessibleName('Data Quality');

      expectReadByFqn(reads, TEST_CASE);

      // Index rather than a name, so the guard holds whichever optional tabs
      // the test case exposes.
      const secondTab = page.getByTestId('tabs').getByRole('tab').nth(1);
      await userEvent.click(secondTab);

      await expect.element(secondTab).toHaveAttribute('aria-selected', 'true');
      await expect.element(trailLink(1)).toHaveAccessibleName('Data Quality');
    });

    test('leads with Incident Manager when opened from the incident listing', async () => {
      serveTestCasePage(INCIDENT_TEST_CASE, { incident: INCIDENT });
      // After the test case page: its `/dataQuality/testCases/:id` read would
      // otherwise answer the incident list too.
      const server = serveIncidentGroups(
        [TABLE_GROUP],
        [INCIDENT],
        [INCIDENT_TEST_CASE]
      );
      const listing = `/observability/incident-manager?groupBy=table&testCaseFQN=${encodeURIComponent(
        INCIDENT_TEST_CASE.fullyQualifiedName ?? ''
      )}`;
      await renderAiApp(listing);

      const groupName = page
        .getByTestId('incident-groups-table')
        .getByRole('rowheader');

      await expect
        .element(groupName, { timeout: scaled(60_000) })
        .toBeVisible();

      await userEvent.click(groupName);
      await userEvent.click(
        page
          .getByRole('dialog', { name: 'Incident group' })
          .getByRole('link', { name: INCIDENT_TEST_CASE.name })
      );
      await expectDetailPage();

      await expect
        .element(trailLink(1))
        .toHaveAccessibleName('Incident Manager');
      await expect
        .element(currentCrumb())
        .toHaveTextContent(INCIDENT_TEST_CASE.name);

      const listingReads = server.groupRequests.length;

      // The crumb returns to the listing as it was left, filters included.
      await userEvent.click(trailLink(1));

      await expect.poll(currentUrl).toBe(listing);
      await expect
        .poll(() => server.groupRequests.length)
        .toBeGreaterThan(listingReads);
      expect(server.groupRequests.at(-1)?.searchParams.get('testCaseFQN')).toBe(
        INCIDENT_TEST_CASE.fullyQualifiedName
      );
    });

    test('keeps the origin across a reload, since history state survives', async () => {
      serveTestCases([TEST_CASE]);
      serveTestCasePage(TEST_CASE);
      const reads = recordTestCaseReads();
      await openFromDataQualityList(TEST_CASE);

      await expect.element(trailLink(1)).toHaveAccessibleName('Data Quality');

      const from = reads.length;
      await reload();

      await expect.element(trailLink(1)).toHaveAccessibleName('Data Quality');

      // The reloaded page read the test case again rather than reusing a cache.
      expectReadByFqn(reads.slice(from), TEST_CASE);
    });

    test('always heads the trail with the observability module crumb', async () => {
      serveTestCasePage(TEST_CASE);
      await renderAiApp(
        `/observability/test-case/${TEST_CASE.fullyQualifiedName}/test-case-results`
      );
      await expectDetailPage();

      await expect.element(trailLink(0)).toHaveAccessibleName('Observability');
    });
  }
);
