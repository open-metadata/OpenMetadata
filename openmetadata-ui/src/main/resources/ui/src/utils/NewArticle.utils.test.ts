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

import { LabelType, State, TagSource } from '../generated/type/tagLabel';
import {
  KnowledgePage,
  PageType,
} from '../interface/knowledge-center.interface';
import { createLocalTextStore } from '../components/discovery/context-center/ArticlePage/localTextStore.utils';
import { useApplicationStore } from '../hooks/useApplicationStore';
import { useArticleDraftStore } from '../hooks/useArticleDraftStore';
import { useContextCenterMenuStore } from '../hooks/useContextCenterMenuStore';
import { getContentDraft } from '../rest/contentDraftAPI';
import { getInlineReviews } from '../rest/inlineReviewAPI';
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

jest.mock('../rest/contentDraftAPI', () => ({ getContentDraft: jest.fn() }));

jest.mock('../rest/inlineReviewAPI', () => ({ getInlineReviews: jest.fn() }));

const owner = { id: 'owner-id', type: 'user' };
const domain = { id: 'domain-id', type: 'domain' };
const CREATED_WITH = ['domain-id', 'owner-id'];

const article = (overrides: Partial<KnowledgePage> = {}) =>
  ({
    id: 'article-id',
    name: 'Article_ab12cd34',
    fullyQualifiedName: 'Article_ab12cd34',
    displayName: '',
    description: '',
    pageType: PageType.ARTICLE,
    owners: [owner],
    domains: [domain],
    ...overrides,
  } as KnowledgePage);

const reference = { id: 'reference-id', type: 'table' };
const certification = {
  appliedDate: 1,
  expiryDate: 2,
  tagLabel: {
    tagFQN: 'Certification.Gold',
    source: TagSource.Classification,
    labelType: LabelType.Manual,
    state: State.Confirmed,
  },
};

describe('isUntouchedArticle', () => {
  it.each([
    ['no title and no text', {}],
    [
      'a blank title and an empty paragraph',
      { displayName: ' ', description: '<p></p>' },
    ],
    [
      'a domain it has from its folder',
      { domains: [domain, { ...reference, inherited: true }] },
    ],
  ])('is true for an article with %s', (_, overrides) => {
    expect(isUntouchedArticle(article(overrides), CREATED_WITH)).toBe(true);
  });

  it.each([
    ['a title', { displayName: 'Runbook' }],
    ['text', { description: 'Restart the job' }],
    ['only an image', { description: '<img src="/a.png">' }],
    ['a data asset', { relatedEntities: [reference] }],
    ['a sub-article', { children: [reference] }],
    ['a reviewer', { reviewers: [reference] }],
    ['a data product', { dataProducts: [reference] }],
    ['a certification', { certification }],
    ['another owner', { owners: [owner, reference] }],
    ['another domain', { domains: [reference] }],
    ['no owner any more', { owners: [] }],
  ])('is false for an article with %s', (_, overrides) => {
    expect(isUntouchedArticle(article(overrides), CREATED_WITH)).toBe(false);
  });
});

describe('removeArticleIfUntouched', () => {
  const NEW_ARTICLE = {
    id: 'article-id',
    fqn: 'Article_ab12cd34',
    ownersAndDomains: CREATED_WITH,
  };

  beforeEach(() => {
    jest.clearAllMocks();
    useArticleDraftStore.setState({ drafts: {} });
    localStorage.clear();
    useContextCenterMenuStore.getState().clearTypedTitle();
    (getKnowledgePageByFqn as jest.Mock).mockResolvedValue(article());
    (getContentDraft as jest.Mock).mockResolvedValue({ content: '' });
    (getInlineReviews as jest.Mock).mockResolvedValue([]);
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

  it('keeps an article whose text is only on this device', async () => {
    const userId = useApplicationStore.getState().currentUser?.id ?? '';
    createLocalTextStore(userId).write('article-id', {
      base: 'base',
      content: '<p>Typed offline</p>',
    });
    await removeArticleIfUntouched(NEW_ARTICLE);

    expect(deleteKnowledgePage).not.toHaveBeenCalled();
  });

  it('keeps an article whose title is still being saved', async () => {
    useContextCenterMenuStore
      .getState()
      .setTypedTitle(NEW_ARTICLE.fqn, 'Runbook');
    await removeArticleIfUntouched(NEW_ARTICLE);

    expect(deleteKnowledgePage).not.toHaveBeenCalled();
  });

  it('keeps an article whose text is only in its draft', async () => {
    (getContentDraft as jest.Mock).mockResolvedValue({
      content: '<p>Not published</p>',
    });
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

  it('keeps an article somebody commented on', async () => {
    (getInlineReviews as jest.Mock).mockResolvedValue([{ id: 'comment-id' }]);
    await removeArticleIfUntouched(NEW_ARTICLE);

    expect(deleteKnowledgePage).not.toHaveBeenCalled();
  });

  it('keeps an article it cannot read', async () => {
    (getKnowledgePageByFqn as jest.Mock).mockRejectedValue(new Error('404'));
    await removeArticleIfUntouched(NEW_ARTICLE);

    expect(deleteKnowledgePage).not.toHaveBeenCalled();
  });
});
