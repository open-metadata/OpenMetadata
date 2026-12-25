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
import { getListBodyState } from './SelectableList.utils';

const idle = {
  fetching: false,
  searching: false,
  updating: false,
  hasOptions: true,
};

describe('getListBodyState', () => {
  it.each([
    ['idle with options', idle, [false, true, false]],
    [
      'idle without options',
      { ...idle, hasOptions: false },
      [false, false, true],
    ],
    [
      'first load keeps the selected items',
      { ...idle, fetching: true },
      [true, true, false],
    ],
    [
      'a search hides the previous results',
      { ...idle, searching: true },
      [true, false, false],
    ],
    [
      'a pending search never reads as empty',
      { ...idle, searching: true, hasOptions: false },
      [true, false, false],
    ],
    ['saving keeps the list', { ...idle, updating: true }, [true, true, false]],
  ] as const)('%s', (_, flags, [showLoader, showOptions, showEmpty]) => {
    expect(getListBodyState(flags)).toEqual({
      showLoader,
      showOptions,
      showEmpty,
    });
  });
});
