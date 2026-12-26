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
import { DEFAULT_ARTICLES_SORT, getNextSort } from './articlesSort.utils';

describe('getNextSort', () => {
  it('starts a column in its own order', () => {
    const byName = getNextSort(DEFAULT_ARTICLES_SORT, 'name');

    expect(byName).toMatchObject({ columnId: 'name', isReversed: false });
    expect(byName.option.sortOrder).toBe('asc');
  });

  it('turns the order of the same column around, and back', () => {
    const oldestFirst = getNextSort(DEFAULT_ARTICLES_SORT, 'updated');

    expect(oldestFirst.isReversed).toBe(true);
    expect(oldestFirst.option.sortOrder).toBe('asc');
    expect(getNextSort(oldestFirst, 'updated')).toEqual(DEFAULT_ARTICLES_SORT);
  });
});
