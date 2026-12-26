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

import type { EditorState } from '@tiptap/pm/state';
import {
  InlineReview,
  Kind,
} from '../../../../generated/entity/feed/inlineReview';
import { reviewMarksKey } from './reviewMarks';
import { getNextSuggestion, getSuggestionsInOrder } from './reviewOrder.utils';

const review = (id: string, kind = Kind.Suggestion) =>
  ({ id, kind } as InlineReview);

describe('getSuggestionsInOrder', () => {
  it('follows the text, not the age, and leaves out comments', () => {
    jest.spyOn(reviewMarksKey, 'getState').mockReturnValue({
      reviews: [],
      isHidden: false,
      canDecide: true,
      hosts: new Map(),
      applied: new Set(),
      ranges: new Map([
        ['old', { from: 90, to: 95 }],
        ['new', { from: 10, to: 15 }],
        ['comment', { from: 1, to: 2 }],
      ]),
    });

    expect(
      getSuggestionsInOrder({} as EditorState, [
        review('words-gone'),
        review('old'),
        review('comment', Kind.Comment),
        review('new'),
      ])
    ).toEqual(['new', 'old', 'words-gone']);
  });
});

describe('getNextSuggestion', () => {
  it.each([
    ['the next one in the text', ['a', 'b', 'c'], 'b', 'c'],
    ['the first that is left after the last one', ['a', 'b', 'c'], 'c', 'a'],
    ['nothing after the only one', ['a'], 'a', undefined],
    ['nothing after a comment', ['a', 'b'], 'comment', undefined],
  ])('is %s', (_case, inOrder, decided, expected) => {
    expect(getNextSuggestion(inOrder, decided)).toBe(expected);
  });
});
