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

/** Below the bar that steps through the changes. */
const FIRST_TOP = 54;
const GAP = 10;
const SPACE_BELOW = 40;

export interface CardBox {
  id: string;
  height: number;
  /** Where the words of the card are; 0 when they are gone from the text. */
  y: number;
}

export interface PlacedCards {
  tops: Record<string, number>;
  /** The height the column needs to hold every card. */
  height: number;
}

const placeDown = (cards: Array<CardBox & { top: number }>, from: number) => {
  for (let index = from; index < cards.length; index++) {
    const previous = cards[index - 1];
    const free = previous ? previous.top + previous.height + GAP : FIRST_TOP;
    cards[index].top = Math.max(cards[index].y, free);
  }
};

const placeUp = (cards: Array<CardBox & { top: number }>, from: number) => {
  for (let index = from; index >= 0; index--) {
    const next = cards[index + 1];
    cards[index].top = Math.min(
      cards[index].top,
      next.top - GAP - cards[index].height
    );
  }
  const missing = FIRST_TOP - cards[0].top;
  if (missing > 0) {
    cards.slice(0, from + 2).forEach((card) => {
      card.top += missing;
    });
  }
};

/**
 * Puts each card beside its words without any two overlapping. The selected card gets its exact
 * place, and the others move out of its way.
 */
export const placeCards = (
  boxes: CardBox[],
  selectedId?: string
): PlacedCards => {
  const cards = [...boxes]
    .sort((left, right) => left.y - right.y)
    .map((box) => ({ ...box, top: 0 }));
  placeDown(cards, 0);
  const selected = cards.findIndex(({ id }) => id === selectedId);
  if (selected >= 0) {
    cards[selected].top = Math.max(FIRST_TOP, cards[selected].y);
    if (selected > 0) {
      placeUp(cards, selected - 1);
    }
    placeDown(cards, selected + 1);
  }
  const last = cards.at(-1);

  return {
    tops: Object.fromEntries(cards.map(({ id, top }) => [id, Math.round(top)])),
    height: last ? Math.round(last.top + last.height + SPACE_BELOW) : 0,
  };
};
