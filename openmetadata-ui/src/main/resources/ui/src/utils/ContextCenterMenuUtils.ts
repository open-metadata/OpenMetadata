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
export const MENU_TREE_LEVEL_SIZE = 5;

/** Query parameters the list pages read to filter by what was picked in the menu. */
export const MENU_LIST_PARAMS = {
  DOMAIN: 'domain',
  FOLDER: 'folder',
  WITHOUT_DOMAIN: 'withoutDomain',
} as const;

export const NO_DOMAIN_KEY = 'no-domain';

export const getDomainKey = (domainFqn: string): string =>
  `domain:${domainFqn}`;

export const getPageKey = (pageFqn: string): string => `page:${pageFqn}`;

export const getFolderKey = (folderFqn: string): string =>
  `folder:${folderFqn}`;

export const getFileKey = (fileId: string): string => `file:${fileId}`;

/** Which pages one level of the Articles tree lists. */
export interface PageLevelScope {
  parent?: string;
  domain?: string;
  withoutDomain?: boolean;
}

const withQuery = (path: string, params: Record<string, string>): string =>
  `${path}?${new URLSearchParams(params).toString()}`;

/** Reads back from the list's URL which pages it is filtered to. */
export const getArticlesListScope = (
  query: URLSearchParams
): PageLevelScope => {
  const parent = query.get(MENU_LIST_PARAMS.FOLDER);
  const domain = query.get(MENU_LIST_PARAMS.DOMAIN);
  let scope: PageLevelScope = {};
  if (parent) {
    scope = { parent };
  } else if (domain) {
    scope = { domain };
  } else if (query.has(MENU_LIST_PARAMS.WITHOUT_DOMAIN)) {
    scope = { withoutDomain: true };
  }

  return scope;
};

/**
 * Search filter for every article and quick link in a scope, however deep. Folders are left out:
 * they only hold other pages and are opened from the menu.
 */
export const getArticlesScopeFilter = ({
  parent,
  domain,
  withoutDomain,
}: PageLevelScope) => {
  const must: Record<string, unknown>[] = [];
  const mustNot: Record<string, unknown>[] = [
    { term: { pageType: PageType.FOLDER } },
  ];
  if (parent) {
    must.push({ prefix: { fullyQualifiedName: `${parent}.` } });
  }
  if (domain) {
    must.push({ term: { 'domains.fullyQualifiedName': domain } });
  }
  if (withoutDomain) {
    mustNot.push({ exists: { field: 'domains.id' } });
  }

  return { query: { bool: { must, must_not: mustNot } } };
};

/** The Articles list filtered to the level's domain, to "no domain", or to its parent page. */
export const getArticlesListHref = (
  listPath: string,
  scope: PageLevelScope
): string => {
  let href = listPath;
  if (scope.parent) {
    href = withQuery(listPath, { [MENU_LIST_PARAMS.FOLDER]: scope.parent });
  } else if (scope.domain) {
    href = withQuery(listPath, { [MENU_LIST_PARAMS.DOMAIN]: scope.domain });
  } else if (scope.withoutDomain) {
    href = withQuery(listPath, { [MENU_LIST_PARAMS.WITHOUT_DOMAIN]: 'true' });
  }

  return href;
};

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

const getArticlesFilterKey = (query: URLSearchParams): string | undefined => {
  const folderFqn = query.get(MENU_LIST_PARAMS.FOLDER);
  const domainFqn = query.get(MENU_LIST_PARAMS.DOMAIN);
  let key: string | undefined;
  if (folderFqn) {
    key = getPageKey(folderFqn);
  } else if (domainFqn) {
    key = getDomainKey(domainFqn);
  } else if (query.has(MENU_LIST_PARAMS.WITHOUT_DOMAIN)) {
    key = NO_DOMAIN_KEY;
  }

  return key;
};

/** The Articles tree row to highlight: the open article, or what the list is filtered to. */
export const getActiveArticlesKey = (
  pathname: string,
  search: string,
  listPath: string
): string | undefined => {
  const activeFqn = getActiveArticleFqn(pathname);
  const filterKey =
    pathname === listPath
      ? getArticlesFilterKey(new URLSearchParams(search))
      : undefined;

  return activeFqn ? getPageKey(activeFqn) : filterKey;
};

/** The id of the document the current URL shows, if it shows one. */
export const getActiveDocumentId = (pathname: string): string | undefined =>
  matchPath(ROUTES.CONTEXT_CENTER_DOCUMENT_DETAIL, pathname)?.params.id;

/**
 * A page's or folder's fully qualified name is its parent's plus its own name, so the chain from
 * the top-level item down to the item itself can be read from the name alone.
 */
export const getFqnChain = (fqn: string): string[] => {
  const parts = Fqn.split(fqn);

  return parts.map((_, index) => Fqn.build(...parts.slice(0, index + 1)));
};

/**
 * The page of the open chain that belongs to a level: the top of the chain for a domain level, or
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

export const getDomainNameFromFqn = (domainFqn: string): string => {
  const parts = Fqn.split(domainFqn);

  return parts[parts.length - 1] ?? domainFqn;
};

/** The label shown beside a file: its extension in capitals (PDF, CSV, MD, DOC). */
export const getFileTypeLabel = (
  fileName: string,
  fileExtension?: string
): string | undefined => {
  const fromName = fileName.includes('.') ? fileName.split('.').pop() : '';
  const extension = (fileExtension ?? fromName ?? '').replace(/^\./, '');

  return extension ? extension.toUpperCase() : undefined;
};
