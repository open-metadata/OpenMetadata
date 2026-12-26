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

import {
  ArticleComment,
  ArticleFullPage,
  ArticleHistory,
  ArticleMarkdown,
} from '@openmetadata/ui-core-components/icons';
import { FC, useCallback } from 'react';
import { useTranslation } from 'react-i18next';
import { KnowledgePage } from '../../../../interface/knowledge-center.interface';
import ArticleModeMenu from './ArticleModeMenu';
import ArticleMoreMenu from './ArticleMoreMenu';
import { ARTICLE_BUTTON, ARTICLE_STYLES } from './ArticlePage.styles';
import {
  ArticleCrumb,
  ArticleMode,
  ArticlePanel,
  ArticleSaveStatus,
  ArticleSocialActions,
} from './ArticlePage.types';
import ArticlePlace from './ArticlePlace';
import PublishArticle from './PublishArticle';
import SaveStatus from './SaveStatus';
import { ComposeOnArticle } from './useArticleComment';

interface ArticleHeaderProps {
  article: KnowledgePage;
  canDelete: boolean;
  social: ArticleSocialActions;
  name: string;
  crumbs: ArticleCrumb[];
  isMaximized: boolean;
  mode: ArticleMode;
  /** The modes this person may use; someone without edit rights never gets Editing. */
  modes: ArticleMode[];
  openReviewCount: number;
  panel?: ArticlePanel;
  /** The version publishing would create; unset when there is nothing to publish. */
  nextVersion?: string;
  saveStatus: ArticleSaveStatus;
  /** Unset for someone who only reads. */
  onComposeOnArticle?: ComposeOnArticle;
  onMaximizedChange: (isMaximized: boolean) => void;
  onModeChange: (mode: ArticleMode) => void;
  onPanelChange: (panel?: ArticlePanel) => void;
  onPublish: () => Promise<void>;
  onRetrySave: () => void;
}

const ArticleHeader: FC<ArticleHeaderProps> = ({
  article,
  canDelete,
  social,
  name,
  crumbs,
  isMaximized,
  mode,
  modes,
  openReviewCount,
  panel,
  nextVersion,
  saveStatus,
  onComposeOnArticle,
  onMaximizedChange,
  onModeChange,
  onPanelChange,
  onPublish,
  onRetrySave,
}) => {
  const { t } = useTranslation();
  const togglePanel = useCallback(
    (next: ArticlePanel, fallback?: ArticlePanel) =>
      onPanelChange(panel === next ? fallback : next),
    [onPanelChange, panel]
  );

  return (
    <header className={ARTICLE_STYLES.header} data-testid="article-header">
      <ArticlePlace
        crumbs={crumbs}
        isMaximized={isMaximized}
        name={name}
        onExit={() => onMaximizedChange(false)}
      />
      {modes.includes('editing') && (
        <SaveStatus
          status={saveStatus}
          onOpenHistory={() => onPanelChange('history')}
          onRetry={onRetrySave}
        />
      )}
      <div className="tw:flex-1" />
      <ArticleModeMenu mode={mode} modes={modes} onChange={onModeChange} />
      <button
        aria-pressed={panel === 'comments'}
        className={
          panel === 'comments' ? ARTICLE_BUTTON.quietOn : ARTICLE_BUTTON.quiet
        }
        type="button"
        onClick={() => togglePanel('comments')}>
        <ArticleComment size={16} />
        {openReviewCount > 0
          ? t('label.comments-with-count', { count: openReviewCount })
          : t('label.comment-plural')}
      </button>
      <button
        aria-pressed={panel === 'markdown'}
        className={
          panel === 'markdown' ? ARTICLE_BUTTON.quietOn : ARTICLE_BUTTON.quiet
        }
        type="button"
        onClick={() => togglePanel('markdown', 'comments')}>
        <ArticleMarkdown size={17} />
        {t('label.markdown')}
      </button>
      <button
        aria-label={t('label.version-history')}
        aria-pressed={panel === 'history'}
        className={
          panel === 'history' ? ARTICLE_BUTTON.iconOn : ARTICLE_BUTTON.icon
        }
        type="button"
        onClick={() => togglePanel('history', 'comments')}>
        <ArticleHistory size={18} />
      </button>
      {!isMaximized && (
        <button
          className={ARTICLE_BUTTON.quiet}
          type="button"
          onClick={() => onMaximizedChange(true)}>
          <ArticleFullPage size={16} />
          {t('label.maximize')}
        </button>
      )}
      {nextVersion && mode === 'editing' && (
        <PublishArticle
          isBlocked={saveStatus.state === 'conflict'}
          version={nextVersion}
          onPublish={onPublish}
        />
      )}
      {!article.deleted && (
        <ArticleMoreMenu
          article={article}
          canDelete={canDelete}
          social={social}
          onComposeOnArticle={onComposeOnArticle}
        />
      )}
    </header>
  );
};

export default ArticleHeader;
