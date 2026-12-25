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

import { getEncodedFqn } from '../../../../utils/StringUtils';
import { AxiosError } from 'axios';
import { useEffect, useState, useSyncExternalStore } from 'react';
import { EntityType } from '../../../../enums/entity.enum';
import { KnowledgePage } from '../../../../interface/knowledge-center.interface';
import {
  discardContentDraft,
  getContentDraft,
  publishContentDraft,
  saveContentDraft,
} from '../../../../rest/contentDraftAPI';
import { getKnowledgePageByFqn } from '../../../../rest/knowledgeCenterAPI';
import { showErrorToast } from '../../../../utils/ToastUtils';
import { DraftServer, DraftSnapshot } from './draftSync.types';
import { DraftSync } from './draftSync.utils';
import { createLocalTextStore } from './localTextStore.utils';
import { useBackOnlineMessage } from './useBackOnlineMessage';

const TYPE = EntityType.KNOWLEDGE_PAGE;
const NOTHING_LOADED: DraftSnapshot = {
  saveState: 'saved',
  isKeptOnDevice: true,
  hasDraft: false,
  textVersion: 0,
};
const subscribeToNothing = () => () => undefined;
const getNothing = () => NOTHING_LOADED;

const createServer = ({
  id,
  fullyQualifiedName,
}: KnowledgePage): DraftServer => ({
  load: () => getContentDraft(TYPE, id),
  save: (request) => saveContentDraft(TYPE, id, request),
  publish: (revision) => publishContentDraft(TYPE, id, revision),
  discard: () => discardContentDraft(TYPE, id),
  loadPublished: async () =>
    (await getKnowledgePageByFqn(getEncodedFqn(fullyQualifiedName)))
      .description ?? '',
});

/** Loads the shared draft of an article for someone who may edit it, and keeps it saved. */
export const useArticleDraft = (
  article: KnowledgePage | undefined,
  userId: string,
  canEdit: boolean
) => {
  const [sync, setSync] = useState<DraftSync>();
  const [hasFailed, setHasFailed] = useState(false);
  const articleId = article?.id;

  useEffect(() => {
    let isCurrent = true;
    let opened: DraftSync | undefined;
    const open = async (page: KnowledgePage) => {
      const server = createServer(page);
      try {
        const draft = await server.load();
        if (isCurrent) {
          opened = new DraftSync(
            page.id,
            draft,
            server,
            createLocalTextStore(userId)
          );
          setSync(opened);
        }
      } catch (error) {
        if (isCurrent) {
          setHasFailed(true);
          showErrorToast(error as AxiosError);
        }
      }
    };
    if (article && canEdit) {
      void open(article);
    }

    return () => {
      isCurrent = false;
      opened?.dispose();
      setSync(undefined);
      setHasFailed(false);
    };
    // The article object changes with every saved field; only another article has another draft.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [articleId, userId, canEdit]);

  useEffect(() => {
    const sendUnsent = () => void sync?.flush().catch(() => undefined);
    window.addEventListener('online', sendUnsent);

    return () => window.removeEventListener('online', sendUnsent);
  }, [sync]);

  const snapshot = useSyncExternalStore(
    sync?.subscribe ?? subscribeToNothing,
    sync?.getSnapshot ?? getNothing
  );

  useBackOnlineMessage(snapshot.saveState);

  return { sync, snapshot, hasFailed };
};
