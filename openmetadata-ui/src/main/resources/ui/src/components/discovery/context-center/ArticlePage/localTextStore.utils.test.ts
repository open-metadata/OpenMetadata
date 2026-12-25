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
import { createLocalTextStore } from './localTextStore.utils';

const TEXT = { content: '<p>Unsent</p>', base: 'b1', typedAt: 5 };

describe('createLocalTextStore', () => {
  beforeEach(() => localStorage.clear());

  it('gives a text back until it is removed', () => {
    const store = createLocalTextStore('ann');
    store.write('article', TEXT);

    expect(store.read('article')).toEqual(TEXT);

    store.remove('article');

    expect(store.read('article')).toBeUndefined();
  });

  it('says so when the browser has no room', () => {
    jest.spyOn(Storage.prototype, 'setItem').mockImplementationOnce(() => {
      throw new DOMException('Full', 'QuotaExceededError');
    });
    const store = createLocalTextStore('ann');

    expect(store.write('article', TEXT)).toBe(false);
    expect(store.write('article', TEXT)).toBe(true);
  });

  it('never shows one person what another typed on the same computer', () => {
    createLocalTextStore('ann').write('article', TEXT);

    expect(createLocalTextStore('ben').read('article')).toBeUndefined();
  });
});
