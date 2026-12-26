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
import { Button, toast } from '@openmetadata/ui-core-components';
import { AxiosError } from 'axios';
import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { KnowledgePage } from '../../../../interface/knowledge-center.interface';
import {
  deleteKnowledgePage,
  restoreKnowledgePage,
} from '../../../../rest/knowledgeCenterAPI';
import { refreshArticleCountAndMenu } from '../../../../utils/ContextCenterPureUtils';
import { removeFromKnowledgeCenterRecentViewed } from '../../../../utils/KnowledgePageUtils';
import { showErrorToast, showSuccessToast } from '../../../../utils/ToastUtils';
import { getIdsInside, getTopmostArticles } from './articleChanges.utils';

/** Long enough to notice that the wrong articles were picked. */
const UNDO_TIMEOUT_MS = 9000;

/**
 * Moves articles to the archive, brings them back, or deletes them for good. Each takes its
 * sub-articles along. One that fails does not stop the others.
 */
export const useArticleArchive = (
  /** What the list shows; sub-articles among it leave and return with their article. */
  listed: KnowledgePage[],
  /** Reads the list again, without the articles that left it and with those that came back. */
  onChanged: (removedIds: string[], returnedIds?: string[]) => void
) => {
  const { t } = useTranslation();
  const [isApplying, setIsApplying] = useState(false);

  const applyToAll = async (
    articles: KnowledgePage[],
    change: (id: string) => Promise<unknown>
  ) => {
    setIsApplying(true);
    const topmost = getTopmostArticles(articles);
    const results = await Promise.allSettled(
      topmost.map(({ id }) => change(id))
    );
    const failure = results.find(
      (result): result is PromiseRejectedResult => result.status === 'rejected'
    );
    if (failure) {
      showErrorToast(failure.reason as AxiosError);
    }
    refreshArticleCountAndMenu();
    setIsApplying(false);

    return topmost.filter((_, index) => results[index].status === 'fulfilled');
  };

  const undo = async (archived: KnowledgePage[]) => {
    const restored = await applyToAll(archived, restoreKnowledgePage);
    onChanged([], getIdsInside(listed, restored));
  };

  /** The undo is a restore, which asks for more rights than archiving. */
  const archive = async (articles: KnowledgePage[], canUndo: boolean) => {
    const archived = await applyToAll(articles, (id) =>
      deleteKnowledgePage(id, true, false)
    );
    archived.forEach(({ id }) => removeFromKnowledgeCenterRecentViewed(id));
    if (archived.length > 0) {
      const key = toast.success(
        <>
          {t('message.articles-moved-to-archive', { count: archived.length })}{' '}
          {canUndo && (
            <Button
              className="tw:ml-2"
              color="link-color"
              data-testid="undo-archive"
              size="sm"
              onClick={() => {
                toast.dismiss(key);
                void undo(archived);
              }}>
              {t('label.undo')}
            </Button>
          )}
        </>,
        { timeout: UNDO_TIMEOUT_MS }
      );
    }
    onChanged(getIdsInside(listed, archived));
  };

  const restore = async (articles: KnowledgePage[]) => {
    const restored = await applyToAll(articles, restoreKnowledgePage);
    if (restored.length > 0) {
      showSuccessToast(
        t('message.articles-restored', { count: restored.length })
      );
    }
    onChanged(getIdsInside(listed, restored));
  };

  const deleteForever = async (articles: KnowledgePage[]) => {
    const deleted = await applyToAll(articles, (id) =>
      deleteKnowledgePage(id, true, true)
    );
    if (deleted.length > 0) {
      showSuccessToast(
        t('message.articles-deleted-forever', { count: deleted.length })
      );
    }
    onChanged(getIdsInside(listed, deleted));
  };

  return { archive, deleteForever, isApplying, restore };
};
