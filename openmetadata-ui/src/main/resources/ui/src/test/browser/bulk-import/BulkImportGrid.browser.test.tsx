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
import { afterEach, describe, expect, test } from 'vitest';
import { Locator, page, userEvent } from 'vitest/browser';
import { serviceConfigOf } from '../entity-matrix/serviceEntity.contract';
import {
  csvOf,
  ENTITY_CREATED,
  ENTITY_UPDATED,
  RECURSIVE_HEADER,
} from '../fixtures/csvImport';
import { suiteTimeout } from '../timeouts';
import {
  activeCell,
  applyChanges,
  DATABASE_EXPORT,
  entityRow,
  expectResult,
  fillRow,
  openImport,
  previewChanges,
  rowAfter,
  selectCell,
  uploadAndPreview,
} from './bulkImport';

const config = serviceConfigOf('Database');
const H = RECURSIVE_HEADER;
const DB = 'pw_database_service.pw_database';
const NEW_SCHEMA = 'playwright,database,schema 1';

const selections = () => page.getByCSS('.rdg-cell-range-selections');
const headerCell = (col: number) =>
  page.getByCSS(`.rdg-header-row .rdg-cell[aria-colindex="${col + 1}"]`);
const cell = (row: number, col: number) =>
  page
    .getByTestId(`rdg-row-${row}`)
    .getByCSS(`.rdg-cell[aria-colindex="${col + 1}"]`);
const isFocused = (locator: Locator) =>
  expect.poll(() => document.activeElement === locator.element()).toBe(true);
const textOf = (locator: Locator) => locator.element().textContent ?? '';

/** Holds Shift while `action` runs; the grid reads it from the key, not the click. */
const withShift = async (action: () => Promise<void>) => {
  await userEvent.keyboard('{Shift>}');
  try {
    await action();
  } finally {
    // Release it even if the action fails, so later tests are not typing with Shift held.
    await userEvent.keyboard('{/Shift}');
  }
};

/**
 * Presses the mouse on `from`, moves it over each of `over` in turn, running
 * `check` after each move, then releases. userEvent has no press-and-hold, so
 * the press and release are the mousedown and mouseup the grid's range
 * selection listens for; the moves are real.
 */
const drag = async (from: Locator, over: [Locator, () => Promise<void>][]) => {
  const mouse = (type: string, target: EventTarget) =>
    target.dispatchEvent(
      new MouseEvent(type, { bubbles: true, cancelable: true, button: 0 })
    );
  mouse('mousedown', from.element());
  for (const [target, check] of over) {
    await userEvent.hover(target);
    await check();
  }
  mouse('mouseup', window);
};

/** An in-memory clipboard, as the spec's mockClipboardApi installs. */
const useMemoryClipboard = () => {
  let text = '';
  Object.defineProperty(navigator, 'clipboard', {
    configurable: true,
    value: {
      writeText: async (value: string) => {
        text = value;
      },
      readText: async () => text,
    },
  });
};

describe('Bulk import grid editing', suiteTimeout(240_000), () => {
  afterEach(() => {
    // Drop the in-memory clipboard, whether or not the prototype has its own.
    Reflect.deleteProperty(navigator, 'clipboard');
  });

  test('edits a row in place and imports it, then clears a column and a row with the keyboard and imports that', async () => {
    const known = new Set(DATABASE_EXPORT.map((row) => row[0]));
    // EntityCsv reports an entity it already has as updated.
    const csv = await openImport(config, H, (row) =>
      known.has(row['name*']) ? ENTITY_UPDATED : ENTITY_CREATED
    );

    await uploadAndPreview(csvOf(H, DATABASE_EXPORT));

    // The first row of the export is edited into a new schema.
    const edits = entityRow({
      name: NEW_SCHEMA,
      label: 'Database',
      entityType: 'databaseSchema',
      option: 'Database Schema',
      fullyQualifiedName: `${DB}.${NEW_SCHEMA}`,
    });
    await fillRow(H, 0, edits);
    const edited = rowAfter(H, edits, DATABASE_EXPORT[0]);
    const firstImport = [H, edited, ...DATABASE_EXPORT.slice(1)];

    expect(await previewChanges(csv)).toMatchObject({
      dryRun: true,
      rows: firstImport,
    });

    await expectResult([
      ENTITY_CREATED,
      ...DATABASE_EXPORT.slice(1).map(() => ENTITY_UPDATED),
    ]);

    expect(
      await applyChanges(
        csv,
        config,
        `Database ${DB} details updated successfully`
      )
    ).toMatchObject({ dryRun: false, rows: firstImport });

    known.add(NEW_SCHEMA);

    // Export again: the new schema, then what the database already had.
    const reexport = [edited, ...DATABASE_EXPORT];
    await userEvent.click(page.getByTestId('manage-button'));
    await userEvent.click(page.getByTestId('import-button-title'));
    await uploadAndPreview(csvOf(H, reexport));

    // Selecting the Display Name header selects the whole column; Delete clears it.
    const displayNameHeader = page.getByRole('columnheader', {
      name: 'Display Name',
    });
    await userEvent.click(displayNameHeader);
    await isFocused(displayNameHeader);

    await expect
      .poll(() => selections().elements().length)
      .toBe(reexport.length);

    await userEvent.keyboard('{Delete}');

    await expect
      .element(
        page.getByRole('gridcell', { name: 'Playwright,Database', exact: true })
      )
      .not.toBeInTheDocument();

    // Then each field of the first row, cleared from its cell with
    // Backspace or Delete, as the spec does.
    const cleared: [string, string][] = [
      ['description', '{Backspace}'],
      ['owner', '{Backspace}'],
      ['tags', '{Backspace}'],
      ['glossaryTerms', '{Delete}'],
      ['tiers', '{Delete}'],
      ['certification', '{Delete}'],
      ['retentionPeriod', '{Delete}'],
      ['sourceUrl', '{Delete}'],
      ['domains', '{Delete}'],
    ];
    for (const [column, key] of cleared) {
      await selectCell(H, 0, column);
      const before = textOf(activeCell());
      await userEvent.keyboard(key);

      await expect.element(activeCell()).not.toHaveTextContent(before);
    }

    const blank = (row: string[], columns: string[]) =>
      row.map((value, i) => (columns.includes(H[i]) ? '' : value));
    const secondImport = [
      H,
      blank(edited, ['displayName', ...cleared.map(([column]) => column)]),
      ...DATABASE_EXPORT.map((row) => blank(row, ['displayName'])),
    ];

    expect(await previewChanges(csv)).toMatchObject({
      dryRun: true,
      rows: secondImport,
    });

    await expectResult(reexport.map(() => ENTITY_UPDATED));

    expect(
      await applyChanges(
        csv,
        config,
        `Database ${DB} details updated successfully`
      )
    ).toMatchObject({ dryRun: false, rows: secondImport });
  });

  test('selects ranges with the keyboard and mouse, and copies, pastes, undoes and redoes them', async () => {
    useMemoryClipboard();
    await openImport(config, H, () => ENTITY_UPDATED);
    await uploadAndPreview(csvOf(H, DATABASE_EXPORT));

    const rows = DATABASE_EXPORT.length;

    await expect.element(cell(0, 0)).toHaveTextContent('pw_schema');

    // The grid renders only the columns in view.
    const cols = page.getByCSS('.rdg-header-row .rdg-cell').elements().length;

    expect(cols).toBeGreaterThanOrEqual(5);

    // Ctrl+A selects every cell; clicking a cell drops the selection.
    await userEvent.click(cell(0, 0));
    await isFocused(cell(0, 0));
    await userEvent.keyboard('{Control>}a{/Control}');

    await expect.poll(() => selections().elements().length).toBe(rows * cols);

    await userEvent.click(cell(0, 1));
    await isFocused(cell(0, 1));

    await expect.poll(() => selections().elements().length).toBe(0);

    // A header click selects its column.
    await userEvent.click(headerCell(0));
    await isFocused(headerCell(0));

    await expect.poll(() => selections().elements().length).toBe(rows);

    // Dragging across headers selects their columns.
    await drag(headerCell(1), [
      [
        headerCell(3),
        () => expect.poll(() => selections().elements().length).toBe(rows * 3),
      ],
    ]);

    // Up from a cell to its header, then Shift+click a header two along.
    await userEvent.click(cell(0, 0));
    await isFocused(cell(0, 0));
    await userEvent.keyboard('{ArrowUp}');
    await isFocused(headerCell(0));
    await withShift(() => userEvent.click(headerCell(2)));

    await expect.poll(() => selections().elements().length).toBe(rows * 3);

    // Drag down-right, then back up-left past the start in the same press;
    // then extend from the focused cell with Shift+click.
    await userEvent.click(cell(3, 1));
    await isFocused(cell(3, 1));
    await drag(cell(3, 1), [
      [
        cell(5, 4),
        () => expect.poll(() => selections().elements().length).toBe(12),
      ],
      [
        cell(0, 0),
        () => expect.poll(() => selections().elements().length).toBe(8),
      ],
    ]);
    await withShift(() => userEvent.click(cell(5, 4)));

    await expect.poll(() => selections().elements().length).toBe(12);

    // The grid hands focus back to the anchor on a timer, and the next
    // Shift+click extends from whichever cell has focus.
    await isFocused(cell(3, 1));

    await withShift(() => userEvent.click(cell(0, 0)));

    await expect.poll(() => selections().elements().length).toBe(8);

    // One cell: copy, paste into the next, undo, redo.
    const name = textOf(cell(0, 0));
    await userEvent.click(cell(0, 0));
    await isFocused(cell(0, 0));
    await userEvent.keyboard('{Control>}c{/Control}');
    await userEvent.keyboard('{ArrowRight}');
    await isFocused(cell(0, 1));
    await userEvent.keyboard('{Control>}v{/Control}');

    await expect.element(cell(0, 1)).toHaveTextContent(name);

    await userEvent.keyboard('{Control>}z{/Control}');

    await expect.element(cell(0, 1)).toHaveTextContent('');

    await userEvent.keyboard('{Control>}y{/Control}');

    await expect.element(cell(0, 1)).toHaveTextContent(name);

    // A range: three columns from the header, pasted three columns along.
    await userEvent.click(cell(0, 0));
    await isFocused(cell(0, 0));
    await userEvent.keyboard('{ArrowUp}');
    await isFocused(headerCell(0));
    await userEvent.keyboard('{Shift>}{ArrowRight}{/Shift}');

    await expect.poll(() => selections().elements().length).toBe(rows * 2);

    await userEvent.keyboard('{Shift>}{ArrowRight}{/Shift}');

    await expect.poll(() => selections().elements().length).toBe(rows * 3);

    await userEvent.keyboard('{Control>}c{/Control}');
    await userEvent.click(cell(0, 3));
    await userEvent.keyboard('{Control>}v{/Control}');

    await expect.element(cell(0, 3)).toHaveTextContent(name);

    await userEvent.keyboard('{Control>}z{/Control}');

    await expect.element(cell(0, 3)).toHaveTextContent('—');

    await userEvent.keyboard('{Control>}y{/Control}');

    await expect.element(cell(0, 3)).toHaveTextContent(name);
  });
});
