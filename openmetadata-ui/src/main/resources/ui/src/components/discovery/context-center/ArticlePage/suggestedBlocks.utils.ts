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
import { getHTMLFromFragment } from '@tiptap/core';
import { Fragment, Node, Schema } from '@tiptap/pm/model';
import {
  InlineReview,
  ReplacementType,
} from '../../../../generated/entity/feed/inlineReview';
import { formatServerContent } from '../../../../utils/BlockEditorUtils';
import { countSharedEnd, createAnchor, TextRange } from './reviewAnchor.utils';
import { toDocument } from './versions.utils';

/** Stands for the block being written, which the server does not know yet. */
export const NEW_BLOCK_ID = 'new-block';

export const addsBlocks = ({
  replacementType,
}: Pick<InlineReview, 'replacementType'>): boolean =>
  replacementType === ReplacementType.Blocks;

const isBlank = ({ type, childCount }: Node) =>
  type.name === 'paragraph' && childCount === 0;

/** The blocks of a text, without the empty lines at its end. */
export const getWrittenBlocks = (doc: Node): Node[] => {
  const blocks: Node[] = [];
  doc.forEach((block) => blocks.push(block));
  while (blocks.length > 0 && isBlank(blocks[blocks.length - 1])) {
    blocks.pop();
  }

  return blocks;
};

/** Blocks in the form the article itself is stored in; empty when nothing was written. */
export const storeBlocks = (doc: Node): string => {
  const blocks = getWrittenBlocks(doc);

  return blocks.length > 0
    ? formatServerContent(
        getHTMLFromFragment(Fragment.from(blocks), doc.type.schema)
      )
    : '';
};

export const readBlocks = (schema: Schema, stored = ''): Node[] =>
  getWrittenBlocks(toDocument(schema, stored));

/** Where blocks go: after the whole block a place is in, or instead of it when it is an empty line. */
export const getBlocksPlace = (doc: Node, position: number): TextRange => {
  const place = doc.resolve(position);
  if (place.depth === 0) {
    return { from: position, to: position };
  }
  const after = place.after(1);

  return { from: isBlank(place.node(1)) ? place.before(1) : after, to: after };
};

/** Where accepted blocks are now, unless they were changed since. */
export const findBlocks = (
  doc: Node,
  blocks: Node[],
  prefix = ''
): TextRange | undefined => {
  const present: Array<{ node: Node; from: number }> = [];
  doc.forEach((node, from) => present.push({ node, from }));
  const [best] = present
    .filter((_, index) =>
      blocks.every((block, offset) => present[index + offset]?.node.eq(block))
    )
    .map(({ from }) => ({
      from,
      score: countSharedEnd(
        createAnchor(doc, { from, to: from }).prefix ?? '',
        prefix
      ),
    }))
    .sort((left, right) => right.score - left.score);
  const size = blocks.reduce((total, { nodeSize }) => total + nodeSize, 0);

  // The same blocks elsewhere are not the ones that were accepted.
  const isSamePlace = best?.score * 2 >= prefix.length;

  return isSamePlace && size > 0
    ? { from: best.from, to: best.from + size }
    : undefined;
};

/** The words of stored blocks, for a line that sums them up. */
export const getBlocksText = (stored = ''): string => {
  const { body } = new DOMParser().parseFromString(stored, 'text/html');

  return [...body.children]
    .map(({ textContent }) => textContent?.trim())
    .filter(Boolean)
    .join(' ');
};
