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
const ARCHIVED_MODES: ArticleMode[] = ['viewing'];

/**
 * How the article is being used. Someone without edit rights is never offered Editing, and an
 * archived article can only be read.
 */
export const useArticleMode = (canEdit: boolean, isArchived = false) => {
  const [mode, setMode] = useState<ArticleMode>(
    canEdit ? 'editing' : 'viewing'
  );

  const writingModes = canEdit ? EDITOR_MODES : READER_MODES;

  return {
    mode: isArchived ? 'viewing' : mode,
    modes: isArchived ? ARCHIVED_MODES : writingModes,
    setMode,
  };
};
