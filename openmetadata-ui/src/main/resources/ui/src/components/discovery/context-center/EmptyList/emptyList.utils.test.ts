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

import { describeEmptyList, EmptyListSituation } from './emptyList.utils';

const NOTHING: EmptyListSituation = {
  kind: 'articles',
  isFolderEmpty: false,
  searchText: '',
  view: 'all',
  hasFilters: false,
  wayOutCount: 0,
};
const describeWith = (situation: Partial<EmptyListSituation>) =>
  describeEmptyList({ ...NOTHING, ...situation });

describe('describeEmptyList', () => {
  it.each([
    ['archive', 'message.archive-is-empty', []],
    ['articles', 'message.no-articles-yet', ['create']],
    ['documents', 'message.no-documents-yet', ['create']],
  ] as const)('introduces %s that hold nothing', (kind, titleKey, actions) => {
    expect(describeWith({ kind })).toMatchObject({ titleKey, actions });
  });

  it('says a folder is empty rather than blame the search in it', () => {
    expect(
      describeWith({
        folder: 'Policies',
        isFolderEmpty: true,
        searchText: 'risk',
        hasFilters: true,
      })
    ).toMatchObject({
      titleKey: 'label.folder-name-is-empty',
      actions: ['create'],
    });
  });

  it.each([
    ['nothing else narrows it', {}, 'message.global-search-no-result-hint'],
    [
      'a filter hides matches',
      { hasFilters: true, wayOutCount: 1 },
      'message.filters-may-hide-what-you-need',
    ],
    [
      'no filter hides a match',
      { hasFilters: true },
      'message.nothing-matches-without-filters',
    ],
    [
      'the folder hides matches',
      { folder: 'Policies', wayOutCount: 1 },
      'message.filters-may-hide-what-you-need',
    ],
  ])('explains a search without results when %s', (_, situation, hint) => {
    expect(describeWith({ searchText: 'risk', ...situation })).toMatchObject({
      titleKey: 'message.no-articles-match-text',
      descriptionKey: hint,
      actions: ['clearSearch', 'searchEverything'],
    });
  });

  it.each([
    [0, 'message.try-different-combination'],
    [1, 'message.remove-this-filter-to-see-results'],
    [2, 'message.remove-any-filter-to-see-results'],
  ])('with %i filters that help, says what to do', (wayOutCount, hint) => {
    expect(describeWith({ hasFilters: true, wayOutCount })).toMatchObject({
      titleKey: 'message.no-articles-match-filters',
      descriptionKey: hint,
      actions: ['clearFilters'],
    });
  });

  it.each([
    [undefined, 'message.no-own-articles-yet'],
    ['Policies', 'message.no-own-articles-in-folder'],
  ])('an empty view in folder %s names the view', (folder, titleKey) => {
    expect(describeWith({ folder, view: 'mine' })).toMatchObject({
      titleKey,
      actions: ['create', 'viewAll'],
    });
  });
});
