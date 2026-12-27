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

import type { Node as DocumentNode, ResolvedPos } from '@tiptap/pm/model';
import { EditorState, Plugin, PluginKey } from '@tiptap/pm/state';
import { TableMap } from '@tiptap/pm/tables';
import { Decoration, DecorationSet } from '@tiptap/pm/view';
import { TFunction } from 'i18next';
import { times } from 'lodash';
import { ARTICLE_TABLE } from './ArticlePage.styles';
import { createIcon } from './icon.utils';

export type TableControl = 'column' | 'resize' | 'row';

const ICON_PATHS = {
  column: 'M7 6v12M12 6v12M17 6v12',
  row: 'M6 7h12M6 12h12M6 17h12',
};
/** The three lines of a handle are heavier than other icons, to be seen at its size. */
const HANDLE_STROKE = 2.2;

const controlsKey = new PluginKey<DecorationSet>('articleTableControls');

const createHandle = (
  line: keyof typeof ICON_PATHS,
  className: string,
  label: string
) => {
  const handle = document.createElement('button');
  handle.type = 'button';
  handle.className = className;
  handle.contentEditable = 'false';
  handle.dataset.tableControl = line;
  handle.ariaLabel = label;
  handle.setAttribute('aria-haspopup', 'menu');
  handle.setAttribute('aria-expanded', 'false');
  handle.append(createIcon(ICON_PATHS[line], 13, HANDLE_STROKE));

  return handle;
};

const createResizer = (title: string) => {
  const resizer = document.createElement('div');
  resizer.className = ARTICLE_TABLE.resizer;
  resizer.contentEditable = 'false';
  resizer.dataset.tableControl = 'resize';
  resizer.title = title;

  return resizer;
};

const createWidget = (
  position: number,
  key: string,
  create: () => HTMLElement
) =>
  Decoration.widget(position, create, {
    key,
    side: -1,
    ignoreSelection: true,
    // The table they are in listens to them.
    stopEvent: () => true,
  });

const getControls = (table: DocumentNode, position: number, t: TFunction) => {
  const map = TableMap.get(table);

  return [...new Set(map.map)].flatMap((offset) => {
    const { left, right, top } = map.findCell(offset);
    const inside = position + offset + 2;
    const controls: Decoration[] = [];
    if (top === 0) {
      controls.push(
        createWidget(inside, `column-${left}`, () =>
          createHandle(
            'column',
            ARTICLE_TABLE.columnHandle,
            t('label.column-number-options', { number: left + 1 })
          )
        )
      );
    } else if (left === 0) {
      controls.push(
        createWidget(inside, `row-${top}`, () =>
          createHandle(
            'row',
            ARTICLE_TABLE.rowHandle,
            t('label.row-number-options', { number: top })
          )
        )
      );
    }
    if (right < map.width) {
      controls.push(
        createWidget(inside, 'resize', () =>
          createResizer(t('label.drag-to-resize'))
        )
      );
    }

    return controls;
  });
};

const createControls = (doc: DocumentNode, t: TFunction) => {
  const controls: Decoration[] = [];
  doc.descendants((node, position) => {
    const isTable = node.type.name === 'table';
    if (isTable) {
      controls.push(...getControls(node, position, t));
    }

    return !isTable && !node.isTextblock;
  });

  return DecorationSet.create(doc, controls);
};

const findTableDepth = (place: ResolvedPos) =>
  times(place.depth, (index) => index + 1).find(
    (depth) => place.node(depth).type.name === 'table'
  );

/** Marks the cell with the cursor, and the cells whose handles go with it. */
const markCurrentCell = ({ doc, selection }: EditorState): Decoration[] => {
  const { $from } = selection;
  const depth = findTableDepth($from);
  if (!depth || $from.depth < depth + 2) {
    return [];
  }
  const table = $from.node(depth);
  const start = $from.start(depth);
  const map = TableMap.get(table);
  const current = $from.before(depth + 2) - start;
  const { left, top } = map.findCell(current);

  return [
    { offset: current, name: 'data-current-cell' },
    { offset: map.map[left], name: 'data-current-column' },
    { offset: map.map[top * map.width], name: 'data-current-row' },
  ].map(({ offset, name }) => {
    const from = start + offset;

    return Decoration.node(from, from + (doc.nodeAt(from)?.nodeSize ?? 0), {
      [name]: '',
    });
  });
};

/** Draws the handles of the rows and columns, and the lines that resize columns, into the cells. */
export const createTableControls = (t: TFunction) =>
  new Plugin<DecorationSet>({
    key: controlsKey,
    state: {
      init: (_config, { doc }) => createControls(doc, t),
      apply: (transaction, controls) =>
        transaction.docChanged ? createControls(transaction.doc, t) : controls,
    },
    props: {
      decorations: (state) =>
        controlsKey.getState(state)?.add(state.doc, markCurrentCell(state)),
    },
  });
