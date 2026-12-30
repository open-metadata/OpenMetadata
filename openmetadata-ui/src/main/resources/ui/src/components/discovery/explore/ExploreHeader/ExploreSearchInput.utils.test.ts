/*
 *  Copyright 2025 Collate.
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

import {
  isFocusWithinSearchControl,
  isSearchFocusShortcut,
} from './ExploreSearchInput.utils';

describe('isFocusWithinSearchControl', () => {
  it('returns true for focus within the search container', () => {
    const searchContainer = document.createElement('form');
    const input = document.createElement('input');
    searchContainer.append(input);

    expect(isFocusWithinSearchControl(input, searchContainer)).toBe(true);
  });

  it('returns true for focus within the portalled search popover', () => {
    const searchContainer = document.createElement('form');
    const popover = document.createElement('div');
    const suggestion = document.createElement('button');
    popover.dataset.testid = 'explore-search-popover';
    popover.append(suggestion);

    expect(isFocusWithinSearchControl(suggestion, searchContainer)).toBe(true);
  });

  it('returns false when focus leaves the search control', () => {
    const searchContainer = document.createElement('form');

    expect(isFocusWithinSearchControl(document.body, searchContainer)).toBe(
      false
    );
    expect(isFocusWithinSearchControl(null, searchContainer)).toBe(false);
  });
});

describe('isSearchFocusShortcut', () => {
  const keyDownOn = (target: EventTarget, init: KeyboardEventInit) => {
    const event = new KeyboardEvent('keydown', { bubbles: true, ...init });
    Object.defineProperty(event, 'target', { value: target });

    return event;
  };

  it('matches a bare / outside text fields', () => {
    expect(isSearchFocusShortcut(keyDownOn(document.body, { key: '/' }))).toBe(
      true
    );
  });

  it('ignores other keys and modified /', () => {
    expect(isSearchFocusShortcut(keyDownOn(document.body, { key: 'k' }))).toBe(
      false
    );
    expect(
      isSearchFocusShortcut(
        keyDownOn(document.body, { key: '/', metaKey: true })
      )
    ).toBe(false);
  });

  it('ignores / typed into a text field', () => {
    const textarea = document.createElement('textarea');

    expect(isSearchFocusShortcut(keyDownOn(textarea, { key: '/' }))).toBe(
      false
    );
  });
});
