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
import contextCenterClassBase from '../../../../utils/ContextCenterClassBase';

const MAX_LINKED_ARTICLES = 20;

/** The full name in a link to an article, or nothing for any other link. */
const getArticleName = (href: string): string | undefined => {
  const { origin } = globalThis.location;
  const articlePath = contextCenterClassBase.getArticlePath('');
  try {
    const url = new URL(href, origin);
    const isArticle =
      url.origin === origin && url.pathname.startsWith(articlePath);

    return isArticle
      ? decodeURIComponent(url.pathname.slice(articlePath.length))
      : undefined;
  } catch {
    // People can type anything as the address of a link.
    return undefined;
  }
};

/** The full names of the articles a text links to, in the order they are first mentioned. */
export const getLinkedArticles = (html: string, ownName: string): string[] => {
  const links = new DOMParser()
    .parseFromString(html, 'text/html')
    .querySelectorAll('a[href]');
  const names = [...links].map((link) =>
    getArticleName(link.getAttribute('href') ?? '')
  );

  return [...new Set(names)]
    .filter((name): name is string => Boolean(name) && name !== ownName)
    .slice(0, MAX_LINKED_ARTICLES);
};
