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

import { useCallback, useRef, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { PagePlacement } from '../interface/knowledge-center.interface';
import { createArticleKnowledgePage } from '../utils/ContextCenterPureUtils';
import { useApplicationStore } from './useApplicationStore';

/** Creates an empty article and opens it. A second click while one is made does not add another. */
export const useCreateArticle = () => {
  const navigate = useNavigate();
  const userId = useApplicationStore((state) => state.currentUser?.id ?? '');
  const [isCreating, setIsCreating] = useState(false);
  const isBusy = useRef(false);

  const createArticle = useCallback(
    async (placement: PagePlacement) => {
      if (isBusy.current) {
        return;
      }
      isBusy.current = true;
      setIsCreating(true);
      await createArticleKnowledgePage(userId, navigate, undefined, placement);
      isBusy.current = false;
      setIsCreating(false);
    },
    [navigate, userId]
  );

  return { createArticle, isCreating };
};
