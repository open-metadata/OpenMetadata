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
  Box,
  PageLayout,
  PaginationCardWithControls,
} from '@openmetadata/ui-core-components';
import { AxiosError } from 'axios';
import classNames from 'classnames';
import { FC, useCallback, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import DocumentTitle from '../../../components/common/DocumentTitle/DocumentTitle';
import ArticlesEmptyState from '../../../components/ContextCenter/ArticlesEmptyState/ArticlesEmptyState';
import ArticlesListToolbar from '../../../components/ContextCenter/ArticlesListToolbar/ArticlesListToolbar';
import { useContextCenterPageLayout } from '../../../components/ContextCenter/ContextCenterLayout/useContextCenterPageLayout';
import ArticlesListHeader from '../../../components/discovery/context-center/ArticlesList/ArticlesListHeader';
import ArticlesListRows from '../../../components/discovery/context-center/ArticlesList/ArticlesListRows';
import { useArticlesList } from '../../../components/discovery/context-center/ArticlesList/useArticlesList';
import { useArticlesScope } from '../../../components/discovery/context-center/ArticlesList/useArticlesScope';
import ExploreQuickFilters from '../../../components/Explore/ExploreQuickFilters';
import { KnowledgePageAccessDenied } from '../../../components/KnowledgeCenter/KnowledgePageListComponent/KnowledgePageListStates';
import {
  QuickLinkFormModal,
  QuickLinkFormModalFormData,
} from '../../../components/KnowledgeCenter/QuickLinkFormModal/QuickLinkFormModal';
import { LIST_PAGE_SIZE_OPTIONS } from '../../../constants/constants';
import {
  ARTICLES_LIST_QUICK_FILTER_FIELDS,
  ARTICLE_SORT_OPTIONS,
  DEFAULT_ARTICLE_SORT_OPTION,
} from '../../../constants/ContextCenter.constants';
import { useLimitStore } from '../../../context/LimitsProvider/useLimitsStore';
import { usePermissionProvider } from '../../../context/PermissionProvider/PermissionProvider';
import { OperationPermission } from '../../../context/PermissionProvider/PermissionProvider.interface';
import { ResourceEntity } from '../../../enums/permissions.enum';
import { SearchIndex } from '../../../enums/search.enum';
import { useDebouncedValue } from '../../../hooks/common/useDebouncedValue';
import { useApplicationStore } from '../../../hooks/useApplicationStore';
import { ExploreQuickFilterField } from '../../../interface/quickFilter.interface';
import contextCenterClassBase from '../../../utils/ContextCenterClassBase';
import { getArticlesScopeFilter } from '../../../utils/ContextCenterMenuUtils';
import {
  createArticleKnowledgePage,
  createQuickLinkKnowledgePage,
} from '../../../utils/ContextCenterPureUtils';
import { getDerivedPermissionFlags } from '../../../utils/PermissionDerivation';
import { DEFAULT_ENTITY_PERMISSION } from '../../../utils/PermissionsUtils';
import { showErrorToast, showSuccessToast } from '../../../utils/ToastUtils';

const SEARCH_DEBOUNCE_MS = 300;

/** A new quick link belongs to its author, who may fill in every field of the form. */
const NEW_QUICK_LINK_PERMISSIONS = {
  EditAll: true,
  EditDescription: true,
  EditDisplayName: true,
  EditTags: true,
} as OperationPermission;

const getDefaultQuickFilters = (): ExploreQuickFilterField[] =>
  ARTICLES_LIST_QUICK_FILTER_FIELDS.map((field) => ({
    ...field,
    singleSelect: false,
  }));

/** The Articles list in AI mode; its folders are in the menu, and it pages by number. */
const ContextCenterArticlesListPage: FC = () => {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const pageLayoutClassNames = useContextCenterPageLayout();
  const userId = useApplicationStore((state) => state.currentUser?.id ?? '');
  const { getResourceLimit } = useLimitStore();
  const { permissions } = usePermissionProvider();
  const knowledge =
    permissions?.[ResourceEntity.KNOWLEDGE_PAGE] ?? DEFAULT_ENTITY_PERMISSION;
  const { canCreate, canDelete, hasViewAccess } =
    getDerivedPermissionFlags(knowledge);

  const { folder, label, placement, scope } = useArticlesScope();
  const [searchText, setSearchText] = useState('');
  const debouncedSearchText = useDebouncedValue(searchText, SEARCH_DEBOUNCE_MS);
  const [quickFilters, setQuickFilters] = useState(getDefaultQuickFilters);
  const [sort, setSort] = useState(DEFAULT_ARTICLE_SORT_OPTION);
  const [isQuickLinkOpen, setIsQuickLinkOpen] = useState(false);

  const list = useArticlesList({
    quickFilters,
    scope,
    searchText: debouncedSearchText,
    sort,
  });
  const { page, pageSize, total } = list;

  const scopeFilter = useMemo(() => getArticlesScopeFilter(scope), [scope]);
  const title = label ?? t('label.article-plural');

  const handleFilterSelect = useCallback(
    (field: ExploreQuickFilterField) =>
      setQuickFilters((current) =>
        current.map((existing) =>
          existing.key === field.key ? field : existing
        )
      ),
    []
  );

  const clearFilters = () => {
    setQuickFilters(getDefaultQuickFilters());
    navigate(contextCenterClassBase.getArticlesListPath());
  };

  const createArticle = () =>
    createArticleKnowledgePage(
      userId,
      navigate,
      () => getResourceLimit('knowledgeCenter', true, true),
      placement
    );

  const createQuickLink = async (formData: QuickLinkFormModalFormData) => {
    try {
      await createQuickLinkKnowledgePage(formData, userId, placement);
      setIsQuickLinkOpen(false);
      showSuccessToast(
        t('message.entity-saved-successfully', {
          entity: t('label.quick-link'),
        })
      );
      void list.reload();
    } catch (error) {
      showErrorToast(error as AxiosError);
    }
  };

  const renderList = () => (
    <>
      <ArticlesListToolbar
        hasActiveFilters={list.hasActiveFilters}
        quickFilters={
          <ExploreQuickFilters
            bordered
            showSelectedCounts
            aggregations={{}}
            defaultQueryFilter={scopeFilter}
            fields={quickFilters}
            index={SearchIndex.KNOWLEDGE_PAGE_INDEX}
            showDeleted={false}
            onFieldValueSelect={handleFilterSelect}
          />
        }
        selectedSortId={sort.id}
        sortOptions={ARTICLE_SORT_OPTIONS}
        onClearFilters={clearFilters}
        onSortChange={(sortId) =>
          setSort(
            ARTICLE_SORT_OPTIONS.find(({ id }) => id === sortId) ??
              DEFAULT_ARTICLE_SORT_OPTION
          )
        }
      />
      <div className="tw:min-h-0 tw:flex-1 tw:overflow-auto tw:py-0.5">
        <ArticlesListRows list={list} />
      </div>
      {total > 0 ? (
        <div className="tw:shrink-0 tw:pt-3">
          <PaginationCardWithControls
            page={page}
            pageSize={pageSize}
            pageSizeOptions={LIST_PAGE_SIZE_OPTIONS}
            total={Math.max(1, list.totalPages)}
            onPageChange={(next) => void list.onPageChange(next)}
            onPageSizeChange={list.onPageSizeChange}
          />
        </div>
      ) : null}
    </>
  );

  const renderContent = () =>
    list.isEmpty ? (
      <ArticlesEmptyState
        canCreate={canCreate}
        onCreateArticle={createArticle}
      />
    ) : (
      renderList()
    );

  return (
    <Box
      className="tw:h-full tw:w-full"
      data-testid="context-center-articles-list-page"
      direction="col">
      <DocumentTitle title={title} />
      <PageLayout
        className={pageLayoutClassNames.root}
        data-testid="context-center-page-layout">
        <PageLayout.Header className={pageLayoutClassNames.header}>
          <ArticlesListHeader
            canCreate={canCreate}
            canDelete={canDelete}
            folder={folder}
            scopeLabel={label}
            searchText={searchText}
            onCreateArticle={createArticle}
            onCreateQuickLink={() => setIsQuickLinkOpen(true)}
            onSearch={setSearchText}
          />
        </PageLayout.Header>
        <PageLayout.Content
          className={classNames(
            'tw:relative tw:flex tw:flex-col tw:min-h-0',
            pageLayoutClassNames.content
          )}>
          {hasViewAccess ? renderContent() : <KnowledgePageAccessDenied />}
        </PageLayout.Content>
      </PageLayout>
      <QuickLinkFormModal
        isOpen={isQuickLinkOpen}
        permissions={NEW_QUICK_LINK_PERMISSIONS}
        onCancel={() => setIsQuickLinkOpen(false)}
        onSave={createQuickLink}
      />
    </Box>
  );
};

export default ContextCenterArticlesListPage;
