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
import {
  buildListQueryFilter,
  BusinessProcessTab,
  LIST_SORT,
  statusOf,
} from './BusinessProcessListPage.utils';

const filters = (tab: BusinessProcessTab, text?: string) =>
  (buildListQueryFilter(tab, text).query as { bool: { filter: object[] } }).bool
    .filter;

describe('buildListQueryFilter', () => {
  it('matches everything on the All tab without a search', () => {
    expect(filters(BusinessProcessTab.ALL)).toEqual([]);
  });

  it('counts a published process with unpublished changes as published', () => {
    expect(filters(BusinessProcessTab.PUBLISHED)).toEqual([
      { term: { published: true } },
    ]);
  });

  it('lists only never-published processes as drafts', () => {
    expect(filters(BusinessProcessTab.DRAFTS)).toEqual([
      { term: { published: false } },
    ]);
  });

  it('searches every typed word as a substring over the listed fields', () => {
    const [clause] = filters(BusinessProcessTab.ALL, '  order  cash ');

    expect(clause).toEqual({
      query_string: {
        query: '*order* *cash*',
        fields: [
          'name',
          'displayName',
          'description',
          'domains.name',
          'domains.displayName',
          'owners.name',
          'owners.displayName',
        ],
        default_operator: 'AND',
        analyze_wildcard: true,
        lenient: true,
      },
    });
  });

  it('cuts a typed word where the index cuts words, so a hyphenated name matches', () => {
    const [clause] = filters(BusinessProcessTab.ALL, 'playwright-process-4e7c');

    expect(clause).toMatchObject({
      query_string: { query: '*playwright* *process* *4e7c*' },
    });
  });

  it('leaves no query syntax in the search', () => {
    const [clause] = filters(BusinessProcessTab.ALL, 'a:b (c) "d"');

    expect(clause).toMatchObject({
      query_string: { query: '*a* *b* *c* *d*' },
    });
  });

  it('adds no search clause for text without a letter or digit', () => {
    expect(filters(BusinessProcessTab.ALL, ' (-) ')).toEqual([]);
  });

  it('combines a tab with a search', () => {
    expect(filters(BusinessProcessTab.DRAFTS, 'x')).toHaveLength(2);
  });

  it('lists the most recently edited first', () => {
    expect(LIST_SORT).toEqual({ sortField: 'lastEditedAt', sortOrder: 'desc' });
  });
});

describe('statusOf', () => {
  it.each([
    [{ published: false }, 'draft'],
    [{ published: true, publicationStatus: 'Published' }, 'published'],
    [
      { published: true, publicationStatus: 'UnpublishedChanges' },
      'unpublishedChanges',
    ],
  ])('%j is %s', (row, status) => {
    expect(statusOf(row)).toBe(status);
  });
});
