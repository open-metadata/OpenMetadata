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

const SEARCH_FIELDS = [
  'name',
  'displayName',
  'description',
  'domains.name',
  'domains.displayName',
  'owners.name',
  'owners.displayName',
];

const TAB_FILTERS: Record<BusinessProcessTab, object[]> = {
  [BusinessProcessTab.ALL]: [],
  [BusinessProcessTab.PUBLISHED]: [{ term: { published: true } }],
  [BusinessProcessTab.DRAFTS]: [{ term: { published: false } }],
};

/**
 * The searched fields are analyzed, so "order-to-cash" is indexed as the terms order, to and cash and
 * a wildcard that spans the hyphen matches none of them. A typed word is therefore cut at every
 * character the analyzer cuts at, which also leaves no query syntax to escape.
 */
const TERM_SEPARATORS = /[^\p{L}\p{N}_]+/u;

/** Every typed word must appear somewhere in the searched fields, as part of a longer word too. */
const textFilter = (text: string): object[] => {
  const words = text.split(TERM_SEPARATORS).filter(Boolean);

  return words.length === 0
    ? []
    : [
        {
          query_string: {
            query: words.map((word) => `*${word}*`).join(' '),
            fields: SEARCH_FIELDS,
            default_operator: 'AND',
            analyze_wildcard: true,
            lenient: true,
          },
        },
      ];
};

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
