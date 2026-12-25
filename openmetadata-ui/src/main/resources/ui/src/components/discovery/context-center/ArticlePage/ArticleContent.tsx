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
import { FC, lazy, useCallback, useRef } from 'react';
import { EntityType } from '../../../../enums/entity.enum';
import { KnowledgePage } from '../../../../interface/knowledge-center.interface';
import { EntityAttachmentProvider } from '../../../common/EntityDescription/EntityAttachmentProvider/EntityAttachmentProvider';
import withSuspenseFallback from '../../../AppRouter/withSuspenseFallback';
import ArticleBody from './ArticleBody';
import ArticleEnd from './ArticleEnd';
import ArticleHeading from './ArticleHeading';
import { ARTICLE_STYLES } from './ArticlePage.styles';
import { countAccepted } from './ArticlePage.utils';
import ArticleTools from './ArticleTools';
import { ArticleMode, ArticleSocialActions } from './ArticlePage.types';
import { DraftSnapshot } from './draftSync.types';
import { DraftSync } from './draftSync.utils';
import { useArticleReviewing } from './useArticleReviewing';
import { useVersions } from './useVersions';

const TwoEdits = withSuspenseFallback(lazy(() => import('./TwoEdits')));
const VersionText = withSuspenseFallback(lazy(() => import('./VersionText')));

interface ArticleContentProps {
  article: KnowledgePage;
  title: string;
  /** Unset for someone who may not edit the text. */
  sync?: DraftSync;
  snapshot: DraftSnapshot;
  mode: ArticleMode;
  isMaximized: boolean;
  canEditTitle: boolean;
  canRestore: boolean;
  social: ArticleSocialActions;
  editor: Editor | null;
  reviewing: ReturnType<typeof useArticleReviewing>;
  history: ReturnType<typeof useVersions>;
  onEditorReady: (editor: Editor | null) => void;
  onRestored: () => void;
  /** For a click on marked words. */
  onReviewSelect: (id: string) => void;
  onTitleChange: (title: string) => void;
}

/** The draft for someone who edits, the published text for everyone else. */
const getShownText = (article: KnowledgePage, sync?: DraftSync) =>
  sync?.getText() ?? article.description ?? '';

/** The title and the text, or an older version of the text to read. */
const ArticleContent: FC<ArticleContentProps> = ({
  article,
  title,
  sync,
  snapshot,
  mode,
  isMaximized,
  canEditTitle,
  canRestore,
  social,
  editor,
  reviewing,
  history: { viewed, compare },
  onEditorReady,
  onRestored,
  onReviewSelect,
  onTitleChange,
}) => {
  const documentRef = useRef<HTMLDivElement>(null);

  const text = getShownText(article, sync);
  const isBehind = Boolean(viewed) || snapshot.otherText !== undefined;

  const handleTextChange = useCallback(
    (text: string) => sync?.change(text),
    [sync]
  );

  return (
    <div className={ARTICLE_STYLES.document} ref={documentRef}>
      <ArticleHeading
        acceptedCount={countAccepted(reviewing.all, snapshot.startedAt)}
        article={article}
        canEditTitle={canEditTitle && mode === 'editing' && !viewed}
        canRestore={canRestore}
        hasDraft={snapshot.hasDraft}
        social={social}
        title={title}
        viewedVersion={viewed?.version}
        onRestored={onRestored}
        onTitleChange={onTitleChange}
      />
      {editor && viewed && (
        <VersionText compare={compare} editor={editor} version={viewed} />
      )}
      {!viewed && (
        <TwoEdits editor={editor} otherText={snapshot.otherText} sync={sync} />
      )}
      {/* Stays in place behind another text, with what was typed and its undo. */}
      <div hidden={isBehind}>
        <EntityAttachmentProvider
          entityFqn={article.fullyQualifiedName}
          entityType={EntityType.KNOWLEDGE_PAGE}>
          <ArticleBody
            key={article.id}
            marks={reviewing.marks}
            mode={mode}
            text={text}
            textVersion={snapshot.textVersion}
            onChange={handleTextChange}
            onEditorReady={onEditorReady}
            onReviewAccept={(id) => reviewing.accept([id])}
            onReviewReject={reviewing.reject}
            onReviewSelect={onReviewSelect}
            onUndoDecision={reviewing.undoLast}
          />
        </EntityAttachmentProvider>
      </div>
      {editor && !isBehind && (
        <ArticleTools
          composer={reviewing.composer}
          documentRef={documentRef}
          editor={editor}
          mode={mode}
        />
      )}
      {!viewed && (
        <ArticleEnd article={article} isMaximized={isMaximized} text={text} />
      )}
    </div>
  );
};

export default ArticleContent;
