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
  Button,
  Card,
  Dropdown,
  PageLayout,
} from '@openmetadata/ui-core-components';
import { ChevronDown } from '@openmetadata/ui-core-components/icons';
import { AxiosError } from 'axios';
import classNames from 'classnames';
import cryptoRandomString from 'crypto-random-string-with-promisify-polyfill';
import { lazy, useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { ReflexContainer, ReflexElement, ReflexSplitter } from 'react-reflex';
import { useNavigate } from 'react-router-dom';
import { withActivityFeed } from '../../../components/AppRouter/withActivityFeed';
import withSuspenseFallback from '../../../components/AppRouter/withSuspenseFallback';
import DocumentTitle from '../../../components/common/DocumentTitle/DocumentTitle';
import '../../../components/common/ResizablePanels/resizable-panels.less';
import ArticleDetailHeader from '../../../components/ContextCenter/ArticleDetailHeader/ArticleDetailHeader.component';
import ArticlesEmptyState from '../../../components/ContextCenter/ArticlesEmptyState/ArticlesEmptyState';
import ArticlesListToolbar from '../../../components/ContextCenter/ArticlesListToolbar/ArticlesListToolbar';
import ArticleVersionHeader from '../../../components/ContextCenter/ArticleVersionHeader/ArticleVersionHeader.component';
import ContextCenterHeader from '../../../components/ContextCenter/ContextCenterHeader/ContextCenterHeader.component';
import { useContextCenterPageLayout } from '../../../components/ContextCenter/ContextCenterLayout/useContextCenterPageLayout';
import ExploreQuickFilters from '../../../components/Explore/ExploreQuickFilters';
import '../../../components/KnowledgeCenter/KnowledgeCenterLayout/knowledge-center-layout.less';
import KnowledgePageDetailComponent from '../../../components/KnowledgeCenter/KnowledgePageDetailComponent/KnowledgePageDetailComponent';
import KnowledgePageListComponent from '../../../components/KnowledgeCenter/KnowledgePageListComponent/KnowledgePageListComponent';
import KnowledgePagesHierarchy from '../../../components/KnowledgeCenter/KnowledgePagesHierarchy/KnowledgePagesHierarchy';
import {
  QuickLinkFormModal,
  QuickLinkFormModalFormData,
} from '../../../components/KnowledgeCenter/QuickLinkFormModal/QuickLinkFormModal';
import {
  ARTICLE_QUICK_FILTER_FIELDS,
  ARTICLE_SORT_OPTIONS,
  DEFAULT_ARTICLE_SORT_OPTION,
} from '../../../constants/ContextCenter.constants';
import {
  getKnowledgePageFields,
  isKnowledgePageFullWidthTab,
} from '../../../constants/KnowledgeCenter.constant';
import { useLimitStore } from '../../../context/LimitsProvider/useLimitsStore';
import { usePermissionProvider } from '../../../context/PermissionProvider/PermissionProvider';
import { OperationPermission } from '../../../context/PermissionProvider/PermissionProvider.interface';
import { ResourceEntity } from '../../../enums/permissions.enum';
import { SearchIndex } from '../../../enums/search.enum';
import LimitWrapper from '../../../hoc/LimitWrapper';
import { useApplicationStore } from '../../../hooks/useApplicationStore';
import { useIsAiMode } from '../../../hooks/useAppMode';
import { useEntityPermissions } from '../../../hooks/useEntityPermissions/useEntityPermissions';
import { useFqn } from '../../../hooks/useFqn';
import { useNewArticleCleanup } from '../../../hooks/useNewArticleCleanup';
import {
  ContentChangeState,
  CreateKnowledgePage,
  KnowledgeCenterPageProps,
  KnowledgeCenterPageRef,
  KnowledgePage,
  KnowledgePagesHierarchyRef,
  PageType,
} from '../../../interface/knowledge-center.interface';
import { ExploreQuickFilterField } from '../../../interface/quickFilter.interface';
import { queryClient } from '../../../queryClient';
import {
  getKnowledgePageByFqn,
  postKnowledgePage,
} from '../../../rest/knowledgeCenterAPI';
import contextCenterClassBase from '../../../utils/ContextCenterClassBase';
import { createArticleKnowledgePage } from '../../../utils/ContextCenterPureUtils';
import {
  CONTEXT_CENTER_ARTICLES_COUNT_QUERY_KEY,
  CONTEXT_CENTER_MENU_ARTICLES_QUERY_KEY,
} from '../../../utils/ContextCenterQueryKeys';
import { getQuickFilterQuery } from '../../../utils/ExplorePureUtils';
import { getLanguageDirection } from '../../../utils/i18next/i18nextUtil';
import { DEFAULT_ENTITY_PERMISSION } from '../../../utils/PermissionsUtils';
import { showErrorToast, showSuccessToast } from '../../../utils/ToastUtils';
import { useRequiredParams } from '../../../utils/useRequiredParams';
import KnowledgePageVersionPage from '../../KnowledgePageVersionPage/KnowledgePageVersionPage';

const ArticlePage = withSuspenseFallback(
  lazy(
    () =>
      import(
        '../../../components/discovery/context-center/ArticlePage/ArticlePage'
      )
  )
);

const ARTICLE_PLURAL_LABEL = 'label.article-plural';

// Pure helper (module scope): the listing is "unfiltered" only when the user isn't
// viewing/searching a specific article and permission loading hasn't already failed.
function getIsArticleListingUnfiltered(
  fqn: string,
  version: string | undefined,
  articleSearchQuery: string,
  permissionFetchFailed: boolean,
  hasActiveFilters: boolean
): boolean {
  const isEntityScoped = Boolean(fqn) || Boolean(version);
  const isFilteredOrSearched = Boolean(articleSearchQuery) || hasActiveFilters;

  return !isEntityScoped && !isFilteredOrSearched && !permissionFetchFailed;
}

const ArticlesPage = () => {
  const { t, i18n } = useTranslation();
  const pageLayoutClassNames = useContextCenterPageLayout();
  const isAiMode = useIsAiMode();
  const navigate = useNavigate();
  const { fqn } = useFqn();
  const { version } = useRequiredParams<{ version?: string }>();
  const { currentUser } = useApplicationStore();
  const USERId = currentUser?.id ?? '';
  const { getResourcePermission } = usePermissionProvider();
  const { getResourceLimit } = useLimitStore();
  const knowledgeCenterPageRef = useRef<KnowledgeCenterPageRef>(null);
  const knowledgePagesHierarchyRef = useRef<KnowledgePagesHierarchyRef>(null);

  const [permissions, setPermissions] = useState<OperationPermission>(
    DEFAULT_ENTITY_PERMISSION
  );
  const [isPermissionsLoading, setIsPermissionsLoading] = useState(true);
  // Resource-level permission leaves isOwner()-style conditions unresolved, so the open
  // article's header must use the entity-level one (shares the detail body's cached query).
  const { permissions: articlePermissions } = useEntityPermissions(
    ResourceEntity.KNOWLEDGE_PAGE,
    fqn,
    { enabled: Boolean(fqn) && !version }
  );
  const [page, setPage] = useState<KnowledgeCenterPageProps>({
    data: undefined,
    rightPanel: null,
    title: '',
  });
  const [isRightPanelOpen, setIsRightPanelOpen] = useState(true);
  const [showAddLinkModal, setShowAddLinkModal] = useState(false);
  const [editingQuickLink, setEditingQuickLink] = useState<KnowledgePage>();
  const [articleSearchQuery, setArticleSearchQuery] = useState('');
  const [debouncedArticleSearchQuery, setDebouncedArticleSearchQuery] =
    useState('');
  const [isArticlesListEmpty, setIsArticlesListEmpty] = useState(false);
  const [permissionFetchFailed, setPermissionFetchFailed] = useState(false);
  const [selectedFilters, setSelectedFilters] = useState<
    ExploreQuickFilterField[]
  >(() =>
    ARTICLE_QUICK_FILTER_FIELDS.map((field) => ({
      ...field,
      singleSelect: false,
    }))
  );
  const [sortId, setSortId] = useState<string>(DEFAULT_ARTICLE_SORT_OPTION.id);

  const handleQuickFilterSelect = useCallback(
    (field: ExploreQuickFilterField) => {
      setSelectedFilters((prev) =>
        prev.map((prevField) =>
          prevField.key === field.key ? field : prevField
        )
      );
    },
    []
  );

  const handleClearFilters = useCallback(() => {
    setSelectedFilters(
      ARTICLE_QUICK_FILTER_FIELDS.map((field) => ({
        ...field,
        singleSelect: false,
      }))
    );
  }, []);

  const quickFilterQuery = useMemo(
    () => getQuickFilterQuery(selectedFilters),
    [selectedFilters]
  );

  const hasActiveFilters = useMemo(
    () => selectedFilters.some((field) => (field.value?.length ?? 0) > 0),
    [selectedFilters]
  );

  const selectedSort = useMemo(
    () =>
      ARTICLE_SORT_OPTIONS.find((option) => option.id === sortId) ??
      DEFAULT_ARTICLE_SORT_OPTION,
    [sortId]
  );

  const articleQuickFiltersElement = useMemo(
    () => (
      <ExploreQuickFilters
        bordered
        showSelectedCounts
        aggregations={{}}
        fields={selectedFilters}
        index={SearchIndex.KNOWLEDGE_PAGE_INDEX}
        showDeleted={false}
        onFieldValueSelect={handleQuickFilterSelect}
      />
    ),
    [selectedFilters, handleQuickFilterSelect]
  );

  const handleFetchKnowledgePageHierarchy = useCallback(
    (forceRefresh?: boolean) => {
      if (forceRefresh) {
        void queryClient.invalidateQueries({
          queryKey: CONTEXT_CENTER_MENU_ARTICLES_QUERY_KEY,
        });
      }

      return (
        knowledgePagesHierarchyRef.current?.fetchKnowledgePageHierarchy(
          forceRefresh
        ) ?? Promise.resolve()
      );
    },
    []
  );

  const handleQuickLinkClick = useCallback(async (fqn: string) => {
    try {
      const quickLinkPage = await getKnowledgePageByFqn(fqn, {
        fields: getKnowledgePageFields(),
      });
      setEditingQuickLink(quickLinkPage);
    } catch (error) {
      showErrorToast(error as AxiosError);
    }
  }, []);

  useEffect(() => {
    const id = setTimeout(
      () => setDebouncedArticleSearchQuery(articleSearchQuery),
      300
    );

    return () => clearTimeout(id);
  }, [articleSearchQuery]);

  const handlePageChange = useCallback(
    (incoming: Partial<KnowledgeCenterPageProps>) => {
      setPage((prev) => ({ ...prev, ...incoming }));
    },
    []
  );

  const handleToggleRightPanel = useCallback(
    () => setIsRightPanelOpen((prev) => !prev),
    []
  );

  const fetchPermission = useCallback(async () => {
    try {
      const response = await getResourcePermission(
        ResourceEntity.KNOWLEDGE_PAGE
      );
      setPermissions(response);
    } catch (error) {
      showErrorToast(error as AxiosError);
      setPermissionFetchFailed(true);
    } finally {
      setIsPermissionsLoading(false);
    }
  }, [getResourcePermission]);

  const addArticleKnowledgePage = useCallback(async () => {
    await createArticleKnowledgePage(USERId, navigate, () =>
      getResourceLimit('knowledgeCenter', true, true)
    );
  }, [USERId, navigate, getResourceLimit]);

  const addQuickLinkKnowledgePage = useCallback(
    async (formData: QuickLinkFormModalFormData) => {
      try {
        const tags = [
          ...(formData.tags ?? []),
          ...(formData.glossaryTerms ?? []),
        ];
        const data: CreateKnowledgePage = {
          description: formData.description,
          displayName: formData.displayName ?? '',
          name: `${PageType.QUICK_LINK}_${cryptoRandomString({
            length: 8,
            type: 'alphanumeric',
          })}`,
          owners: [{ id: USERId, type: 'user' }],
          page: { url: formData.url },
          pageType: PageType.QUICK_LINK,
          relatedEntities: formData?.relatedEntities,
          tags,
        };
        const response = await postKnowledgePage(data);
        queryClient.invalidateQueries({
          queryKey: CONTEXT_CENTER_ARTICLES_COUNT_QUERY_KEY,
        });
        knowledgeCenterPageRef.current?.addKnowledgePage(response);
        knowledgePagesHierarchyRef.current?.fetchKnowledgePageHierarchy(true);
        showSuccessToast(
          t('message.entity-saved-successfully', {
            entity: t('label.quick-link'),
          })
        );
      } catch (error) {
        showErrorToast(error as AxiosError);
      }
    },
    [USERId, t]
  );

  const handleOpenAddLinkModal = useCallback(
    () => setShowAddLinkModal(true),
    []
  );

  const handleCloseAddLinkModal = useCallback(
    () => setShowAddLinkModal(false),
    []
  );

  const handleSaveQuickLink = useCallback(
    async (data: QuickLinkFormModalFormData) => {
      await addQuickLinkKnowledgePage(data);
      setShowAddLinkModal(false);
    },
    [addQuickLinkKnowledgePage]
  );

  const handleCloseEditQuickLink = useCallback(
    () => setEditingQuickLink(undefined),
    []
  );

  const handleSaveEditQuickLink = useCallback(() => {
    setEditingQuickLink(undefined);
    knowledgePagesHierarchyRef.current?.fetchKnowledgePageHierarchy(true);
  }, []);

  useEffect(() => {
    fetchPermission();
  }, [fetchPermission]);

  const renderHeader = () => {
    if (version) {
      return <ArticleVersionHeader knowledgePage={page.data} />;
    }

    if (fqn) {
      return (
        <ArticleDetailHeader
          activeTab={page.activeTab}
          contentChangeState={
            page.handlers?.contentChangeState ?? ContentChangeState.SAVED
          }
          feedCount={page?.feedCount}
          fetchKnowledgePageHierarchy={handleFetchKnowledgePageHierarchy}
          isRightPanelOpen={isRightPanelOpen}
          knowledgePage={page.data}
          permissions={articlePermissions}
          tabs={page.tabs}
          onFollowChange={
            page.handlers?.onFollowChange ?? (async () => undefined)
          }
          onSetThreadLink={page.handlers?.onSetThreadLink ?? (() => undefined)}
          onTabChange={page.onTabChange}
          onToggleRightPanel={handleToggleRightPanel}
          onUpdate={page.handlers?.onUpdate}
          onVoteChange={page.handlers?.onVoteChange ?? (async () => undefined)}
        />
      );
    }

    return (
      <ContextCenterHeader
        actionsSlot={
          <LimitWrapper resource="knowledgeCenter">
            <Dropdown.Root>
              <Button
                color="primary"
                data-testid="create-knowledge-page-btn"
                iconTrailing={ChevronDown}>
                {t('label.create')}
              </Button>

              <Dropdown.Popover className="tw:w-30">
                <Dropdown.Menu aria-label="create knowledge page">
                  <Dropdown.Item
                    data-testid="create-article-btn"
                    key={PageType.ARTICLE}
                    onAction={addArticleKnowledgePage}>
                    {t('label.article')}
                  </Dropdown.Item>

                  <Dropdown.Item
                    data-testid="create-quick-link-btn"
                    key={PageType.QUICK_LINK}
                    onAction={handleOpenAddLinkModal}>
                    {t('label.quick-link')}
                  </Dropdown.Item>
                </Dropdown.Menu>
              </Dropdown.Popover>
            </Dropdown.Root>
          </LimitWrapper>
        }
        breadcrumbs={[{ label: t(ARTICLE_PLURAL_LABEL) }]}
        hasPermission={permissions?.Create}
        searchPlaceholder={t('label.search-entity', {
          entity: t(ARTICLE_PLURAL_LABEL),
        })}
        searchQuery={articleSearchQuery}
        subtitle={t('message.internal-knowledge-base-agent-training')}
        title={t(ARTICLE_PLURAL_LABEL)}
        onSearch={setArticleSearchQuery}
      />
    );
  };

  const isFullWidthTab =
    Boolean(fqn) && isKnowledgePageFullWidthTab(page.activeTab);

  const centerPanelFlex = isAiMode ? 0.8 : 0.6;
  // In AI mode the article tree is in the Context Center menu.
  const leftSidebar =
    isFullWidthTab || isAiMode ? null : (
      <KnowledgePagesHierarchy
        activeKey={fqn}
        activePage={page.data}
        homeRoute={contextCenterClassBase.getArticlesListPath()}
        permissions={permissions}
        ref={knowledgePagesHierarchyRef}
        onPageDelete={knowledgeCenterPageRef.current?.onPageDelete}
        onQuickLinkClick={handleQuickLinkClick}
      />
    );

  const rightSidebar = useMemo(() => {
    if (isFullWidthTab || version) {
      return null;
    }

    if (isRightPanelOpen) {
      return page.rightPanel;
    }

    return null;
  }, [isFullWidthTab, version, isRightPanelOpen, page.rightPanel]);

  const centerContent = useMemo(() => {
    if (version) {
      return <KnowledgePageVersionPage onPageChange={handlePageChange} />;
    }

    if (fqn) {
      return (
        <KnowledgePageDetailComponent
          isRightPanelOpen={isRightPanelOpen}
          onArticleSaved={() => handleFetchKnowledgePageHierarchy(true)}
          onPageChange={handlePageChange}
          onToggleRightPanel={handleToggleRightPanel}
        />
      );
    }

    return (
      <KnowledgePageListComponent
        hideAddButton
        isPermissionsLoading={isPermissionsLoading}
        permissions={permissions}
        quickFilterQuery={quickFilterQuery}
        ref={knowledgeCenterPageRef}
        restSortField={selectedSort.restSortBy}
        rightPanelSlot={
          contextCenterClassBase.isEmbeddedMode() ? null : undefined
        }
        searchQuery={debouncedArticleSearchQuery}
        sortField={selectedSort.esSortField}
        sortOrder={selectedSort.sortOrder}
        onEmptyStateChange={setIsArticlesListEmpty}
        onPageChange={handlePageChange}
      />
    );
  }, [
    version,
    fqn,
    isRightPanelOpen,
    permissions,
    isPermissionsLoading,
    debouncedArticleSearchQuery,
    quickFilterQuery,
    selectedSort,
    handlePageChange,
    handleFetchKnowledgePageHierarchy,
    handleToggleRightPanel,
  ]);

  const isArticleListingUnfiltered = getIsArticleListingUnfiltered(
    fqn,
    version,
    articleSearchQuery,
    permissionFetchFailed,
    hasActiveFilters
  );
  const showArticlesEmptyState =
    isArticlesListEmpty && isArticleListingUnfiltered;

  const renderCenterPanel = () => (
    <ReflexElement
      className={classNames('center-panel', {
        'has-sidebar': leftSidebar,
      })}
      data-testid="center-panel"
      flex={rightSidebar ? centerPanelFlex : 1}
      minSize={700}>
      {fqn || version ? (
        <Card className="tw:h-full tw:flex tw:flex-col tw:p-0">
          <Card.Content
            className={classNames(
              'tw:flex-1 tw:min-h-0 tw:overflow-auto',
              isFullWidthTab && !version ? 'tw:p-0' : 'tw:p-6 tw:pl-8'
            )}>
            {centerContent}
          </Card.Content>
        </Card>
      ) : (
        <Box className="tw:h-full tw:min-h-0" direction="col">
          <ArticlesListToolbar
            hasActiveFilters={hasActiveFilters}
            quickFilters={articleQuickFiltersElement}
            selectedSortId={sortId}
            sortOptions={ARTICLE_SORT_OPTIONS}
            onClearFilters={handleClearFilters}
            onSortChange={setSortId}
          />
          <Box
            className="tw:flex-1 tw:min-h-0 tw:overflow-auto tw:py-0.5"
            direction="col">
            {centerContent}
          </Box>
        </Box>
      )}
    </ReflexElement>
  );

  const renderReflexLayout = () => (
    <ReflexContainer
      className={classNames(
        'knowledge-center-layout',
        isAiMode ? 'tw:h-[calc(100vh-226px)]' : 'tw:h-full',
        { 'tw:invisible tw:absolute tw:inset-0': showArticlesEmptyState }
      )}
      data-testid="knowledge-center-layout"
      orientation="vertical"
      style={showArticlesEmptyState ? { display: 'none' } : undefined}>
      {/* left: AI mode has no such panel, and an empty one would still take up width */}
      {isAiMode ? null : (
        <ReflexElement
          className={classNames('left-panel', {
            'left-panel-collapsed': !leftSidebar,
          })}
          data-testid="left-panel"
          flex={0.25}
          minSize={280}>
          {leftSidebar}
        </ReflexElement>
      )}

      {isAiMode ? null : (
        <ReflexSplitter
          className={classNames('splitter left-panel-splitter', {
            hidden: !leftSidebar,
          })}>
          {leftSidebar && (
            <div className="panel-grabber-vertical">
              <div className="handle-icon handle-icon-vertical" />
            </div>
          )}
        </ReflexSplitter>
      )}

      {/* middle */}
      {renderCenterPanel()}

      <ReflexSplitter
        className={classNames('splitter right-panel-splitter', {
          hidden: !rightSidebar,
        })}>
        {!!rightSidebar && (
          <div className="panel-grabber-vertical">
            <div className="handle-icon handle-icon-vertical" />
          </div>
        )}
      </ReflexSplitter>

      <ReflexElement
        className={classNames('right-panel', {
          'right-panel-collapsed': !rightSidebar,
        })}
        data-testid="right-panel"
        flex={rightSidebar ? 0.2 : 0}
        minSize={280}
        style={rightSidebar ? {} : { display: 'none' }}>
        {rightSidebar}
      </ReflexElement>
    </ReflexContainer>
  );

  const hasVersionTimeline = Boolean(version);

  return (
    <div
      className={classNames(
        'tw:flex tw:flex-col tw:h-full',
        contextCenterClassBase.getPageContainerClassName(isAiMode),
        // The version history is fixed to the viewport edge; `version-data` narrows the page
        // to keep it clear (it loses to `tw:w-full`, so the two are exclusive).
        {
          'version-data': hasVersionTimeline,
          'tw:w-full': !hasVersionTimeline,
        }
      )}
      data-testid="context-center-articles-page">
      <PageLayout
        className={pageLayoutClassNames.root}
        data-testid="context-center-page-layout">
        <PageLayout.Header className={pageLayoutClassNames.header}>
          {renderHeader()}
        </PageLayout.Header>
        <PageLayout.Content
          className={classNames(
            'tw:relative tw:flex tw:flex-col tw:min-h-0 tw:overflow-hidden tw:rounded-xl',
            pageLayoutClassNames.content
          )}
          dir={getLanguageDirection(i18n)}
          id="knowledge-center-layout-container">
          <DocumentTitle title={page.title || t(ARTICLE_PLURAL_LABEL)} />
          {showArticlesEmptyState && (
            <ArticlesEmptyState
              canCreate={permissions?.Create}
              onCreateArticle={addArticleKnowledgePage}
            />
          )}
          {renderReflexLayout()}
        </PageLayout.Content>
      </PageLayout>

      <QuickLinkFormModal
        isOpen={showAddLinkModal}
        permissions={
          {
            EditAll: true,
            EditDescription: true,
            EditDisplayName: true,
            EditTags: true,
          } as OperationPermission
        }
        onCancel={handleCloseAddLinkModal}
        onSave={handleSaveQuickLink}
      />

      <QuickLinkFormModal
        isOpen={Boolean(editingQuickLink)}
        permissions={permissions}
        quickLink={editingQuickLink}
        onCancel={handleCloseEditQuickLink}
        onSave={handleSaveEditQuickLink}
      />
    </div>
  );
};

const ArticlesPageWithFeed = withActivityFeed(ArticlesPage);

/**
 * AI mode opens an article on its own page. Notifications link to an article's activity tab, which
 * that page does not have, so a link with a tab still opens the page shared with Classic.
 */
const ContextCenterArticlesPage = () => {
  const isAiMode = useIsAiMode();
  const { fqn } = useFqn();
  const { tab, version } = useRequiredParams<{
    tab?: string;
    version?: string;
  }>();
  useNewArticleCleanup(fqn, isAiMode);

  const isPlainArticleLink = Boolean(fqn) && !version && !tab;

  return isAiMode && isPlainArticleLink ? (
    <ArticlePage fqn={fqn} key={fqn} />
  ) : (
    <ArticlesPageWithFeed />
  );
};

export default ContextCenterArticlesPage;
