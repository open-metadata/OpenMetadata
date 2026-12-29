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

import type { Editor } from '@tiptap/core';
import { FC, lazy } from 'react';
import { KnowledgePage } from '../../../../interface/knowledge-center.interface';
import withSuspenseFallback from '../../../AppRouter/withSuspenseFallback';
import { ArticlePanel } from './ArticlePage.types';
import { useArticleReviewing } from './useArticleReviewing';
import { useVersions } from './useVersions';

const MarkdownPanel = withSuspenseFallback(
  lazy(() => import('./MarkdownPanel'))
);
const VersionHistoryPanel = withSuspenseFallback(
  lazy(() => import('./VersionHistoryPanel'))
);

interface ArticleSidePanelProps {
  panel?: ArticlePanel;
  article: KnowledgePage;
  title: string;
  editor: Editor | null;
  hasDraft: boolean;
  isEditing: boolean;
  history: ReturnType<typeof useVersions>;
  reviewing: Pick<
    ReturnType<typeof useArticleReviewing>,
    'add' | 'openReviews'
  >;
  onClose: () => void;
}

/** What is docked beside the article and stays in place while the article scrolls. */
const ArticleSidePanel: FC<ArticleSidePanelProps> = ({
  panel,
  article,
  title,
  editor,
  hasDraft,
  isEditing,
  history,
  reviewing,
  onClose,
}) => {
  if (panel === 'history' && editor) {
    return (
      <VersionHistoryPanel
        hasDraft={hasDraft}
        isError={history.isError}
        schema={editor.schema}
        versions={history.versions}
        viewed={history.viewed}
        onClose={onClose}
        onShowNow={history.showNow}
        onView={history.view}
      />
    );
  }

  return panel === 'markdown' && editor ? (
    <MarkdownPanel
      article={article}
      editor={editor}
      hasDraft={hasDraft}
      isReadOnly={!isEditing}
      reviews={reviewing.openReviews}
      title={title}
      onAddReview={reviewing.add}
    />
  ) : null;
};

export default ArticleSidePanel;
