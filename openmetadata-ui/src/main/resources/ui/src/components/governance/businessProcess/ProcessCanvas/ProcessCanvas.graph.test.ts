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
import { resizedBounds } from './ProcessCanvas.graph';

describe('resizedBounds', () => {
  it('moves the edges a resize dragged and keeps the fractions of the others', () => {
    const stored = { x: 100.5, y: 60.25, width: 100.4, height: 80.6 };
    const measured = { x: 70.5, y: 40.25, width: 100, height: 81 };

    expect([
      resizedBounds(stored, measured, { ...measured, width: 120 }),
      resizedBounds(stored, measured, {
        x: 50.5,
        y: 20.25,
        width: 120,
        height: 101,
      }),
    ]).toEqual([
      { x: 100.5, y: 60.25, width: 120.4, height: 80.6 },
      { x: 80.5, y: 40.25, width: 120.4, height: 100.6 },
    ]);
  });
});
