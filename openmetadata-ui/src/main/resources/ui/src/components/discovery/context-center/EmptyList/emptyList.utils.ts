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

import { ArticlesView } from '../ArticlesList/articlesView.utils';

export type EmptyListKind = 'archive' | 'articles' | 'documents';

export type EmptyListIcon =
  | 'archive'
  | 'document'
  | 'done'
  | 'filters'
  | 'folder'
  | 'search'
  | 'star';

export type EmptyListAction =
  | 'clearFilters'
  | 'clearSearch'
  | 'create'
  | 'searchEverything'
  | 'viewAll';

/** Why a list has nothing to show. */
export interface EmptyListSituation {
  kind: EmptyListKind;
  /** Name of the folder the list is narrowed to. */
  folder?: string;
  /** The folder has nothing in it, even without what else narrows the list. */
  isFolderEmpty: boolean;
  searchText: string;
  view: ArticlesView;
  hasFilters: boolean;
  /** How many single things can be taken away to see something. */
  wayOutCount: number;
}

/** What an empty list says and offers. */
export interface EmptyListMessage {
  icon: EmptyListIcon;
  titleKey: string;
  descriptionKey: string;
  /** The main action comes first. */
  actions: EmptyListAction[];
}

type Words = Pick<EmptyListMessage, 'descriptionKey' | 'titleKey'>;

const NO_MATCH_KEYS: Record<EmptyListKind, string> = {
  archive: 'message.no-archived-articles-match-text',
  articles: 'message.no-articles-match-text',
  documents: 'message.no-documents-match-text',
};

const NOTHING_AT_ALL: Record<EmptyListKind, EmptyListMessage> = {
  archive: {
    icon: 'archive',
    titleKey: 'message.archive-is-empty',
    descriptionKey: 'message.deleted-articles-move-here',
    actions: [],
  },
  articles: {
    icon: 'document',
    titleKey: 'message.no-articles-yet',
    descriptionKey: 'message.write-down-rules-and-definitions',
    actions: ['create'],
  },
  documents: {
    icon: 'folder',
    titleKey: 'message.no-documents-yet',
    descriptionKey: 'message.upload-files-for-people-and-agents',
    actions: ['create'],
  },
};

const EMPTY_VIEWS: Record<
  Exclude<ArticlesView, 'all'>,
  EmptyListMessage & { titleInFolderKey: string }
> = {
  'needs-review': {
    icon: 'done',
    titleKey: 'message.nothing-needs-review',
    titleInFolderKey: 'message.nothing-needs-review-in-folder',
    descriptionKey: 'message.articles-in-review-wait-here',
    actions: ['viewAll'],
  },
  mine: {
    icon: 'document',
    titleKey: 'message.no-own-articles-yet',
    titleInFolderKey: 'message.no-own-articles-in-folder',
    descriptionKey: 'message.own-articles-show-here',
    actions: ['create', 'viewAll'],
  },
  following: {
    icon: 'star',
    titleKey: 'message.no-followed-articles-yet',
    titleInFolderKey: 'message.no-followed-articles-in-folder',
    descriptionKey: 'message.follow-article-to-find-it-here',
    actions: ['viewAll'],
  },
};

const describeEmptyFolder = (kind: EmptyListKind): EmptyListMessage => ({
  icon: 'folder',
  titleKey: 'label.folder-name-is-empty',
  descriptionKey:
    kind === 'documents'
      ? 'message.upload-file-to-folder'
      : 'message.add-first-article-to-folder',
  actions: ['create'],
});

const getSearchWords = ({
  kind,
  folder,
  hasFilters,
  view,
  wayOutCount,
}: EmptyListSituation): Words => {
  const isNarrowed = hasFilters || Boolean(folder) || view !== 'all';
  const narrowedKey =
    wayOutCount > 0
      ? 'message.filters-may-hide-what-you-need'
      : 'message.nothing-matches-without-filters';

  return {
    titleKey: NO_MATCH_KEYS[kind],
    descriptionKey: isNarrowed
      ? narrowedKey
      : 'message.global-search-no-result-hint',
  };
};

const getFilterWords = ({ kind, wayOutCount }: EmptyListSituation): Words => {
  const removeKey =
    wayOutCount === 1
      ? 'message.remove-this-filter-to-see-results'
      : 'message.remove-any-filter-to-see-results';

  return {
    titleKey:
      kind === 'documents'
        ? 'message.no-documents-match-filters'
        : 'message.no-articles-match-filters',
    descriptionKey:
      wayOutCount > 0 ? removeKey : 'message.try-different-combination',
  };
};

export const describeEmptyList = (
  situation: EmptyListSituation
): EmptyListMessage => {
  const { kind, folder, hasFilters, isFolderEmpty, searchText, view } =
    situation;
  if (folder && isFolderEmpty) {
    return describeEmptyFolder(kind);
  }
  if (searchText) {
    return {
      icon: 'search',
      ...getSearchWords(situation),
      actions: ['clearSearch', 'searchEverything'],
    };
  }
  if (hasFilters) {
    return {
      icon: 'filters',
      ...getFilterWords(situation),
      actions: ['clearFilters'],
    };
  }
  if (view !== 'all') {
    const { titleInFolderKey, titleKey, ...message } = EMPTY_VIEWS[view];

    return { ...message, titleKey: folder ? titleInFolderKey : titleKey };
  }

  return folder ? describeEmptyFolder(kind) : NOTHING_AT_ALL[kind];
};
