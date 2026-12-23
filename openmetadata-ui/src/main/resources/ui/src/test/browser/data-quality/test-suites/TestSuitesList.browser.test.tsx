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
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { BundleSuiteBulkAddRequestClass } from '../../../../generated/api/tests/bundleSuiteBulkAddRequest';
import { TestCaseStatus } from '../../../../generated/tests/testCase';
import { TestSuite } from '../../../../generated/tests/testSuite';
import {
  makeBasicTestSuite,
  makeLogicalTestSuite,
  makeTestCase,
  serveDataQualityReport,
  serveTestCases,
  serveTestSuites,
} from '../../fixtures/dataQuality';
import { many, named } from '../../fixtures/entities';
import { offsetPage, serveSearch } from '../../fixtures/paging';
import { makeTable, TABLE_FQN } from '../../fixtures/table';
import { worker } from '../../msw';
import { networkIdle } from '../../network';
import { renderApp } from '../../renderWithApp';
import { scaled } from '../../timeouts';

const withTests = makeBasicTestSuite(makeTable(), {
  tests: [{ id: makeTestCase(1).id ?? '', type: 'testCase' }],
});
const emptyTable = makeTable({
  ...named('table', 2, 'sample_data.ecommerce_db.shopify'),
});
const empty = makeBasicTestSuite(emptyTable);
const bundles = [1, 2].map((i) => makeLogicalTestSuite(i, [makeTestCase(i)]));

beforeEach(() => {
  serveDataQualityReport();
});

describe('Data Quality test suites list', () => {
  test(
    'Table Suites lists table suites with tests; Bundle Suites lists bundles',
    async () => {
      const calls = serveTestSuites([withTests, empty, ...bundles]);
      await renderApp('/data-quality/test-suites');

      await expect
        .element(page.getByText(withTests.basicEntityReference?.name ?? ''), {
          timeout: scaled(60_000),
        })
        .toBeVisible();

      await networkIdle();

      expect(calls.at(-1)?.searchParams.get('testSuiteType')).toBe('basic');
      expect(page.getByText(emptyTable.name).query()).toBeNull();

      await userEvent.click(page.getByTestId('bundle-suite-radio-btn'));

      await expect
        .element(page.getByText(bundles[0].displayName ?? ''))
        .toBeVisible();

      await networkIdle();

      expect(calls.at(-1)?.searchParams.get('testSuiteType')).toBe('logical');
      expect(
        page.getByText(withTests.basicEntityReference?.name ?? '').query()
      ).toBeNull();
    },
    scaled(90_000)
  );
});

const lastParams = (calls: URL[]) => calls.at(-1)?.searchParams;

describe('Data Quality test suites list: stale responses and paging', () => {
  test(
    'switching to Bundle Suites while the Table Suites response is in flight keeps the bundle rows',
    async () => {
      serveTestSuites([withTests, ...bundles]);
      let releaseBasic = () => {};
      const basicHeld = new Promise<void>((resolve) => {
        releaseBasic = resolve;
      });
      let basicRequests = 0;
      worker.use(
        http.get(
          '/api/v1/dataQuality/testSuites/search/list',
          async ({ request }) => {
            const url = new URL(request.url);
            if (url.searchParams.get('testSuiteType') !== 'basic') {
              return undefined;
            }
            basicRequests++;
            await basicHeld;

            return HttpResponse.json(offsetPage([withTests], url));
          }
        )
      );
      await renderApp('/data-quality/test-suites/table-suites');
      const tableSuite = page
        .getByTestId('test-suite-table')
        .getByText(withTests.basicEntityReference?.name ?? '');

      await expect
        .poll(() => basicRequests, { timeout: scaled(60_000) })
        .toBeGreaterThan(0);

      await userEvent.click(page.getByTestId('bundle-suite-radio-btn'));

      await expect.element(page.getByTestId(bundles[0].name)).toBeVisible();

      releaseBasic();
      await networkIdle();

      await expect.element(page.getByTestId(bundles[0].name)).toBeVisible();
      expect(tableSuite.query()).toBeNull();
    },
    scaled(90_000)
  );

  test(
    'a search from page 2 of Bundle Suites restarts at page 1 and finds the suite',
    async () => {
      const suites = many(20, (i) => makeLogicalTestSuite(i));
      const calls = serveTestSuites(suites);
      const indicator = page.getByTestId('page-indicator');
      await renderApp('/data-quality/test-suites/bundle-suites?pageSize=15');

      await expect
        .element(page.getByTestId(suites[0].name), {
          timeout: scaled(60_000),
        })
        .toBeVisible();
      await expect.element(indicator).toHaveTextContent(/1\s*of\s*2/);

      await userEvent.click(page.getByTestId('next'));

      await expect.element(page.getByTestId(suites[15].name)).toBeVisible();
      await expect.element(indicator).toHaveTextContent(/2\s*of\s*2/);
      expect(lastParams(calls)?.get('offset')).toBe('15');

      // Suite 3 is on page 1 only. Keeping the page-2 offset for this
      // one-row search showed the empty state instead (OpenMetadata#33399).
      await userEvent.fill(page.getByTestId('searchbar'), suites[2].name);

      await expect.element(page.getByTestId(suites[2].name)).toBeVisible();
      expect(lastParams(calls)?.get('q')).toBe(suites[2].name);
      expect(lastParams(calls)?.get('offset')).toBe('0');
      expect(lastParams(calls)?.get('testSuiteType')).toBe('logical');

      await userEvent.clear(page.getByTestId('searchbar'));

      await expect.element(page.getByTestId(suites[0].name)).toBeVisible();
      await expect.element(indicator).toHaveTextContent(/1\s*of\s*2/);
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

describe('Bundle suite create form', () => {
  beforeEach(() => {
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
  });

  test(
    'Status, Test Type, Table and Column filters send their parameters and clear back; select all toggles every row',
    async () => {
      serveTestSuites(bundles);
      const testCases = many(3, (i) => makeTestCase(i));
      const calls = serveTestCases(testCases);
      await renderApp('/data-quality/test-suites/bundle-suites');

      await userEvent.click(page.getByTestId('add-test-suite-btn'), {
        timeout: scaled(60_000),
      });

      const firstRow = page.getByRole('checkbox', {
        name: testCases[0].displayName,
      });

      await expect.element(firstRow).toBeInTheDocument();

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
      expect(lastParams(calls)?.get('includeAllTests')).toBe('true');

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

      const selectAll = page.getByTestId('select-all-test-cases');
      await userEvent.click(selectAll);

      await expect.element(firstRow).toBeChecked();

      await userEvent.click(selectAll);

      await expect.element(firstRow).not.toBeChecked();
    },
    scaled(90_000)
  );

  test(
    'a failed test case add leaves no suite behind, so Create works again with the same name',
    async () => {
      const testCases = many(2, (i) => makeTestCase(i));
      const suite = makeLogicalTestSuite(9);
      const suites: TestSuite[] = [];
      serveTestSuites(suites);
      serveTestCases(testCases);
      let failBulkAdd = true;
      worker.use(
        http.post('/api/v1/dataQuality/testSuites', () => {
          if (suites.length > 0) {
            return HttpResponse.json(
              { code: 409, message: 'Entity already exists' },
              { status: 409 }
            );
          }
          suites.push(suite);

          return HttpResponse.json(suite, { status: 201 });
        }),
        http.put(
          '/api/v1/dataQuality/testCases/logicalTestCases/bulk',
          async ({ request }) => {
            if (failBulkAdd) {
              return HttpResponse.json(
                { code: 400, message: 'One or more test cases do not exist.' },
                { status: 400 }
              );
            }
            const { selection } =
              (await request.json()) as BundleSuiteBulkAddRequestClass;
            suites[0] = {
              ...suite,
              tests: selection.ids?.map((id) => ({ id, type: 'testCase' })),
            };

            return HttpResponse.json(suites[0]);
          }
        ),
        http.delete(
          '/api/v1/dataQuality/testSuites/:id',
          ({ params, request }) => {
            // A soft-deleted suite keeps its name, so only a hard delete frees it.
            const hardDelete = new URL(request.url).searchParams.get(
              'hardDelete'
            );
            if (params.id === suite.id && hardDelete === 'true') {
              suites.length = 0;
            }

            return HttpResponse.json(suite);
          }
        )
      );
      await renderApp('/data-quality/test-suites/bundle-suites');

      await userEvent.click(page.getByTestId('add-test-suite-btn'), {
        timeout: scaled(60_000),
      });
      await userEvent.fill(
        page.getByTestId('test-suite-name').getByRole('textbox'),
        suite.name
      );
      await userEvent.click(page.getByTestId(`checkbox-${testCases[0].name}`));

      await expect
        .element(page.getByRole('checkbox', { name: testCases[0].displayName }))
        .toBeChecked();

      await userEvent.click(page.getByTestId('submit-button'));

      await expect
        .element(page.getByText('One or more test cases do not exist.'))
        .toBeVisible();
      expect(suites).toEqual([]);

      failBulkAdd = false;
      await userEvent.click(page.getByTestId('submit-button'));

      await expect
        .poll(() => location.pathname)
        .toBe(`/test-suites/${suite.fullyQualifiedName}`);

      await networkIdle();

      expect(suites).toHaveLength(1);
      expect(suites[0].tests?.map(({ id }) => id)).toEqual([testCases[0].id]);
    },
    scaled(90_000)
  );
});
