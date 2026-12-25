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
  ArticleExitFullPage,
  ArticleFullPage,
  ArticleHistory,
  ArticleMarkdown,
} from '@openmetadata/ui-core-components/icons';
import classNames from 'classnames';
import { FC, Fragment, useCallback } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import { KnowledgePage } from '../../../../interface/knowledge-center.interface';
import { ARTICLE_BUTTON, ARTICLE_STYLES } from './ArticlePage.styles';
import {
  ArticleCrumb,
  ArticleMode,
  ArticlePanel,
  ArticleSaveStatus,
  ArticleSocialActions,
} from './ArticlePage.types';
import ArticleMoreMenu from './ArticleMoreMenu';
import SaveStatus from './SaveStatus';

const MODE_LABEL_KEYS: Record<ArticleMode, string> = {
  editing: 'label.editing',
  suggesting: 'label.suggesting',
  viewing: 'label.viewing',
};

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
  onMaximizedChange: (isMaximized: boolean) => void;
  onModeChange: (mode: ArticleMode) => void;
  onPanelChange: (panel?: ArticlePanel) => void;
  onPublish: () => void;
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
      {isMaximized ? (
        <>
          <button
            aria-keyshortcuts="Escape"
            className={ARTICLE_BUTTON.quiet}
            type="button"
            onClick={() => onMaximizedChange(false)}>
            <ArticleExitFullPage size={16} />
            {t('label.exit')}
          </button>
          <span className="tw:min-w-0 tw:truncate tw:font-medium tw:text-article-text-secondary">
            {name}
          </span>
        </>
      ) : (
        <nav
          aria-label={t('label.breadcrumb')}
          className="tw:flex tw:min-w-0 tw:items-center tw:gap-2">
          {crumbs.map((crumb, index) => (
            <Fragment key={crumb.key}>
              {index > 0 && (
                <span aria-hidden="true" className={ARTICLE_STYLES.meta}>
                  /
                </span>
              )}
              <Link
                className={classNames(
                  ARTICLE_STYLES.crumb,
                  crumb.isParentArticle &&
                    'tw:max-w-[170px] tw:min-w-16 tw:truncate'
                )}
                to={crumb.href}>
                {crumb.label}
              </Link>
            </Fragment>
          ))}
        </nav>
      )}
      <SaveStatus
        status={saveStatus}
        onOpenHistory={() => onPanelChange('history')}
        onRetry={onRetrySave}
      />
      <div className="tw:flex-1" />
      <select
        aria-label={t('label.mode')}
        className={ARTICLE_STYLES.select}
        value={mode}
        onChange={(event) => onModeChange(event.target.value as ArticleMode)}>
        {modes.map((item) => (
          <option key={item} value={item}>
            {t(MODE_LABEL_KEYS[item])}
          </option>
        ))}
      </select>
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
        <button
          className={ARTICLE_BUTTON.main}
          data-testid="publish-article"
          type="button"
          onClick={onPublish}>
          {t('label.publish-version', { version: nextVersion })}
        </button>
      )}
      {!article.deleted && (
        <ArticleMoreMenu
          article={article}
          canDelete={canDelete}
          social={social}
        />
      )}
    </header>
  );
};

export default ArticleHeader;
