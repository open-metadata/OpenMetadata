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

const EDITOR_MODES: ArticleMode[] = ['editing', 'suggesting', 'viewing'];
const READER_MODES: ArticleMode[] = ['suggesting', 'viewing'];

/** How the article is being used; someone without edit rights is never offered Editing. */
export const useArticleMode = (canEdit: boolean) => {
  const [mode, setMode] = useState<ArticleMode>(
    canEdit ? 'editing' : 'viewing'
  );

  return { mode, modes: canEdit ? EDITOR_MODES : READER_MODES, setMode };
};
