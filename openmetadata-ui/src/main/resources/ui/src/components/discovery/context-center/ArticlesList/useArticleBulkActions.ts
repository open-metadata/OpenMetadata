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
import { useQueryClient } from '@tanstack/react-query';
import { AxiosError } from 'axios';
import { Operation } from 'fast-json-patch';
import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { EntityReference } from '../../../../generated/entity/type';
import { TagLabel } from '../../../../generated/type/tagLabel';
import { KnowledgePage } from '../../../../interface/knowledge-center.interface';
import { patchKnowledgePage } from '../../../../rest/knowledgeCenterAPI';
import { CONTEXT_CENTER_MENU_ARTICLES_QUERY_KEY } from '../../../../utils/ContextCenterQueryKeys';
import { showErrorToast, showSuccessToast } from '../../../../utils/ToastUtils';
import {
  getDomainPatch,
  getIdsInside,
  getMovePatch,
  getTagPatch,
  getTopmostArticles,
} from './articleChanges.utils';

interface ArticleBulkActionsOptions {
  /** The full name of the folder the list shows, together with everything under it. */
  folderFqn?: string;
  selected: KnowledgePage[];
  /** Reads the list again; the given articles are no longer part of it. */
  onChanged: (removedIds: string[]) => void;
}

/** Moves the selected articles, or sets their domain or tags. One that fails does not stop the others. */
export const useArticleBulkActions = ({
  folderFqn,
  selected,
  onChanged,
}: ArticleBulkActionsOptions) => {
  const { t } = useTranslation();
  const queryClient = useQueryClient();
  const [isApplying, setIsApplying] = useState(false);
  const entity = t('label.article-plural');

  const patchAll = async (
    articles: KnowledgePage[],
    getPatch: (article: KnowledgePage) => Operation[],
    successKey: string,
    errorKey: string
  ) => {
    setIsApplying(true);
    const changes = articles
      .map((article) => ({ id: article.id, patch: getPatch(article) }))
      .filter(({ patch }) => patch.length > 0);
    const results = await Promise.allSettled(
      changes.map(({ id, patch }) => patchKnowledgePage(id, patch))
    );
    const failure = results.find(({ status }) => status === 'rejected');
    if (failure) {
      showErrorToast(
        (failure as PromiseRejectedResult).reason as AxiosError,
        t(errorKey, { entity })
      );
    } else if (changes.length > 0) {
      showSuccessToast(t(successKey, { entity }));
    }
    void queryClient.invalidateQueries({
      queryKey: CONTEXT_CENTER_MENU_ARTICLES_QUERY_KEY,
    });
    setIsApplying(false);

    return changes
      .filter((_, index) => results[index].status === 'fulfilled')
      .map(({ id }) => id);
  };

  const move = async (folder?: KnowledgePage) => {
    // What is under a moved article moves with it, and stays under it.
    const topmost = getTopmostArticles(selected);
    const movedIds = await patchAll(
      topmost,
      (article) => getMovePatch(article, folder),
      'message.entity-moved-successfully',
      'server.move-entity-error'
    );
    const isStillInside =
      !folderFqn ||
      folder?.fullyQualifiedName === folderFqn ||
      folder?.fullyQualifiedName.startsWith(`${folderFqn}.`);
    const moved = topmost.filter(({ id }) => movedIds.includes(id));
    onChanged(isStillInside ? [] : getIdsInside(selected, moved));
  };

  const addTags = async (tags: TagLabel[]) => {
    await patchAll(
      selected,
      (article) => getTagPatch(article, tags),
      'server.entity-updated-success',
      'server.entity-updating-error'
    );
    onChanged([]);
  };

  const setDomain = async (domain: EntityReference) => {
    await patchAll(
      selected,
      (article) => getDomainPatch(article, domain),
      'server.entity-updated-success',
      'server.entity-updating-error'
    );
    onChanged([]);
  };

  return { addTags, isApplying, move, setDomain };
};
