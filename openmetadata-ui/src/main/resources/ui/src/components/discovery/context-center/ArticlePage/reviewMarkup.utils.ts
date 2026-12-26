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

import {
  InlineReview,
  Kind,
} from '../../../../generated/entity/feed/inlineReview';

/** One comment or suggestion as Markdown shows it: `{--old--}{++new++}` or `{==words==}{>>text<<}`. */
export interface ReviewMarkup {
  kind: Kind;
  /** The article's own words inside the markup. */
  quote: string;
  /** The suggested words, or the comment. */
  text: string;
  raw: string;
  start: number;
}

const MARKUP =
  /\{--([\s\S]*?)--\}|\{\+\+([\s\S]*?)\+\+\}|\{==([\s\S]*?)==\}|\{>>([\s\S]*?)<<\}/g;

const REVIEW =
  /\{--([\s\S]*?)--\}(?:\{\+\+([\s\S]*?)\+\+\})?|\{\+\+([\s\S]*?)\+\+\}|\{==([\s\S]*?)==\}\{>>([\s\S]*?)<<\}/g;

/** Splits what would end the markup early, which would put the rest into the article. */
const keepInside = (text: string) =>
  text.replace(/(--|\+\+|<<)\}/g, (_, end) => `${end} }`);

/** The article's own text, without the comments and suggestions written into it. */
export const removeReviewMarkup = (source: string): string =>
  source.replace(
    MARKUP,
    (_, removed?: string, _added?: string, commented?: string) =>
      removed ?? commented ?? ''
  );

export const findReviewMarkup = (source: string): ReviewMarkup[] =>
  [...source.matchAll(REVIEW)].map((match) => {
    const [raw, removed, replacement, added, commented, comment] = match;
    const isComment = commented !== undefined;

    return {
      kind: isComment ? Kind.Comment : Kind.Suggestion,
      quote: commented ?? removed ?? '',
      text: isComment ? comment : replacement ?? added ?? '',
      raw,
      start: match.index,
    };
  });

/** New blocks as Markdown shows them: on lines of their own, between the blocks of the article. */
export const getBlocksMarkup = (markdown: string): string =>
  `{++\n\n${keepInside(markdown)}\n\n++}`;

/** Whether added text stands on lines of its own, and so is blocks and not words. */
export const isBlocksMarkup = ({ quote, text }: ReviewMarkup): boolean =>
  !quote && text.startsWith('\n');

/** What goes before and after the words a comment or suggestion is about. */
export const getReviewMarkup = (
  { kind, message, replacement = '' }: InlineReview,
  author: string,
  hasWords: boolean
): [string, string] => {
  if (kind === Kind.Comment) {
    return ['{==', `==}{>>${keepInside(`${author}: ${message ?? ''}`)}<<}`];
  }
  const added = replacement ? `{++${keepInside(replacement)}++}` : '';

  return hasWords ? ['{--', `--}${added}`] : ['', added];
};
