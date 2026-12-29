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
  ArticleAdd,
  ArticleCrumb,
  ArticleLibrary,
  ArticleSearch,
} from '@openmetadata/ui-core-components/icons';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { FC, Fragment } from 'react';
import { useTranslation } from 'react-i18next';
import { Link, useNavigate } from 'react-router-dom';
import LimitWrapper from '../../../../hoc/LimitWrapper';
import { KnowledgePage } from '../../../../interface/knowledge-center.interface';
import { deleteKnowledgePage } from '../../../../rest/knowledgeCenterAPI';
import contextCenterClassBase from '../../../../utils/ContextCenterClassBase';
import { isFolderPage } from '../../../../utils/ContextCenterMenuUtils';
import { CONTEXT_CENTER_MENU_ARTICLES_QUERY_KEY } from '../../../../utils/ContextCenterQueryKeys';
import { formatNumberWithComma } from '../../../../utils/NumberUtils';
import {
  ARTICLE_BUTTON,
  ARTICLE_STYLES,
} from '../ArticlePage/ArticlePage.styles';
import { getArticleCountQuery } from '../ContextCenterMenu/usePageLevel';
import DeleteFolderButton from '../DeleteFolderButton/DeleteFolderButton';
import { ARTICLES_LIST_STYLES } from './ArticlesList.styles';

export interface ArticlesListCrumb {
  href: string;
  label: string;
}

interface ArticlesListHeaderProps {
  canCreate: boolean;
  canDelete: boolean;
  /** What leads to the listed folder, from the list of every article down. */
  crumbs: ArticlesListCrumb[];
  /** The folder the list shows, or the article whose sub-articles it shows. */
  parent?: KnowledgePage;
  searchText: string;
  title: string;
  onCreateArticle: () => void;
  onSearch: (text: string) => void;
}

const ArticlesListHeader: FC<ArticlesListHeaderProps> = ({
  canCreate,
  canDelete,
  crumbs,
  parent,
  searchText,
  title,
  onCreateArticle,
  onSearch,
}) => {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const { data: count } = useQuery(
    getArticleCountQuery({ parent: parent?.fullyQualifiedName })
  );
  const searchLabel = t('label.search-entity', {
    entity: parent ? title : t('label.article-lowercase-plural'),
  });
  const canDeleteFolder = canDelete && parent && isFolderPage(parent);

  const handleFolderDeleted = () => {
    navigate(contextCenterClassBase.getArticlesListPath(), { replace: true });
    void queryClient.invalidateQueries({
      queryKey: CONTEXT_CENTER_MENU_ARTICLES_QUERY_KEY,
    });
  };

  return (
    <header
      className={ARTICLES_LIST_STYLES.header}
      data-testid="articles-list-header">
      <nav
        aria-label={t('label.breadcrumb')}
        className={ARTICLES_LIST_STYLES.crumbs}>
        <ArticleLibrary className="tw:mr-[3px] tw:ml-1 tw:shrink-0" size={17} />
        <ArticleCrumb className="tw:shrink-0" size={12} />
        {crumbs.map(({ href, label }) => (
          <Fragment key={href}>
            <Link className={ARTICLES_LIST_STYLES.crumb} to={href}>
              {label}
            </Link>
            <span aria-hidden className={ARTICLE_STYLES.meta}>
              /
            </span>
          </Fragment>
        ))}
        <span
          aria-current="page"
          className={
            crumbs.length > 0
              ? ARTICLES_LIST_STYLES.crumbHere
              : ARTICLES_LIST_STYLES.crumbOnly
          }>
          {title}
        </span>
      </nav>
      <div className={ARTICLES_LIST_STYLES.heading}>
        <div className="tw:min-w-0 tw:flex-[1_1_200px]">
          <h1
            className={ARTICLES_LIST_STYLES.title}
            data-testid="articles-list-title">
            {title}
          </h1>
          <p className={ARTICLES_LIST_STYLES.subtitle}>
            {count === undefined
              ? '\u00a0'
              : t('label.article-with-count', {
                  count,
                  replace: { count: formatNumberWithComma(count) },
                })}
          </p>
        </div>
        <div className={ARTICLES_LIST_STYLES.search}>
          <ArticleSearch
            className={ARTICLES_LIST_STYLES.searchIcon}
            size={16}
          />
          <input
            aria-label={searchLabel}
            autoComplete="off"
            className={ARTICLES_LIST_STYLES.searchInput}
            data-testid="articles-search"
            placeholder={searchLabel}
            type="text"
            value={searchText}
            onChange={(event) => onSearch(event.target.value)}
          />
        </div>
        {canDeleteFolder && (
          <DeleteFolderButton
            message={t('message.delete-article-folder')}
            name={title}
            // Not recursive: the server refuses while the folder still holds articles, which a
            // page delete would remove for good.
            onDelete={() => deleteKnowledgePage(parent.id, false, true)}
            onDeleted={handleFolderDeleted}
          />
        )}
        {canCreate && (
          <LimitWrapper resource="knowledgeCenter">
            <button
              className={ARTICLE_BUTTON.main}
              data-testid="create-article-btn"
              type="button"
              onClick={onCreateArticle}>
              <ArticleAdd size={16} />
              {t('label.new-article')}
            </button>
          </LimitWrapper>
        )}
      </div>
    </header>
  );
};

export default ArticlesListHeader;
