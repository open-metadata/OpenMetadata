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

import { AxiosError } from 'axios';
import { useCallback, useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import { useLimitStore } from '../../../../context/LimitsProvider/useLimitsStore';
import { useApplicationStore } from '../../../../hooks/useApplicationStore';
import { PagePlacement } from '../../../../interface/knowledge-center.interface';
import { startArticle } from '../../../../utils/ContextCenterPureUtils';
import { showErrorToast, showInfoToast } from '../../../../utils/ToastUtils';
import { toArticleContent } from './articleSource.utils';
import { UnreadableFileError } from './importFile.utils';
import { ArticleSource } from './NewArticle.types';

/**
 * Creates an article from the text it is given and opens it. One start runs at a time. Whoever
 * leaves while the text is still being written gets no article and stays where they went.
 */
export const useStartArticle = (placement: PagePlacement) => {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const userId = useApplicationStore((state) => state.currentUser?.id ?? '');
  const { getResourceLimit } = useLimitStore();
  const [isStarting, setIsStarting] = useState(false);
  const isGoneRef = useRef(false);

  useEffect(() => {
    isGoneRef.current = false;

    return () => {
      isGoneRef.current = true;
    };
  }, []);

  const start = useCallback(
    async (getSource?: () => Promise<ArticleSource>) => {
      const { href } = globalThis.location;
      // This page stays, hidden, until the next one has loaded; the address changes at once.
      const hasLeft = () =>
        isGoneRef.current || globalThis.location.href !== href;
      setIsStarting(true);
      try {
        const source = await getSource?.();
        const { content, omittedPictures = 0 } = source
          ? await toArticleContent(t, source)
          : {};
        if (hasLeft()) {
          return;
        }
        if (omittedPictures > 0) {
          showInfoToast(
            t('message.pictures-left-out', { count: omittedPictures })
          );
        }
        await startArticle(
          userId,
          (to) => {
            if (!hasLeft()) {
              navigate(to);
            }
          },
          { title: source?.title, content, placement }
        );
        void getResourceLimit('knowledgeCenter', true, true);
      } catch (error) {
        if (!hasLeft()) {
          showErrorToast(
            error instanceof UnreadableFileError
              ? t('message.file-can-not-be-imported', { name: error.message })
              : (error as AxiosError)
          );
        }
      } finally {
        setIsStarting(false);
      }
    },
    [getResourceLimit, navigate, placement, t, userId]
  );

  return { isStarting, start };
};
