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

import { Fragment, Node, Schema } from '@tiptap/pm/model';
import { EditorState, TextSelection, Transaction } from '@tiptap/pm/state';
import {
  addColumn,
  addRow,
  moveTableColumn,
  moveTableRow,
  removeColumn,
  removeRow,
  TableMap,
} from '@tiptap/pm/tables';
import { mean, sum, times } from 'lodash';

export type TableLine = 'column' | 'row';

/** What a change to a table makes of it; nothing when it does not apply. */
export type TableChange = (
  state: EditorState,
  position: number
) => Transaction | undefined;

const TABLE = 'table';

const getTable = (doc: Node, position: number) => {
  const table = doc.nodeAt(position);

  return table?.type.name === TABLE ? table : undefined;
};

const getRect = (table: Node, position: number) => {
  const map = TableMap.get(table);

  return {
    map,
    table,
    tableStart: position + 1,
    left: 0,
    top: 0,
    right: map.width,
    bottom: map.height,
  };
};

/** Widths that add up to `total`, in the proportions of the given ones. */
const fitWidths = (widths: number[], total: number) => {
  const whole = sum(widths);

  return widths.map((width) =>
    Math.max(1, Math.round((width * total) / whole))
  );
};

/** The stored width of every column. There is none while the columns are equal. */
export const getColumnWidths = (table: Node): number[] | undefined => {
  const map = TableMap.get(table);
  const widths = times(map.width, (column): number | undefined => {
    const cell = map.map[column];

    return table.nodeAt(cell)?.attrs.colwidth?.[
      column - map.findCell(cell).left
    ];
  });
  const known = widths.filter((width): width is number => Boolean(width));

  return known.length > 0
    ? widths.map((width) => width || Math.round(mean(known)))
    : undefined;
};

/** How much of the table each column takes, in percent. */
export const getColumnShares = (table: Node): number[] => {
  const { width } = TableMap.get(table);
  const widths = getColumnWidths(table) ?? times(width, () => 1);
  const total = sum(widths);

  return widths.map((columnWidth) => (columnWidth * 100) / total);
};

const setWidths = (
  transaction: Transaction,
  position: number,
  widths?: number[]
) => {
  const table = getTable(transaction.doc, position);
  if (table) {
    const map = TableMap.get(table);
    new Set(map.map).forEach((offset) => {
      const { left, right } = map.findCell(offset);
      const cell = table.nodeAt(offset);
      const colwidth = widths?.slice(left, right) ?? null;
      if (String(cell?.attrs.colwidth ?? '') !== String(colwidth ?? '')) {
        transaction.setNodeAttribute(
          position + 1 + offset,
          'colwidth',
          colwidth
        );
      }
    });
  }

  return transaction;
};

const putCursor = (
  transaction: Transaction,
  position: number,
  row: number,
  column: number
) => {
  const table = getTable(transaction.doc, position);
  if (table) {
    const map = TableMap.get(table);
    const cell = position + 1 + map.map[row * map.width + column];
    transaction.setSelection(
      TextSelection.near(transaction.doc.resolve(cell + 1))
    );
  }

  return transaction;
};

/** Puts an empty column or row at `index`, with the cursor in it. */
export const insertLine =
  (line: TableLine, index: number): TableChange =>
  ({ doc, tr }, position) => {
    const table = getTable(doc, position);
    if (!table) {
      return undefined;
    }
    const rect = getRect(table, position);
    if (line === 'row') {
      return putCursor(addRow(tr, rect, index), position, index, 0);
    }
    const widths = getColumnWidths(table);
    addColumn(tr, rect, index);
    if (widths) {
      const total = sum(widths);
      setWidths(
        tr,
        position,
        fitWidths(widths.toSpliced(index, 0, total / widths.length), total)
      );
    }

    return putCursor(tr, position, 0, index);
  };

export const removeLine =
  (line: TableLine, index: number): TableChange =>
  ({ doc, tr }, position) => {
    const table = getTable(doc, position);
    if (!table) {
      return undefined;
    }
    const rect = getRect(table, position);
    if (line === 'row') {
      removeRow(tr, rect, index);
    } else {
      const widths = getColumnWidths(table);
      removeColumn(tr, rect, index);
      if (widths) {
        setWidths(
          tr,
          position,
          fitWidths(widths.toSpliced(index, 1), sum(widths))
        );
      }
    }

    return tr;
  };

export const moveLine =
  (line: TableLine, from: number, to: number): TableChange =>
  (state, position) => {
    const move = line === 'row' ? moveTableRow : moveTableColumn;
    let moved: Transaction | undefined;
    move({ from, to, select: false, pos: position + 1 })(
      state,
      (transaction) => {
        moved = transaction;
      }
    );

    return moved;
  };

/** Stores the shares as widths of a table this wide; without them, the columns are equal again. */
export const resizeColumns =
  (shares?: number[], tableWidth = 0): TableChange =>
  ({ tr }, position) =>
    setWidths(tr, position, shares && fitWidths(shares, tableWidth));

const readCells = (text: string) =>
  text
    .replace(/\r/g, '')
    .replace(/\n$/, '')
    .split('\n')
    .map((row) => row.split('\t'));

const createCell = (schema: Schema, row: number, text = '') =>
  schema.nodes[row === 0 ? 'tableHeader' : 'tableCell'].create(
    null,
    schema.nodes.paragraph.create(null, text ? schema.text(text) : null)
  );

/**
 * Fills the cells from the one with the cursor on with text that has tabs between its columns, as
 * copied from a spreadsheet. The table grows when there is more of it.
 */
export const fillCells = (
  { schema, selection, tr }: EditorState,
  text: string
): Transaction | undefined => {
  const { $from } = selection;
  const depth = times($from.depth, (index) => index + 1).find(
    (level) => $from.node(level).type.name === TABLE
  );
  if (!depth || !text.includes('\t')) {
    return undefined;
  }
  const table = $from.node(depth);
  const map = TableMap.get(table);
  // Cells that were merged have no single place in a grid of text.
  if (new Set(map.map).size !== map.map.length) {
    return undefined;
  }
  const pasted = readCells(text);
  const top = $from.index(depth);
  const left = $from.index(depth + 1);
  const width = Math.max(
    map.width,
    left + Math.max(...pasted.map((r) => r.length))
  );
  const height = Math.max(map.height, top + pasted.length);
  const rows = times(height, (row) =>
    schema.nodes.tableRow.create(
      null,
      times(width, (column) => {
        const value = pasted[row - top]?.[column - left];
        const cell =
          row < map.height && column < map.width
            ? table.child(row).child(column)
            : undefined;

        return cell && value === undefined
          ? cell
          : createCell(schema, row, value);
      })
    )
  );
  const position = $from.before(depth);
  const widths = width === map.width ? getColumnWidths(table) : undefined;
  tr.replaceWith(
    position,
    position + table.nodeSize,
    table.copy(Fragment.from(rows))
  );

  return putCursor(setWidths(tr, position, widths), position, top, left);
};

/** A table as Markdown can say it: without the widths of its columns. */
export const removeWidths = (node: Node): Node => {
  let plain = node;
  if (node.attrs.colwidth) {
    plain = node.type.create({ ...node.attrs, colwidth: null }, node.content);
  } else if (!node.isTextblock && !node.isLeaf) {
    plain = node.copy(
      Fragment.from(
        times(node.childCount, (index) => removeWidths(node.child(index)))
      )
    );
  }

  return plain;
};

const findTables = (doc: Node) => {
  const tables: Array<{ table: Node; position: number }> = [];
  doc.descendants((node, position) => {
    if (node.type.name === TABLE) {
      tables.push({ table: node, position });
    }
  });

  return tables;
};

/** Gives the tables of a text read from Markdown the widths they had, unless their columns changed. */
export const keepWidths = (previous: Node, next: Node): Node => {
  const known = findTables(previous);
  if (!known.some(({ table }) => getColumnWidths(table))) {
    return next;
  }
  const { tr } = EditorState.create({ doc: next });
  findTables(next).forEach(({ table, position }, index) => {
    const widths = known[index] && getColumnWidths(known[index].table);
    if (widths?.length === TableMap.get(table).width) {
      setWidths(tr, position, widths);
    }
  });

  return tr.doc;
};
