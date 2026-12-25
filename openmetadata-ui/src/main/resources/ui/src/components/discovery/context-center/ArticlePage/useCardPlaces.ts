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
import { RefObject, useCallback, useLayoutEffect, useState } from 'react';
import { TextRange } from './reviewAnchor.utils';
import { PlacedCards, placeCards } from './reviewCards.utils';
import { reviewMarksKey } from './reviewMarks';

/** The card of the comment or suggestion being written. */
export const NEW_CARD_ID = 'new';
/** A card starts a little above its words, so that their first lines are level. */
const LIFT = 8;

const isSame = (left: PlacedCards, right: PlacedCards) =>
  JSON.stringify(left) === JSON.stringify(right);

/** Keeps every card beside its words while text, cards and window change size. */
export const useCardPlaces = (
  columnRef: RefObject<HTMLElement>,
  editor: Editor | null,
  selectedId: string | undefined
) => {
  const [places, setPlaces] = useState<PlacedCards>({ tops: {}, height: 0 });

  const measure = useCallback(() => {
    const column = columnRef.current;
    if (!column || !editor || editor.isDestroyed) {
      return;
    }
    const columnTop = column.getBoundingClientRect().top;
    const marks = reviewMarksKey.getState(editor.state);
    const topOf = (range?: TextRange) =>
      range ? editor.view.coordsAtPos(range.from).top - columnTop - LIFT : 0;
    const boxes = [
      ...column.querySelectorAll<HTMLElement>('[data-review-card]'),
    ].map((card) => {
      const id = card.dataset.reviewCard ?? '';
      const block = marks?.ranges.has(id) ? marks.hosts.get(id) : undefined;
      const range =
        id === NEW_CARD_ID ? marks?.composing : marks?.ranges.get(id);

      return {
        id,
        height: card.offsetHeight,
        y: block ? block.getBoundingClientRect().top - columnTop : topOf(range),
      };
    });
    const next = placeCards(boxes, selectedId);
    setPlaces((previous) => (isSame(previous, next) ? previous : next));
  }, [columnRef, editor, selectedId]);

  // Every render can add a card or change its size; an unchanged result ends it here.
  useLayoutEffect(measure);

  useLayoutEffect(() => {
    if (!editor || editor.isDestroyed) {
      return undefined;
    }
    const observer = new ResizeObserver(measure);
    observer.observe(editor.view.dom);
    editor.on('transaction', measure);

    return () => {
      observer.disconnect();
      editor.off('transaction', measure);
    };
  }, [editor, measure]);

  return places;
};
