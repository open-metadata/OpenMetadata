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

import { useEffect } from 'react';
import { removeArticleIfUntouched } from '../utils/NewArticle.utils';
import { useContextCenterMenuStore } from './useContextCenterMenuStore';

const handleLeave = (fqn: string) => {
  const { newArticle, openArticleFqn, setNewArticle } =
    useContextCenterMenuStore.getState();
  // A tab, the version page and a live refresh mount the page again for the same article.
  if (openArticleFqn !== fqn && newArticle?.fqn === fqn) {
    setNewArticle(undefined);
    void removeArticleIfUntouched(newArticle);
  }
};

/** Removes the article created last if the person leaves its page without putting anything in it. */
export const useNewArticleCleanup = (fqn: string, isEnabled: boolean) => {
  useEffect(() => {
    const { setOpenArticleFqn } = useContextCenterMenuStore.getState();
    const isTracked = isEnabled && Boolean(fqn);
    if (isTracked) {
      setOpenArticleFqn(fqn);
    }

    return () => {
      if (isTracked) {
        setOpenArticleFqn(undefined);
        // Later than this commit, so the next page is mounted and typed text is in the draft.
        setTimeout(() => handleLeave(fqn));
      }
    };
  }, [fqn, isEnabled]);
};
