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
import type { Mark, Node as DocumentNode } from '@tiptap/pm/model';
import type { Transaction } from '@tiptap/pm/state';
import { Mapping } from '@tiptap/pm/transform';
import {
  Anchor,
  InlineReview,
  Kind,
} from '../../../../generated/entity/feed/inlineReview';

/** How much text around the words is kept to tell two equal quotes apart. */
const CONTEXT_LENGTH = 40;

/** Stands for the edge between two blocks, so a quote never matches across one by accident. */
export const BLOCK_BREAK = '\n';

/** Stands for something in the text that is not text, such as an image or a catalog item. */
export const NOT_TEXT = '\uFFFC';

export interface TextRange {
  from: number;
  to: number;
}

interface DocumentText {
  text: string;
  /** The document position of each character of `text`. */
  positions: number[];
}

const readText = (doc: DocumentNode): DocumentText => {
  let text = '';
  const positions: number[] = [];
  const add = (value: string, position: number) => {
    for (let index = 0; index < value.length; index++) {
      positions.push(position + index);
    }
    text += value;
  };
  doc.descendants((node, position) => {
    if (node.isText) {
      add(node.text ?? '', position);
    } else if (node.isTextblock) {
      add(BLOCK_BREAK, position);
    } else if (node.isLeaf) {
      add(NOT_TEXT, position);
    }
  });

  return { text, positions };
};

export const countSharedEnd = (left: string, right: string): number => {
  const limit = Math.min(left.length, right.length);
  let count = 0;
  while (count < limit && left.at(-1 - count) === right.at(-1 - count)) {
    count++;
  }

  return count;
};

const countSharedStart = (left: string, right: string): number => {
  const limit = Math.min(left.length, right.length);
  let count = 0;
  while (count < limit && left[count] === right[count]) {
    count++;
  }

  return count;
};

const findAll = (text: string, quote: string): number[] => {
  const starts: number[] = [];
  let start = text.indexOf(quote);
  while (start >= 0) {
    starts.push(start);
    start = text.indexOf(quote, start + 1);
  }

  return starts;
};

/** The place between two texts, for a suggestion that only adds words. */
const findGaps = (text: string, prefix: string, suffix: string): number[] =>
  prefix || suffix
    ? findAll(text, prefix + suffix).map((start) => start + prefix.length)
    : [];

const toRange = (
  { positions }: DocumentText,
  start: number,
  length: number
): TextRange | undefined => {
  if (length > 0) {
    return {
      from: positions[start],
      to: positions[start + length - 1] + 1,
    };
  }
  const place = start > 0 ? positions[start - 1] + 1 : 0;

  return { from: place, to: place };
};

/**
 * Moves a place along with an edit. Nothing is left of one whose words were deleted, or of a place
 * between words when those on both sides were.
 */
export const mapRange = (
  { from, to }: TextRange,
  mapping: Mapping
): TextRange | undefined => {
  let next: TextRange | undefined;
  if (from === to) {
    const { deletedAcross, pos } = mapping.mapResult(from, -1);
    next = deletedAcross ? undefined : { from: pos, to: pos };
  } else {
    const words = { from: mapping.map(from, 1), to: mapping.map(to, -1) };
    next = words.to > words.from ? words : undefined;
  }

  return next;
};

/** Follows a place through edits; the result ends that and gives the place it has then. */
export const followRange = (editor: Editor, range: TextRange) => {
  const mapping = new Mapping();
  const follow = ({ transaction }: { transaction: Transaction }) =>
    mapping.appendMapping(transaction.mapping);
  editor.on('transaction', follow);

  return (): TextRange | undefined => {
    editor.off('transaction', follow);

    return mapRange(range, mapping);
  };
};

/**
 * Finds the words of a comment or suggestion. The text around them decides between equal ones and
 * has to be at least half of what it was: the same words elsewhere are not the ones that were
 * meant. If that does not tell two places apart, none is returned, because a change accepted in
 * the wrong place is worse than one shown without its place.
 */
export const locateAnchor = (
  doc: DocumentNode,
  { quote, prefix = '', suffix = '' }: Anchor
): TextRange | undefined => {
  const content = readText(doc);
  const starts = quote
    ? findAll(content.text, quote)
    : findGaps(content.text, prefix, suffix);
  const scored = starts
    .map((start) => ({
      start,
      score:
        countSharedEnd(content.text.slice(0, start), prefix) +
        countSharedStart(content.text.slice(start + quote.length), suffix),
    }))
    .sort((left, right) => right.score - left.score);
  const [best, next] = scored;
  const isSamePlace = best?.score * 2 >= prefix.length + suffix.length;
  const isCertain = Boolean(best) && isSamePlace && best.score !== next?.score;

  return isCertain ? toRange(content, best.start, quote.length) : undefined;
};

/** Describes a place in the text so that it can be found again after an edit. */
export const createAnchor = (
  doc: DocumentNode,
  { from, to }: TextRange
): Anchor => {
  const { text, positions } = readText(doc);
  const firstAtOrAfter = (position: number) => {
    const index = positions.findIndex((value) => value >= position);

    return index < 0 ? text.length : index;
  };
  const start = firstAtOrAfter(from);
  const end = Math.max(start, firstAtOrAfter(to));

  return {
    quote: text.slice(start, end),
    prefix: text.slice(Math.max(0, start - CONTEXT_LENGTH), start),
    suffix: text.slice(end, end + CONTEXT_LENGTH),
  };
};

/**
 * The formatting new words get in place of a range: that of the words they replace. Words that are
 * only added take a format when both of their neighbours have it.
 */
export const getReplacementMarks = (
  doc: DocumentNode,
  { from, to }: TextRange
): readonly Mark[] => {
  const start = doc.resolve(from);
  const after = start.nodeAfter?.marks ?? [];

  return from === to
    ? (start.nodeBefore?.marks ?? []).filter((mark) => mark.isInSet(after))
    : after;
};

/** A comment without words of the text is about all of it. */
export const isOnWholeArticle = ({
  anchor,
  kind,
}: Pick<InlineReview, 'anchor' | 'kind'>) =>
  kind === Kind.Comment && !anchor.quote;
