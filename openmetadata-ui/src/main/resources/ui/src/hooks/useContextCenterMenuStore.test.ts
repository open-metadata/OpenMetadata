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

import { useContextCenterMenuStore } from './useContextCenterMenuStore';

const store = () => useContextCenterMenuStore.getState();

describe('useContextCenterMenuStore', () => {
  beforeEach(() =>
    useContextCenterMenuStore.setState(
      useContextCenterMenuStore.getInitialState(),
      true
    )
  );

  it('opens one tree without touching the other', () => {
    store().setTreeOpen('articles', true);

    expect(store().openTrees).toEqual({ articles: true, documents: false });
  });

  it('opens levels on top of the ones already open, each once', () => {
    store().setExpandedKeys('articles', ['a']);
    store().expandKeys('articles', ['a', 'b']);

    expect(store().expandedKeys).toEqual({
      articles: ['a', 'b'],
      documents: [],
    });
  });

  it('changes nothing when every level is open already', () => {
    store().setExpandedKeys('articles', ['a', 'b']);
    const before = store();
    store().expandKeys('articles', ['b']);

    expect(store()).toBe(before);
  });
});
