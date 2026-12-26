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
import { getSchema } from '@tiptap/core';
import { TFunction } from 'i18next';
import { getArticleExtensions } from './articleExtensions';
import { createAnchor, locateAnchor } from './reviewAnchor.utils';
import {
  findBlocks,
  getBlocksPlace,
  getBlocksText,
  readBlocks,
  storeBlocks,
} from './suggestedBlocks.utils';
import { toDocument } from './versions.utils';

const schema = getSchema(
  getArticleExtensions(((key: string) => key) as unknown as TFunction)
);
const docOf = (html: string) => toDocument(schema, html);
const METRIC =
  '<div data-type="catalog-item" data-kind="metric" data-id="m1"></div>';

describe('storeBlocks', () => {
  it('reads back as the same blocks, without the empty lines at the end', () => {
    const doc = docOf(`<h2>Scope</h2><p></p><ul><li><p>a</p></li></ul><p></p>`);
    const blocks = readBlocks(schema, storeBlocks(doc));

    expect(blocks.map(({ type }) => type.name)).toEqual([
      'heading',
      'paragraph',
      'bulletList',
    ]);
  });

  it('is empty when nothing was written', () => {
    expect(storeBlocks(docOf('<p></p><p></p>'))).toBe('');
  });
});

describe('getBlocksPlace', () => {
  // "One" takes 0 to 5, the empty line 5 to 7, the list 7 to 14.
  const doc = docOf('<p>One</p><p></p><ul><li><p>a</p></li></ul>');

  it.each([
    ['after the block with the words', 4, { from: 5, to: 5 }],
    ['in place of an empty line', 6, { from: 5, to: 7 }],
    ['after a whole list', 10, { from: 14, to: 14 }],
    ['between two blocks', 5, { from: 5, to: 5 }],
  ])('is %s', (_case, position, expected) => {
    expect(getBlocksPlace(doc, position)).toEqual(expected);
  });
});

describe('the place of new blocks', () => {
  it.each([
    ['the start of the text', 0],
    ['the end of the text', undefined],
  ])('is found again at %s', (_case, position) => {
    const doc = docOf('<p>Same</p><hr><p>Same</p><hr>');
    const from = position ?? doc.content.size;

    expect(locateAnchor(doc, createAnchor(doc, { from, to: from }))).toEqual({
      from,
      to: from,
    });
  });
});

describe('findBlocks', () => {
  const [heading] = readBlocks(schema, '<h2>Scope</h2>');

  it('finds the blocks that follow the same words', () => {
    const doc = docOf('<p>One</p><h2>Scope</h2><p>Two</p><h2>Scope</h2>');

    expect(findBlocks(doc, [heading], '\nOne\nScope\nTwo')).toEqual({
      from: 17,
      to: 24,
    });
  });

  it('does not take the same blocks elsewhere for the ones that were deleted', () => {
    const doc = docOf('<p>Something else entirely</p><h2>Scope</h2>');

    expect(
      findBlocks(doc, [heading], '\nMask every date of birth')
    ).toBeUndefined();
  });

  it('finds nothing once they were changed', () => {
    expect(findBlocks(docOf('<h2>Scopes</h2>'), [heading])).toBeUndefined();
  });
});

describe('getBlocksText', () => {
  it('is the words of the blocks, and nothing for an item of the catalog', () => {
    expect(getBlocksText('<h2>Scope</h2><p>All rows</p>')).toBe(
      'Scope All rows'
    );
    expect(getBlocksText(METRIC)).toBe('');
  });
});
