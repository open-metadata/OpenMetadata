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

import { PageType } from '../interface/knowledge-center.interface';
import {
  getActiveArticlesKey,
  getActiveDocumentId,
  getArticlesListHref,
  getArticlesListScope,
  getArticlesScopeFilter,
  getDocumentsListHref,
  getFileTypeLabel,
  getFqnChain,
  getMenuPageName,
  getPinnedPageFqn,
  isChainAncestor,
} from './ContextCenterMenuUtils';

const LIST_PATH = '/context-center/articles';

describe('ContextCenterMenuUtils', () => {
  describe('the Articles list address', () => {
    it.each([
      ['a folder', { parent: 'policies' }, `${LIST_PATH}?folder=policies`],
      ['a domain', { domain: 'Finance' }, `${LIST_PATH}?domain=Finance`],
      [
        'pages without a domain',
        { withoutDomain: true },
        `${LIST_PATH}?withoutDomain=true`,
      ],
    ])('carries %s and reads it back', (_, scope, href) => {
      expect(getArticlesListHref(LIST_PATH, scope)).toBe(href);
      expect(
        getArticlesListScope(new URLSearchParams(href.split('?')[1]))
      ).toEqual(scope);
    });

    it('has no filter when nothing was picked', () => {
      expect(getArticlesListHref(LIST_PATH, {})).toBe(LIST_PATH);
      expect(getArticlesListScope(new URLSearchParams('search=risk'))).toEqual(
        {}
      );
    });

    it('keeps a name with reserved characters whole', () => {
      const href = getArticlesListHref(LIST_PATH, { parent: 'a&b="c d"' });

      expect(
        getArticlesListScope(new URLSearchParams(href.split('?')[1]))
      ).toEqual({ parent: 'a&b="c d"' });
    });
  });

  describe('getArticlesScopeFilter', () => {
    it('matches everything under a folder but not a folder whose name starts alike', () => {
      expect(getArticlesScopeFilter({ parent: 'policies' }).query.bool).toEqual(
        {
          must: [{ prefix: { fullyQualifiedName: 'policies.' } }],
          must_not: [{ term: { pageType: PageType.FOLDER } }],
        }
      );
    });

    it('asks for pages that have no domain', () => {
      expect(
        getArticlesScopeFilter({ withoutDomain: true }).query.bool
      ).toEqual({
        must: [],
        must_not: [
          { term: { pageType: PageType.FOLDER } },
          { exists: { field: 'domains.id' } },
        ],
      });
    });
  });

  it.each([
    [
      'the open article',
      `${LIST_PATH}/policies.credit`,
      '',
      'page:policies.credit',
    ],
    [
      'the folder the list shows',
      LIST_PATH,
      '?folder=policies',
      'page:policies',
    ],
    [
      'the domain the list shows',
      LIST_PATH,
      '?domain=Finance',
      'domain:Finance',
    ],
    ['no domain', LIST_PATH, '?withoutDomain=true', 'no-domain'],
    ['nothing on the plain list', LIST_PATH, '', undefined],
    ['nothing on another page', '/explore', '?domain=Finance', undefined],
  ])('highlights %s', (_, pathname, search, key) => {
    expect(getActiveArticlesKey(pathname, search, LIST_PATH)).toBe(key);
  });

  it('reads the open document from its address', () => {
    expect(getActiveDocumentId('/context-center/documents/file-1')).toBe(
      'file-1'
    );
    expect(getActiveDocumentId('/context-center/documents')).toBeUndefined();
  });

  it('filters the Documents list to a folder', () => {
    expect(getDocumentsListHref('/docs', 'folder-1')).toBe(
      '/docs?folder=folder-1'
    );
    expect(getDocumentsListHref('/docs')).toBe('/docs');
  });

  describe('the chain down to the open article', () => {
    it('keeps a quoted name with a dot as one step', () => {
      expect(getFqnChain('policies."v1.2".credit')).toEqual([
        'policies',
        'policies."v1.2"',
        'policies."v1.2".credit',
      ]);
    });

    it.each([
      ['the top of the chain for a domain level', { domain: 'Finance' }, 'a'],
      ['the step under the parent', { parent: 'a' }, 'a.b'],
      ['nothing under the open article itself', { parent: 'a.b' }, undefined],
      ['nothing in another branch', { parent: 'z' }, undefined],
    ])('pins %s', (_, scope, pinned) => {
      expect(getPinnedPageFqn(['a', 'a.b'], scope)).toBe(pinned);
    });

    it('knows which rows are above the open article', () => {
      expect(isChainAncestor(['a', 'a.b'], 'a')).toBe(true);
      expect(isChainAncestor(['a', 'a.b'], 'a.b')).toBe(false);
      expect(isChainAncestor(['a', 'a.b'], 'z')).toBe(false);
    });
  });

  it.each([
    ['the title', { name: 'Article_x1', displayName: 'Runbook' }, 'Runbook'],
    [
      'nothing for an emptied title',
      { name: 'Article_x1', displayName: ' ' },
      '',
    ],
    ['the name when there is no title', { name: 'runbook' }, 'runbook'],
  ])('names a page by %s', (_, page, name) => {
    expect(getMenuPageName(page)).toBe(name);
  });

  it.each([
    ['report.pdf', undefined, 'PDF'],
    ['report', '.csv', 'CSV'],
    ['report.pdf', 'md', 'MD'],
    ['report', undefined, undefined],
  ])('labels %s with extension %s as %s', (name, extension, label) => {
    expect(getFileTypeLabel(name, extension)).toBe(label);
  });
});
