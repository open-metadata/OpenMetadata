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

import type { Node as DocumentNode } from '@tiptap/pm/model';
import { TextRange } from './reviewAnchor.utils';

/** A suggestion while it is being typed: the words it takes away and those it puts there. */
export interface TypedChange extends TextRange {
  replacement: string;
}

export type EraseUnit = 'character' | 'word' | 'line';

const LAST_WORD = /\S+\s*$/;
const FIRST_WORD = /^\s*\S+/;
/** Stands for an image or line break, which take one position and have no text. */
const NO_TEXT = '\ufffc';

const isAt = (change: TypedChange | undefined, { from, to }: TextRange) =>
  change !== undefined &&
  from === to &&
  (from === change.from || from === change.to);

/** The change goes on while the cursor stays at it; anywhere else a new one starts. */
const continueOrStart = (
  change: TypedChange | undefined,
  selection: TextRange
): TypedChange =>
  change && isAt(change, selection)
    ? change
    : { from: selection.from, to: selection.to, replacement: '' };

const getErasedLength = (text: string, unit: EraseUnit, isForward: boolean) => {
  if (unit === 'line') {
    return text.length;
  }
  if (unit === 'word') {
    return (isForward ? FIRST_WORD : LAST_WORD).exec(text)?.[0].length ?? 0;
  }
  // An emoji is two characters long but goes in one step.
  const characters = [...text];

  return (isForward ? characters[0] : characters.at(-1))?.length ?? 0;
};

const dropWhenEmpty = (change: TypedChange): TypedChange | undefined =>
  change.from === change.to && !change.replacement ? undefined : change;

export const typeText = (
  change: TypedChange | undefined,
  selection: TextRange,
  text: string
): TypedChange => {
  const current = continueOrStart(change, selection);

  return { ...current, replacement: current.replacement + text };
};

/** Takes back typed words first, then marks the approved ones next to them as removed. */
export const eraseText = (
  doc: DocumentNode,
  change: TypedChange | undefined,
  selection: TextRange,
  unit: EraseUnit,
  isForward: boolean
): TypedChange | undefined => {
  const current = continueOrStart(change, selection);
  if (selection.from !== selection.to) {
    return current;
  }
  const { from, to, replacement } = current;
  if (!isForward && replacement) {
    const kept = replacement.length - getErasedLength(replacement, unit, false);

    return dropWhenEmpty({ from, to, replacement: replacement.slice(0, kept) });
  }
  const text = isForward
    ? doc.textBetween(to, doc.resolve(to).end(), '', NO_TEXT)
    : doc.textBetween(doc.resolve(from).start(), from, '', NO_TEXT);
  const length = getErasedLength(text, unit, isForward);

  return dropWhenEmpty(
    isForward
      ? { from, to: to + length, replacement }
      : { from: from - length, to, replacement }
  );
};

/** New words go after the ones they replace; without any, the cursor goes on erasing to the left. */
export const getCursor = ({ from, to, replacement }: TypedChange): number =>
  replacement ? to : from;

/** Where the words of a selection start: selecting everything starts in front of the first block. */
const getFirstWords = (doc: DocumentNode, { from, to }: TextRange) => {
  let start = doc.resolve(from).parent.isTextblock ? from : undefined;
  doc.nodesBetween(from, to, ({ isTextblock }, position) => {
    if (start === undefined && isTextblock) {
      start = position + 1;
    }

    return start === undefined;
  });

  return start;
};

/**
 * One suggestion is about words of one block, so a longer selection ends with its first block.
 * There is none for a selection without a place for words, such as an image block.
 */
export const keepToOneBlock = (
  doc: DocumentNode,
  selection: TextRange
): TextRange | undefined => {
  const from = getFirstWords(doc, selection);

  return from === undefined
    ? undefined
    : { from, to: Math.min(selection.to, doc.resolve(from).end()) };
};

/** The selected words of the first block, if a suggestion can replace them: they are only text. */
export const getReplaceable = (
  doc: DocumentNode,
  selection: TextRange
): TextRange | undefined => {
  const range = keepToOneBlock(doc, selection);
  const words = range ? doc.textBetween(range.from, range.to, '', NO_TEXT) : '';

  return words.trim() && !words.includes(NO_TEXT) ? range : undefined;
};

export const hasCursorLeft = (
  change: TypedChange,
  selection: TextRange
): boolean => !isAt(change, selection);

/**
 * What was typed since a change was sent, as a change of its own beside it. There is none when the
 * typing took back words that are already on their way.
 */
export const leaveOutSent = (
  sent: TypedChange,
  typed: TypedChange | undefined
): TypedChange | undefined => {
  if (!typed?.replacement.startsWith(sent.replacement)) {
    return undefined;
  }
  const replacement = typed.replacement.slice(sent.replacement.length);

  return typed.from < sent.from
    ? { from: typed.from, to: sent.from, replacement }
    : { from: sent.to, to: typed.to, replacement };
};
