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
import { useQuery } from '@tanstack/react-query';
import { useCallback, useMemo, useState } from 'react';
import {
  KnowledgePage,
  PageHierarchy,
  PageType,
} from '../../../../interface/knowledge-center.interface';
import {
  getArticleCount,
  getKnowledgePageByFqn,
  getPageTreeLevel,
} from '../../../../rest/knowledgeCenterAPI';
import {
  getPinnedPageFqn,
  isFolderPage,
  MENU_ARTICLES_SIZE,
  MENU_FOLDERS_SIZE,
  MENU_MORE_FOLDERS_SIZE,
  PageLevelScope,
} from '../../../../utils/ContextCenterMenuUtils';
import { CONTEXT_CENTER_MENU_ARTICLES_QUERY_KEY } from '../../../../utils/ContextCenterQueryKeys';
import { getEncodedFqn } from '../../../../utils/StringUtils';

const toTreePage = (page: KnowledgePage): PageHierarchy => ({
  id: page.id,
  name: page.name,
  fullyQualifiedName: page.fullyQualifiedName,
  displayName: page.displayName,
  pageType: page.pageType,
  childrenCount: page.children?.length ?? 0,
});

const NO_PAGES: PageHierarchy[] = [];

/** How many articles and quick links are somewhere under a page. */
export const getArticleCountQuery = (scope: PageLevelScope) => ({
  queryKey: [...CONTEXT_CENTER_MENU_ARTICLES_QUERY_KEY, 'count', scope],
  queryFn: () => getArticleCount(scope),
});

interface PageLevel {
  folders: PageHierarchy[];
  /** The first few articles and quick links. */
  articles: PageHierarchy[];
  /** How many articles the level's link leads to: nested ones too, folders not. */
  articleCount: number;
  hasMoreArticles: boolean;
  /** How many folders are not shown yet. */
  hiddenFolderCount: number;
  /** Whether folders past the first few are shown, so they can be put away again. */
  showsMoreFolders: boolean;
  isLoading: boolean;
  /** Part of the level could not be read, so what is listed may not be all of it. */
  hasFailed: boolean;
  onRetry: () => void;
  onShowMoreFolders: () => void;
  onShowFewerFolders: () => void;
}

/** Folders of a level; the Articles list leaves them out, so all must be reachable from here. */
const useLevelFolders = (scope: PageLevelScope, holdsFolders: boolean) => {
  const [limit, setLimit] = useState(MENU_FOLDERS_SIZE);
  const { data, isLoadingError, isLoading, refetch } = useQuery({
    queryKey: [
      ...CONTEXT_CENTER_MENU_ARTICLES_QUERY_KEY,
      'folders',
      scope,
      limit,
    ],
    queryFn: () =>
      getPageTreeLevel({ ...scope, pageType: PageType.FOLDER, limit }),
    enabled: holdsFolders,
    placeholderData: (previous) => previous,
  });
  const folders = data?.data ?? NO_PAGES;

  return {
    folders,
    folderTotal: data?.paging.total ?? 0,
    isLoadingError,
    isLoading,
    refetch,
    showsMoreFolders: limit > MENU_FOLDERS_SIZE,
    onShowMoreFolders: useCallback(
      () => setLimit((current) => current + MENU_MORE_FOLDERS_SIZE),
      []
    ),
    onShowFewerFolders: useCallback(() => setLimit(MENU_FOLDERS_SIZE), []),
  };
};

/**
 * The folders of a level and its first few articles, plus the open article's page there when it is
 * not among them.
 */
export const usePageLevel = (
  scope: PageLevelScope,
  activeChain: string[],
  holdsFolders: boolean
): PageLevel => {
  const {
    folders,
    folderTotal,
    isLoadingError: haveFoldersFailed,
    isLoading: isLoadingFolders,
    refetch: refetchFolders,
    ...moreFolders
  } = useLevelFolders(scope, holdsFolders);
  const {
    data: level,
    isLoadingError: havePagesFailed,
    isLoading: isLoadingPages,
    refetch: refetchPages,
  } = useQuery({
    queryKey: [...CONTEXT_CENTER_MENU_ARTICLES_QUERY_KEY, 'level', scope],
    // Folders are mixed in with the articles here, so room is left for many of them.
    queryFn: () =>
      getPageTreeLevel({
        ...scope,
        limit: MENU_ARTICLES_SIZE + (holdsFolders ? MENU_MORE_FOLDERS_SIZE : 0),
      }),
  });
  const isLoading = isLoadingPages || isLoadingFolders;
  const articles = useMemo(
    () =>
      (level?.data ?? NO_PAGES)
        .filter((page) => !isFolderPage(page))
        .slice(0, MENU_ARTICLES_SIZE),
    [level]
  );
  const levelArticleTotal = (level?.paging.total ?? 0) - folderTotal;
  const hasMoreArticles = levelArticleTotal > articles.length;

  const { data: articleCount = levelArticleTotal } = useQuery({
    ...getArticleCountQuery(scope),
    enabled: !isLoading && hasMoreArticles,
  });

  // A page past the first few, or created a moment ago and not searchable yet, is read by name.
  const pinnedFqn = getPinnedPageFqn(activeChain, scope);
  const isPinnedMissing =
    !isLoading &&
    pinnedFqn !== undefined &&
    ![...folders, ...articles].some(
      (page) => page.fullyQualifiedName === pinnedFqn
    );
  const { data: pinnedPage } = useQuery({
    queryKey: [...CONTEXT_CENTER_MENU_ARTICLES_QUERY_KEY, 'page', pinnedFqn],
    queryFn: () =>
      getKnowledgePageByFqn(getEncodedFqn(pinnedFqn ?? ''), {
        fields: 'children',
      }),
    enabled: isPinnedMissing,
  });
  const pinned =
    isPinnedMissing && pinnedPage ? [toTreePage(pinnedPage)] : NO_PAGES;

  return {
    folders: [...folders, ...pinned.filter(isFolderPage)],
    articles: [...articles, ...pinned.filter((page) => !isFolderPage(page))],
    articleCount,
    hasMoreArticles,
    hiddenFolderCount: Math.max(0, folderTotal - folders.length),
    hasFailed: haveFoldersFailed || havePagesFailed,
    isLoading,
    onRetry: () => {
      if (haveFoldersFailed) {
        void refetchFolders();
      }
      if (havePagesFailed) {
        void refetchPages();
      }
    },
    ...moreFolders,
  };
};
