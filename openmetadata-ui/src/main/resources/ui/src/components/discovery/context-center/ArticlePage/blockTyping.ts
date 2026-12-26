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

import { Extension, InputRule } from '@tiptap/core';
import type { Node as DocumentNode, ResolvedPos } from '@tiptap/pm/model';
import { EditorState, Plugin, PluginKey } from '@tiptap/pm/state';
import { Decoration, DecorationSet } from '@tiptap/pm/view';
import { TFunction } from 'i18next';
import { ARTICLE_BLOCK, ARTICLE_TABLE } from './ArticlePage.styles';
import { BlockType, insertBlock } from './blocks.utils';
import { reviewMarksKey } from './reviewMarks';

/** Typed at the start of a line, with a space. The shared editor already turns the others. */
const SHORTCUTS: Array<{ find: RegExp; type: BlockType }> = [
  { find: /^#{1,2}\s$/, type: 'heading' },
  { find: /^\[\s?\]\s$/, type: 'todo' },
  { find: /^!\s$/, type: 'callout' },
];

const PLACEHOLDERS: Partial<Record<string, string>> = {
  agentNote: 'message.tell-agents-how-to-use',
  articleRule: 'message.state-one-rule',
  blockquote: 'label.quote',
  callout: 'message.what-should-readers-notice',
  codeBlock: 'label.code',
  heading: 'label.heading',
  listItem: 'label.list-item',
  paragraph: 'message.write-or-type-slash',
  tableHeader: 'label.column-number',
  taskItem: 'label.to-do',
};

const getPlaceholder = (place: ResolvedPos): string | undefined => {
  const { parent } = place;
  const container = place.depth > 1 ? place.node(-1) : undefined;
  let placeholder = PLACEHOLDERS[container?.type.name ?? parent.type.name];
  if (container?.type.name === 'articleToggle') {
    placeholder =
      place.index(-1) === 0
        ? 'label.toggle-title'
        : 'message.hidden-until-opened';
  }

  return placeholder;
};

const isFolded = (place: ResolvedPos) =>
  place.depth > 1 &&
  place.node(-1).type.name === 'articleToggle' &&
  place.index(-1) > 0;

const isColumnName = (place: ResolvedPos) =>
  place.depth > 1 && place.node(-1).type.name === 'tableHeader';

/** The body of a toggle and a column always say what they are; other blocks only while they are written. */
const isPrompted = (doc: DocumentNode, place: ResolvedPos, cursor: number) =>
  doc.childCount === 1 ||
  place.pos === cursor ||
  isFolded(place) ||
  isColumnName(place);

const createPlaceholder = (text: string, className: string) => {
  const element = document.createElement('span');
  element.className = className;
  element.dataset.placeholder = text;
  element.setAttribute('aria-hidden', 'true');

  return element;
};

const getPlaceholders = (
  { doc, selection }: EditorState,
  t: TFunction
): Decoration[] => {
  const placeholders: Decoration[] = [];
  doc.descendants((node, position) => {
    if (node.isTextblock && node.childCount === 0) {
      const place = doc.resolve(position + 1);
      const key = isPrompted(doc, place, selection.from)
        ? getPlaceholder(place)
        : undefined;
      if (key) {
        const isColumn = isColumnName(place);
        const number = isColumn ? place.index(-2) + 1 : undefined;
        placeholders.push(
          Decoration.widget(
            place.pos,
            () =>
              createPlaceholder(
                t(key, { number }),
                isColumn
                  ? ARTICLE_TABLE.columnPlaceholder
                  : ARTICLE_BLOCK.placeholder
              ),
            { key: `${key}-${number}`, side: 1 }
          )
        );
      }
    }
  });

  return placeholders;
};

/** Anything but text itself, and the cells of a table, which are text for as long as it exists. */
const canBecomeText = (place: ResolvedPos) =>
  place.depth === 1
    ? place.parent.type.name !== 'paragraph'
    : !place.node(-1).type.spec.isolating;

interface BlockTypingOptions {
  t: TFunction;
}

/** What typing does beyond text: shortcuts to blocks, a way back to text, and prompts. */
export const BlockTyping = Extension.create<BlockTypingOptions>({
  name: 'articleBlockTyping',
  // Before the shared editor's own rules, which make "# " a page title.
  priority: 900,

  addOptions() {
    return { t: ((key: string) => key) as TFunction };
  },

  addInputRules() {
    return SHORTCUTS.map(
      ({ find, type }) =>
        new InputRule({
          find,
          handler: ({ chain, range }) => {
            insertBlock(chain(), range, type);
          },
        })
    );
  },

  addKeyboardShortcuts() {
    const makeText = (isAllowed: (place: ResolvedPos) => boolean) => () => {
      const { empty, $from } = this.editor.state.selection;

      return (
        empty &&
        canBecomeText($from) &&
        isAllowed($from) &&
        this.editor.commands.clearNodes()
      );
    };
    const isFirst = (place: ResolvedPos) =>
      place.depth === 1 || place.index(-1) === 0;

    return {
      Backspace: makeText(
        (place) => place.parentOffset === 0 && isFirst(place)
      ),
      Enter: makeText(
        (place) =>
          place.parent.childCount === 0 &&
          place.parent.type.name !== 'codeBlock' &&
          (place.depth === 1 || place.node(-1).childCount === 1)
      ),
    };
  },

  addProseMirrorPlugins() {
    const { editor, options } = this;

    return [
      new Plugin({
        key: new PluginKey('articlePlaceholders'),
        props: {
          decorations: (state) =>
            editor.isEditable && !reviewMarksKey.getState(state)?.typing
              ? DecorationSet.create(
                  state.doc,
                  getPlaceholders(state, options.t)
                )
              : undefined,
        },
      }),
    ];
  },
});
