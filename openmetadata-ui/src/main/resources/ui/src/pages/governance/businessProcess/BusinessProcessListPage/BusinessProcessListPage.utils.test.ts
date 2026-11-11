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

const wordOf = (clause: object) =>
  (
    clause as {
      bool: { should: { wildcard?: { description: { value: string } } }[] };
    }
  ).bool.should
    .find((each) => each.wildcard?.description)
    ?.wildcard?.description.value.slice(1, -1);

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

  it('requires every typed word, each found by substring in a name or as a word in the description, or in a domain or owner', () => {
    const clauses = filters(BusinessProcessTab.ALL, '  Orders  cash ');

    expect(clauses).toHaveLength(2);
    expect(clauses[0]).toEqual({
      bool: {
        minimum_should_match: 1,
        should: [
          { match: { 'name.ngram': { query: 'Orders', operator: 'and' } } },
          {
            match: {
              'displayName.ngram': { query: 'Orders', operator: 'and' },
            },
          },
          { match: { description: { query: 'Orders', operator: 'and' } } },
          {
            wildcard: {
              description: { value: '*Orders*', case_insensitive: true },
            },
          },
          {
            wildcard: {
              'domains.name': { value: '*Orders*', case_insensitive: true },
            },
          },
          {
            wildcard: {
              'domains.displayName.keyword': {
                value: '*Orders*',
                case_insensitive: true,
              },
            },
          },
          {
            nested: {
              path: 'owners',
              query: {
                bool: {
                  should: [
                    {
                      wildcard: {
                        'owners.name': {
                          value: '*Orders*',
                          case_insensitive: true,
                        },
                      },
                    },
                    {
                      wildcard: {
                        'owners.displayName.keyword': {
                          value: '*Orders*',
                          case_insensitive: true,
                        },
                      },
                    },
                  ],
                },
              },
            },
          },
        ],
      },
    });
  });

  it('cuts a typed word at hyphens and underscores, so a hyphenated name matches', () => {
    const clauses = filters(BusinessProcessTab.ALL, 'playwright-process_4e7c');

    expect(clauses.map(wordOf)).toEqual(['playwright', 'process', '4e7c']);
  });

  it('looks for a word shorter than the n-gram size anywhere in the whole name, so Report_Q3 matches Q3', () => {
    const clauses = filters(BusinessProcessTab.ALL, 'Report_Q3') as {
      bool: { should: object[] };
    }[];

    expect(clauses.map(wordOf)).toEqual(['Report', 'Q3']);
    expect(clauses[1].bool.should.slice(0, 2)).toEqual([
      {
        wildcard: {
          'name.keyword': { value: '*Q3*', case_insensitive: true },
        },
      },
      {
        wildcard: {
          'displayName.keyword': { value: '*Q3*', case_insensitive: true },
        },
      },
    ]);
  });

  it('leaves no query syntax in the search', () => {
    const clauses = filters(BusinessProcessTab.ALL, 'a:b (c*) "d" e?');

    expect(clauses.map(wordOf)).toEqual(['a', 'b', 'c', 'd', 'e']);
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
