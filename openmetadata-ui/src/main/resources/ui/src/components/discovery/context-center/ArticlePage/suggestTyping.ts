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

import { Extension } from '@tiptap/core';
import {
  EditorState,
  Plugin,
  TextSelection,
  Transaction,
} from '@tiptap/pm/state';
import { EditorView } from '@tiptap/pm/view';
import { reviewMarksKey } from './reviewMarks';
import {
  eraseText,
  EraseUnit,
  getCursor,
  keepToOneBlock,
  TypedChange,
  typeText,
} from './typedChange.utils';

const TEXT_CHANGE = 'articleTextChange';

export interface SuggestTypingOptions {
  isSuggesting: () => boolean;
}

/** Marks a change of the text itself, such as an accepted suggestion, as allowed in any mode. */
export const allowTextChange = (transaction: Transaction): Transaction =>
  transaction.setMeta(TEXT_CHANGE, true);

export const getTypedChange = (state: EditorState): TypedChange | undefined =>
  reviewMarksKey.getState(state)?.typing;

export const showTypedChange = (view: EditorView, typing?: TypedChange) => {
  const transaction = view.state.tr.setMeta(reviewMarksKey, { typing });
  if (typing) {
    transaction
      .setSelection(TextSelection.create(transaction.doc, getCursor(typing)))
      .scrollIntoView();
  }
  view.dispatch(transaction);
};

const getSelection = ({ doc, selection }: EditorState) =>
  keepToOneBlock(doc, selection);

const type = (view: EditorView, text: string) =>
  showTypedChange(
    view,
    typeText(getTypedChange(view.state), getSelection(view.state), text)
  );

const getEraseUnit = (event: KeyboardEvent): EraseUnit => {
  if (event.metaKey) {
    return 'line';
  }

  return event.altKey || event.ctrlKey ? 'word' : 'character';
};

const erase = (view: EditorView, event: KeyboardEvent) =>
  showTypedChange(
    view,
    eraseText(
      view.state.doc,
      getTypedChange(view.state),
      getSelection(view.state),
      getEraseUnit(event),
      event.key === 'Delete'
    )
  );

/**
 * Turns typing into a suggestion. The text itself cannot change in this mode, whatever tries to:
 * a key, a shortcut, a paste or another extension.
 */
export const SuggestTyping = Extension.create<SuggestTypingOptions>({
  name: 'suggestTyping',
  // Before the shortcuts and Markdown rules of the other extensions.
  priority: 1000,

  addProseMirrorPlugins() {
    const { isSuggesting } = this.options;

    return [
      new Plugin({
        filterTransaction: (transaction) =>
          !transaction.docChanged ||
          !isSuggesting() ||
          transaction.getMeta(TEXT_CHANGE) === true,
        props: {
          handleTextInput: (view, _from, _to, text) => {
            if (isSuggesting()) {
              type(view, text);
            }

            return isSuggesting();
          },
          handleKeyDown: (view, event) => {
            const isErasing =
              event.key === 'Backspace' || event.key === 'Delete';
            if (isErasing && isSuggesting()) {
              erase(view, event);
              event.preventDefault();
            }

            return isSuggesting() && (isErasing || event.key === 'Enter');
          },
          handlePaste: (view, _event, { content }) => {
            if (isSuggesting()) {
              type(view, content.textBetween(0, content.size, ' '));
            }

            return isSuggesting();
          },
          handleDrop: () => isSuggesting(),
        },
      }),
    ];
  },
});
