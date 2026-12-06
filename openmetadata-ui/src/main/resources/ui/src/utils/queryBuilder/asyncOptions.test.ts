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
import { createDebouncedOptionsFetch } from './asyncOptions';

describe('createDebouncedOptionsFetch', () => {
  beforeEach(() => jest.useFakeTimers());

  afterEach(() => {
    jest.clearAllTimers();
    jest.useRealTimers();
  });

  it('runs only the latest of quickly typed searches and settles the rest empty', async () => {
    const lookup = jest.fn().mockResolvedValue([{ value: 'x', title: 'x' }]);
    const fetchOptions = createDebouncedOptionsFetch(lookup);

    const superseded = fetchOptions('a');
    const latest = fetchOptions('ab');

    await expect(superseded).resolves.toEqual({ values: [], hasMore: false });

    await jest.advanceTimersByTimeAsync(300);

    await expect(latest).resolves.toEqual({
      values: [{ value: 'x', title: 'x' }],
      hasMore: false,
    });
    expect(lookup).toHaveBeenCalledTimes(1);
    expect(lookup).toHaveBeenCalledWith('ab');
  });

  it('settles empty when the lookup fails', async () => {
    const fetchOptions = createDebouncedOptionsFetch(
      jest.fn().mockRejectedValue(new Error('down'))
    );

    const result = fetchOptions('a');
    await jest.advanceTimersByTimeAsync(300);

    await expect(result).resolves.toEqual({ values: [], hasMore: false });
  });

  it('keeps separate fetchers from settling each other', async () => {
    const lookup = jest.fn().mockResolvedValue([{ value: 'x', title: 'x' }]);
    const first = createDebouncedOptionsFetch(lookup)('a');
    const second = createDebouncedOptionsFetch(lookup)('a');

    await jest.advanceTimersByTimeAsync(300);

    await expect(first).resolves.toMatchObject({ values: [{ value: 'x' }] });
    await expect(second).resolves.toMatchObject({ values: [{ value: 'x' }] });
  });
});
