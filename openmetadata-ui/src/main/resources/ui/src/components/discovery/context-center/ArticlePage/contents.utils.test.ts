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

import { countReached, getLineGap } from './contents.utils';

describe('countReached', () => {
  it.each([
    ['nothing before the first heading', [120, 400], 0],
    ['a heading that is near the top', [90, 400], 1],
    ['the last of those above the top', [-300, 20, 400], 2],
    ['nothing without headings', [], 0],
  ])('counts %s', (_name, tops, expected) => {
    expect(countReached(tops)).toBe(expected);
  });
});

describe('getLineGap', () => {
  it.each([
    [3, 9],
    [60, 5],
    [200, 3],
  ])('puts the lines of %i entries %i apart', (count, gap) => {
    expect(getLineGap(count)).toBe(gap);
  });
});
