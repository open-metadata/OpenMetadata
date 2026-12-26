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
import { FC, lazy, useCallback, useMemo, useRef } from 'react';
import { EntityType } from '../../../../enums/entity.enum';
import { KnowledgePage } from '../../../../interface/knowledge-center.interface';
import withSuspenseFallback from '../../../AppRouter/withSuspenseFallback';
import { CatalogPickerContext } from '../../../BlockEditor/Extensions/ArticleBlocks/catalogPicker.context';
import { EntityAttachmentProvider } from '../../../common/EntityDescription/EntityAttachmentProvider/EntityAttachmentProvider';
import ArticleBody from './ArticleBody';
import ArticleEnd from './ArticleEnd';
import ArticleHeading from './ArticleHeading';
import { ARTICLE_STYLES } from './ArticlePage.styles';
import {
  ArticleChange,
  ArticleMode,
  ArticleSocialActions,
} from './ArticlePage.types';
import { countAccepted, getDataAssets } from './ArticlePage.utils';
import ArticleTools from './ArticleTools';
import { DraftSnapshot } from './draftSync.types';
import { DraftSync } from './draftSync.utils';
import SuggestedBlocks from './SuggestedBlocks';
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
  canComment: boolean;
  canSuggest: boolean;
  canEditStatus: boolean;
  canEditTitle: boolean;
  canPublish: boolean;
  canRestore: boolean;
  social: ArticleSocialActions;
  editor: Editor | null;
  reviewing: ReturnType<typeof useArticleReviewing>;
  history: ReturnType<typeof useVersions>;
  onArticleChange: ArticleChange;
  onEditorReady: (editor: Editor | null) => void;
  onRestored: () => void;
  /** For a click on marked words. */
  onReviewSelect: (id: string) => void;
  onTitleChange: (title: string) => void;
}

/** The draft for someone who edits, the published text for everyone else. */
const getShownText = (article: KnowledgePage, sync?: DraftSync) =>
  sync?.getText() ?? article.description ?? '';

/** Whoever may not edit the text starts in Viewing, and may still set some properties. */
const isLocked = (isOlder: boolean, mode: ArticleMode, sync?: DraftSync) =>
  isOlder || (mode === 'viewing' && Boolean(sync));

/** Editing is only there for whoever may edit the text; others change the title in any mode. */
const isTitleLocked = (isOlder: boolean, mode: ArticleMode, sync?: DraftSync) =>
  isOlder || (mode !== 'editing' && Boolean(sync));

/** The title and the text, or an older version of the text to read. */
const ArticleContent: FC<ArticleContentProps> = ({
  article,
  title,
  sync,
  snapshot,
  mode,
  isMaximized,
  canComment,
  canSuggest,
  canEditStatus,
  canEditTitle,
  canPublish,
  canRestore,
  social,
  editor,
  reviewing,
  history: { viewed, compare },
  onArticleChange,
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

  // A block of the text itself is only changed by someone who edits, not by a suggestion.
  const canPick = mode === 'editing';
  const picking = useMemo(
    () => ({ canPick, linkedIds: getDataAssets(article).map(({ id }) => id) }),
    [article, canPick]
  );

  return (
    <div className={ARTICLE_STYLES.document} ref={documentRef}>
      <ArticleHeading
        acceptedCount={countAccepted(reviewing.all, snapshot.startedAt)}
        arePropertiesLocked={isLocked(Boolean(viewed), mode, sync)}
        article={article}
        canEditStatus={canEditStatus}
        canEditTitle={canEditTitle}
        canPublish={canPublish}
        canRestore={canRestore}
        hasDraft={snapshot.hasDraft}
        isEditing={mode === 'editing' && !viewed}
        isTitleLocked={isTitleLocked(Boolean(viewed), mode, sync)}
        social={social}
        title={title}
        viewedVersion={viewed?.version}
        onArticleChange={onArticleChange}
        onRestored={onRestored}
        onTitleChange={onTitleChange}
        onTitleLeave={() => editor?.view.focus()}
      />
      {editor && viewed && (
        <VersionText compare={compare} editor={editor} version={viewed} />
      )}
      {!viewed && (
        <TwoEdits
          editor={editor}
          hasOtherChanged={snapshot.hasOtherChanged}
          otherText={snapshot.otherText}
          sync={sync}
        />
      )}
      {/* Stays in place behind another text, with what was typed and its undo. */}
      <div hidden={isBehind}>
        <EntityAttachmentProvider
          canUploadImages={Boolean(sync)}
          entityFqn={article.fullyQualifiedName}
          entityType={EntityType.KNOWLEDGE_PAGE}>
          <CatalogPickerContext.Provider value={picking}>
            <ArticleBody
              key={article.id}
              marks={reviewing.marks}
              mode={mode}
              newBlock={reviewing.newBlock}
              text={text}
              textVersion={snapshot.textVersion}
              onChange={handleTextChange}
              onEditorReady={onEditorReady}
              onReviewAccept={(id) => reviewing.accept([id])}
              onReviewReject={reviewing.reject}
              onReviewSelect={onReviewSelect}
              onUndoDecision={reviewing.undoLast}
            />
          </CatalogPickerContext.Provider>
          {/* Outside, as what someone suggested is read and not changed. */}
          <SuggestedBlocks
            marks={reviewing.marks}
            newBlock={reviewing.newBlock}
            onAccept={(id) => reviewing.accept([id])}
            onReject={reviewing.reject}
            onSelect={onReviewSelect}
          />
        </EntityAttachmentProvider>
      </div>
      {editor && !isBehind && (
        <ArticleTools
          canComment={canComment}
          canSuggest={canSuggest}
          composer={reviewing.composer}
          documentRef={documentRef}
          editor={editor}
          mode={mode}
          newBlock={reviewing.newBlock}
        />
      )}
      {!viewed && (
        <ArticleEnd article={article} isMaximized={isMaximized} text={text} />
      )}
    </div>
  );
};

export default ArticleContent;
