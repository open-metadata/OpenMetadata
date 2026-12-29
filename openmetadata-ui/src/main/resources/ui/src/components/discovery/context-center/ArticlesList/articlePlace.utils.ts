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
import { KnowledgePage } from '../../../../interface/knowledge-center.interface';
import {
  getFqnChain,
  isFolderPage,
} from '../../../../utils/ContextCenterMenuUtils';
import { getEntityName } from '../../../../utils/EntityNameUtils';

export type PagesByFqn = ReadonlyMap<string, KnowledgePage>;

/** Where an article is: its folders from the top, and the article it is under. */
export interface ArticlePlace {
  folders: { fqn: string; name: string }[];
  parentName?: string;
}

const getAncestorFqns = ({ fullyQualifiedName }: KnowledgePage): string[] =>
  getFqnChain(fullyQualifiedName).slice(0, -1);

/** Every page the articles are inside of, once each. */
export const getAllAncestorFqns = (articles: KnowledgePage[]): string[] => [
  ...new Set(articles.flatMap(getAncestorFqns)),
];

/** What leads to a page from the top, as far as it is known. */
export const getArticleCrumbs = (
  page?: KnowledgePage,
  pages?: PagesByFqn
): { fqn: string; name: string }[] =>
  (page ? getAncestorFqns(page) : [])
    .map((fqn) => pages?.get(fqn))
    .filter((ancestor) => ancestor !== undefined)
    .map((ancestor) => ({
      fqn: ancestor?.fullyQualifiedName ?? '',
      name: getEntityName(ancestor),
    }));

/** Nothing until the pages it is inside of are read. */
export const getArticlePlace = (
  article: KnowledgePage,
  pages?: PagesByFqn
): ArticlePlace | undefined => {
  const ancestorFqns = getAncestorFqns(article);
  const parentFqn = ancestorFqns.at(-1);
  if (!parentFqn) {
    return { folders: [] };
  }
  if (!pages) {
    return undefined;
  }
  const folders = ancestorFqns
    .map((fqn) => pages.get(fqn))
    .filter((page) => page !== undefined && isFolderPage(page))
    .map((page) => ({
      fqn: page?.fullyQualifiedName ?? '',
      name: getEntityName(page),
    }));
  const parent = pages.get(parentFqn);
  // A parent made a moment ago is not in the search index yet, but the article names it.
  const unknownParent =
    !parent && article.parent
      ? [{ fqn: parentFqn, name: getEntityName(article.parent) }]
      : [];

  return {
    folders: [...folders, ...unknownParent],
    parentName:
      parent && !isFolderPage(parent) ? getEntityName(parent) : undefined,
  };
};
