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

import { Editor, Extension } from '@tiptap/core';
import {
  EditorState,
  Plugin,
  TextSelection,
  Transaction,
} from '@tiptap/pm/state';
import { EditorView } from '@tiptap/pm/view';
import { ENDS_UPLOAD } from '../../../common/EntityDescription/EntityAttachmentProvider/EntityAttachmentProvider.constants';
import { BeforeComposing, findComposedText } from './composedInput.utils';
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

/** Tiptap sets it on a change that is not an edit: loading the text. */
export const LOADS_TEXT = 'preventUpdate';
/** Changes that nobody makes by typing, so they go through in every mode. */
const ALLOWED_CHANGES = [TEXT_CHANGE, LOADS_TEXT, ENDS_UPLOAD];

export interface SuggestTypingOptions {
  isSuggesting: () => boolean;
  /** Starts a new block after the one at the position, with what was typed so far. */
  onNewBlock: (position: number, typed: string) => void;
  /** Whether a new block was asked for that cannot be typed in yet. */
  isOpeningBlock: () => boolean;
  /** Keeps what is typed until then, for the new block. */
  onTypedEarly: (text: string) => void;
}

interface SuggestTypingStorage {
  /** Set while an input method writes in the text, until its words are a suggestion. */
  before?: BeforeComposing;
}

declare module '@tiptap/core' {
  interface Storage {
    suggestTyping: SuggestTypingStorage;
  }
}

/** Whether the text holds words of an input method for a moment, which are not part of it. */
export const holdsComposedText = ({ storage }: Editor): boolean =>
  storage.suggestTyping?.before !== undefined;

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

const type = (
  view: EditorView,
  text: string,
  place = getSelection(view.state)
) => {
  if (place) {
    showTypedChange(view, typeText(getTypedChange(view.state), place, text));
  }
};

/** Takes what an input method wrote out of the text again and gives it to be suggested. */
const takeComposed = (view: EditorView, before: BeforeComposing) => {
  const { doc, tr } = view.state;
  const composed = findComposedText(before, doc);
  if (composed) {
    const { replaced, end } = composed;
    tr.replace(
      replaced.from,
      end,
      before.doc.slice(replaced.from, replaced.to)
    );
    tr.setSelection(
      TextSelection.create(tr.doc, before.selection.from, before.selection.to)
    );
    view.dispatch(allowTextChange(tr).setMeta('addToHistory', false));
  }

  return composed;
};

const getEraseUnit = (event: KeyboardEvent): EraseUnit => {
  if (event.metaKey) {
    return 'line';
  }

  return event.altKey || event.ctrlKey ? 'word' : 'character';
};

const erase = (view: EditorView, event: KeyboardEvent) => {
  const selection = getSelection(view.state);
  if (selection) {
    showTypedChange(
      view,
      eraseText(
        view.state.doc,
        getTypedChange(view.state),
        selection,
        getEraseUnit(event),
        event.key === 'Delete'
      )
    );
  }
};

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
 * Turns typing into a suggestion. The text itself cannot be edited in this mode, whatever tries to:
 * a key, a shortcut, a paste or another extension. Loading it and ending an upload are no edits.
 */
export const SuggestTyping = Extension.create<
  SuggestTypingOptions,
  SuggestTypingStorage
>({
  name: 'suggestTyping',
  // Before the shortcuts and Markdown rules of the other extensions.
  priority: 1000,

  addStorage: () => ({}),

  addProseMirrorPlugins() {
    const { isSuggesting, onNewBlock, isOpeningBlock, onTypedEarly } =
      this.options;
    const { storage } = this;
    let settling: ReturnType<typeof setTimeout> | undefined;

    /**
     * An input method needs its unfinished letters to stay in the text. They are let in, and once
     * it is done they are taken out and suggested.
     */
    const hold = ({ state }: EditorView) => {
      clearTimeout(settling);
      const isUnchanged = storage.before?.doc === state.doc;
      const selection = getSelection(state);
      if (isSuggesting() && selection && (!storage.before || isUnchanged)) {
        storage.before = { doc: state.doc, selection };
      }
    };
    const settle = (view: EditorView) => {
      clearTimeout(settling);
      const { before } = storage;
      storage.before = undefined;
      const composed =
        before && !view.isDestroyed ? takeComposed(view, before) : undefined;
      if (composed && isOpeningBlock()) {
        onTypedEarly(composed.text);
      } else if (composed) {
        type(
          view,
          composed.text,
          keepToOneBlock(view.state.doc, composed.replaced)
        );
      }
    };

    return [
      new Plugin({
        filterTransaction: (transaction) => {
          const isComposed =
            storage.before !== undefined &&
            transaction.getMeta('composition') !== undefined;
          if (isComposed) {
            transaction.setMeta('addToHistory', false);
          }

          return (
            !transaction.docChanged ||
            !isSuggesting() ||
            isComposed ||
            ALLOWED_CHANGES.some((key) => transaction.getMeta(key) === true)
          );
        },
        props: {
          handleDOMEvents: {
            compositionstart: hold,
            compositionupdate: hold,
            // The editor reads the last letters right after this event.
            compositionend: (view) => {
              settling = setTimeout(() => settle(view));
            },
            blur: settle,
          },
          handleTextInput: (view, _from, _to, text) => {
            if (storage.before) {
              return false;
            }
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
            // The key belongs to the input method until it is done.
            if (storage.before && view.composing) {
              return false;
            }
            settle(view);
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
