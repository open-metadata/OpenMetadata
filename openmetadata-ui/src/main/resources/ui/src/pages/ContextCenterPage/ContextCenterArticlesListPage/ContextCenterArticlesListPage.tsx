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
import { FC, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import DocumentTitle from '../../../components/common/DocumentTitle/DocumentTitle';
import ArticlesEmptyState from '../../../components/ContextCenter/ArticlesEmptyState/ArticlesEmptyState';
import ActiveArticlesFilters from '../../../components/discovery/context-center/ArticlesList/ActiveArticlesFilters';
import { getArticleCrumbs } from '../../../components/discovery/context-center/ArticlesList/articlePlace.utils';
import { ARTICLES_PAGE_SIZES } from '../../../components/discovery/context-center/ArticlesList/ArticlesList.constants';
import { ARTICLES_LIST_STYLES } from '../../../components/discovery/context-center/ArticlesList/ArticlesList.styles';
import ArticlesListHeader from '../../../components/discovery/context-center/ArticlesList/ArticlesListHeader';
import ArticlesPager from '../../../components/discovery/context-center/ArticlesList/ArticlesPager';
import ArticlesSelectionBar from '../../../components/discovery/context-center/ArticlesList/ArticlesSelectionBar';
import {
  DEFAULT_ARTICLES_SORT,
  getNextSort,
} from '../../../components/discovery/context-center/ArticlesList/articlesSort.utils';
import ArticlesTable from '../../../components/discovery/context-center/ArticlesList/ArticlesTable';
import ArticlesToolbar from '../../../components/discovery/context-center/ArticlesList/ArticlesToolbar';
import ArticleSubfolders from '../../../components/discovery/context-center/ArticlesList/ArticleSubfolders';
import { useArticlePlaces } from '../../../components/discovery/context-center/ArticlesList/useArticlePlaces';
import { useArticleSelection } from '../../../components/discovery/context-center/ArticlesList/useArticleSelection';
import { useArticlesFilters } from '../../../components/discovery/context-center/ArticlesList/useArticlesFilters';
import { useArticlesList } from '../../../components/discovery/context-center/ArticlesList/useArticlesList';
import { useArticlesScope } from '../../../components/discovery/context-center/ArticlesList/useArticlesScope';
import {
  KnowledgePageAccessDenied,
  KnowledgePageListErrorState,
} from '../../../components/KnowledgeCenter/KnowledgePageListComponent/KnowledgePageListStates';
import { usePermissionProvider } from '../../../context/PermissionProvider/PermissionProvider';
import { ResourceEntity } from '../../../enums/permissions.enum';
import { useDebouncedValue } from '../../../hooks/common/useDebouncedValue';
import contextCenterClassBase from '../../../utils/ContextCenterClassBase';
import { getArticlesListHref } from '../../../utils/ContextCenterMenuUtils';
import { refreshArticleCountAndMenu } from '../../../utils/ContextCenterPureUtils';
import { getDerivedPermissionFlags } from '../../../utils/PermissionDerivation';
import { DEFAULT_ENTITY_PERMISSION } from '../../../utils/PermissionsUtils';

const SEARCH_DEBOUNCE_MS = 300;

/** The Articles list in AI mode: one table, whose folders are in the menu beside it. */
const ContextCenterArticlesListPage: FC = () => {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const { permissions } = usePermissionProvider();
  const knowledge =
    permissions?.[ResourceEntity.KNOWLEDGE_PAGE] ?? DEFAULT_ENTITY_PERMISSION;
  const { canCreate, canDelete, hasViewAccess } =
    getDerivedPermissionFlags(knowledge);

  const listPath = contextCenterClassBase.getArticlesListPath();
  const { folder, label, page: parent, scope } = useArticlesScope();
  const parentPlaces = useArticlePlaces(
    useMemo(() => (parent ? [parent] : []), [parent])
  );
  const articles = t('label.article-plural');
  const title = label ?? articles;
  const ancestors = getArticleCrumbs(parent, parentPlaces);

  const filters = useArticlesFilters();
  const [sort, setSort] = useState(DEFAULT_ARTICLES_SORT);
  const list = useArticlesList({
    pageSizeOptions: ARTICLES_PAGE_SIZES,
    quickFilters: filters.quickFilters,
    scope,
    searchText: useDebouncedValue(filters.searchText, SEARCH_DEBOUNCE_MS),
    sort: sort.option,
    statuses: filters.statuses,
    view: filters.view,
  });
  const selection = useArticleSelection(list.articles);
  const isSelecting = selection.selected.length > 0;

  const handleArticlesChanged = (
    removedIds: string[],
    returnedIds?: string[]
  ) => {
    selection.clear();
    void list.reload(removedIds, returnedIds);
  };

  const handleQuickLinkChanged = () => {
    refreshArticleCountAndMenu();
    void list.reload();
  };

  const goToPage = (page: number) => {
    selection.clear();

    return list.onPageChange(page);
  };

  const clearFilters = () => {
    filters.clear();
    navigate(listPath);
  };

  const createArticle = () =>
    navigate(
      getArticlesListHref(contextCenterClassBase.getNewArticlePath(), scope)
    );

  const activeFilters = [
    ...(label
      ? [
          {
            id: 'folder',
            label: t('label.in-folder', {
              folder: [...ancestors.map(({ name }) => name), label].join(' / '),
            }),
            onRemove: () => navigate(listPath),
          },
        ]
      : []),
    ...filters.active,
  ];

  const renderNoneFound = () => (
    <p className={ARTICLES_LIST_STYLES.none} data-testid="no-articles-found">
      {t('message.nothing-matches-these-filters')}{' '}
      <button
        className={ARTICLES_LIST_STYLES.textButton}
        type="button"
        onClick={clearFilters}>
        {t('label.clear-filter-plural')}
      </button>
    </p>
  );

  const renderFound = () => (
    <>
      <ArticlesTable
        list={list}
        selection={selection}
        sort={sort}
        onQuickLinkChanged={handleQuickLinkChanged}
        onSort={(columnId) =>
          setSort((current) => getNextSort(current, columnId))
        }
      />
      {list.total > 0 && (
        <ArticlesPager list={{ ...list, onPageChange: goToPage }} />
      )}
    </>
  );

  const renderResults = () => {
    if (list.hasFailed) {
      return (
        <KnowledgePageListErrorState
          onReload={() => void list.onPageChange(list.page)}
        />
      );
    }

    return !list.isLoading && list.articles.length === 0
      ? renderNoneFound()
      : renderFound();
  };

  const renderList = () => (
    <>
      {folder && <ArticleSubfolders folderFqn={folder.fullyQualifiedName} />}
      <ArticlesToolbar
        filters={filters}
        scope={scope}
        selectionBar={
          isSelecting && (
            <ArticlesSelectionBar
              folderId={folder?.id}
              selected={selection.selected}
              onChanged={handleArticlesChanged}
              onClear={selection.clear}
            />
          )
        }
      />
      <div className={ARTICLES_LIST_STYLES.active}>
        {!isSelecting && (
          <ActiveArticlesFilters
            filters={activeFilters}
            resultCount={
              filters.active.length > 0 && !list.isLoading
                ? list.total
                : undefined
            }
          />
        )}
      </div>
      {renderResults()}
    </>
  );

  const renderContent = () =>
    list.isEmpty ? (
      <div
        className={ARTICLES_LIST_STYLES.placeholder}
        data-testid="articles-introduction">
        <ArticlesEmptyState
          canCreate={canCreate}
          onCreateArticle={createArticle}
        />
      </div>
    ) : (
      renderList()
    );

  return (
    <div
      className={ARTICLES_LIST_STYLES.page}
      data-testid="context-center-articles-page">
      <DocumentTitle title={title} />
      <div className={ARTICLES_LIST_STYLES.content}>
        <ArticlesListHeader
          canCreate={canCreate}
          canDelete={canDelete}
          crumbs={
            label
              ? [
                  { href: listPath, label: articles },
                  ...ancestors.map(({ fqn, name }) => ({
                    href: getArticlesListHref(listPath, { parent: fqn }),
                    label: name,
                  })),
                ]
              : []
          }
          parent={parent}
          searchText={filters.searchText}
          title={title}
          onCreateArticle={createArticle}
          onSearch={filters.setSearchText}
        />
        {hasViewAccess ? (
          renderContent()
        ) : (
          <div className={ARTICLES_LIST_STYLES.placeholder}>
            <KnowledgePageAccessDenied />
          </div>
        )}
      </div>
    </div>
  );
};

export default ContextCenterArticlesListPage;
