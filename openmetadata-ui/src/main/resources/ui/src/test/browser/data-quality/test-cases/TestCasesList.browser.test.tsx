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
 * The Data Quality test cases list (`/data-quality/test-cases`, and
 * `/observability/data-quality/test-cases` in AI mode) served by the shared
 * Data Quality fixtures. It pages the search-backed list by offset. Which rows
 * each filter returns is the server's job (TestCaseResourceIT); these tests
 * check what the page sends and shows.
 */
import { http, HttpResponse } from 'msw';
import { afterEach, beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { ResourceEntity } from '../../../../enums/permissions.enum';
import { Operation } from '../../../../generated/entity/policies/policy';
import { TestCase, TestCaseStatus } from '../../../../generated/tests/testCase';
import { queryClient } from '../../../../queryClient';
// Registers the `getByCSS` locator.
import '../../entity-matrix/entityMatrix';
import {
  makeLogicalTestSuite,
  makeTestCase,
  serveDataQualityReport,
  serveTestCasePage,
  serveTestCases,
  serveTestSuites,
  TEST_CASE_VIEWER,
} from '../../fixtures/dataQuality';
import { DATA_PRODUCTS } from '../../fixtures/domains';
import { many, named } from '../../fixtures/entities';
import { serveSearch } from '../../fixtures/paging';
import { ADMIN, Persona, servePersona } from '../../fixtures/personas';
import { makeDatabaseService } from '../../fixtures/services';
import { makeTable, TABLE_FQN } from '../../fixtures/table';
import { PII_NONE, serveTiers } from '../../fixtures/tags';
import { EMPTY_LIST, worker } from '../../msw';
import { networkIdle } from '../../network';
import { currentUrl, renderAiApp, renderApp } from '../../renderWithApp';
import { scaled } from '../../timeouts';
import { dashboardReport } from '../dashboard/dashboard';

const TOTAL = 25;
const PAGE_SIZE = 15;

// Every fifth test case failed its last run.
const testCases = many(TOTAL, (i) =>
  makeTestCase(i, {
    status: i % 5 === 0 ? TestCaseStatus.Failed : TestCaseStatus.Success,
  })
);

// Can read every test case (Export) but edit none (no Import). The
// /data-quality routes are guarded by test suite view, so it needs that too.
const TEST_CASE_READER: Persona = {
  ...TEST_CASE_VIEWER,
  user: {
    ...TEST_CASE_VIEWER.user,
    name: 'pw_test_case_reader',
    displayName: 'PW test_case_reader',
    fullyQualifiedName: 'pw_test_case_reader',
    email: 'pw_test_case_reader@open-metadata.org',
  },
  allowedOn: {
    ...TEST_CASE_VIEWER.allowedOn,
    [ResourceEntity.TEST_CASE]: [Operation.ViewAll],
    [ResourceEntity.TEST_SUITE]: [Operation.ViewBasic],
  },
};

const row = (i: number) =>
  page.getByText(named('test_case', i).displayName, { exact: true });

const openList = async (url: string, persona: Persona = ADMIN) => {
  queryClient.clear();
  servePersona(persona);
  const calls = serveTestCases(testCases, persona);
  await renderApp(url, persona.user);
  await networkIdle();

  return calls;
};

const lastParams = (calls: URL[]) => calls.at(-1)?.searchParams;

const pickOption = async (testId: string, option: string) => {
  await userEvent.click(page.getByTestId(testId).getByRole('combobox'));
  await userEvent.click(page.getByRole('option', { name: option }));
};

const toggleFilter = async (key: string) => {
  await userEvent.click(page.getByTestId('advanced-filter'));
  await userEvent.click(page.getByTestId(`advanced-filter-option-${key}`));
};

const mountList = async (url: string) => {
  servePersona(ADMIN);
  const calls = serveTestCases(testCases);
  const screen = await renderApp(url);

  return { calls, screen };
};

const testCaseRow = (i: number) =>
  page.getByRole('row').filter({ hasText: named('test_case', i).displayName });

// The core Table's checkbox input is visually hidden under its label.
const selectRow = (i: number) =>
  userEvent.click(testCaseRow(i).getByCSS('label[slot="selection"]'));

const serveTestCaseDeleteAndRestore = (rows: TestCase[]) => {
  const server = { deletes: [] as URL[], restores: [] as unknown[] };
  const setDeleted = (id: string, deleted: boolean) => {
    const index = rows.findIndex((testCase) => testCase.id === id);
    rows[index] = { ...rows[index], deleted };

    return rows[index];
  };
  worker.use(
    http.put('/api/v1/dataQuality/testCases/restore', async ({ request }) => {
      const body = (await request.json()) as { id: string };
      server.restores.push(body);

      return HttpResponse.json(setDeleted(body.id, false));
    }),
    http.delete('/api/v1/dataQuality/testCases/:id', ({ request, params }) => {
      server.deletes.push(new URL(request.url));

      return HttpResponse.json(setDeleted(String(params.id), true));
    })
  );

  return server;
};

beforeEach(() => {
  serveDataQualityReport();
  // The AI shell counts the signed-in user's open tasks.
  worker.use(
    http.get('/api/v1/tasks/visible', () => HttpResponse.json(EMPTY_LIST))
  );
  // The table and tag filter pickers load their first options on mount.
  serveSearch('table', []);
  serveSearch('tag', []);
});

describe('Data Quality test cases list', () => {
  test(
    'pages the list by offset',
    async () => {
      const calls = await openList('/data-quality/test-cases');

      await expect.element(row(1), { timeout: scaled(60_000) }).toBeVisible();

      expect(calls).toHaveLength(1);
      expect(calls[0].searchParams.get('offset')).toBe('0');
      expect(calls[0].searchParams.get('limit')).toBe(String(PAGE_SIZE));
      expect(calls[0].searchParams.get('includeAllTests')).toBe('true');
      expect(row(PAGE_SIZE + 1).query()).toBeNull();

      calls.length = 0;
      await userEvent.click(page.getByTestId('next'));

      await expect.element(row(PAGE_SIZE + 1)).toBeVisible();

      await networkIdle();

      expect(calls.map((call) => call.searchParams.get('offset'))).toEqual([
        String(PAGE_SIZE),
      ]);
      expect(row(1).query()).toBeNull();
    },
    scaled(90_000)
  );

  test(
    'a status in the URL filters the request and the rows',
    async () => {
      const calls = await openList(
        `/data-quality/test-cases?testCaseStatus=${TestCaseStatus.Failed}`
      );

      // Test case 5 is on the unfiltered first page too, so wait for a
      // passing row to be absent rather than reading the DOM once.
      await expect.element(row(5), { timeout: scaled(60_000) }).toBeVisible();
      await expect.element(row(1)).not.toBeInTheDocument();

      await networkIdle();

      expect(calls.length).toBeGreaterThan(0);
      expect(
        calls.map((call) => call.searchParams.get('testCaseStatus'))
      ).toEqual(calls.map(() => TestCaseStatus.Failed));
    },
    scaled(90_000)
  );

  test.each([
    { persona: ADMIN, canImport: true },
    { persona: TEST_CASE_READER, canImport: false },
  ])(
    'Import shows only for a user who can edit every test case ($persona.user.name)',
    async ({ persona, canImport }) => {
      await openList('/data-quality/test-cases', persona);

      await expect.element(row(1), { timeout: scaled(60_000) }).toBeVisible();

      await userEvent.click(page.getByTestId('manage-button'));

      // Export shows for both, so the menu is open before Import is checked.
      await expect.element(page.getByTestId('export-button')).toBeVisible();

      expect(Boolean(page.getByTestId('import-button').query())).toBe(
        canImport
      );
    },
    scaled(90_000)
  );
});

describe('Data Quality test cases list in AI mode', () => {
  test(
    'search sends the term, and a result opens the AI test case page',
    async () => {
      const target = testCases[11];
      servePersona(ADMIN);
      const calls = serveTestCases(testCases);
      serveTestCasePage(target);
      await renderAiApp('/observability/data-quality/test-cases');

      await expect.element(row(1), { timeout: scaled(60_000) }).toBeVisible();

      await userEvent.fill(page.getByTestId('searchbar'), target.name);

      await expect
        .poll(() => calls.at(-1)?.searchParams.get('q') ?? '')
        .toContain(target.name);
      // Row 1 is on the page until the search answers.
      await expect.element(row(1)).not.toBeInTheDocument();

      const link = page.getByTestId(target.name).getByRole('link');
      const detailsPath = `/observability/test-case/${target.fullyQualifiedName}/test-case-results`;

      await expect.element(link).toHaveAttribute('href', detailsPath);

      await userEvent.click(link);

      await expect
        .element(page.getByTestId('test-case-detail-page'), {
          timeout: scaled(60_000),
        })
        .toBeVisible();

      expect(currentUrl()).toBe(detailsPath);
    },
    scaled(90_000)
  );
});

describe('Data Quality test cases list filters (Classic)', () => {
  test(
    'each filter sends its parameter, Clear and the Advanced menu drop it, and the URL restores them',
    async () => {
      const service = makeDatabaseService();
      serveSearch('databaseService', [service]);
      serveSearch('tag', [PII_NONE]);
      serveTiers();
      const { calls, screen } = await mountList('/data-quality/test-cases');

      await expect.element(row(1), { timeout: scaled(60_000) }).toBeVisible();

      await toggleFilter('testPlatforms');
      await toggleFilter('serviceName');
      await toggleFilter('tier');

      await pickOption('service-select-filter', service.name);

      await expect
        .poll(() => lastParams(calls)?.get('serviceName'))
        .toBe(service.name);

      // The pick re-renders the filter bar while its option search lands, and
      // on a slow runner that drops this click: the URL keeps serviceName and
      // the ✕ stays. Click again only while the ✕ is still there.
      const clearService = page.getByRole('button', {
        name: 'Clear Service',
        exact: true,
      });

      await expect
        .poll(
          async () => {
            if (clearService.query()) {
              await userEvent
                .click(clearService, { timeout: 2_000 })
                .catch(() => {
                  // Detached by a re-render; the next poll reads it again.
                });
            }

            return Boolean(clearService.query());
          },
          { timeout: 10_000, interval: 300 }
        )
        .toBe(false);

      await expect
        .poll(() => lastParams(calls)?.has('serviceName'))
        .toBe(false);

      await pickOption('tags-select-filter', 'None');
      // A multi-select keeps its list open after a pick.
      await userEvent.keyboard('{Escape}');

      await expect
        .poll(() => lastParams(calls)?.get('tags'))
        .toBe(PII_NONE.fullyQualifiedName);

      await pickOption('tier-select-filter', 'Tier2');

      await expect
        .poll(() => lastParams(calls)?.get('tier'))
        .toBe('Tier.Tier2');

      await userEvent.click(page.getByTestId('test-case-type-select-filter'));
      await userEvent.click(page.getByRole('option', { name: 'Column' }));

      await expect
        .poll(() => lastParams(calls)?.get('testCaseType'))
        .toBe('column');

      // Selected statuses are combined with OR, so adding one keeps the other.
      await pickOption('status-select-filter', TestCaseStatus.Success);
      await userEvent.keyboard('{Escape}');
      await pickOption('status-select-filter', TestCaseStatus.Failed);
      await userEvent.keyboard('{Escape}');

      await expect
        .poll(() => lastParams(calls)?.get('testCaseStatus'))
        .toBe('Success,Failed');

      await pickOption('platform-select-filter', 'dbt');
      await userEvent.keyboard('{Escape}');

      await expect
        .poll(() => lastParams(calls)?.get('testPlatforms'))
        .toBe('dbt');

      await networkIdle();
      const applied = {
        tags: PII_NONE.fullyQualifiedName,
        tier: 'Tier.Tier2',
        testCaseType: 'column',
        testCaseStatus: 'Success,Failed',
        testPlatforms: 'dbt',
      };
      const sent = (params?: URLSearchParams) =>
        Object.fromEntries(
          Object.keys(applied).map((key) => [key, params?.get(key)])
        );

      expect(sent(lastParams(calls))).toEqual(applied);

      // A reload keeps only the URL.
      const url = `${location.pathname}${location.search}`;
      await screen.unmount();
      calls.length = 0;
      await renderApp(url);

      await expect
        .element(page.getByTestId('platform-select-filter'))
        .toBeVisible();
      await expect.poll(() => calls.length).toBeGreaterThan(0);

      await networkIdle();

      expect(sent(lastParams(calls))).toEqual(applied);

      await toggleFilter('testPlatforms');

      await expect
        .element(page.getByTestId('platform-select-filter'))
        .not.toBeInTheDocument();
      await expect
        .poll(() => lastParams(calls)?.has('testPlatforms'))
        .toBe(false);
      expect(location.search).not.toContain('testPlatforms');
    },
    scaled(90_000)
  );

  test(
    'the table filter sends the table entity link',
    async () => {
      const tableSearches = serveSearch('table', [makeTable()]);
      const { calls } = await mountList('/data-quality/test-cases');

      await expect.element(row(1), { timeout: scaled(60_000) }).toBeVisible();

      await pickOption('table-select-filter', 'orders');

      await expect
        .poll(() => lastParams(calls)?.get('entityLink'))
        .toBe(`<#E::table::${TABLE_FQN}>`);

      // Picking a table writes it into the combobox, which reruns the table
      // search after a 1 s debounce. Let it land here, not in the next test.
      await expect
        .poll(
          () =>
            tableSearches.some((url) =>
              url.searchParams.get('q')?.includes(TABLE_FQN)
            ),
          { timeout: 5_000 }
        )
        .toBe(true);
    },
    scaled(90_000)
  );

  test(
    'the Data Product filter sends dataProductFqn, and removing it from the Advanced menu drops it',
    async () => {
      const [dataProduct] = DATA_PRODUCTS;
      const dataProductSearches = serveSearch('dataProduct', DATA_PRODUCTS);
      const { calls } = await mountList('/data-quality/test-cases');

      await expect.element(row(1), { timeout: scaled(60_000) }).toBeVisible();

      await toggleFilter('dataProductFqn');

      await expect
        .element(page.getByTestId('data-product-select-filter'))
        .toBeVisible();
      await expect.poll(() => dataProductSearches.length).toBeGreaterThan(0);

      await pickOption(
        'data-product-select-filter',
        dataProduct.displayName ?? ''
      );

      await expect
        .poll(() => lastParams(calls)?.get('dataProductFqn'))
        .toBe(dataProduct.fullyQualifiedName);

      // As with the table filter, the pick reruns the option search after a
      // 1 s debounce. Let it land here, not in the next test.
      await expect
        .poll(
          () =>
            dataProductSearches.some((url) =>
              url.searchParams
                .get('q')
                ?.includes(dataProduct.fullyQualifiedName ?? '')
            ),
          { timeout: 5_000 }
        )
        .toBe(true);

      await toggleFilter('dataProductFqn');

      await expect
        .element(page.getByTestId('data-product-select-filter'))
        .not.toBeInTheDocument();
      await expect
        .poll(() => lastParams(calls)?.has('dataProductFqn'))
        .toBe(false);
    },
    scaled(90_000)
  );

  test(
    'search sends the typed text as q verbatim, Lucene-reserved characters included',
    async () => {
      const { calls } = await mountList('/data-quality/test-cases');

      await expect.element(row(1), { timeout: scaled(60_000) }).toBeVisible();

      const pastedUrl = 'https://localhost:8585/table/orders';
      await userEvent.fill(page.getByTestId('searchbar'), pastedUrl);

      await expect.poll(() => lastParams(calls)?.get('q')).toBe(pastedUrl);

      await userEvent.clear(page.getByTestId('searchbar'));

      await expect.poll(() => lastParams(calls)?.has('q')).toBe(false);
      await expect.element(row(1)).toBeVisible();
    },
    scaled(90_000)
  );
});

describe('Data Quality test cases list pagination (Classic)', () => {
  test(
    'Next and Previous move by offset; a search from page 2 restarts at page 1',
    async () => {
      const { calls } = await mountList('/data-quality/test-cases');
      const indicator = page.getByTestId('page-indicator');

      await expect.element(row(1), { timeout: scaled(60_000) }).toBeVisible();
      await expect.element(page.getByTestId('previous')).toBeDisabled();
      await expect.element(indicator).toHaveTextContent(/1\s*of\s*2/);

      await userEvent.click(page.getByTestId('next'));

      await expect.element(row(PAGE_SIZE + 1)).toBeVisible();
      await expect.element(indicator).toHaveTextContent(/2\s*of\s*2/);
      expect(lastParams(calls)?.get('offset')).toBe(String(PAGE_SIZE));
      expect(new URL(location.href).searchParams.get('currentPage')).toBe('2');

      await userEvent.click(page.getByTestId('previous'));

      await expect.element(row(1)).toBeVisible();
      await expect.element(indicator).toHaveTextContent(/1\s*of\s*2/);
      expect(lastParams(calls)?.get('offset')).toBe('0');

      await userEvent.click(page.getByTestId('next'));

      await expect.element(row(PAGE_SIZE + 1)).toBeVisible();

      // Test case 3 is on page 1 only. Keeping the page-2 offset for a
      // one-row search showed the empty state instead (OpenMetadata#33322).
      const target = named('test_case', 3).name;
      await userEvent.fill(page.getByTestId('searchbar'), target);

      await expect.element(row(3)).toBeVisible();
      expect(lastParams(calls)?.get('q')).toBe(target);
      expect(lastParams(calls)?.get('offset')).toBe('0');
      expect(new URL(location.href).searchParams.get('currentPage')).toBe('1');

      await userEvent.clear(page.getByTestId('searchbar'));

      await expect.element(row(1)).toBeVisible();
      await expect.element(indicator).toHaveTextContent(/1\s*of\s*2/);
    },
    scaled(90_000)
  );

  test(
    'the page size menu offers three sizes and a new size refetches with that limit',
    async () => {
      const { calls } = await mountList('/data-quality/test-cases');
      const dropdown = page.getByTestId('page-size-selection-dropdown');

      await expect.element(row(1), { timeout: scaled(60_000) }).toBeVisible();
      await expect.element(dropdown).toHaveTextContent(`${PAGE_SIZE} / Page`);

      await userEvent.click(dropdown);

      await expect.poll(() => page.getByRole('menuitem').all()).toHaveLength(3);

      await userEvent.click(page.getByRole('menuitem', { name: '25 / Page' }));

      await expect.poll(() => lastParams(calls)?.get('limit')).toBe('25');
      await expect.element(row(TOTAL)).toBeVisible();
    },
    scaled(90_000)
  );
});

describe('Data Quality test cases list sorting (Classic)', () => {
  const sortByName = () =>
    userEvent.click(page.getByRole('columnheader', { name: /^Name/ }));

  test(
    'sorting by Name sends the sort, and Next keeps it',
    async () => {
      const { calls } = await mountList('/data-quality/test-cases');

      await expect.element(row(1), { timeout: scaled(60_000) }).toBeVisible();

      // Ascending, then descending.
      await sortByName();

      await expect.poll(() => lastParams(calls)?.get('sortType')).toBe('asc');

      await sortByName();

      await expect.poll(() => lastParams(calls)?.get('sortType')).toBe('desc');
      expect(lastParams(calls)?.get('sortField')).toBe('name.keyword');
      await expect.element(row(TOTAL)).toBeVisible();

      await userEvent.click(page.getByTestId('next'));

      await expect.element(row(TOTAL - PAGE_SIZE)).toBeVisible();
      await expect.element(row(TOTAL)).not.toBeInTheDocument();
      expect(lastParams(calls)?.get('offset')).toBe(String(PAGE_SIZE));
      expect(lastParams(calls)?.get('sortField')).toBe('name.keyword');
      expect(lastParams(calls)?.get('sortType')).toBe('desc');
    },
    scaled(90_000)
  );

  test(
    'with a sort on, a search or a status that matches nothing shows the empty state',
    async () => {
      const { calls } = await mountList('/data-quality/test-cases');
      const empty = page.getByTestId('empty-placeholder');

      await expect.element(row(1), { timeout: scaled(60_000) }).toBeVisible();

      await sortByName();
      await userEvent.fill(page.getByTestId('searchbar'), 'temp-test-case');

      await expect.element(empty).toBeVisible();
      expect(lastParams(calls)?.get('q')).toBe('temp-test-case');
      expect(lastParams(calls)?.get('sortField')).toBe('name.keyword');
      expect(lastParams(calls)?.get('sortType')).toBe('asc');

      await userEvent.clear(page.getByTestId('searchbar'));

      await expect.element(row(1)).toBeVisible();

      // No test case is Queued.
      await pickOption('status-select-filter', TestCaseStatus.Queued);
      await userEvent.keyboard('{Escape}');

      await expect.element(empty).toBeVisible();
      expect(lastParams(calls)?.get('testCaseStatus')).toBe('Queued');
      expect(lastParams(calls)?.get('sortField')).toBe('name.keyword');
      expect(lastParams(calls)?.get('sortType')).toBe('asc');
    },
    scaled(90_000)
  );
});

describe('Data Quality test cases list bulk selection (Classic)', () => {
  test(
    'selecting rows shows the count and the bundle action; Clear selection and unselect all hide them',
    async () => {
      await mountList('/data-quality/test-cases');
      const addToSuite = page.getByTestId('add-selected-to-bundle-suite');

      await expect.element(row(1), { timeout: scaled(60_000) }).toBeVisible();
      expect(addToSuite.query()).toBeNull();

      await selectRow(1);
      await selectRow(2);

      await expect
        .element(page.getByText('2 test case(s) selected'))
        .toBeVisible();
      await expect.element(addToSuite).toBeVisible();

      await userEvent.click(page.getByTestId('bulk-clear-test-case-selection'));

      await expect.element(addToSuite).not.toBeInTheDocument();
      await expect
        .element(testCaseRow(1).getByRole('checkbox'))
        .not.toBeChecked();

      const selectAll = page.getByCSS(
        '[role="columnheader"] label[slot="selection"]'
      );
      await userEvent.click(selectAll);

      await expect
        .element(page.getByText(`${PAGE_SIZE} test case(s) selected`))
        .toBeVisible();
      await expect.element(addToSuite).toBeVisible();

      await userEvent.click(selectAll);

      await expect.element(addToSuite).not.toBeInTheDocument();
    },
    scaled(90_000)
  );

  test(
    'adds the selected test cases to an existing bundle suite by id',
    async () => {
      const suite = makeLogicalTestSuite(1);
      const suiteCalls = serveTestSuites([suite]);
      const bodies: unknown[] = [];
      worker.use(
        http.put(
          '/api/v1/dataQuality/testCases/logicalTestCases/bulk',
          async ({ request }) => {
            bodies.push(await request.json());

            return HttpResponse.json(suite);
          }
        )
      );
      await mountList('/data-quality/test-cases');

      await expect.element(row(1), { timeout: scaled(60_000) }).toBeVisible();

      await selectRow(1);
      await selectRow(2);
      await userEvent.click(page.getByTestId('add-selected-to-bundle-suite'));
      await userEvent.click(page.getByTestId('add-to-existing-bundle-suite'));

      const dialog = page.getByRole('dialog');

      await expect.poll(() => suiteCalls.length).toBeGreaterThan(0);
      expect(lastParams(suiteCalls)?.get('testSuiteType')).toBe('logical');

      await userEvent.click(dialog.getByRole('combobox'));
      await userEvent.click(
        page.getByRole('option', { name: suite.displayName })
      );
      await userEvent.click(dialog.getByRole('button', { name: 'Add' }));

      await expect.poll(() => bodies).toHaveLength(1);
      expect(bodies[0]).toEqual({
        testSuiteId: suite.id,
        mode: 'ids',
        selection: { ids: [testCases[0].id, testCases[1].id] },
      });
      await expect
        .poll(() => location.pathname)
        .toBe(`/test-suites/${suite.fullyQualifiedName}`);
    },
    scaled(90_000)
  );
});

/** DELETE and PUT /restore as TestCaseResource answers them, applied to `rows`. */
describe.each([
  { mode: 'Classic', url: '/data-quality/test-cases', mount: renderApp },
  {
    mode: 'AI',
    url: '/observability/data-quality/test-cases',
    mount: renderAiApp,
  },
])('Data Quality test cases list ($mode mode)', ({ url, mount }) => {
  const openRows = async (rows: TestCase[]) => {
    servePersona(ADMIN);
    const calls = serveTestCases(rows);
    const server = serveTestCaseDeleteAndRestore(rows);
    await mount(url);

    return { calls, server };
  };

  test(
    'soft deletes a test case recursively; Show Deleted lists it',
    async () => {
      const rows = many(3, (i) => makeTestCase(i));
      const { calls, server } = await openRows(rows);
      const name = rows[0].name;

      await expect.element(row(1), { timeout: scaled(60_000) }).toBeVisible();

      await userEvent.click(page.getByTestId(`action-dropdown-${name}`));
      await userEvent.click(page.getByTestId(`delete-${name}`));

      const modal = page.getByTestId('delete-modal');

      await expect
        .element(modal.getByTestId('modal-header'))
        .toHaveTextContent(`Delete "${rows[0].displayName}" Test Case`);
      await expect.element(modal.getByTestId('soft-delete')).toBeVisible();

      await userEvent.click(modal.getByTestId('confirm-button'));

      await expect.poll(() => server.deletes).toHaveLength(1);
      expect(server.deletes[0].pathname).toBe(
        `/api/v1/dataQuality/testCases/${rows[0].id}`
      );
      expect(server.deletes[0].searchParams.get('hardDelete')).toBe('false');
      expect(server.deletes[0].searchParams.get('recursive')).toBe('true');
      await expect.element(row(1)).not.toBeInTheDocument();
      await expect.element(row(2)).toBeVisible();

      await userEvent.click(page.getByTestId('show-deleted'));

      await expect.element(row(1)).toBeVisible();
      await expect.element(row(2)).not.toBeInTheDocument();
      expect(lastParams(calls)?.get('include')).toBe('deleted');
    },
    scaled(90_000)
  );

  test(
    'restores a deleted test case; it leaves the deleted list and is back in the active one',
    async () => {
      const rows = many(3, (i) => makeTestCase(i, { deleted: i === 1 }));
      const { calls, server } = await openRows(rows);
      const name = rows[0].name;

      await expect.element(row(2), { timeout: scaled(60_000) }).toBeVisible();
      expect(row(1).query()).toBeNull();

      await userEvent.click(page.getByTestId('show-deleted'));

      await expect.element(row(1)).toBeVisible();
      expect(lastParams(calls)?.get('include')).toBe('deleted');

      await userEvent.click(page.getByTestId(`action-dropdown-${name}`));
      await userEvent.click(page.getByTestId(`restore-${name}`));

      const dialog = page.getByTestId('confirmation-modal');

      await expect
        .element(dialog.getByTestId('body-text'))
        .toHaveTextContent(rows[0].displayName ?? '');

      await userEvent.click(dialog.getByTestId('save-button'));

      await expect.poll(() => server.restores).toEqual([{ id: rows[0].id }]);
      await expect.element(row(1)).not.toBeInTheDocument();

      await userEvent.click(page.getByTestId('show-deleted'));

      await expect.element(row(1)).toBeVisible();
      expect(lastParams(calls)?.get('include')).toBe('non-deleted');
    },
    scaled(90_000)
  );
});

describe('Data Quality test cases Last Run filter', () => {
  test(
    'Classic: shows All time, a preset sends startTimestamp, Clear returns to All time',
    async () => {
      const { calls } = await mountList('/data-quality/test-cases');
      const lastRun = page.getByTestId('date-picker-menu');

      await expect.element(row(1), { timeout: scaled(60_000) }).toBeVisible();
      await expect.element(lastRun).toHaveTextContent('All time');
      expect(lastParams(calls)?.has('startTimestamp')).toBe(false);

      await userEvent.click(lastRun);
      await userEvent.click(
        page.getByRole('menuitem', { name: 'Last 7 days' })
      );

      await expect
        .poll(() => lastParams(calls)?.has('startTimestamp'))
        .toBe(true);
      expect(lastParams(calls)?.has('endTimestamp')).toBe(true);
      await expect.element(lastRun).toHaveTextContent('Last 7 days');

      await userEvent.click(page.getByTestId('clear-date-picker'));

      await expect
        .poll(() => lastParams(calls)?.has('startTimestamp'))
        .toBe(false);
      await expect.element(lastRun).toHaveTextContent('All time');
    },
    scaled(90_000)
  );

  test(
    'AI: shows All time, a range sends startTimestamp, Clear returns to All time',
    async () => {
      servePersona(ADMIN);
      const calls = serveTestCases(testCases);
      await renderAiApp('/observability/data-quality/test-cases');
      const lastRun = page
        .getByRole('group', { name: 'Date range picker' })
        .getByRole('button');

      await expect.element(row(1), { timeout: scaled(60_000) }).toBeVisible();
      await expect.element(lastRun).toHaveTextContent('Last Run: All time');

      await userEvent.click(lastRun);
      await userEvent.click(
        page.getByRole('button', { name: 'This week', exact: true })
      );
      await userEvent.click(
        page.getByRole('button', { name: 'Apply', exact: true })
      );

      await expect
        .poll(() => lastParams(calls)?.has('startTimestamp'))
        .toBe(true);
      await expect.element(lastRun).not.toHaveTextContent('All time');

      await userEvent.click(page.getByTestId('clear-date-filter'));

      await expect
        .poll(() => lastParams(calls)?.has('startTimestamp'))
        .toBe(false);
      await expect.element(lastRun).toHaveTextContent('Last Run: All time');
    },
    scaled(90_000)
  );
});

// The browser-test viewport from vitest.browser.config.ts.
const DEFAULT_VIEWPORT = { width: 1440, height: 900 };
const SUMMARY_CARDS = [
  'Total Tests',
  'Healthy Data Assets',
  'Data Assets Coverage',
];

const summaryCard = (title: string) => {
  const chart = page
    .getByRole('img', { name: new RegExp(`^${title}\\.`) })
    .element();
  // The AI card pads itself; the classic card pads its Card.Content child.
  const content =
    chart.closest('[data-testid="dq-summary-card"]') ??
    chart.closest('.pie-chart-summary-panel')?.firstElementChild;
  const label = [...(content?.querySelectorAll('*') ?? [])].find(
    (element) =>
      element.children.length === 0 && /%$/.test(element.textContent ?? '')
  );

  return { chart, content, label };
};

// How far each summary donut sticks out past its card's padding.
const donutOverflows = () =>
  SUMMARY_CARDS.map((title) => {
    const { chart, content } = summaryCard(title);
    const contentRight = content
      ? content.getBoundingClientRect().right -
        Number.parseFloat(getComputedStyle(content).paddingRight)
      : 0;

    return Math.max(0, chart.getBoundingClientRect().right - contentRight);
  });

// Whether each centre label fits the donut's hole, 63.75% of its width.
const labelsFit = () =>
  SUMMARY_CARDS.map((title) => {
    const { chart, label } = summaryCard(title);

    return (
      (label?.getBoundingClientRect().width ?? Infinity) <=
      chart.getBoundingClientRect().width * 0.6375
    );
  });

// #40742: in the full app with the sidebar expanded the cards are 329px wide
// at 1280px, 302px at 1200px and 244px at 1024px. renderApp has no sidebar,
// so these viewports give the cards those widths.
describe('Data Quality test cases summary cards', () => {
  afterEach(() =>
    page.viewport(DEFAULT_VIEWPORT.width, DEFAULT_VIEWPORT.height)
  );

  test.each([
    [1280, 1052],
    [1200, 970],
    [1024, 796],
  ])(
    'keep their donuts inside the card at %ipx with the sidebar expanded',
    async (_appWidth, viewport) => {
      await page.viewport(viewport, 800);
      serveDataQualityReport(dashboardReport);
      await openList('/data-quality/test-cases');

      await expect
        .element(page.getByRole('img', { name: /^Total Tests\./ }), {
          timeout: scaled(60_000),
        })
        .toBeVisible();

      await expect.poll(donutOverflows).toEqual([0, 0, 0]);
      expect(labelsFit()).toEqual([true, true, true]);
    },
    scaled(90_000)
  );
});

// How far the AI card row runs past the panel that holds it.
const aiRowOverflow = () => {
  const row = page.getByTestId('dq-summary-card').elements()[0]?.parentElement;

  return row ? row.scrollWidth - row.clientWidth : Infinity;
};

describe('Data Quality test cases summary cards (AI mode)', () => {
  afterEach(() =>
    page.viewport(DEFAULT_VIEWPORT.width, DEFAULT_VIEWPORT.height)
  );

  test.each([1280, 1024])(
    'stay inside the panel, with donuts inside the card, at %ipx',
    async (viewport) => {
      await page.viewport(viewport, 800);
      serveDataQualityReport(dashboardReport);
      queryClient.clear();
      servePersona(ADMIN);
      serveTestCases(testCases);
      await renderAiApp('/observability/data-quality/test-cases');

      await expect
        .element(page.getByRole('img', { name: /^Total Tests\./ }), {
          timeout: scaled(60_000),
        })
        .toBeVisible();

      await expect.poll(aiRowOverflow).toBe(0);
      await expect.poll(donutOverflows).toEqual([0, 0, 0]);
      expect(labelsFit()).toEqual([true, true, true]);
    },
    scaled(90_000)
  );
});
