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
import classNames from 'classnames';
import { FC, useCallback, useMemo, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { KnowledgePage } from '../../../../interface/knowledge-center.interface';
import DocumentTitle from '../../../common/DocumentTitle/DocumentTitle';
import ArticleContent from './ArticleContent';
import ArticleContents from './ArticleContents';
import ArticleHeader from './ArticleHeader';
import { ARTICLE_STYLES } from './ArticlePage.styles';
import { ArticleChange, ArticlePanel } from './ArticlePage.types';
import { getArticleCrumbs, getPublishableVersion } from './ArticlePage.utils';
import ArticleSidePanel from './ArticleSidePanel';
import { DraftSnapshot } from './draftSync.types';
import { DraftSync } from './draftSync.utils';
import EditorNotes from './EditorNotes';
import ReviewColumn from './ReviewColumn';
import { useArticleComment } from './useArticleComment';
import { useArticleMode } from './useArticleMode';
import { useArticlePanel } from './useArticlePanel';
import { useArticleReviewing } from './useArticleReviewing';
import { useArticleSocial } from './useArticleSocial';
import { useMaximized } from './useMaximized';
import { useVersions } from './useVersions';
import VersionBar from './VersionBar';

interface ArticleDocumentProps {
  article: KnowledgePage;
  title: string;
  /** Unset for someone who may not edit the text. */
  sync?: DraftSync;
  snapshot: DraftSnapshot;
  canComment: boolean;
  canSuggest: boolean;
  canEditStatus: boolean;
  canEditTitle: boolean;
  canPublish: boolean;
  /** Also what lets someone bring the article back. */
  canDelete: boolean;
  canRestore: boolean;
  onArticleChange: ArticleChange;
  onPublish: () => Promise<void>;
  onRestored: () => void;
  onRetrySave: () => void;
  onTitleChange: (title: string) => void;
}

/** An article on screen: header, title, status, details and text. */
const ArticleDocument: FC<ArticleDocumentProps> = ({
  article,
  title,
  sync,
  snapshot,
  canComment,
  canSuggest,
  canEditStatus,
  canEditTitle,
  canPublish,
  canDelete,
  canRestore,
  onArticleChange,
  onPublish,
  onRestored,
  onRetrySave,
  onTitleChange,
}) => {
  const { t } = useTranslation();
  const { mode, modes, setMode } = useArticleMode({
    canEdit: Boolean(sync),
    canSuggest,
    canComment,
    isArchived: article.deleted,
  });
  const scrollerRef = useRef<HTMLDivElement>(null);
  const social = useArticleSocial(article, onArticleChange);
  const [isMaximized, setIsMaximized] = useMaximized();
  const [editor, setEditor] = useState<Editor | null>(null);
  const reviewing = useArticleReviewing(article, editor, mode, {
    sync,
    canComment,
    onRightsChanged: onRestored,
  });
  const { composer } = reviewing;
  const { panel, setPanel, selectInText } = useArticlePanel({
    isComposing: composer.composing !== undefined,
    select: reviewing.select,
    selectedId: reviewing.selectedId,
  });
  const history = useVersions(article, editor, panel === 'history');
  const { viewed, showNow, restore } = history;

  const handlePanelChange = useCallback(
    (next?: ArticlePanel) => {
      setPanel(next);
      showNow();
    },
    [setPanel, showNow]
  );

  const composeOnArticle = useArticleComment({
    canComment,
    mode,
    start: composer.startOnArticle,
    onPanelChange: handlePanelChange,
  });

  const handleRestore = useCallback(() => {
    restore();
    setMode('editing');
  }, [restore, setMode]);

  const crumbs = useMemo(() => getArticleCrumbs(t, article), [article, t]);
  const name = title || t('label.untitled');

  return (
    <main
      className={classNames(ARTICLE_STYLES.page, {
        'tw:fixed! tw:inset-0 tw:z-50': isMaximized,
      })}
      data-testid="article-page">
      <DocumentTitle title={name} />
      <ArticleHeader
        article={article}
        canDelete={canDelete}
        crumbs={crumbs}
        isMaximized={isMaximized}
        mode={mode}
        modes={modes}
        name={name}
        nextVersion={getPublishableVersion(
          article.version,
          canPublish && snapshot.hasDraft && !viewed
        )}
        openReviewCount={reviewing.openCount}
        panel={panel}
        saveStatus={{
          state: snapshot.saveState,
          isKeptOnDevice: snapshot.isKeptOnDevice,
          hasDraft: snapshot.hasDraft,
          savedAt: snapshot.savedAt,
        }}
        social={social}
        onComposeOnArticle={composeOnArticle}
        onMaximizedChange={setIsMaximized}
        onModeChange={setMode}
        onPanelChange={handlePanelChange}
        onPublish={onPublish}
        onRetrySave={onRetrySave}
      />
      {viewed && (
        <VersionBar
          compare={history.compare}
          version={viewed}
          onBack={showNow}
          onCompareChange={history.setCompare}
          onRestore={sync && handleRestore}
        />
      )}
      {sync && !viewed && (
        <EditorNotes
          editor={editor}
          recoveredFrom={snapshot.recoveredFrom}
          sync={sync}
        />
      )}
      <div className="tw:relative tw:flex tw:min-h-0 tw:flex-1 tw:max-[1100px]:flex-wrap tw:max-[1100px]:overflow-auto">
        <ArticleContents scrollerRef={scrollerRef} title={name} />
        <div
          className="tw:flex tw:h-full tw:min-w-0 tw:flex-1 tw:items-start tw:overflow-auto tw:max-[1100px]:flex-wrap"
          ref={scrollerRef}>
          <ArticleContent
            article={article}
            canComment={canComment}
            canEditStatus={canEditStatus}
            canEditTitle={canEditTitle}
            canPublish={canPublish}
            canRestore={canRestore}
            canSuggest={canSuggest}
            editor={editor}
            history={history}
            isMaximized={isMaximized}
            mode={mode}
            reviewing={reviewing}
            snapshot={snapshot}
            social={social}
            sync={sync}
            title={title}
            onArticleChange={onArticleChange}
            onEditorReady={setEditor}
            onRestored={onRestored}
            onReviewSelect={selectInText}
            onTitleChange={onTitleChange}
          />
          {panel === 'comments' && (
            <ReviewColumn
              canAskAgent={canSuggest}
              canDecide={reviewing.canDecide}
              canUndoChanges={reviewing.decidesOnChanges}
              composing={composer.composing}
              editor={editor}
              isEditor={Boolean(sync)}
              loadState={reviewing.loadState}
              reviews={reviewing.shown}
              selectedId={reviewing.selectedId}
              onAccept={reviewing.accept}
              onCancelNew={composer.cancel}
              onComposeOnArticle={composeOnArticle}
              onHideDecided={reviewing.hideDecided}
              onReject={reviewing.reject}
              onReload={reviewing.reload}
              onReply={reviewing.reply}
              onResolve={reviewing.resolve}
              onSelect={reviewing.select}
              onSubmitNew={composer.submit}
              onUndo={reviewing.undo}
            />
          )}
        </div>
        <ArticleSidePanel
          article={article}
          editor={editor}
          hasDraft={snapshot.hasDraft}
          history={history}
          isEditing={mode === 'editing'}
          panel={panel}
          reviewing={reviewing}
          title={name}
          onClose={() => handlePanelChange('comments')}
        />
      </div>
    </main>
  );
};

export default ArticleDocument;
