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
import type { Node } from '@tiptap/pm/model';
import type { Transaction } from '@tiptap/pm/state';
import { Mapping } from '@tiptap/pm/transform';
import { groupBy } from 'lodash';
import { getReplacementMarks, TextRange } from './reviewAnchor.utils';
import { allowTextChange } from './suggestTyping';

export interface TextReplacement extends TextRange {
  text: string;
  /** Whole blocks to put there instead of words. */
  blocks?: Node[];
}

export interface ReplacedText {
  /** Ends the wait for the outcome; the new text stays. */
  keep: () => void;
  /** Puts the old text back, wherever it is after what was typed in the meantime. */
  revert: () => void;
}

/** Blocks for the same place go there together, in the order they were given. */
const joinBlocks = (changes: TextReplacement[]): TextReplacement[] =>
  Object.values(
    groupBy(
      changes.filter(({ blocks }) => blocks),
      'to'
    )
  ).map((group) => ({
    ...group[0],
    blocks: group.flatMap(({ blocks = [] }) => blocks),
  }));

/** Words added where others are replaced go in after those, so they stay in front of them. */
const byPlaceFromLast = (left: TextReplacement, right: TextReplacement) =>
  right.from - left.from || right.to - left.to;

const isOverlapping = (left: TextReplacement, right: TextReplacement) =>
  !left.blocks && !right.blocks && left.from < right.to && right.from < left.to;

/** Two suggestions for the same words cannot both be taken: the first in the text is kept. */
export const leaveOutOverlapping = <T extends TextReplacement>(
  changes: T[]
): T[] =>
  [...changes]
    .sort((left, right) => left.from - right.from || left.to - right.to)
    .reduce<T[]>(
      (kept, change) =>
        kept.some((other) => isOverlapping(other, change))
          ? kept
          : [...kept, change],
      []
    );

const replaceBlocks = (
  transaction: Transaction,
  { from, to, blocks = [] }: TextReplacement
) => {
  const start = transaction.mapping.map(from, -1);
  const end = transaction.mapping.map(to);
  // An empty line that got words in the same step is not replaced any more.
  const isWritten = end - start !== to - from;
  transaction.replaceWith(isWritten ? end : start, end, blocks);
};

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
  changes
    .filter(({ blocks }) => !blocks)
    // Of words added in the same place, the last go in first and end up behind the others.
    .reverse()
    .sort(byPlaceFromLast)
    .forEach(({ from, to, text }) => {
      const marks = getReplacementMarks(applied.doc, { from, to });
      const words = text ? editor.schema.text(text, marks) : [];
      applied.replaceWith(from, to, words);
    });
  const blockChanges = joinBlocks(changes).sort(byPlaceFromLast);
  blockChanges.forEach((change) => replaceBlocks(applied, change));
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
