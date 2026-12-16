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
 * Editing a table's columns in the bulk edit grid: the description editor,
 * copying and pasting cells and text, and the grid search. Replaces
 * playwright/e2e/Features/BulkEditTableGridInteractions.spec.ts.
 */
import { afterEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { entityConfig, mountEntityPage } from '../entity-matrix/entityMatrix';
import {
  csvOf,
  ENTITY_UPDATED,
  pushSocket,
  serveCsvExport,
  serveCsvImport,
  TABLE_HEADER,
} from '../fixtures/csvImport';
import { ADMIN } from '../fixtures/personas';
import { scaled, suiteTimeout } from '../timeouts';
import {
  activeCell,
  selectCell,
  useMemoryClipboard,
  withCsvJobs,
} from './bulkImport';

const TAG_FQN = 'PII.Sensitive';
const DESCRIPTION = 'Order id';

// The table's column export: the first column is tagged and described.
const EXPORT = [
  ['order_id', '', DESCRIPTION, 'int', 'INT', '', '', TAG_FQN, ''],
  ['status', '', 'Order status', 'varchar(20)', 'VARCHAR', '', '20', '', ''],
  ['total', '', '', 'decimal', 'DECIMAL', '', '', '', ''],
];
const [FIRST, SECOND] = EXPORT.map(([name]) => name);
// Bulk edit puts each row's Operation before the export's columns.
const GRID_COLUMNS = ['operation', ...TABLE_HEADER];

const columnClass = (key: string) =>
  `rdg-cell-${key.replaceAll(/[^a-zA-Z0-9-_]/g, '')}`;

const gridRow = (row: number) => page.getByTestId(`rdg-row-${row}`);

const rowIndexOf = (name: string) =>
  EXPORT.findIndex(([columnName]) => columnName === name);

/**
 * The cell of `key` in `name`'s row. Rows keep their export index as their
 * test id, filtered or not; the column renders only while it is in view.
 */
const cellOf = (name: string, key: string) =>
  gridRow(rowIndexOf(name)).getByCSS(`.${columnClass(key)}`);

/** Selects `name`'s cell of `key`, scrolling it into view, and reads it. */
const selectedText = async (name: string, key: string) => {
  await selectCell(GRID_COLUMNS, rowIndexOf(name), key);

  return activeCell().element().textContent;
};

const search = () =>
  page.getByTestId('bulk-edit-search').getByRole('searchbox');

/** The names of the rows the grid shows; it renders only the columns in view. */
const shownNames = () => {
  page.getByRole('grid').element().scrollLeft = 0;

  return page
    .getByCSS(`.rdg-row .${columnClass('column.name*')}`)
    .elements()
    .map((cell) => cell.textContent);
};

/** A filtered grid keeps each row's own index: the first row shown's. */
const firstShownRow = () =>
  Number(
    page
      .getByCSS('.rdg-row')
      .element()
      .getAttribute('data-testid')
      ?.replace('rdg-row-', '')
  );

/** Opens the table page and its bulk edit grid over the export. */
const openBulkEdit = async () => {
  const socket = pushSocket();
  // The grid's column documentation and the jobs list, then the export.
  serveCsvImport(TABLE_HEADER, () => ENTITY_UPDATED, socket);
  const exports = serveCsvExport(socket, () => csvOf(TABLE_HEADER, EXPORT));
  await mountEntityPage(entityConfig('Table'), ADMIN, {
    wrap: withCsvJobs(socket),
  });

  await userEvent.click(page.getByTestId('bulk-edit-table'));

  await expect
    .poll(shownNames, { timeout: scaled(60_000) })
    .toEqual(EXPORT.map(([name]) => name));
  expect(exports).toHaveLength(1);
};

/** Filters the grid by `term` and waits for the search to apply. */
const searchFor = async (term: string, names: string[]) => {
  await userEvent.fill(search(), term);

  await expect.poll(shownNames).toEqual(names);
};

// Meta on macOS, Control elsewhere, as the select-all step presses.
const copy = () => userEvent.keyboard('{ControlOrMeta>}c{/ControlOrMeta}');
const paste = () => userEvent.keyboard('{ControlOrMeta>}v{/ControlOrMeta}');

describe('Bulk edit table grid', suiteTimeout(240_000), () => {
  afterEach(() => {
    Reflect.deleteProperty(navigator, 'clipboard');
  });

  test(
    'select-all inside the description editor selects the text so it can be cleared',
    async () => {
      await openBulkEdit();
      await selectCell(GRID_COLUMNS, 0, 'column.description');
      await userEvent.dblClick(activeCell());

      const editor = page.getByRole('grid').getByRole('textbox');

      await expect.element(editor).toHaveFocus();
      await expect.element(editor).toHaveValue(DESCRIPTION);

      // Select-all is Meta+A in a macOS text box and Ctrl+A elsewhere.
      await userEvent.keyboard('{ControlOrMeta>}a{/ControlOrMeta}');

      await expect
        .poll(() => {
          const box = editor.element() as HTMLTextAreaElement;

          return box.selectionEnd - box.selectionStart;
        })
        .toBe(DESCRIPTION.length);

      await userEvent.keyboard('{Backspace}');

      await expect.element(editor).toHaveValue('');
    },
    scaled(120_000)
  );

  test(
    'copies a column tags cell and pastes it onto another row',
    async () => {
      useMemoryClipboard();
      await openBulkEdit();

      await selectCell(GRID_COLUMNS, rowIndexOf(FIRST), 'column.tags');

      await expect.element(activeCell()).toHaveTextContent(TAG_FQN);

      await copy();

      await expect.poll(() => navigator.clipboard.readText()).toBe(TAG_FQN);

      await selectCell(GRID_COLUMNS, rowIndexOf(SECOND), 'column.tags');

      await expect.element(activeCell()).not.toHaveTextContent(TAG_FQN);

      await paste();

      await expect
        .element(cellOf(SECOND, 'column.tags'))
        .toHaveTextContent(TAG_FQN);
      // The glossary terms column may be out of view: select it to read it.
      expect(await selectedText(SECOND, 'column.glossaryTerms')).not.toContain(
        TAG_FQN
      );
    },
    scaled(120_000)
  );

  test(
    'search filters column rows and keeps hidden rows when a visible row is edited',
    async () => {
      await openBulkEdit();
      await searchFor(SECOND, [SECOND]);

      await selectCell(GRID_COLUMNS, firstShownRow(), 'column.displayName');
      await userEvent.keyboard('{Enter}');
      const box = page.getByCSS('.rdg-editor-container').getByRole('textbox');
      await userEvent.fill(box, 'PW searched display name');
      await userEvent.keyboard('{Enter}');

      await expect
        .element(cellOf(SECOND, 'column.displayName'))
        .toHaveTextContent('PW searched display name');

      await searchFor(
        '',
        EXPORT.map(([name]) => name)
      );

      // Clearing the search scrolls the grid back to its first column, so each
      // display name is selected into view before it is read.
      expect(await selectedText(SECOND, 'column.displayName')).toBe(
        'PW searched display name'
      );
      expect(await selectedText(FIRST, 'column.displayName')).toBe('');
    },
    scaled(120_000)
  );

  test(
    'pastes onto the searched row, not the row at the same position in the full list',
    async () => {
      useMemoryClipboard();
      await openBulkEdit();
      await selectCell(GRID_COLUMNS, rowIndexOf(FIRST), 'column.tags');
      await copy();

      await expect.poll(() => navigator.clipboard.readText()).toBe(TAG_FQN);

      await searchFor(SECOND, [SECOND]);
      // The searched row is the only one shown, first where the copied row was.
      await selectCell(GRID_COLUMNS, firstShownRow(), 'column.tags');
      await paste();

      await expect
        .element(cellOf(SECOND, 'column.tags'))
        .toHaveTextContent(TAG_FQN);

      await searchFor(
        '',
        EXPORT.map(([name]) => name)
      );

      expect(await selectedText(FIRST, 'column.tags')).toContain(TAG_FQN);
      expect(await selectedText(SECOND, 'column.tags')).toContain(TAG_FQN);
      expect(await selectedText('total', 'column.tags')).not.toContain(TAG_FQN);
    },
    scaled(120_000)
  );

  test(
    'pastes text copied outside the grid into the selected cell only',
    async () => {
      useMemoryClipboard();
      await openBulkEdit();
      await navigator.clipboard.writeText(
        'Customer id, primary key\nSecond paragraph'
      );

      await selectCell(GRID_COLUMNS, rowIndexOf(FIRST), 'column.description');
      await paste();

      await expect
        .element(cellOf(FIRST, 'column.description'))
        .toHaveTextContent('Customer id, primary key');
      await expect
        .element(cellOf(SECOND, 'column.description'))
        .toHaveTextContent('Order status');
    },
    scaled(120_000)
  );

  test(
    'pastes multi-line text onto a column header one line per row',
    async () => {
      useMemoryClipboard();
      await openBulkEdit();
      await navigator.clipboard.writeText('PW first line\nPW second line');

      await userEvent.click(
        page.getByRole('columnheader', {
          name: 'Column Display Name',
          exact: true,
        })
      );
      await paste();

      await expect
        .element(cellOf(FIRST, 'column.displayName'))
        .toHaveTextContent('PW first line');
      await expect
        .element(cellOf(SECOND, 'column.displayName'))
        .toHaveTextContent('PW second line');
      await expect
        .element(cellOf('total', 'column.displayName'))
        .toHaveTextContent('');
    },
    scaled(120_000)
  );
});
