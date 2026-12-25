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

import { Node } from '@tiptap/pm/model';
import { CreateInlineReview } from '../../../../generated/api/feed/createInlineReview';
import {
  Kind,
  ReplacementType,
} from '../../../../generated/entity/feed/inlineReview';
import { createAnchor } from './reviewAnchor.utils';
import {
  findReviewMarkup,
  isBlocksMarkup,
  removeReviewMarkup,
  ReviewMarkup,
} from './reviewMarkup.utils';
import { storeBlocks } from './suggestedBlocks.utils';

// Characters no text uses, to find in the text where the markup was in the Markdown.
const START = '\uE000';
const END = '\uE001';

const findCharacter = (doc: Node, character: string) => {
  let found = -1;
  doc.descendants((node, position) => {
    const index = node.text?.indexOf(character) ?? -1;
    if (found < 0 && index >= 0) {
      found = position + index;
    }
  });

  return found;
};

/** Suggested blocks go between two blocks, so a paragraph of its own marks their place. */
const toBlocksRequest = (
  source: string,
  { text, raw, start }: ReviewMarkup,
  read: (source: string) => Node
): CreateInlineReview[] => {
  const before = removeReviewMarkup(source.slice(0, start));
  const after = removeReviewMarkup(source.slice(start + raw.length));
  const marked = read(`${before}\n\n${START}\n\n${after}`);
  const place = findCharacter(marked, START) - 1;
  const replacement = storeBlocks(read(text));

  return place >= 0 && replacement
    ? [
        {
          kind: Kind.Suggestion,
          anchor: createAnchor(read(source), { from: place, to: place }),
          replacement,
          replacementType: ReplacementType.Blocks,
        },
      ]
    : [];
};

const toRequest = (
  source: string,
  { kind, quote, text, raw, start }: ReviewMarkup,
  read: (source: string) => Node
): CreateInlineReview[] => {
  const before = removeReviewMarkup(source.slice(0, start));
  const after = removeReviewMarkup(source.slice(start + raw.length));
  const marked = read(before + START + quote + END + after);
  const from = findCharacter(marked, START);
  const to = findCharacter(marked, END) - START.length;
  const content =
    kind === Kind.Comment ? { message: text } : { replacement: text };

  return from >= 0 && to >= from
    ? [{ kind, anchor: createAnchor(read(source), { from, to }), ...content }]
    : [];
};

/** The comments and suggestions someone wrote into the Markdown. */
export const findNewReviews = (
  source: string,
  previous: string,
  read: (source: string) => Node
): CreateInlineReview[] => {
  const known = findReviewMarkup(previous).map(({ raw }) => raw);

  return findReviewMarkup(source)
    .filter(({ raw }) => {
      const index = known.indexOf(raw);
      if (index >= 0) {
        known.splice(index, 1);
      }

      return index < 0;
    })
    .flatMap((markup) =>
      isBlocksMarkup(markup)
        ? toBlocksRequest(source, markup, read)
        : toRequest(source, markup, read)
    );
};
