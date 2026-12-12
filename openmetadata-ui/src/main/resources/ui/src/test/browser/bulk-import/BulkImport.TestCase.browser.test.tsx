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
 * Test case CSV import, export and bulk edit from the three lists that offer
 * them: a table's Data Quality tab, the Data Quality page and a bundle suite.
 * Who may export, import or bulk edit, where each goes, and what the page
 * sends. What the export holds and what an import writes is the Java ITs' job
 * (TestCaseExportFilterIT, TestCaseResourceIT).
 */
import { beforeEach, describe, expect, test } from 'vitest';
import { cleanup } from 'vitest-browser-react';
import { page, userEvent } from 'vitest/browser';
import { ResourceEntity } from '../../../enums/permissions.enum';
import { Operation } from '../../../generated/entity/policies/policy';
import { TestCase, TestCaseStatus } from '../../../generated/tests/testCase';
import { queryClient } from '../../../queryClient';
import { entityConfig, mountEntityPage } from '../entity-matrix/entityMatrix';
import {
  csvOf,
  ENTITY_CREATED,
  pushSocket,
  serveCsvExport,
  serveCsvImport,
  TEST_CASE_HEADER,
} from '../fixtures/csvImport';
import {
  makeLogicalTestSuite,
  makeTestCase,
  persona,
  serveDataQualityReport,
  serveTableProfile,
  serveTestCases,
  serveTestSuites,
} from '../fixtures/dataQuality';
import { serveEntity } from '../fixtures/entityPage';
import { serveSearch } from '../fixtures/paging';
import {
  ADMIN,
  DATA_CONSUMER,
  DATA_STEWARD,
  Persona,
  servePersona,
} from '../fixtures/personas';
import { makeTable, TABLE_FQN } from '../fixtures/table';
import { networkIdle } from '../network';
import { currentUrl, renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import {
  expectResult,
  previewChanges,
  uploadAndPreview,
  withCsvJobs,
} from './bulkImport';

const BASE_TEST_CASES = [
  makeTestCase(1, {
    name: 'nulls_failed',
    displayName: 'nulls_failed',
    status: TestCaseStatus.Failed,
  }),
  makeTestCase(2, {
    name: 'other_failed',
    displayName: 'other_failed',
    status: TestCaseStatus.Failed,
  }),
  makeTestCase(3, {
    name: 'nulls_success',
    displayName: 'nulls_success',
    status: TestCaseStatus.Success,
  }),
];
const SUITE = makeLogicalTestSuite(1, BASE_TEST_CASES);
/** In their table's suite and in the bundle, as the server lists them. */
const TEST_CASES = BASE_TEST_CASES.map((testCase) => ({
  ...testCase,
  testSuites: [...(testCase.testSuites ?? []), SUITE],
}));
const [MATCHING, OTHER_FAILED, SUCCESSFUL] = TEST_CASES;

/**
 * The spec's user: EditAll, ViewAll and ViewBasic on test cases, and ViewAll
 * on everything else.
 */
const TEST_CASE_BULK_EDITOR: Persona = {
  ...persona('test_case_bulk_editor', 19, {
    [ResourceEntity.TEST_CASE]: [
      Operation.EditAll,
      Operation.ViewAll,
      Operation.ViewBasic,
    ],
  }),
  allowed: [Operation.ViewAll],
};

const exportRow = (testCase: TestCase) =>
  TEST_CASE_HEADER.map(
    (column) =>
      ({
        'name*': testCase.name,
        displayName: testCase.displayName ?? '',
        'testDefinition*': testCase.testDefinition.fullyQualifiedName ?? '',
        'entityFQN*': testCase.entityFQN ?? '',
        computePassedFailedRowCount: 'false',
        useDynamicAssertion: 'false',
      }[column] ?? '')
  );

/** The export as the server filters it: by `q` and `testCaseStatus`. */
const exportOf = (request: URL) => {
  const q = request.searchParams.get('q') ?? '';
  const status = request.searchParams.get('testCaseStatus');

  return csvOf(
    TEST_CASE_HEADER,
    TEST_CASES.filter(
      (testCase) =>
        testCase.name.includes(q) &&
        (!status || testCase.testCaseStatus === status)
    ).map(exportRow)
  );
};

const TABLE_URL = `/table/${TABLE_FQN}/profiler/data-quality`;
const SUITE_URL = `/test-suites/${SUITE.fullyQualifiedName}`;
const GLOBAL_URL = '/data-quality/test-cases';

const byTestId = (id: string) => page.getByTestId(id);
const row = (testCase: TestCase) =>
  page.getByText(testCase.displayName ?? '', { exact: true });

/** Serves the CSV APIs the lists and the import page call. */
const serveCsv = () => {
  const socket = pushSocket();

  return {
    wrap: withCsvJobs(socket),
    imports: serveCsvImport(TEST_CASE_HEADER, () => ENTITY_CREATED, socket),
    exports: serveCsvExport(socket, exportOf),
  };
};

type Csv = ReturnType<typeof serveCsv>;

const openTableTab = async (who: Persona = ADMIN) => {
  const csv = serveCsv();
  const searches = serveTestCases(TEST_CASES, who);
  // The rows link their suite; hovering one fetches it for the hover card.
  serveTestSuites([SUITE]);
  serveTableProfile();
  await mountEntityPage(entityConfig('Table'), who, { wrap: csv.wrap });
  await userEvent.click(byTestId('profiler'));
  await userEvent.click(byTestId('data-quality'));

  await expect
    .element(row(MATCHING), { timeout: scaled(30_000) })
    .toBeVisible();

  return { csv, searches };
};

/** Renders the app at `url`: the global list, a suite or a bulk page. */
const openUrl = async (url: string, who: Persona = ADMIN) => {
  const csv = serveCsv();
  servePersona(who);
  serveTestCases(TEST_CASES, who);
  serveTestSuites([SUITE]);
  // The import page's breadcrumb reads the table it was opened from.
  serveEntity('tables', makeTable());
  // The global list's table and tag filters load their first options on mount.
  serveSearch('table', []);
  serveSearch('tag', []);
  const screen = await renderApp(url, who.user, { wrap: csv.wrap });

  return { csv, screen };
};

const openList = async (url: string, who: Persona = ADMIN) => {
  const opened = await openUrl(url, who);

  await expect
    .element(row(MATCHING), { timeout: scaled(60_000) })
    .toBeVisible();

  return opened.csv;
};

const LISTS = {
  table: {
    open: async (who?: Persona) => (await openTableTab(who)).csv,
    fqn: TABLE_FQN,
    source: 'table',
  },
  global: {
    open: (who?: Persona) => openList(GLOBAL_URL, who),
    fqn: '*',
    source: undefined,
  },
  suite: {
    open: (who?: Persona) => openList(SUITE_URL, who),
    fqn: SUITE.fullyQualifiedName ?? '',
    source: 'testSuite',
  },
};

type ListName = keyof typeof LISTS;

const openManage = async (list: ListName, who: Persona = ADMIN) => {
  const csv: Csv = await LISTS[list].open(who);
  await networkIdle();
  await userEvent.click(
    list === 'table'
      ? byTestId('table-profiler-container').getByTestId('manage-button')
      : byTestId('manage-button')
  );

  // Export shows for every persona here, so the menu is open when it does.
  await expect.element(byTestId('export-button')).toBeVisible();

  return csv;
};

const withSource = (path: string, list: ListName) =>
  LISTS[list].source ? `${path}?sourceEntityType=${LISTS[list].source}` : path;

/** The test cases the bulk edit grid shows, one per row, loaded from the export. */
const expectGridRows = async (shown: TestCase[]) => {
  await expect
    .poll(
      () =>
        page
          .getByCSS('.rdg-row')
          .elements()
          .map(
            (gridRow) =>
              TEST_CASES.find((testCase) =>
                gridRow.textContent?.includes(testCase.name)
              )?.name
          ),
      { timeout: scaled(30_000) }
    )
    .toEqual(shown.map((testCase) => testCase.name));
};

/** The import route sends a user without test case EditAll to not-found. */
const expectNotFound = async () => {
  await expect.poll(currentUrl, { timeout: scaled(60_000) }).toBe('/404');

  expect(byTestId('upload-file-widget').query()).toBeNull();
  expect(page.getByCSS('.rdg-row').query()).toBeNull();
};

beforeEach(() => {
  queryClient.clear();
  serveDataQualityReport();
});

describe('Test case manage menu', suiteTimeout(180_000), () => {
  test.each<{ who: Persona; list: ListName; edit: boolean }>([
    { who: ADMIN, list: 'table', edit: true },
    { who: ADMIN, list: 'global', edit: true },
    { who: ADMIN, list: 'suite', edit: true },
    { who: DATA_CONSUMER, list: 'table', edit: false },
    { who: DATA_CONSUMER, list: 'global', edit: false },
    { who: DATA_STEWARD, list: 'table', edit: false },
    { who: DATA_STEWARD, list: 'global', edit: false },
    { who: TEST_CASE_BULK_EDITOR, list: 'table', edit: true },
    { who: TEST_CASE_BULK_EDITOR, list: 'global', edit: true },
  ])(
    '$who.user.name on the $list list: Import and Bulk edit $edit, Export starts its job',
    async ({ who, list, edit }) => {
      const csv = await openManage(list, who);

      expect(Boolean(byTestId('import-button').query())).toBe(edit);
      expect(Boolean(byTestId('bulk-edit-button').query())).toBe(edit);

      // A CSV-only export starts at once, without the export dialog.
      await userEvent.click(byTestId('export-button'));

      await expect
        .poll(() => csv.exports.map((request) => request.pathname))
        .toEqual([
          `/api/v1/dataQuality/testCases/name/${encodeURIComponent(
            LISTS[list].fqn
          )}/exportAsync`,
        ]);
    }
  );

  test.each<ListName>(['table', 'global', 'suite'])(
    'Import from the %s list opens its import page',
    async (list) => {
      await openManage(list);
      await userEvent.click(byTestId('import-button'));

      await expect
        .element(byTestId('upload-file-widget'), { timeout: scaled(60_000) })
        .toBeVisible();

      expect(currentUrl()).toBe(
        withSource(`/bulk/import/testCase/${LISTS[list].fqn}`, list)
      );
    }
  );

  test.each<{ list: ListName; back: string }>([
    { list: 'table', back: TABLE_URL },
    { list: 'global', back: GLOBAL_URL },
    { list: 'suite', back: SUITE_URL },
  ])(
    'Bulk edit from the $list list loads its test cases; Cancel goes back',
    async ({ list, back }) => {
      await openManage(list);
      await userEvent.click(byTestId('bulk-edit-button'));

      await expectGridRows(TEST_CASES);

      const url = new URL(currentUrl(), location.origin);

      expect(url.pathname).toBe(`/bulk/edit/testCase/${LISTS[list].fqn}`);
      expect(url.searchParams.get('sourceEntityType')).toBe(
        LISTS[list].source ?? null
      );

      await userEvent.click(page.getByRole('button', { name: 'Cancel' }));

      await expect.poll(currentUrl).toBe(back);
      await expect
        .element(row(MATCHING), { timeout: scaled(30_000) })
        .toBeVisible();
    }
  );
});

describe('Test case import and bulk edit pages', suiteTimeout(180_000), () => {
  test.each<{ who: Persona; allowed: boolean }>([
    { who: DATA_CONSUMER, allowed: false },
    { who: DATA_STEWARD, allowed: false },
    { who: TEST_CASE_BULK_EDITOR, allowed: true },
  ])(
    '$who.user.name opens the import and bulk edit URLs: allowed $allowed',
    async ({ who, allowed }) => {
      for (const action of ['import', 'edit']) {
        queryClient.clear();
        const url = `/bulk/${action}/testCase/${TABLE_FQN}?sourceEntityType=table`;
        const { screen } = await openUrl(url, who);

        if (allowed) {
          await (action === 'import'
            ? expect
                .element(byTestId('upload-file-widget'), {
                  timeout: scaled(60_000),
                })
                .toBeVisible()
            : expectGridRows(TEST_CASES));

          expect(currentUrl()).toBe(url);
        } else {
          await expectNotFound();
        }

        await screen.unmount();
      }
    }
  );

  test('a valid CSV previews in the grid and passes the dry run', async () => {
    const url = `/bulk/import/testCase/${TABLE_FQN}?sourceEntityType=table`;
    const { csv } = await openUrl(url);

    await expect
      .element(byTestId('upload-file-widget'), { timeout: scaled(60_000) })
      .toBeVisible();

    const rows = TEST_CASES.map(exportRow);
    await uploadAndPreview(csvOf(TEST_CASE_HEADER, rows));

    expect(csv.imports.requests[0]).toMatchObject({
      path: `/api/v1/dataQuality/testCases/name/${TABLE_FQN}/importAsync`,
      dryRun: true,
      rows: [TEST_CASE_HEADER, ...rows],
    });

    const dryRun = await previewChanges(csv.imports);

    expect(dryRun).toMatchObject({
      dryRun: true,
      rows: [TEST_CASE_HEADER, ...rows],
    });

    await expectResult(rows.map(() => ENTITY_CREATED));
  });

  test('a CSV with the wrong header is aborted with INVALID_HEADER', async () => {
    const url = `/bulk/import/testCase/${TABLE_FQN}?sourceEntityType=table`;
    await openUrl(url);

    await expect
      .element(byTestId('upload-file-widget'), { timeout: scaled(60_000) })
      .toBeVisible();

    await userEvent.upload(
      byTestId('upload-file-input'),
      new File(
        [
          csvOf(
            ['name', 'displayName', 'testDefinition'],
            [['incomplete_test', 'Incomplete Test', 'columnValuesToBeNotNull']]
          ),
        ],
        'invalid.csv',
        { type: 'text/csv' }
      )
    );
    await userEvent.click(page.getByRole('button', { name: 'Next: Preview' }));

    await expect
      .element(byTestId('abort-reason'), { timeout: scaled(30_000) })
      .toHaveTextContent(/INVALID_HEADER/);
  });
});

describe('Table test case filters', suiteTimeout(180_000), () => {
  test('search, status and sort carry into the export and Bulk edit', async () => {
    const {
      csv: { exports },
      searches,
    } = await openTableTab();
    const lastSearch = () => searches[searches.length - 1].searchParams;

    await userEvent.fill(
      byTestId('quality-tab-search').getByRole('textbox'),
      'nulls'
    );

    await expect.poll(() => lastSearch().get('q')).toBe('nulls');
    await expect.element(row(OTHER_FAILED)).not.toBeInTheDocument();

    await userEvent.click(
      byTestId('classic-quality-status-filter').getByRole('button')
    );
    await userEvent.click(
      page.getByRole('option', { name: 'Failed', exact: true })
    );

    await expect
      .poll(() => lastSearch().get('testCaseStatus'))
      .toBe(TestCaseStatus.Failed);

    expect(lastSearch().get('q')).toBe('nulls');
    await expect.element(row(SUCCESSFUL)).not.toBeInTheDocument();

    await userEvent.click(page.getByRole('columnheader', { name: /^Name/ }));

    await expect.poll(() => lastSearch().get('sortField')).toBe('name.keyword');

    expect(lastSearch().get('q')).toBe('nulls');
    expect(lastSearch().get('testCaseStatus')).toBe(TestCaseStatus.Failed);
    await expect.element(row(MATCHING)).toBeVisible();

    await userEvent.click(
      byTestId('table-profiler-container').getByTestId('manage-button')
    );
    await userEvent.click(byTestId('export-button'));

    await expect.poll(() => exports).toHaveLength(1);

    expect(exports[0].searchParams.get('q')).toBe('nulls');
    expect(exports[0].searchParams.get('testCaseStatus')).toBe(
      TestCaseStatus.Failed
    );

    await userEvent.click(
      byTestId('table-profiler-container').getByTestId('manage-button')
    );
    await userEvent.click(byTestId('bulk-edit-button'));

    await expectGridRows([MATCHING]);

    const bulkEditUrl = currentUrl();
    const { pathname, searchParams } = new URL(bulkEditUrl, location.origin);

    expect(pathname).toBe(`/bulk/edit/testCase/${TABLE_FQN}`);
    expect(searchParams.get('sourceEntityType')).toBe('table');
    expect(searchParams.get('q')).toBe('nulls');
    expect(searchParams.get('testCaseStatus')).toBe(TestCaseStatus.Failed);

    // A reload rebuilds the page from its URL alone.
    await cleanup();
    queryClient.clear();
    const reloaded = await openUrl(bulkEditUrl);

    await expectGridRows([MATCHING]);

    const [request] = reloaded.csv.exports;

    expect(request.searchParams.get('q')).toBe('nulls');
    expect(request.searchParams.get('testCaseStatus')).toBe(
      TestCaseStatus.Failed
    );
  });
});
