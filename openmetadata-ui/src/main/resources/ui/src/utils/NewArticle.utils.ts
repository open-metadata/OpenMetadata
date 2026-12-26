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

import { isEmpty, isEqual } from 'lodash';
import { createLocalTextStore } from '../components/discovery/context-center/ArticlePage/localTextStore.utils';
import { EntityType } from '../enums/entity.enum';
import { useApplicationStore } from '../hooks/useApplicationStore';
import {
  ArticleDraft,
  useArticleDraftStore,
} from '../hooks/useArticleDraftStore';
import {
  NewArticle,
  useContextCenterMenuStore,
} from '../hooks/useContextCenterMenuStore';
import { KnowledgePage } from '../interface/knowledge-center.interface';
import { getContentDraft } from '../rest/contentDraftAPI';
import { getInlineReviews } from '../rest/inlineReviewAPI';
import {
  deleteKnowledgePage,
  getKnowledgePageByFqn,
} from '../rest/knowledgeCenterAPI';
import {
  getOwnersAndDomains,
  refreshArticleCountAndMenu,
} from './ContextCenterPureUtils';
import { removeFromKnowledgeCenterRecentViewed } from './KnowledgePageUtils';
import { getEncodedFqn } from './StringUtils';

/** What the editor holds before anything is written; any other markup, such as an image, counts. */
const EMPTY_BODIES = new Set(['', '<p></p>']);

const hasNoText = ({
  displayName = '',
  description = '',
}: Pick<ArticleDraft, 'description' | 'displayName'>): boolean =>
  !displayName.trim() && EMPTY_BODIES.has(description.trim());

/** Nothing was put in the article, and its owners and domains are those it was created with. */
export const isUntouchedArticle = (
  page: KnowledgePage,
  ownersAndDomains: string[]
): boolean =>
  hasNoText(page) &&
  isEqual(getOwnersAndDomains(page), ownersAndDomains) &&
  [
    page.tags,
    page.relatedEntities,
    page.children,
    page.reviewers,
    page.dataProducts,
    page.certification,
  ].every(isEmpty);

/** What was typed on this device and may not have reached the server yet. */
const getTypedHere = (id: string, fqn: string): Partial<ArticleDraft>[] => {
  const userId = useApplicationStore.getState().currentUser?.id ?? '';
  const { typedTitle } = useContextCenterMenuStore.getState();

  return [
    useArticleDraftStore.getState().getDraft(id) ?? {},
    { description: createLocalTextStore(userId).read(id)?.content },
    { displayName: typedTitle?.fqn === fqn ? typedTitle.title : undefined },
  ];
};

/**
 * Deletes an article that was created and left with nothing in it. Text typed but not saved yet
 * is on this device; everything else is read from the server, since the delete is permanent.
 */
export const removeArticleIfUntouched = async ({
  id,
  fqn,
  ownersAndDomains,
}: NewArticle): Promise<void> => {
  if (!getTypedHere(id, fqn).every(hasNoText)) {
    return;
  }

  try {
    const [page, draft, reviews] = await Promise.all([
      getKnowledgePageByFqn(getEncodedFqn(fqn), {
        fields:
          'owners,domains,tags,relatedEntities,children,reviewers,dataProducts,certification',
      }),
      getContentDraft(EntityType.KNOWLEDGE_PAGE, id),
      getInlineReviews(EntityType.KNOWLEDGE_PAGE, id),
    ]);
    if (
      isUntouchedArticle(page, ownersAndDomains) &&
      hasNoText({ description: draft.content }) &&
      isEmpty(reviews)
    ) {
      await deleteKnowledgePage(id, false, true);
      removeFromKnowledgeCenterRecentViewed(id);
      refreshArticleCountAndMenu();
    }
  } catch {
    // Already deleted, or not theirs to delete: an empty draft left behind does no harm.
  }
};
