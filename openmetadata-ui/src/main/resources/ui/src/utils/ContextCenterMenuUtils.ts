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
import { matchPath } from 'react-router-dom';
import { ROUTES } from '../constants/constants';
import {
  PageHierarchy,
  PageType,
} from '../interface/knowledge-center.interface';
import Fqn from './Fqn';

/** How many items a tree level lists before its "All N" link to the list page. */
export const MENU_ARTICLES_SIZE = 3;
export const MENU_FILES_SIZE = 8;

/** How many article folders a level shows until the person asks for the others. */
export const MENU_FOLDERS_SIZE = 8;
export const MENU_MORE_FOLDERS_SIZE = 100;

/** Query parameters the list pages read to filter by what was picked in the menu. */
export const MENU_LIST_PARAMS = {
  FOLDER: 'folder',
} as const;

export const getPageKey = (pageFqn: string): string => `page:${pageFqn}`;

export const getFolderKey = (folderFqn: string): string =>
  `folder:${folderFqn}`;

export const getFileKey = (fileId: string): string => `file:${fileId}`;

/** Which pages one level of the Articles tree lists: those of a parent page, or the top ones. */
export interface PageLevelScope {
  parent?: string;
}

const withQuery = (path: string, params: Record<string, string>): string =>
  `${path}?${new URLSearchParams(params).toString()}`;

/** Reads back from the list's URL which pages it is filtered to. */
export const getArticlesListScope = (
  query: URLSearchParams
): PageLevelScope => {
  const parent = query.get(MENU_LIST_PARAMS.FOLDER);

  return parent ? { parent } : {};
};

/**
 * Search filter for every article and quick link in a scope, however deep. Folders are left out:
 * they only hold other pages and are opened from the menu.
 */
export const getArticlesScopeFilter = ({ parent }: PageLevelScope) => ({
  query: {
    bool: {
      must: parent ? [{ prefix: { fullyQualifiedName: `${parent}.` } }] : [],
      must_not: [{ term: { pageType: PageType.FOLDER } }],
    },
  },
});

/** The Articles list, filtered to a parent page when there is one. */
export const getArticlesListHref = (
  listPath: string,
  { parent }: PageLevelScope
): string =>
  parent
    ? withQuery(listPath, { [MENU_LIST_PARAMS.FOLDER]: parent })
    : listPath;

export const getDocumentsListHref = (
  listPath: string,
  folderId?: string
): string =>
  folderId
    ? withQuery(listPath, { [MENU_LIST_PARAMS.FOLDER]: folderId })
    : listPath;

/** The fully qualified name of the article the current URL shows, if it shows one. */
export const getActiveArticleFqn = (pathname: string): string | undefined =>
  matchPath(
    { path: ROUTES.CONTEXT_CENTER_ARTICLE_DETAIL, end: false },
    pathname
  )?.params.fqn;

/** The page the Articles tree opens to: the open article, or the folder the list is filtered to. */
export const getActivePageFqn = (
  pathname: string,
  search: string,
  listPath: string
): string | undefined => {
  const folderFqn =
    pathname === listPath
      ? new URLSearchParams(search).get(MENU_LIST_PARAMS.FOLDER)
      : undefined;

  return getActiveArticleFqn(pathname) ?? folderFqn ?? undefined;
};

/** The Articles tree row to highlight. */
export const getActiveArticlesKey = (
  pathname: string,
  search: string,
  listPath: string
): string | undefined => {
  const pageFqn = getActivePageFqn(pathname, search, listPath);

  return pageFqn ? getPageKey(pageFqn) : undefined;
};

/** The id of the document the current URL shows, if it shows one. */
export const getActiveDocumentId = (pathname: string): string | undefined =>
  matchPath(ROUTES.CONTEXT_CENTER_DOCUMENT_DETAIL, pathname)?.params.id;

/** Whether the documents tree has a row for what the current URL shows: a document, or a folder's files. */
export const hasActiveDocumentsRow = (
  pathname: string,
  search: string,
  listPath: string
): boolean =>
  Boolean(getActiveDocumentId(pathname)) ||
  (pathname === listPath &&
    Boolean(new URLSearchParams(search).get(MENU_LIST_PARAMS.FOLDER)));

/**
 * A page's or folder's fully qualified name is its parent's plus its own name, so the chain from
 * the top-level item down to the item itself can be read from the name alone.
 */
export const getFqnChain = (fqn: string): string[] => {
  const parts = Fqn.split(fqn);

  return parts.map((_, index) => Fqn.build(...parts.slice(0, index + 1)));
};

/**
 * The page of the open chain that belongs to a level: the top of the chain for the top level, or
 * the page right under the level's parent.
 */
export const getPinnedPageFqn = (
  chain: string[],
  scope: PageLevelScope
): string | undefined => {
  const parentIndex = scope.parent ? chain.indexOf(scope.parent) : -1;
  let pinned: string | undefined = chain[0];
  if (scope.parent) {
    pinned = parentIndex >= 0 ? chain[parentIndex + 1] : undefined;
  }

  return pinned;
};

/** Whether the item is above the open item in its chain, so it has a child even before any loads. */
export const isChainAncestor = (chain: string[], fqn: string): boolean => {
  const index = chain.indexOf(fqn);

  return index >= 0 && index < chain.length - 1;
};

export const isFolderPage = (page: Pick<PageHierarchy, 'pageType'>): boolean =>
  page.pageType === PageType.FOLDER;

/**
 * A page's title. Its name stands in only when there is no title field at all: the name of an
 * article is generated, so a title that is merely empty reads as untitled.
 */
export const getMenuPageName = ({
  displayName,
  name,
}: Pick<PageHierarchy, 'displayName' | 'name'>): string =>
  (displayName ?? name).trim();

/** The label shown beside a file: its extension in capitals (PDF, CSV, MD, DOC). */
export const getFileTypeLabel = (
  fileName: string,
  fileExtension?: string
): string | undefined => {
  const fromName = fileName.includes('.') ? fileName.split('.').pop() : '';
  const extension = (fileExtension ?? fromName ?? '').replace(/^\./, '');

  return extension ? extension.toUpperCase() : undefined;
};
