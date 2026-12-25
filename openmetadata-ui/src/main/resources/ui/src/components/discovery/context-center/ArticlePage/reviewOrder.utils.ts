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

/** The open suggestions as they follow each other in the text; those whose words are gone come last. */
export const getSuggestionsInOrder = (
  state: EditorState,
  openReviews: InlineReview[]
): string[] => {
  const ranges = reviewMarksKey.getState(state)?.ranges;
  const place = (id: string) => ranges?.get(id)?.from ?? Infinity;

  return openReviews
    .filter(({ kind }) => kind === Kind.Suggestion)
    .map(({ id }) => id)
    .sort((left, right) => (place(left) < place(right) ? -1 : 1));
};

/** The suggestion to decide on after this one: the next in the text, or else the first that is left. */
export const getNextSuggestion = (
  inOrder: string[],
  decidedId: string
): string | undefined => {
  const index = inOrder.indexOf(decidedId);

  return index < 0
    ? undefined
    : inOrder[index + 1] ?? inOrder.find((id) => id !== decidedId);
};
