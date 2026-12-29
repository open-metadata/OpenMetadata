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

import { placeCards } from './reviewCards.utils';

const card = (id: string, y: number, height = 100) => ({ id, y, height });

describe('placeCards', () => {
  it('puts a card beside its words, below the bar', () => {
    expect(placeCards([card('a', 300), card('b', 10)]).tops).toEqual({
      a: 300,
      b: 54,
    });
  });

  it('moves a card down when the one above needs the room', () => {
    expect(placeCards([card('a', 100), card('b', 120)]).tops).toEqual({
      a: 100,
      b: 210,
    });
  });

  it('gives the selected card its exact place and moves the others', () => {
    const boxes = [card('a', 300), card('b', 320), card('c', 330)];

    expect(placeCards(boxes, 'b').tops).toEqual({ a: 210, b: 320, c: 430 });
  });

  it('never moves a card above the bar to make room', () => {
    expect(placeCards([card('a', 60), card('b', 80)], 'b').tops).toEqual({
      a: 54,
      b: 164,
    });
  });

  it('reserves the height the cards take', () => {
    expect(placeCards([card('a', 300)]).height).toBe(440);
    expect(placeCards([]).height).toBe(0);
  });
});
