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

import { useCallback, useEffect, useState } from 'react';
import { ArticlePanel } from './ArticlePage.types';
import { TYPING_ID } from './reviewMarks';

interface ReviewingState {
  selectedId?: string;
  isComposing: boolean;
  select: (id: string) => void;
}

/** Which panel is open beside the text. Reviewing opens the comments, where its cards are. */
export const useArticlePanel = ({
  selectedId,
  isComposing,
  select,
}: ReviewingState) => {
  const [panel, setPanel] = useState<ArticlePanel | undefined>('comments');
  const isTyping = selectedId === TYPING_ID;

  useEffect(() => {
    if (isComposing) {
      setPanel('comments');
    }
  }, [isComposing]);

  useEffect(() => {
    if (isTyping) {
      setPanel((current) => current ?? 'comments');
    }
  }, [isTyping]);

  /** For a click on marked words. The Markdown stays, which lists the comments too. */
  const selectInText = useCallback(
    (id: string) => {
      select(id);
      setPanel((current) => (current === 'markdown' ? current : 'comments'));
    },
    [select]
  );

  return { panel, setPanel, selectInText };
};
