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
import { Fragment, Node } from '@tiptap/pm/model';
import type { Transaction } from '@tiptap/pm/state';
import { Mapping } from '@tiptap/pm/transform';
import { groupBy, sumBy } from 'lodash';
import { getReplacementMarks, mapRange, TextRange } from './reviewAnchor.utils';
import { allowTextChange } from './suggestTyping';

export interface TextReplacement extends TextRange {
  text: string;
  /** Whole blocks to put there instead of words. */
  blocks?: Node[];
  /** What to put there as it is, with its formats, links and images; `text` is only its words. */
  content?: Fragment;
}

export interface ReplacedText {
  /** Where the new words or blocks of each change are. */
  places: ReadonlyMap<TextReplacement, TextRange>;
  /** What stood in the place of new words, to put it back as it was. */
  removed: ReadonlyMap<TextReplacement, Fragment>;
  /** Ends the wait for the outcome; the new text stays. */
  keep: () => void;
  /**
   * Puts the old text back, wherever it is after what was typed in the meantime. The result moves
   * places from before the change to after this.
   */
  revert: () => Mapping;
}

interface JoinedBlocks extends TextReplacement {
  parts: TextReplacement[];
}

/** Blocks for the same place go there together, in the order they were given. */
const joinBlocks = (changes: TextReplacement[]): JoinedBlocks[] =>
  Object.values(
    groupBy(
      changes.filter(({ blocks }) => blocks),
      'to'
    )
  ).map((parts) => ({
    ...parts[0],
    blocks: parts.flatMap(({ blocks = [] }) => blocks),
    parts,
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

/** Returns where the blocks start. */
const replaceBlocks = (
  transaction: Transaction,
  { from, to, blocks = [] }: TextReplacement
): number => {
  const start = transaction.mapping.map(from, -1);
  const end = transaction.mapping.map(to);
  // An empty line that got words in the same step is not replaced any more.
  const isWritten = end - start !== to - from;
  const place = isWritten ? end : start;
  transaction.replaceWith(place, end, blocks);

  return place;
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
  const added: Array<{
    change: TextReplacement;
    range: TextRange;
    stepCount: number;
  }> = [];
  const addPlace = (change: TextReplacement, from: number, size: number) =>
    added.push({
      change,
      range: { from, to: from + size },
      stepCount: applied.steps.length,
    });
  const removed = new Map<TextReplacement, Fragment>();
  // Last first, so that no change moves the place of the next one.
  changes
    .filter(({ blocks }) => !blocks)
    // Of words added in the same place, the last go in first and end up behind the others.
    .reverse()
    .sort(byPlaceFromLast)
    .forEach((change) => {
      const { from, to, text } = change;
      const marks = getReplacementMarks(applied.doc, { from, to });
      const words = text ? editor.schema.text(text, marks) : undefined;
      const content = change.content ?? Fragment.from(words);
      removed.set(change, applied.doc.slice(from, to).content);
      applied.replaceWith(from, to, content);
      addPlace(change, from, content.size);
    });
  const blockChanges = joinBlocks(changes).sort(byPlaceFromLast);
  blockChanges.forEach((joined) => {
    let start = replaceBlocks(applied, joined);
    joined.parts.forEach((part) => {
      const size = sumBy(part.blocks, 'nodeSize');
      addPlace(part, start, size);
      start += size;
    });
  });
  const places = new Map(
    added.flatMap(({ change, range, stepCount }) => {
      const place = mapRange(range, applied.mapping.slice(stepCount));

      return place ? [[change, place] as const] : [];
    })
  );
  editor.view.dispatch(applied);

  const later = new Mapping();
  const follow = ({ transaction }: { transaction: typeof applied }) =>
    later.appendMapping(transaction.mapping);
  const keep = () => void editor.off('transaction', follow);
  editor.on('transaction', follow);

  return {
    places,
    removed,
    keep,
    revert: () => {
      keep();
      const reverted = allowTextChange(editor.state.tr).setMeta(
        'addToHistory',
        false
      );
      let toCurrent = [...later.maps];
      const toReverted = new Mapping([...applied.mapping.maps, ...later.maps]);
      applied.steps
        .map((step, index) => ({ step, index, before: applied.docs[index] }))
        .reverse()
        .forEach(({ step, index, before }) => {
          const back = step.invert(before).map(new Mapping(toCurrent));
          if (back) {
            reverted.step(back);
            toCurrent = [step.getMap(), ...toCurrent, back.getMap()];
            // Paired with the step it takes back, or places in what is back would count as deleted.
            toReverted.appendMap(back.getMap(), index);
          }
        });
      editor.view.dispatch(reverted);

      return toReverted;
    },
  };
};
