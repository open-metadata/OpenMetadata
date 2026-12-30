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

import type { NodeViewRendererProps } from '@tiptap/core';
import { closeHistory } from '@tiptap/pm/history';
import type { Node as DocumentNode } from '@tiptap/pm/model';
import { TableMap } from '@tiptap/pm/tables';
import type { NodeView } from '@tiptap/pm/view';
import { TFunction } from 'i18next';
import { clamp } from 'lodash';
import { ARTICLE_TABLE } from './ArticlePage.styles';
import { createIcon } from './icon.utils';
import {
  getColumnShares,
  insertLine,
  moveLine,
  removeLine,
  resizeColumns,
  TableChange,
  TableLine,
} from './tableChanges.utils';
import { TableControl } from './tableControls';
import { openTableMenu, TableMenuItem } from './tableMenu';

const PATHS = {
  add: 'M12 5v14M5 12h14',
  left: 'M19 12H5M11 6l-6 6 6 6',
  right: 'M5 12h14M13 6l6 6-6 6',
  up: 'M12 19V5M6 11l6-6 6 6',
  down: 'M12 5v14M6 13l6 6 6-6',
  equal: 'M7 6v12M12 6v12M17 6v12',
  remove: 'M4 7h16M9 7V4h6v3M6 7l1 14h10l1-14',
};
const EQUAL_STROKE = 2.2;
/** The least of the table a column can be made to take, in percent. */
const LEAST_SHARE = 6;
/** With more columns than this the table scrolls instead of squeezing them. */
const MOST_FITTING = 5;
const SCROLLED_COLUMN_WIDTH = 130;

interface TableActions {
  t: TFunction;
  map: TableMap;
  change: (change: TableChange) => void;
}

const getColumnItems = (
  index: number,
  { t, map, change }: TableActions
): TableMenuItem[] => [
  {
    label: t('label.insert-column-left'),
    path: PATHS.add,
    run: () => change(insertLine('column', index)),
  },
  {
    label: t('label.insert-column-right'),
    path: PATHS.add,
    run: () => change(insertLine('column', index + 1)),
  },
  {
    label: t('label.move-left'),
    path: PATHS.left,
    isDisabled: index === 0,
    run: () => change(moveLine('column', index, index - 1)),
  },
  {
    label: t('label.move-right'),
    path: PATHS.right,
    isDisabled: index >= map.width - 1,
    run: () => change(moveLine('column', index, index + 1)),
  },
  {
    label: t('label.make-columns-equal'),
    path: PATHS.equal,
    strokeWidth: EQUAL_STROKE,
    run: () => change(resizeColumns()),
  },
  {
    label: t('label.delete-column'),
    path: PATHS.remove,
    isDisabled: map.width < 2,
    run: () => change(removeLine('column', index)),
  },
];

/** The first row names the columns, so nothing goes above it and one more row always stays. */
const getRowItems = (
  index: number,
  { t, map, change }: TableActions
): TableMenuItem[] => [
  {
    label: t('label.insert-row-above'),
    path: PATHS.add,
    run: () => change(insertLine('row', index)),
  },
  {
    label: t('label.insert-row-below'),
    path: PATHS.add,
    run: () => change(insertLine('row', index + 1)),
  },
  {
    label: t('label.move-up'),
    path: PATHS.up,
    isDisabled: index <= 1,
    run: () => change(moveLine('row', index, index - 1)),
  },
  {
    label: t('label.move-down'),
    path: PATHS.down,
    isDisabled: index >= map.height - 1,
    run: () => change(moveLine('row', index, index + 1)),
  },
  {
    label: t('label.delete-row'),
    path: PATHS.remove,
    isDisabled: map.height <= 2,
    run: () => change(removeLine('row', index)),
  },
];

const createAddButton = (label: string, className: string, add: () => void) => {
  const button = document.createElement('button');
  button.type = 'button';
  button.className = className;
  button.contentEditable = 'false';
  button.ariaLabel = label;
  button.title = label;
  button.append(createIcon(PATHS.add, 14));
  button.addEventListener('mousedown', (event) => event.preventDefault());
  button.addEventListener('click', add);

  return button;
};

const findControl = ({ target }: Event) =>
  target instanceof Element
    ? target.closest<HTMLElement>('[data-table-control]')
    : null;

/** Shows the handle of the column under the pointer, which is drawn in another cell. */
const showColumn = (body: HTMLElement, { target }: Event) => {
  const cell = target instanceof Element ? target.closest('td, th') : null;
  const column = cell?.parentElement
    ? [...cell.parentElement.children].indexOf(cell)
    : -1;
  body
    .querySelectorAll<HTMLElement>('[data-table-control=column]')
    .forEach((handle, index) =>
      handle.toggleAttribute('data-pointed', index === column)
    );
};

/** A table with its frame, the buttons that make it bigger, and the menus of its rows and columns. */
export const createTableView = (
  { editor, getPos, node, view }: NodeViewRendererProps,
  t: TFunction
): NodeView => {
  let current = node;
  let closeMenu: (() => void) | undefined;
  let stopResizing: (() => void) | undefined;

  const dom = document.createElement('div');
  dom.className = ARTICLE_TABLE.frame;
  const scroller = document.createElement('div');
  scroller.className = ARTICLE_TABLE.scroller;
  const table = document.createElement('table');
  const columns = document.createElement('colgroup');
  const contentDOM = document.createElement('tbody');
  table.append(columns, contentDOM);
  scroller.append(table);

  const change = (make: TableChange) => {
    const position = getPos();
    const transaction =
      editor.isEditable && position !== undefined
        ? make(view.state, position)
        : undefined;
    if (transaction) {
      // Each change of the table is taken back on its own.
      view.dispatch(closeHistory(transaction));
    }
    view.focus();
  };

  const show = (next: DocumentNode) => {
    const shares = getColumnShares(next);
    current = next;
    columns.replaceChildren(
      ...shares.map((share) => {
        const column = document.createElement('col');
        column.style.width = `${share}%`;

        return column;
      })
    );
    table.style.minWidth =
      shares.length > MOST_FITTING
        ? `${shares.length * SCROLLED_COLUMN_WIDTH}px`
        : '';
  };

  const findCell = (control: HTMLElement) => {
    const start = (getPos() ?? 0) + 1;
    const cell = control.closest('td, th');
    const inside = cell ? view.posAtDOM(cell, 0) : start + 1;

    return TableMap.get(current).findCell(inside - 1 - start);
  };

  const openMenu = (handle: HTMLElement, line: TableLine) => {
    const isOpen = handle.getAttribute('aria-expanded') === 'true';
    closeMenu?.();
    if (!isOpen) {
      const { left, top } = findCell(handle);
      const actions = { t, map: TableMap.get(current), change };
      closeMenu = openTableMenu({
        frame: dom,
        handle,
        items:
          line === 'column'
            ? getColumnItems(left, actions)
            : getRowItems(top, actions),
        onClose: () => {
          closeMenu = undefined;
        },
      });
    }
  };

  const startResizing = (resizer: HTMLElement, event: PointerEvent) => {
    event.preventDefault();
    const { width } = table.getBoundingClientRect();
    const index = findCell(resizer).right - 1;
    const shares = getColumnShares(current);
    const both = shares[index] + shares[index + 1];
    const least = Math.min(LEAST_SHARE, both / 2);
    const resized = [...shares];
    const listeners = new AbortController();
    const { signal } = listeners;
    stopResizing = () => listeners.abort();
    window.addEventListener(
      'pointermove',
      ({ clientX }) => {
        const share = shares[index] + ((clientX - event.clientX) / width) * 100;
        resized[index] = clamp(share, least, both - least);
        resized[index + 1] = both - resized[index];
        [index, index + 1].forEach((column) => {
          const element = columns.children[column] as HTMLElement;
          element.style.width = `${resized[column]}%`;
        });
      },
      { signal }
    );
    const finish = () => {
      listeners.abort();
      if (resized[index] !== shares[index]) {
        change(resizeColumns(resized, width));
      }
    };
    window.addEventListener('pointerup', finish, { signal });
    window.addEventListener('pointercancel', finish, { signal });
  };

  const addColumnButton = createAddButton(
    t('label.add-a-column'),
    ARTICLE_TABLE.addColumn,
    () => change(insertLine('column', TableMap.get(current).width))
  );
  const addRowButton = createAddButton(
    t('label.add-a-row'),
    ARTICLE_TABLE.addRow,
    () => change(insertLine('row', TableMap.get(current).height))
  );
  dom.append(scroller, addColumnButton, addRowButton);

  contentDOM.addEventListener('mousedown', (event) => {
    if (findControl(event)) {
      event.preventDefault();
    }
  });
  contentDOM.addEventListener('pointerdown', (event) => {
    const control = findControl(event);
    if (control?.dataset.tableControl === 'resize') {
      startResizing(control, event);
    }
  });
  contentDOM.addEventListener('click', (event) => {
    const control = findControl(event);
    const line = control?.dataset.tableControl as TableControl | undefined;
    if (control && line && line !== 'resize') {
      openMenu(control, line);
    }
  });
  contentDOM.addEventListener('pointerover', (event) =>
    showColumn(contentDOM, event)
  );
  contentDOM.addEventListener('pointerleave', (event) =>
    showColumn(contentDOM, event)
  );
  show(node);

  return {
    dom,
    contentDOM,
    update: (next) => {
      const isSame = next.type === node.type;
      if (isSame) {
        if (next !== current) {
          closeMenu?.();
        }
        show(next);
      }

      return isSame;
    },
    // Keys and clicks in the menu and the buttons are their own, not the article's.
    stopEvent: ({ target }) =>
      target instanceof Node &&
      dom.contains(target) &&
      !contentDOM.contains(target),
    ignoreMutation: ({ type, target }) =>
      type !== 'selection' && !contentDOM.contains(target),
    destroy: () => {
      closeMenu?.();
      stopResizing?.();
    },
  };
};
