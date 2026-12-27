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

import { useCallback } from 'react';
import { ArticleMode, ArticlePanel } from './ArticlePage.types';

export type ComposeOnArticle = (kind: 'ask' | 'comment') => void;

interface ArticleCommentInput {
  canComment: boolean;
  mode: ArticleMode;
  start: ComposeOnArticle;
  onPanelChange: (panel: ArticlePanel) => void;
}

/** Starts a comment on the whole article beside the text; unset for someone who only reads. */
export const useArticleComment = ({
  canComment,
  mode,
  start,
  onPanelChange,
}: ArticleCommentInput): ComposeOnArticle | undefined => {
  const compose = useCallback<ComposeOnArticle>(
    (kind) => {
      onPanelChange('comments');
      start(kind);
    },
    [onPanelChange, start]
  );

  return canComment && mode !== 'viewing' ? compose : undefined;
};
