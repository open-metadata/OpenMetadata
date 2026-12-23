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
 * A bundle (logical) test suite's details page, `/test-suites/<fqn>` in
 * Classic mode and `/observability/test-suites/<fqn>` in AI mode: searching,
 * paging and bulk-removing its test cases, the add-test-cases modal, and the
 * domain and owner pickers in its header.
 */
import { http, HttpResponse } from 'msw';
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  IngestionPipeline,
  PipelineType,
} from '../../../../generated/entity/services/ingestionPipelines/ingestionPipeline';
import { TestCase, TestCaseStatus } from '../../../../generated/tests/testCase';
import { TestSuite } from '../../../../generated/tests/testSuite';
import {
  servePickers,
  setUserOwners,
  toggleDomain,
  USERS,
} from '../../entity-matrix/entityMatrix';
import {
  makeLogicalTestSuite,
  makeTestCase,
  serveDataQualityReport,
  serveTestCases,
  serveTestSuitePipelines,
} from '../../fixtures/dataQuality';
import { DOMAINS } from '../../fixtures/domains';
import { many, uid } from '../../fixtures/entities';
import { serveEntity } from '../../fixtures/entityPage';
import { serveSearch } from '../../fixtures/paging';
import { ADMIN, servePersona } from '../../fixtures/personas';
import { makeTable, TABLE_FQN } from '../../fixtures/table';
import { EMPTY_LIST, worker } from '../../msw';
import { networkIdle } from '../../network';
import { renderAiApp, renderApp } from '../../renderWithApp';
import { scaled } from '../../timeouts';

const lastParams = (calls: URL[]) => calls.at(-1)?.searchParams;

/**
 * A bundle suite holding `count` test cases, plus `outside` test cases in no
 * suite, served as the server answers the suite page: the suite by name
 * (PATCH applied), the test cases from search, and the bulk remove, which
 * unlinks the cases from both.
 */
const serveSuite = (count: number, outside = 0) => {
  const suite = makeLogicalTestSuite(1);
  const testCases = many(count + outside, (i) =>
    makeTestCase(i, { testSuites: i <= count ? [suite] : [] })
  );
  const suiteWithTests: TestSuite = {
    ...makeLogicalTestSuite(1, testCases.slice(0, count)),
    id: suite.id ?? '',
  };
  const server = serveEntity('dataQuality/testSuites', {
    ...suiteWithTests,
    id: suite.id ?? '',
  });
  const calls = serveTestCases(testCases);
  const removed: unknown[] = [];
  worker.use(
    http.post(
      '/api/v1/dataQuality/testCases/logicalTestCases/bulk/remove',
      async ({ request }) => {
        const body = (await request.json()) as { testCaseIds: string[] };
        removed.push(body);
        testCases.forEach((testCase, index) => {
          if (body.testCaseIds.includes(testCase.id ?? '')) {
            testCases[index] = { ...testCase, testSuites: [] };
          }
        });
        const current = server.current();
        server.replace({
          ...current,
          tests: current.tests?.filter(
            ({ id }) => !body.testCaseIds.includes(id)
          ),
        });

        return HttpResponse.json(server.current());
      }
    )
  );

  return { suite: suiteWithTests, testCases, server, calls, removed };
};

const makePipeline = (i: number, suite: TestSuite): IngestionPipeline => ({
  id: uid('91be0000', i),
  name: `bundle_pipeline_${i}`,
  fullyQualifiedName: `${suite.fullyQualifiedName}.bundle_pipeline_${i}`,
  pipelineType: PipelineType.TestSuite,
  airflowConfig: {},
  sourceConfig: { config: {} },
  service: {
    id: suite.id ?? '',
    type: 'testSuite',
    name: suite.name,
    fullyQualifiedName: suite.fullyQualifiedName,
  },
});

const testCaseRow = (testCase: TestCase) =>
  page.getByRole('row').filter({ hasText: testCase.displayName });

beforeEach(() => {
  servePersona(ADMIN);
  serveDataQualityReport();
  // The AI shell counts the signed-in user's open tasks.
  worker.use(
    http.get('/api/v1/tasks/visible', () => HttpResponse.json(EMPTY_LIST))
  );
});

describe.each([
  { mode: 'Classic', prefix: '/test-suites', mount: renderApp },
  { mode: 'AI', prefix: '/observability/test-suites', mount: renderAiApp },
])('Bundle suite test cases ($mode mode)', ({ prefix, mount }) => {
  test(
    'the search sends q as typed, with the suite id, and lists only the match',
    async () => {
      const { suite, testCases, calls } = serveSuite(2);
      await mount(`${prefix}/${suite.fullyQualifiedName}`);

      await expect
        .element(testCaseRow(testCases[1]), { timeout: scaled(60_000) })
        .toBeVisible();

      // An upper-cased fragment of the name: the server matches it
      // case-insensitively (TestCaseResourceIT covers that).
      const query = testCases[0].name.slice(-7).toUpperCase();
      await userEvent.fill(
        page.getByTestId('test-suite-test-case-search'),
        query
      );

      await expect.poll(() => lastParams(calls)?.get('q')).toBe(query);
      expect(lastParams(calls)?.get('testSuiteId')).toBe(suite.id);
      await expect.element(testCaseRow(testCases[1])).not.toBeInTheDocument();
      await expect.element(testCaseRow(testCases[0])).toBeVisible();
    },
    scaled(90_000)
  );

  test(
    'a reload on page three lists page three, and Previous goes to page two',
    async () => {
      // Four pages of 15.
      const { suite, testCases, calls } = serveSuite(50);
      const indicator = page.getByTestId('page-indicator');
      await mount(`${prefix}/${suite.fullyQualifiedName}?currentPage=3`);

      await expect
        .element(testCaseRow(testCases[30]), { timeout: scaled(60_000) })
        .toBeVisible();
      await expect.element(indicator).toHaveTextContent('Page 3 of 4');
      await expect.element(testCaseRow(testCases[0])).not.toBeInTheDocument();

      await userEvent.click(page.getByTestId('previous'));

      await expect.element(testCaseRow(testCases[15])).toBeVisible();
      await expect.element(indicator).toHaveTextContent('Page 2 of 4');
      expect(calls.map((url) => url.searchParams.get('offset'))).toEqual([
        '30',
        '15',
      ]);
    },
    scaled(90_000)
  );

  test(
    'paging the pipelines past the last page of test cases stays on that page',
    async () => {
      // One page of test cases, two pages of pipelines.
      const { suite, testCases } = serveSuite(1);
      serveTestSuitePipelines(
        [suite],
        many(20, (i) => makePipeline(i, suite))
      );
      const indicator = page.getByTestId('page-indicator');
      await mount(`${prefix}/${suite.fullyQualifiedName}`);
      await userEvent.click(page.getByRole('tab', { name: /Pipelines/ }), {
        timeout: scaled(60_000),
      });

      await expect.element(indicator).toHaveTextContent('Page 1 of 2');

      await userEvent.click(page.getByTestId('next'));

      await expect
        .element(page.getByText('bundle_pipeline_20', { exact: true }))
        .toBeVisible();

      // Both tabs read the page from the URL, so the test case list reacts too.
      await networkIdle();

      await expect.element(indicator).toHaveTextContent('Page 2 of 2');

      await userEvent.click(page.getByRole('tab', { name: /Test Cases/ }));

      await expect.element(testCaseRow(testCases[0])).toBeVisible();
      await expect.element(indicator).toHaveTextContent('Page 1 of 1');
    },
    scaled(90_000)
  );

  test(
    'removes two selected test cases in one request and keeps the third',
    async () => {
      const { suite, testCases, removed } = serveSuite(3);
      const [kept, ...toRemove] = testCases;
      await mount(`${prefix}/${suite.fullyQualifiedName}`);

      await expect
        .element(testCaseRow(kept), { timeout: scaled(60_000) })
        .toBeVisible();

      // The selection bar joins the header row instead of inserting a row
      // above the table, so selecting must not push the rows down.
      const search = page.getByTestId('test-suite-test-case-search');
      const offset = () =>
        testCaseRow(kept).element().getBoundingClientRect().top -
        search.element().getBoundingClientRect().top;
      const before = offset();

      for (const testCase of toRemove) {
        await userEvent.click(
          testCaseRow(testCase).getByCSS('label[slot="selection"]')
        );
      }

      await expect
        .element(page.getByText('2 test case(s) selected'))
        .toBeVisible();
      expect(offset()).toBe(before);
      expect(
        page.getByTestId('add-selected-to-bundle-suite').query()
      ).toBeNull();

      await userEvent.click(page.getByTestId('bulk-remove-test-cases'));

      const confirm = page.getByRole('dialog').getByTestId('save-button');

      await expect.element(confirm).toHaveClass('tw:bg-error-solid');

      await userEvent.click(confirm);

      await expect.poll(() => removed).toHaveLength(1);
      expect(removed[0]).toEqual({
        testSuiteId: suite.id,
        testCaseIds: toRemove.map(({ id }) => id),
      });

      for (const testCase of toRemove) {
        await expect.element(testCaseRow(testCase)).not.toBeInTheDocument();
      }

      await expect.element(testCaseRow(kept)).toBeVisible();
      await expect
        .element(page.getByTestId('bulk-remove-test-cases'))
        .not.toBeInTheDocument();
    },
    scaled(90_000)
  );
});

const COLUMN = 'order_col_001';

const applyFilter = async (label: string, option: string) => {
  await userEvent.click(page.getByTestId(`search-dropdown-${label}`));
  await userEvent.click(page.getByTestId(option));
  await userEvent.click(page.getByTestId('update-btn'));
};

describe('Bundle suite details (Classic mode)', () => {
  test(
    'the add test cases modal keeps its footer in view, filters, selects all and cancels without a request',
    async () => {
      // Enough rows for the modal's list to scroll.
      const { suite, testCases, calls } = serveSuite(1, 20);
      serveSearch('table', [makeTable()]);
      worker.use(
        http.get('/api/v1/search/aggregate', ({ request }) => {
          const field = new URL(request.url).searchParams.get('field');

          return HttpResponse.json({
            hits: { total: { value: 0 }, hits: [] },
            aggregations: {
              [`sterms#${field}`]: { buckets: [{ key: COLUMN }] },
            },
          });
        })
      );
      const writes: string[] = [];
      worker.use(
        http.put(
          '/api/v1/dataQuality/testCases/logicalTestCases/bulk',
          ({ request }) => {
            writes.push(request.url);

            return HttpResponse.json(suite);
          }
        )
      );
      await renderApp(`/test-suites/${suite.fullyQualifiedName}`);

      await userEvent.click(page.getByTestId('add-test-case-btn'), {
        timeout: scaled(60_000),
      });

      const dialog = page.getByRole('dialog', { name: 'Add Test Cases' });
      const submit = dialog.getByTestId('submit');
      const cancel = dialog.getByTestId('cancel');
      const selectAll = dialog.getByTestId('select-all-test-cases');

      await expect.element(selectAll).toBeVisible();

      const submitBox = submit.element().getBoundingClientRect();
      const cancelBox = cancel.element().getBoundingClientRect();

      // The footer sits outside the modal's scroll area, so the actions stay
      // in view however long the list is.
      const scrollsTheFooter = () => {
        for (
          let parent = submit.element().parentElement;
          parent;
          parent = parent.parentElement
        ) {
          if (
            /auto|scroll/.test(getComputedStyle(parent).overflowY) &&
            parent.scrollHeight > parent.clientHeight
          ) {
            return true;
          }
        }

        return false;
      };

      expect(submitBox.bottom).toBeLessThanOrEqual(window.innerHeight);
      expect(scrollsTheFooter()).toBe(false);
      expect(
        Math.abs(
          cancelBox.top +
            cancelBox.height / 2 -
            submitBox.top -
            submitBox.height / 2
        )
      ).toBeLessThan(1);

      await applyFilter('Test Type', 'table');

      await expect
        .poll(() => lastParams(calls)?.get('testCaseType'))
        .toBe('table');

      await applyFilter('Status', TestCaseStatus.Success);

      await expect
        .poll(() => lastParams(calls)?.get('testCaseStatus'))
        .toBe(TestCaseStatus.Success);

      await applyFilter('Table', TABLE_FQN);

      await expect
        .poll(() => lastParams(calls)?.get('entityLink'))
        .toBe(`<#E::table::${TABLE_FQN}>`);

      await applyFilter('Column', COLUMN);

      await expect
        .poll(() => lastParams(calls)?.get('columnName'))
        .toBe(COLUMN);

      await applyFilter('Test Type', 'all');
      await applyFilter('Table', TABLE_FQN);
      await applyFilter('Column', COLUMN);
      await applyFilter('Status', TestCaseStatus.Success);

      await expect
        .poll(() =>
          ['testCaseType', 'testCaseStatus', 'entityLink', 'columnName'].filter(
            (key) => lastParams(calls)?.has(key)
          )
        )
        .toEqual([]);

      // Test case 1 is in the suite already, so it starts checked.
      const inSuite = dialog.getByRole('checkbox', {
        name: testCases[0].displayName,
      });
      const notInSuite = dialog.getByRole('checkbox', {
        name: testCases[1].displayName,
      });

      await expect.element(inSuite).toBeChecked();
      await expect.element(notInSuite).not.toBeChecked();
      expect(
        dialog.getByTestId('select-all-total-test-cases').query()
      ).toBeNull();

      await userEvent.click(selectAll);

      await expect.element(notInSuite).toBeChecked();

      await userEvent.click(selectAll);

      await expect.element(notInSuite).not.toBeChecked();
      await expect.element(inSuite).not.toBeChecked();

      // A pending selection is dropped by Cancel, not submitted.
      await userEvent.click(selectAll);

      await expect.element(notInSuite).toBeChecked();

      await userEvent.click(cancel);

      await expect.element(dialog).not.toBeInTheDocument();

      await networkIdle();

      expect(writes).toEqual([]);
    },
    scaled(90_000)
  );

  test(
    'adds, replaces and removes the domain, and adds then removes a user owner',
    async () => {
      servePickers();
      const { suite, server } = serveSuite(1);
      await renderApp(`/test-suites/${suite.fullyQualifiedName}`);

      await expect
        .element(page.getByTestId('add-domain'), { timeout: scaled(60_000) })
        .toBeVisible();

      const domainsOf = () =>
        (server.current().domains ?? []).map(
          ({ fullyQualifiedName }) => fullyQualifiedName
        );

      await toggleDomain(DOMAINS[0]);

      await expect.poll(domainsOf).toEqual([DOMAINS[0].fullyQualifiedName]);

      await toggleDomain(DOMAINS[1]);

      await expect.poll(domainsOf).toEqual([DOMAINS[1].fullyQualifiedName]);

      await toggleDomain(DOMAINS[1]);

      await expect.poll(domainsOf).toEqual([]);

      const ownerIds = () =>
        (server.current().owners ?? []).map(({ id }) => id);

      await setUserOwners([USERS[0]]);

      await expect.poll(ownerIds).toEqual([USERS[0].id]);
      await expect
        .element(page.getByTestId(USERS[0].displayName))
        .toBeVisible();

      await setUserOwners([]);

      await expect.poll(ownerIds).toEqual([]);
      expect(server.patches).toHaveLength(5);
    },
    scaled(90_000)
  );
});

describe('Bundle suite details (AI mode)', () => {
  test(
    'the rename modal overlay covers the page tabs',
    async () => {
      const { suite, server } = serveSuite(1);
      await renderAiApp(
        `/observability/test-suites/${suite.fullyQualifiedName}`
      );

      const tabList = page.getByTestId('tabs-root').getByRole('tablist');

      await expect.element(tabList, { timeout: scaled(60_000) }).toBeVisible();

      // Hit-testing alone cannot see a scrim the tabs paint through (or a transparent one), so
      // compare the tab strip's rendered pixels before and after the modal opens.
      const beforeModal = await page.screenshot({
        element: tabList,
        save: false,
      });

      await userEvent.click(page.getByTestId('manage-button'));
      await userEvent.click(page.getByRole('menuitem', { name: /Rename/ }));

      const dialog = page.getByTestId('entity-name-modal');

      await expect.element(dialog.getByText('Edit Display Name')).toBeVisible();

      const afterModal = await page.screenshot({
        element: tabList,
        save: false,
      });

      expect(afterModal).not.toBe(beforeModal);

      const tabs = tabList.element().getBoundingClientRect();
      const hit = document.elementFromPoint(
        tabs.left + tabs.width / 2,
        tabs.top + tabs.height / 2
      );

      // The topmost element at the tabs' centre is the overlay holding the dialog.
      expect(hit?.contains(dialog.element())).toBe(true);
      // The tabs' z-10 stays scoped to the page shell, under the scrim.
      await expect
        .element(page.getByTestId('test-suite-detail-page'))
        .toHaveStyle({ isolation: 'isolate' });
      expect(server.patches).toEqual([]);
    },
    scaled(90_000)
  );
});
