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

import { isEmpty } from 'lodash';
import {
  ArticleDraft,
  useArticleDraftStore,
} from '../hooks/useArticleDraftStore';
import { KnowledgePage } from '../interface/knowledge-center.interface';
import {
  deleteKnowledgePage,
  getKnowledgePageByFqn,
} from '../rest/knowledgeCenterAPI';
import { refreshArticleCountAndMenu } from './ContextCenterPureUtils';
import { removeFromKnowledgeCenterRecentViewed } from './KnowledgePageUtils';
import { getEncodedFqn } from './StringUtils';

/** What the editor holds before anything is written; any other markup, such as an image, counts. */
const EMPTY_BODIES = new Set(['', '<p></p>']);

const hasNoText = ({
  displayName = '',
  description = '',
}: Pick<ArticleDraft, 'description' | 'displayName'>): boolean =>
  !displayName.trim() && EMPTY_BODIES.has(description.trim());

export const isUntouchedArticle = (page: KnowledgePage): boolean =>
  hasNoText(page) &&
  [
    page.tags,
    page.relatedEntities,
    page.children,
    page.reviewers,
    page.dataProducts,
  ].every(isEmpty);

/**
 * Deletes an article that was created and left with nothing in it. Text typed but not saved yet
 * is in the local draft; everything else is read from the server, since the delete is permanent.
 */
export const removeArticleIfUntouched = async ({
  id,
  fqn,
}: {
  id: string;
  fqn: string;
}): Promise<void> => {
  const draft = useArticleDraftStore.getState().getDraft(id);
  if (draft && !hasNoText(draft)) {
    return;
  }

  try {
    const page = await getKnowledgePageByFqn(getEncodedFqn(fqn), {
      fields: 'tags,relatedEntities,children,reviewers,dataProducts',
    });
    if (isUntouchedArticle(page)) {
      await deleteKnowledgePage(id, false, true);
      removeFromKnowledgeCenterRecentViewed(id);
      refreshArticleCountAndMenu();
    }
  } catch {
    // Already deleted, or not theirs to delete: an empty draft left behind does no harm.
  }
};
