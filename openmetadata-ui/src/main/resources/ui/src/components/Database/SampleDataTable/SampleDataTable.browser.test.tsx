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
 * A table's Sample Data tab: the rows it shows and how many, columns whose
 * names clash with the table widget's own fields, the CSV export, deleting
 * the sample data, the empty state, and who is offered Delete. Replaces
 * playwright/e2e/Features/SampleDataTableOperations.spec.ts. Real page, real
 * tab; only the network is mocked. That DELETE removes the stored sample data
 * has no Java IT yet, so the spec's "should delete sample data and show empty
 * state after confirmation" stays in Playwright.
 */
import { http, HttpResponse } from 'msw';
import { afterEach, beforeEach, describe, expect, test, vi } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  Column,
  DataType,
  Table,
  TableData,
} from '../../../generated/entity/data/table';
import { recordDownloads } from '../../../test/browser/data-contracts/dataContract';
import {
  entityConfig,
  mountEntityPage,
} from '../../../test/browser/entity-matrix/entityMatrix';
import {
  ADMIN,
  DATA_CONSUMER,
  Persona,
} from '../../../test/browser/fixtures/personas';
import { makeTable } from '../../../test/browser/fixtures/table';
import { worker } from '../../../test/browser/msw';
import { scaled, suiteTimeout } from '../../../test/browser/timeouts';

const TABLE = entityConfig('Table');

/** The cell `addSampleDataViaApi` writes at a row and column. */
const cell = (column: number, row: number) => `sample_value_${column}_${row}`;

/** `count` rows of sample data for `columns`, as the spec's helper writes them. */
const sampleOf = (columns: string[], count: number): TableData => ({
  columns,
  rows: Array.from({ length: count }, (_, row) =>
    columns.map((_, column) => cell(column, row))
  ),
});

/**
 * `children` is the table widget's nested-rows field and `name` was its row
 * key: a table with both is the payload that used to crash the tab.
 */
const RESERVED = ['children', 'name', 'label'];
const reservedColumns: Column[] = RESERVED.map((name) => ({
  name,
  dataType: DataType.Varchar,
  dataLength: 100,
  dataTypeDisplay: 'varchar',
}));

/** More rows than the smallest row limit, so the limit visibly cuts them. */
const ROW_COUNT = 15;
/** More rows than the default limit of 100, so 100 and 1000 show apart. */
const MANY_ROWS = 120;

interface SampleDataServer {
  gets: number;
  deletes: number;
}

/**
 * GET and DELETE `/api/v1/tables/:id/sampleData` as TableResource answers
 * them: the table with its sample data, and once deleted, without it.
 */
const serveSampleData = (table: Table, initial?: TableData) => {
  let sampleData = initial;
  const server: SampleDataServer = { gets: 0, deletes: 0 };
  worker.use(
    http.get(`/api/v1/tables/${table.id}/sampleData`, () => {
      server.gets += 1;

      return HttpResponse.json({ ...table, sampleData });
    }),
    http.delete(`/api/v1/tables/${table.id}/sampleData`, () => {
      server.deletes += 1;
      sampleData = undefined;

      return HttpResponse.json(table);
    })
  );

  return server;
};

let server: SampleDataServer;

/** Mounts `table`'s page as `persona` and opens its Sample Data tab. */
const openSampleData = async (
  persona: Persona,
  sample: TableData | undefined,
  table = makeTable()
) => {
  server = serveSampleData(table, sample);
  await mountEntityPage({ ...TABLE, make: () => table }, persona);
  await userEvent.click(page.getByTestId('sample_data'));

  await expect
    .element(page.getByTestId(sample ? 'sample-data' : 'no-data-placeholder'), {
      timeout: scaled(30_000),
    })
    .toBeVisible();
};

const withData = (rows = ROW_COUNT) =>
  sampleOf(
    makeTable()
      .columns.slice(0, 3)
      .map((column) => column.name),
    rows
  );

const bodyRows = () =>
  document.querySelectorAll('[data-testid="sample-data-table"] tbody tr');

/** Picks `limit` in the row-limit select and confirms the select shows it. */
const setRowLimit = async (limit: number) => {
  await userEvent.click(page.getByTestId('row-limit-select'));
  await userEvent.click(page.getByTestId(`row-limit-option-${limit}`));

  await expect
    .element(page.getByTestId('row-limit-select').getByRole('button'))
    .toHaveTextContent(String(limit));
};

const openManage = async () => {
  await userEvent.click(page.getByTestId('sample-data-manage-button'));

  await expect.element(page.getByTestId('export-button')).toBeVisible();
};

const openDeleteModal = async () => {
  await openManage();
  await userEvent.click(page.getByTestId('delete-button'));

  await expect.element(page.getByTestId('modal-header')).toBeVisible();
};

describe('Sample Data tab', suiteTimeout(120_000), () => {
  describe('an admin, on a table with sample data', () => {
    beforeEach(async () => {
      await openSampleData(ADMIN, withData());
    }, scaled(90_000));

    test('shows the rows, the row-limit select and the manage button', async () => {
      await expect.element(page.getByTestId('row-limit-select')).toBeVisible();
      await expect
        .element(page.getByTestId('sample-data-manage-button'))
        .toBeVisible();
      await expect
        .element(page.getByTestId('sample-data-table').getByText(cell(0, 0)))
        .toBeVisible();

      expect(server.gets).toBe(1);
    });

    test('the row limit caps the rows shown, without asking the server again', async () => {
      await expect.poll(() => bodyRows().length).toBe(ROW_COUNT);

      await setRowLimit(10);

      await expect.poll(() => bodyRows().length).toBe(10);

      await setRowLimit(100);

      await expect.poll(() => bodyRows().length).toBe(ROW_COUNT);

      expect(server.gets).toBe(1);
    });

    test('the row limit is back at 100 after leaving the tab and returning', async () => {
      await setRowLimit(10);

      await userEvent.click(page.getByRole('tab', { name: 'Columns' }));
      await userEvent.click(page.getByRole('tab', { name: 'Sample Data' }));

      await expect
        .element(page.getByTestId('row-limit-select').getByRole('button'))
        .toHaveTextContent('100');
      await expect.poll(() => bodyRows().length).toBe(ROW_COUNT);
    });

    test('the manage menu offers Export and Delete, and Escape closes it', async () => {
      await openManage();

      await expect.element(page.getByTestId('delete-button')).toBeVisible();

      await userEvent.keyboard('{Escape}');

      await expect
        .element(page.getByTestId('export-button'))
        .not.toBeInTheDocument();
    });

    describe('export', () => {
      let exported: Blob[];
      let downloads: ReturnType<typeof recordDownloads>;

      beforeEach(() => {
        exported = [];
        downloads = recordDownloads();
        const createObjectURL = URL.createObjectURL.bind(URL);
        vi.spyOn(URL, 'createObjectURL').mockImplementation((blob) => {
          exported.push(blob as Blob);

          return createObjectURL(blob);
        });
      });

      afterEach(() => {
        downloads.stop();
        vi.restoreAllMocks();
      });

      test('downloads the rows shown as CSV, headed by the column names', async () => {
        await openManage();
        await userEvent.click(page.getByTestId('export-button'));

        await expect
          .poll(() => downloads.files)
          .toEqual(['sample_data_100_rows.csv']);

        const bytes = new Uint8Array(await exported[0].arrayBuffer());

        // Excel reads the file as UTF-8 only with a byte-order mark.
        expect([...bytes.slice(0, 3)]).toEqual([0xef, 0xbb, 0xbf]);

        // text() decodes as UTF-8, which drops the byte-order mark.
        const [header, ...lines] = (await exported[0].text())
          .trim()
          .split(/\r?\n/);
        const { columns = [] } = withData();

        expect(header).toBe(columns.join(','));
        expect(lines).toHaveLength(ROW_COUNT);
        expect(lines[0]).toBe(columns.map((_, i) => cell(i, 0)).join(','));
      });

      test('downloads only as many rows as the row limit shows', async () => {
        await setRowLimit(10);
        await openManage();
        await userEvent.click(page.getByTestId('export-button'));

        await expect
          .poll(() => downloads.files)
          .toEqual(['sample_data_10_rows.csv']);

        const lines = (await exported[0].text()).trim().split(/\r?\n/);

        expect(lines).toHaveLength(1 + 10);
      });
    });

    test('the delete modal can be cancelled, and the sample data stays', async () => {
      await openDeleteModal();

      await expect.element(page.getByTestId('confirm-button')).toBeVisible();

      await userEvent.click(page.getByTestId('cancel-button'));

      await expect
        .element(page.getByTestId('modal-header'))
        .not.toBeInTheDocument();
      await expect
        .element(page.getByTestId('sample-data-table').getByText(cell(0, 0)))
        .toBeVisible();

      expect(server.deletes).toBe(0);
    });

    test('confirming the delete removes the sample data and shows the empty state', async () => {
      await openDeleteModal();

      await expect.element(page.getByTestId('confirm-button')).toBeEnabled();

      await userEvent.click(page.getByTestId('confirm-button'));

      await expect
        .element(page.getByTestId('no-data-placeholder'))
        .toBeVisible();
      await expect
        .element(page.getByTestId('sample-data'))
        .not.toBeInTheDocument();

      expect(server.deletes).toBe(1);
      expect(server.gets).toBe(2);
    });
  });

  test(
    'with more rows than the default limit, 100 shows 100 and 1000 shows them all',
    async () => {
      await openSampleData(ADMIN, withData(MANY_ROWS));

      await expect.poll(() => bodyRows().length).toBe(100);

      await setRowLimit(1000);

      await expect.poll(() => bodyRows().length).toBe(MANY_ROWS);

      await setRowLimit(100);

      await expect.poll(() => bodyRows().length).toBe(100);

      expect(server.gets).toBe(1);
    },
    scaled(90_000)
  );

  test(
    'columns named like the table widget fields render, each value under its column',
    async () => {
      const table = makeTable({ columns: reservedColumns });
      await openSampleData(ADMIN, sampleOf(RESERVED, 3), table);

      const headers = () =>
        [
          ...document.querySelectorAll(
            '[data-testid="sample-data-table"] thead th'
          ),
        ].map((th) => th.textContent ?? '');

      await expect
        .poll(headers)
        .toEqual(RESERVED.map((name) => expect.stringContaining(name)));

      for (const row of [0, 2]) {
        const cells = [...bodyRows()[row].querySelectorAll('td')].map(
          (td) => td.textContent ?? ''
        );

        expect(cells).toEqual(RESERVED.map((_, column) => cell(column, row)));
      }
    },
    scaled(90_000)
  );

  test(
    'a table with no sample data shows the empty state and no controls',
    async () => {
      await openSampleData(ADMIN, undefined);

      await expect
        .element(page.getByTestId('sample-data'))
        .not.toBeInTheDocument();
      await expect
        .element(page.getByTestId('row-limit-select'))
        .not.toBeInTheDocument();
      await expect
        .element(page.getByTestId('sample-data-manage-button'))
        .not.toBeInTheDocument();
    },
    scaled(90_000)
  );

  test(
    'a Data Consumer who does not own the table is offered Export but not Delete',
    async () => {
      await openSampleData(DATA_CONSUMER, withData());
      await openManage();

      await expect
        .element(page.getByTestId('delete-button'))
        .not.toBeInTheDocument();
    },
    scaled(90_000)
  );
});
