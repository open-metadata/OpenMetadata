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

import TableCell from '@tiptap/extension-table-cell';
import TableHeader from '@tiptap/extension-table-header';
import { sumBy } from 'lodash';

/** The width of a `<col>` in pixels, or 0 for one that takes what is left. */
const getWidth = (column: HTMLTableColElement) => {
  const [, width] =
    /^(\d+)(?:\.\d+)?(?:px)?$/.exec(column.style.width || column.width) ?? [];

  return Number(width ?? 0);
};

/**
 * The widths of the columns a cell is in. Tables are saved with them in the style of each `<col>`,
 * where Tiptap does not look, so a resized column was even again once the text was reopened.
 */
export const readColumnWidths = (element: HTMLElement): number[] | null => {
  const cell = element as HTMLTableCellElement;
  const own = cell.getAttribute('colwidth');
  const siblings = [...(cell.parentElement?.children ?? [])];
  const before = siblings.slice(0, siblings.indexOf(cell));
  const start = sumBy(before as HTMLTableCellElement[], 'colSpan');
  const columns =
    cell
      .closest('table')
      ?.querySelectorAll<HTMLTableColElement>(':scope > colgroup > col') ?? [];
  const widths = own
    ? own.split(',').map(Number)
    : [...columns].slice(start, start + cell.colSpan).map(getWidth);

  return widths.some(Boolean) ? widths : null;
};

const COLUMN_WIDTHS = {
  colwidth: { default: null, parseHTML: readColumnWidths },
};

export const SizedTableCell = TableCell.extend({
  addAttributes() {
    return { ...this.parent?.(), ...COLUMN_WIDTHS };
  },
});

export const SizedTableHeader = TableHeader.extend({
  addAttributes() {
    return { ...this.parent?.(), ...COLUMN_WIDTHS };
  },
});
