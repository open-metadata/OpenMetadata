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

export enum BusinessProcessTab {
  ALL = 'all',
  PUBLISHED = 'published',
  DRAFTS = 'drafts',
}

export const BUSINESS_PROCESS_TABS = Object.values(BusinessProcessTab);

export const LIST_SORT = { sortField: 'lastEditedAt', sortOrder: 'desc' };

const TAB_FILTERS: Record<BusinessProcessTab, object[]> = {
  [BusinessProcessTab.ALL]: [],
  [BusinessProcessTab.PUBLISHED]: [{ term: { published: true } }],
  [BusinessProcessTab.DRAFTS]: [{ term: { published: false } }],
};

/**
 * The `.ngram` subfield of each name keeps every 3 to 20 character slice of each word. A typed word is
 * cut at every character the n-gram tokenizer cuts at, which also leaves no query syntax to escape.
 */
const TERM_SEPARATORS = /[^\p{L}\p{N}]+/u;
/**
 * The shortest slice the `.ngram` subfields index. A shorter word is looked for in the whole lowercased
 * name (`.keyword`): the analyzed field splits "Report_Q3" into report, q and 3, so no token holds "q3".
 */
const MIN_NGRAM = 3;

const substringOf = (field: string, word: string) => ({
  wildcard: { [field]: { value: `*${word}*`, case_insensitive: true } },
});

const nameClause = (field: string, word: string) =>
  word.length >= MIN_NGRAM
    ? { match: { [`${field}.ngram`]: { query: word, operator: 'and' } } }
    : substringOf(`${field}.keyword`, word);

/**
 * One typed word: a substring of a name or description, a description word, or part of a domain or owner name.
 * A display name is searched through its `.keyword` subfield, which folds case and accents; the raw field does
 * not, so "revenue" would miss "Rëvenue". `domains.name` has no folded subfield and stays raw.
 */
const wordClause = (word: string): object => ({
  bool: {
    minimum_should_match: 1,
    should: [
      nameClause('name', word),
      nameClause('displayName', word),
      { match: { description: { query: word, operator: 'and' } } },
      substringOf('description', word),
      substringOf('domains.name', word),
      substringOf('domains.displayName.keyword', word),
      {
        nested: {
          path: 'owners',
          query: {
            bool: {
              should: [
                substringOf('owners.name', word),
                substringOf('owners.displayName.keyword', word),
              ],
            },
          },
        },
      },
    ],
  },
});

/** Every typed word must be found somewhere in the process. */
const textFilter = (text: string): object[] =>
  text.split(TERM_SEPARATORS).filter(Boolean).map(wordClause);

export const buildListQueryFilter = (
  tab: BusinessProcessTab,
  text = ''
): Record<string, unknown> => ({
  query: { bool: { filter: [...TAB_FILTERS[tab], ...textFilter(text)] } },
});

export type ProcessStatus = 'draft' | 'published' | 'unpublishedChanges';

export const statusOf = ({
  published,
  publicationStatus,
}: {
  published?: boolean;
  publicationStatus?: string;
}): ProcessStatus => {
  if (!published) {
    return 'draft';
  }

  return publicationStatus === 'UnpublishedChanges'
    ? 'unpublishedChanges'
    : 'published';
};
