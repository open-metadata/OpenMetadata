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
import { FOLDER_PAGE_SIZE } from '../../../../constants/ContextCenter.constants';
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
  MENU_TREE_LEVEL_SIZE,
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

interface PageLevel {
  folders: PageHierarchy[];
  /** The first few articles and quick links. */
  articles: PageHierarchy[];
  /** How many articles the level's link leads to: nested ones too, folders not. */
  articleCount: number;
  hasMoreArticles: boolean;
  hasMoreFolders: boolean;
  isLoading: boolean;
  showMoreFolders: () => void;
}

/** Folders of a level, a page at a time; the Articles list leaves them out, so all must be reachable. */
const useLevelFolders = (scope: PageLevelScope, holdsFolders: boolean) => {
  const [limit, setLimit] = useState(FOLDER_PAGE_SIZE);
  const { data, isLoading } = useQuery({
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
    isLoading,
    showMoreFolders: useCallback(
      () => setLimit((current) => current + FOLDER_PAGE_SIZE),
      []
    ),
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
  const { folders, folderTotal, showMoreFolders, ...folderQuery } =
    useLevelFolders(scope, holdsFolders);
  const { data: level, isLoading: isLoadingPages } = useQuery({
    queryKey: [...CONTEXT_CENTER_MENU_ARTICLES_QUERY_KEY, 'level', scope],
    // Folders are mixed in with the articles here, so room is left for a page of them.
    queryFn: () =>
      getPageTreeLevel({
        ...scope,
        limit: MENU_TREE_LEVEL_SIZE + (holdsFolders ? FOLDER_PAGE_SIZE : 0),
      }),
  });
  const isLoading = isLoadingPages || folderQuery.isLoading;
  const articles = useMemo(
    () =>
      (level?.data ?? NO_PAGES)
        .filter((page) => !isFolderPage(page))
        .slice(0, MENU_TREE_LEVEL_SIZE),
    [level]
  );
  const levelArticleTotal = (level?.paging.total ?? 0) - folderTotal;
  const hasMoreArticles = levelArticleTotal > articles.length;

  const { data: articleCount = levelArticleTotal } = useQuery({
    queryKey: [...CONTEXT_CENTER_MENU_ARTICLES_QUERY_KEY, 'count', scope],
    queryFn: () => getArticleCount(scope),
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
    hasMoreFolders: folderTotal > folders.length,
    isLoading,
    showMoreFolders,
  };
};
