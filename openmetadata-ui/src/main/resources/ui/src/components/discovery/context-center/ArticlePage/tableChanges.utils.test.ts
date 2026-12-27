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

import { Editor } from '@tiptap/core';
import { TableKit } from '@tiptap/extension-table';
import StarterKit from '@tiptap/starter-kit';
import {
  fillCells,
  getColumnShares,
  insertLine,
  keepWidths,
  moveLine,
  removeLine,
  resizeColumns,
  TableChange,
} from './tableChanges.utils';

const createEditor = (rows: string[], widths: number[] = []) =>
  new Editor({
    extensions: [
      StarterKit,
      TableKit.configure({ table: { resizable: false } }),
    ],
    content: `<table>${rows
      .map((row, index) => {
        const tag = index === 0 ? 'th' : 'td';
        const cells = row
          .split('|')
          .map(
            (text, column) =>
              `<${tag}${
                widths[column] ? ` colwidth="${widths[column]}"` : ''
              }><p>${text}</p></${tag}>`
          );

        return `<tr>${cells.join('')}</tr>`;
      })
      .join('')}</table>`,
  });

const TABLE = 0;

const read = (editor: Editor) => {
  const rows: string[] = [];
  editor.state.doc.firstChild?.forEach((row) => {
    const cells: string[] = [];
    row.forEach((cell) => cells.push(cell.textContent));
    rows.push(cells.join('|'));
  });

  return rows;
};

const getShares = (editor: Editor) =>
  getColumnShares(editor.state.doc.child(0)).map(Math.round);

const getCursorCell = (editor: Editor) => {
  const { $from } = editor.state.selection;

  return [$from.index(1), $from.index(2)];
};

const apply = (editor: Editor, change: TableChange) => {
  const transaction = change(editor.state, TABLE);
  if (transaction) {
    editor.view.dispatch(transaction);
  }

  return transaction;
};

const ROWS = ['a|b|c', '1|2|3', '4|5|6'];

describe('changes of rows and columns', () => {
  it.each<[string, TableChange, string[]]>([
    ['a new column', insertLine('column', 1), ['a||b|c', '1||2|3', '4||5|6']],
    ['a new last row', insertLine('row', 3), [...ROWS, '||']],
    ['a removed column', removeLine('column', 0), ['b|c', '2|3', '5|6']],
    ['a removed row', removeLine('row', 1), ['a|b|c', '4|5|6']],
    ['a moved column', moveLine('column', 0, 1), ['b|a|c', '2|1|3', '5|4|6']],
    ['a moved row', moveLine('row', 1, 2), ['a|b|c', '4|5|6', '1|2|3']],
  ])('makes %s', (_name, change, expected) => {
    const editor = createEditor(ROWS);
    apply(editor, change);

    expect(read(editor)).toEqual(expected);
  });

  it('puts the cursor in what is new', () => {
    const editor = createEditor(ROWS);
    apply(editor, insertLine('column', 2));

    expect(getCursorCell(editor)).toEqual([0, 2]);

    apply(editor, insertLine('row', 1));

    expect(getCursorCell(editor)).toEqual([1, 0]);
  });

  it('does nothing where there is no table any more', () => {
    const editor = new Editor({
      extensions: [StarterKit],
      content: '<p>Text</p>',
    });

    expect(apply(editor, insertLine('row', 1))).toBeUndefined();
  });
});

describe('widths of columns', () => {
  it('are equal until one is resized, and equal again when asked', () => {
    const editor = createEditor(ROWS);

    expect(getShares(editor)).toEqual([33, 33, 33]);

    apply(editor, resizeColumns([50, 25, 25], 800));

    expect(getShares(editor)).toEqual([50, 25, 25]);

    apply(editor, resizeColumns());

    expect(getShares(editor)).toEqual([33, 33, 33]);
  });

  it('give a new column its even part and keep the rest in proportion', () => {
    const editor = createEditor(ROWS, [400, 200, 200]);
    apply(editor, insertLine('column', 3));

    expect(getShares(editor)).toEqual([38, 19, 19, 25]);
  });

  it('go along with a column that moves, and close up after one that goes', () => {
    const editor = createEditor(ROWS, [400, 200, 200]);
    apply(editor, moveLine('column', 0, 2));

    expect(getShares(editor)).toEqual([25, 25, 50]);

    apply(editor, removeLine('column', 0));

    expect(getShares(editor)).toEqual([33, 67]);
  });

  it('fill in for a column without one, as the classic editor leaves it', () => {
    expect(getShares(createEditor(ROWS, [100, 0, 300]))).toEqual([17, 33, 50]);
  });

  it('stay when Markdown is edited, unless its columns changed', () => {
    const { doc } = createEditor(ROWS, [400, 200, 200]).state;
    const typed = createEditor(['a|b|c', '1|2|changed']).state.doc;
    const wider = createEditor(['a|b|c|d', '1|2|3|4']).state.doc;
    const toShares = (next: typeof doc) =>
      getColumnShares(keepWidths(doc, next).child(0)).map(Math.round);

    expect(toShares(typed)).toEqual([50, 25, 25]);
    expect(toShares(wider)).toEqual([25, 25, 25, 25]);
  });
});

describe('fillCells', () => {
  const paste = (editor: Editor, text: string) => {
    const filled = fillCells(editor.state, text);
    if (filled) {
      editor.view.dispatch(filled);
    }

    return filled;
  };
  const putCursorIn = (editor: Editor, text: string) => {
    editor.state.doc.descendants((node, position) => {
      if (node.isText && node.text === text) {
        editor.commands.setTextSelection(position);
      }
    });
  };

  it('fills from the cell with the cursor and makes the table bigger', () => {
    const editor = createEditor(ROWS);
    putCursorIn(editor, '5');

    expect(paste(editor, 'x\ty\tz\r\nq\tr\n')).toBeDefined();
    expect(read(editor)).toEqual(['a|b|c|', '1|2|3|', '4|x|y|z', '|q|r|']);
    expect(editor.state.doc.child(0).child(0).child(3).type.name).toBe(
      'tableHeader'
    );
  });

  it('leaves text without tabs, and text outside a table, to the usual paste', () => {
    const editor = createEditor(ROWS);
    putCursorIn(editor, '5');

    expect(paste(editor, 'one line')).toBeUndefined();

    const text = new Editor({
      extensions: [StarterKit, TableKit],
      content: '<p>Text</p>',
    });

    expect(paste(text, 'a\tb')).toBeUndefined();
  });

  it('leaves a table with merged cells alone', () => {
    const editor = new Editor({
      extensions: [StarterKit, TableKit],
      content:
        '<table><tr><th colspan="2"><p>Both</p></th></tr><tr><td><p>1</p></td><td><p>2</p></td></tr></table>',
    });
    putCursorIn(editor, '1');

    expect(paste(editor, 'a\tb')).toBeUndefined();
  });
});
