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

import {
  KnowledgePage,
  PageType,
} from '../interface/knowledge-center.interface';
import { useArticleDraftStore } from '../hooks/useArticleDraftStore';
import {
  deleteKnowledgePage,
  getKnowledgePageByFqn,
} from '../rest/knowledgeCenterAPI';
import {
  isUntouchedArticle,
  removeArticleIfUntouched,
} from './NewArticle.utils';

jest.mock('../rest/knowledgeCenterAPI', () => ({
  deleteKnowledgePage: jest.fn(),
  getKnowledgePageByFqn: jest.fn(),
}));

const article = (overrides: Partial<KnowledgePage> = {}) =>
  ({
    id: 'article-id',
    name: 'Article_ab12cd34',
    fullyQualifiedName: 'Article_ab12cd34',
    displayName: '',
    description: '',
    pageType: PageType.ARTICLE,
    ...overrides,
  } as KnowledgePage);

const reference = { id: 'reference-id', type: 'table' };

describe('isUntouchedArticle', () => {
  it.each([
    ['no title and no text', {}],
    [
      'a blank title and an empty paragraph',
      { displayName: ' ', description: '<p></p>' },
    ],
    [
      'the domain and owner it was created with',
      { domains: [reference], owners: [reference] },
    ],
  ])('is true for an article with %s', (_, overrides) => {
    expect(isUntouchedArticle(article(overrides))).toBe(true);
  });

  it.each([
    ['a title', { displayName: 'Runbook' }],
    ['text', { description: 'Restart the job' }],
    ['only an image', { description: '<img src="/a.png">' }],
    ['a data asset', { relatedEntities: [reference] }],
    ['a sub-article', { children: [reference] }],
    ['a reviewer', { reviewers: [reference] }],
    ['a data product', { dataProducts: [reference] }],
  ])('is false for an article with %s', (_, overrides) => {
    expect(isUntouchedArticle(article(overrides))).toBe(false);
  });
});

describe('removeArticleIfUntouched', () => {
  const NEW_ARTICLE = { id: 'article-id', fqn: 'Article_ab12cd34' };

  beforeEach(() => {
    jest.clearAllMocks();
    useArticleDraftStore.setState({ drafts: {} });
    (getKnowledgePageByFqn as jest.Mock).mockResolvedValue(article());
  });

  it('deletes an article with nothing in it for good', async () => {
    await removeArticleIfUntouched(NEW_ARTICLE);

    expect(deleteKnowledgePage).toHaveBeenCalledWith('article-id', false, true);
  });

  it('keeps an article whose text has not reached the server yet', async () => {
    useArticleDraftStore
      .getState()
      .setDraft('article-id', { displayName: 'Runbook' });
    await removeArticleIfUntouched(NEW_ARTICLE);

    expect(deleteKnowledgePage).not.toHaveBeenCalled();
  });

  it('keeps an article that has a title on the server', async () => {
    (getKnowledgePageByFqn as jest.Mock).mockResolvedValue(
      article({ displayName: 'Runbook' })
    );
    await removeArticleIfUntouched(NEW_ARTICLE);

    expect(deleteKnowledgePage).not.toHaveBeenCalled();
  });

  it('keeps an article it cannot read', async () => {
    (getKnowledgePageByFqn as jest.Mock).mockRejectedValue(new Error('404'));
    await removeArticleIfUntouched(NEW_ARTICLE);

    expect(deleteKnowledgePage).not.toHaveBeenCalled();
  });
});
