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
  /** Starts a new block after the one at the position, with what was typed so far. */
  onNewBlock: (position: number, typed: string) => void;
  /** Whether a new block was asked for that cannot be typed in yet. */
  isOpeningBlock: () => boolean;
  /** Keeps what is typed until then, for the new block. */
  onTypedEarly: (text: string) => void;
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

const isEmptyLine = ({ selection: { $from } }: EditorState) =>
  $from.depth === 1 &&
  $from.parent.type.name === 'paragraph' &&
  $from.parent.childCount === 0;

/** Whether the cursor is where Enter would start a new block, and not split the one it is in. */
const isAtBlockEnd = (state: EditorState) => {
  const { empty, $from } = state.selection;
  const hasWords = $from.parent.childCount > 0;

  return (
    empty &&
    (hasWords || isEmptyLine(state)) &&
    $from.parentOffset === $from.parent.content.size
  );
};

const CHANGING_KEYS = new Set(['Backspace', 'Delete', 'Enter']);

/** Suggests what a key would do to the text: erase words, or start a new block. */
const changeByKey = (
  view: EditorView,
  event: KeyboardEvent,
  onNewBlock: SuggestTypingOptions['onNewBlock']
) => {
  if (event.key !== 'Enter') {
    erase(view, event);
  } else if (!event.shiftKey && isAtBlockEnd(view.state)) {
    onNewBlock(view.state.selection.from, '');
  }
};

/**
 * Turns typing into a suggestion. The text itself cannot change in this mode, whatever tries to:
 * a key, a shortcut, a paste or another extension.
 */
export const SuggestTyping = Extension.create<SuggestTypingOptions>({
  name: 'suggestTyping',
  // Before the shortcuts and Markdown rules of the other extensions.
  priority: 1000,

  addProseMirrorPlugins() {
    const { isSuggesting, onNewBlock, isOpeningBlock, onTypedEarly } =
      this.options;

    return [
      new Plugin({
        filterTransaction: (transaction) =>
          !transaction.docChanged ||
          !isSuggesting() ||
          transaction.getMeta(TEXT_CHANGE) === true,
        props: {
          handleTextInput: (view, _from, _to, text) => {
            const isSlash =
              text === '/' &&
              isEmptyLine(view.state) &&
              !getTypedChange(view.state);
            if (isOpeningBlock()) {
              onTypedEarly(text);
            } else if (isSuggesting() && isSlash) {
              onNewBlock(view.state.selection.from, text);
            } else if (isSuggesting()) {
              type(view, text);
            }

            return isSuggesting();
          },
          handleKeyDown: (view, event) => {
            const isHandled = isSuggesting() && CHANGING_KEYS.has(event.key);
            if (isHandled && !isOpeningBlock()) {
              changeByKey(view, event, onNewBlock);
            }

            return isHandled;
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
