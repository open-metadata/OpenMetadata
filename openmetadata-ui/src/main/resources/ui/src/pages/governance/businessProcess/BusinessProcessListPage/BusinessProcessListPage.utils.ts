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

const MINUTE_MS = 60_000;
const HOUR_MS = 60 * MINUTE_MS;
const DAY_MS = 24 * HOUR_MS;
const WEEK_MS = 7 * DAY_MS;

type Translate = (key: string, options?: Record<string, unknown>) => string;

/** The list's compact age: "Just now", "5 min ago", "4 h ago", "3 days ago", then a short date. */
export const formatAgo = (
  timestamp: number | undefined,
  t: Translate,
  now = Date.now()
): string => {
  if (timestamp === undefined) {
    return '';
  }
  const age = now - timestamp;
  if (age < MINUTE_MS) {
    return t('label.just-now');
  }
  if (age < HOUR_MS) {
    return t('label.n-min-ago-short', { count: Math.round(age / MINUTE_MS) });
  }
  if (age < DAY_MS) {
    return t('label.n-h-ago-short', { count: Math.round(age / HOUR_MS) });
  }
  if (age < WEEK_MS) {
    return t('label.n-days-ago', { count: Math.round(age / DAY_MS) });
  }

  return new Date(timestamp).toLocaleDateString([], {
    month: 'short',
    day: 'numeric',
    year: 'numeric',
  });
};

/** Up to two capitals, from the first two words of a name. */
export const initialsOf = (name: string): string =>
  name
    .split(/\s+/)
    .filter(Boolean)
    .slice(0, 2)
    .map((word) => Array.from(word)[0].toUpperCase())
    .join('');

/**
 * The prototype's column template, with lower floors on the three flexible columns: OpenMetadata's side
 * navigation is about 180px wider than the prototype's, and the prototype's floors would push the row menu
 * out of view below a 1440px window. From about 1440px up the columns match the prototype's.
 */
export const LIST_GRID_CLASS =
  'tw:grid tw:grid-cols-[minmax(160px,2.4fr)_minmax(96px,1fr)_minmax(140px,1.2fr)_64px_170px_130px_52px] tw:items-center tw:gap-4 tw:px-5';

/** The sum of the template's floors, gaps and padding, so row borders and hover span a scrolled table. */
export const LIST_MIN_WIDTH_CLASS = 'tw:min-w-[948px]';
