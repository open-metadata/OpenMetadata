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

import { useState } from 'react';
import { ArticleMode } from './ArticlePage.types';

interface ArticleRights {
  canEdit: boolean;
  canSuggest: boolean;
  canComment: boolean;
  isArchived?: boolean;
}

const getModes = ({
  canEdit,
  canSuggest,
  canComment,
  isArchived,
}: ArticleRights): ArticleMode[] => {
  const modes: ArticleMode[] = ['viewing'];
  if (!isArchived) {
    // One who edits or suggests comments there too.
    const writing: Partial<Record<ArticleMode, boolean>> = {
      editing: canEdit,
      suggesting: canSuggest,
      commenting: canComment && !canEdit && !canSuggest,
    };
    modes.unshift(
      ...(Object.keys(writing) as ArticleMode[]).filter((mode) => writing[mode])
    );
  }

  return modes;
};

/**
 * How the article is being used. A mode someone has no right to is not offered, and an archived
 * article can only be read.
 */
export const useArticleMode = (rights: ArticleRights) => {
  const [mode, setMode] = useState<ArticleMode>(
    rights.canEdit ? 'editing' : 'viewing'
  );
  const modes = getModes(rights);

  return { mode: modes.includes(mode) ? mode : 'viewing', modes, setMode };
};
