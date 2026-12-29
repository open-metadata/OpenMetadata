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

import { AxiosError } from 'axios';
import { FC, useCallback } from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import { useApplicationStore } from '../../../../hooks/useApplicationStore';
import { useContextCenterMenuStore } from '../../../../hooks/useContextCenterMenuStore';
import { queryClient } from '../../../../queryClient';
import contextCenterClassBase from '../../../../utils/ContextCenterClassBase';
import { getArticlesListHref } from '../../../../utils/ContextCenterMenuUtils';
import { CONTEXT_CENTER_MENU_ARTICLES_QUERY_KEY } from '../../../../utils/ContextCenterQueryKeys';
import { showErrorToast, showSuccessToast } from '../../../../utils/ToastUtils';
import NoDataPlaceholder from '../../../common/EmptyPlaceholder/NoDataPlaceholder';
import SomethingWentWrongPlaceholder from '../../../common/EmptyPlaceholder/SomethingWentWrongPlaceholder';
import Loader from '../../../common/Loader/Loader';
import BlockedArticle from '../../../KnowledgeCenter/KnowledgePageDetailComponent/BlockedArticle';
import ArticleDocument from './ArticleDocument';
import { formatVersion } from './ArticlePage.utils';
import QuickLinkPage from './QuickLinkPage';
import { useArticle } from './useArticle';
import { useArticleDraft } from './useArticleDraft';

const refreshMenu = () =>
  void queryClient.invalidateQueries({
    queryKey: CONTEXT_CENTER_MENU_ARTICLES_QUERY_KEY,
  });

/** An article in AI mode: loads it with its draft, saves what changes, and publishes. */
const ArticlePage: FC<{ fqn: string }> = ({ fqn }) => {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const userId = useApplicationStore((state) => state.currentUser?.id ?? '');
  const setTypedTitle = useContextCenterMenuStore(
    (state) => state.setTypedTitle
  );

  // Search, links and bookmarks can lead to a folder; it shows as the list of what it holds.
  const showFolder = useCallback(
    (parent: string) =>
      navigate(
        getArticlesListHref(contextCenterClassBase.getArticlesListPath(), {
          parent,
        }),
        { replace: true }
      ),
    [navigate]
  );

  const {
    article,
    quickLink,
    title,
    changeArticle,
    changeTitle,
    reload,
    reloadWithRights,
    retry,
    isBlocked,
    isMissing,
    hasLoadFailed,
    isRefused,
    canEditStatus,
    canEditText,
    canEditTitle,
    canPublish,
    canDelete,
    canRestore,
    canComment,
    canSuggest,
  } = useArticle({
    fqn,
    onFolderOpened: showFolder,
    onTitleSaved: refreshMenu,
  });
  const { sync, snapshot, hasFailed } = useArticleDraft(
    article,
    userId,
    canEditText
  );

  const handleTitleChange = useCallback(
    (next: string) => {
      changeTitle(next);
      setTypedTitle(fqn, next);
    },
    [changeTitle, fqn, setTypedTitle]
  );

  const handlePublish = useCallback(async () => {
    if (!sync || !article) {
      return;
    }
    try {
      const isPublished = await sync.publish();
      const { version } = (await reload()) ?? article;
      refreshMenu();
      showSuccessToast(
        isPublished
          ? t('message.article-published-agents-read', {
              version: formatVersion(version),
            })
          : t('message.article-waits-for-approval')
      );
    } catch (error) {
      showErrorToast(error as AxiosError);
    }
  }, [article, reload, sync, t]);

  const handleRetrySave = useCallback(() => {
    sync?.flush().catch((error) => showErrorToast(error as AxiosError));
  }, [sync]);

  if (isBlocked) {
    return <BlockedArticle fqn={fqn} isRefused={isRefused} />;
  }

  if (isMissing) {
    return (
      <div className="tw:relative tw:h-full tw:flex-1">
        <NoDataPlaceholder
          title={t('label.no-entity', { entity: t('label.article') })}
        />
      </div>
    );
  }

  if (hasLoadFailed || hasFailed) {
    return (
      <div className="tw:relative tw:h-full tw:flex-1">
        <SomethingWentWrongPlaceholder
          onReload={hasLoadFailed ? retry : () => window.location.reload()}
        />
      </div>
    );
  }

  if (quickLink) {
    return <QuickLinkPage quickLink={quickLink} />;
  }

  if (!article || (canEditText && !sync)) {
    return <Loader />;
  }

  return (
    <ArticleDocument
      article={article}
      canComment={canComment}
      canDelete={canDelete}
      canEditStatus={canEditStatus}
      canEditTitle={canEditTitle}
      canPublish={canPublish}
      canRestore={canRestore}
      canSuggest={canSuggest}
      key={article.id}
      snapshot={snapshot}
      sync={sync}
      title={title}
      onArticleChange={changeArticle}
      onPublish={handlePublish}
      onRestored={reloadWithRights}
      onRetrySave={handleRetrySave}
      onTitleChange={handleTitleChange}
    />
  );
};

export default ArticlePage;
