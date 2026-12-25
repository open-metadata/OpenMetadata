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

import type { Editor } from '@tiptap/core';
import { Mapping } from '@tiptap/pm/transform';
import { getReplacementMarks, TextRange } from './reviewAnchor.utils';
import { allowTextChange } from './suggestTyping';

export interface TextReplacement extends TextRange {
  text: string;
}

export interface ReplacedText {
  /** Ends the wait for the outcome; the new text stays. */
  keep: () => void;
  /** Puts the old text back, wherever it is after what was typed in the meantime. */
  revert: () => void;
}

/**
 * Puts `text` in place of each range, in the formatting `getReplacementMarks` gives it. It is not
 * part of the editor's undo: the card of the decision has its own, which also takes the decision
 * back.
 */
export const replaceText = (
  editor: Editor,
  changes: TextReplacement[]
): ReplacedText => {
  const applied = allowTextChange(editor.state.tr).setMeta(
    'addToHistory',
    false
  );
  // Last first, so that no change moves the place of the next one.
  [...changes]
    .sort((left, right) => right.from - left.from)
    .forEach(({ from, to, text }) => {
      const marks = getReplacementMarks(applied.doc, { from, to });
      const words = text ? editor.schema.text(text, marks) : [];
      applied.replaceWith(from, to, words);
    });
  editor.view.dispatch(applied);

  const later = new Mapping();
  const follow = ({ transaction }: { transaction: typeof applied }) =>
    later.appendMapping(transaction.mapping);
  const keep = () => void editor.off('transaction', follow);
  editor.on('transaction', follow);

  return {
    keep,
    revert: () => {
      keep();
      const reverted = allowTextChange(editor.state.tr).setMeta(
        'addToHistory',
        false
      );
      let toCurrent = [...later.maps];
      applied.steps
        .map((step, index) => ({ step, before: applied.docs[index] }))
        .reverse()
        .forEach(({ step, before }) => {
          const back = step.invert(before).map(new Mapping(toCurrent));
          if (back) {
            reverted.step(back);
            toCurrent = [step.getMap(), ...toCurrent, back.getMap()];
          }
        });
      editor.view.dispatch(reverted);
    },
  };
};
