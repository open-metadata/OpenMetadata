/*
 *  Copyright 2023 Collate.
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

import { Box, Card, Input } from '@openmetadata/ui-core-components';
import {
  Globe01,
  NoSearch,
  Plus,
} from '@openmetadata/ui-core-components/icons';
import classNames from 'classnames';
import { isEmpty } from 'lodash';
import { FC, useCallback, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { ROUTES } from '../../constants/constants';
import { LEARNING_PAGE_IDS } from '../../constants/Learning.constants';
import { VIEW_MODE_PAGE } from '../../constants/platform/personaAppLayout.constants';
import { DOMAIN_LIST_COLUMNS_PREFERENCE_KEY } from '../../constants/TableKeys.constants';
import { usePermissionProvider } from '../../context/PermissionProvider/PermissionProvider';
import { EntityType } from '../../enums/entity.enum';
import { PageViewMode } from '../../generated/type/personaPreferences';
import { useSavedPageSize } from '../../hooks/paging/useSavedPageSize';
import { usePersonaViewMode } from '../../hooks/platform/usePersonaViewMode';
import { useIsAiMode } from '../../hooks/useAppMode';
import { useMarketplaceStore } from '../../hooks/useMarketplaceStore';
import { getViewPageSizeOptions } from '../../utils/PaginationUtils';
import { useDelete } from '../common/atoms/actions/useDelete';
import { useCustomizableListingColumns } from '../common/atoms/domain/ui/useCustomizableListingColumns';
import { useDomainCardTemplates } from '../common/atoms/domain/ui/useDomainCardTemplates';
import { useDomainFilters } from '../common/atoms/domain/ui/useDomainFilters';
import { useDomainTableColumns } from '../common/atoms/domain/ui/useDomainTableColumns';
import ListingCustomPropertyFilter from '../common/atoms/filters/ListingCustomPropertyFilter';
import { useFilterSelection } from '../common/atoms/filters/useFilterSelection';
import { useListSearchInput } from '../common/atoms/navigation/useListSearchInput';
import { usePageHeader } from '../common/atoms/navigation/usePageHeader';
import { useTitleAndCount } from '../common/atoms/navigation/useTitleAndCount';
import { hasActiveSearchOrFilter } from '../common/atoms/shared/utils/hasActiveSearchOrFilter';
import NoDataPlaceholder from '../common/EmptyPlaceholder/NoDataPlaceholder';
import NoSearchResultsPlaceholder from '../common/EmptyPlaceholder/NoSearchResultsPlaceholder';
import EntityCardView from '../common/EntityCardView/EntityCardView.component';
import EntityListingTable from '../common/EntityListingTable/EntityListingTable.component';
import HeaderBreadcrumb from '../common/HeaderBreadcrumb/HeaderBreadcrumb.component';
import NextPrevious from '../common/NextPrevious/NextPrevious';
import ViewToggle from '../common/ViewToggle/ViewToggle';
import MarketplaceSearchInput from '../DataMarketplace/MarketplaceSearchInput/MarketplaceSearchInput.component';
import PageLayoutV1 from '../PageLayoutV1/PageLayoutV1';
import DomainTreeView from './components/DomainTreeView';
import { DomainListPageProps } from './DomainListPage.interface';
import { getDomainListCardStyle } from './DomainListPage.utils';
import { useDomainCreateDrawer } from './hooks/useDomainCreateDrawer';
import { useDomainListingData } from './hooks/useDomainListingData';

const DomainListPage = ({ renderPageHeader }: DomainListPageProps) => {
  const { isMarketplace, domainBasePath } = useMarketplaceStore();
  const { t } = useTranslation();
  const isAiMode = useIsAiMode();
  const personaView = usePersonaViewMode(VIEW_MODE_PAGE.Domains);
  const [selectedView, setView] = useState<PageViewMode>();
  const view = selectedView ?? personaView;
  const listingPageSizeOptions = getViewPageSizeOptions(view);
  const { savedPageSize: listingPageSize } = useSavedPageSize(
    listingPageSizeOptions
  );
  const domainListing = useDomainListingData({
    enableNlq: isAiMode,
    pageSize: listingPageSize,
    pageSizeOptions: listingPageSizeOptions,
  });
  const { resetPaging } = domainListing;
  const handleViewChange = useCallback(
    (nextView: PageViewMode) => {
      setView(nextView);
      resetPaging?.();
    },
    [resetPaging]
  );
  const { permissions } = usePermissionProvider();
  const [treeRefreshToken, setTreeRefreshToken] = useState(0);

  const { quickFilters, defaultFilters } = useDomainFilters({
    baseFilter: domainListing.baseFilter,
    aggregations: domainListing.aggregations || undefined,
    parsedFilters: domainListing.parsedFilters,
    onFilterChange: domainListing.handleFilterChange,
  });

  const { filterSelectionDisplay } = useFilterSelection({
    urlState: domainListing.urlState,
    filterConfigs: defaultFilters,
    parsedFilters: domainListing.parsedFilters,
    onClearAll: domainListing.handleClearFilters,
    onFilterChange: domainListing.handleFilterChange,
  });

  const { refetch: refetchDomainListing } = domainListing;

  const refreshAllDomains = useCallback(() => {
    refetchDomainListing();
    setTreeRefreshToken((prev) => prev + 1);
  }, [refetchDomainListing]);

  const { formDrawer, openDrawer } = useDomainCreateDrawer(refreshAllDomains);

  const breadcrumbItems = useMemo(
    () => [
      ...(isMarketplace
        ? [
            {
              label: t('label.data-marketplace'),
              href: ROUTES.DATA_MARKETPLACE,
            },
          ]
        : []),
      { label: t('label.domain-plural'), href: domainBasePath },
    ],
    [domainBasePath, isMarketplace, t]
  );

  const headerBreadcrumb = (
    <HeaderBreadcrumb noMargin items={breadcrumbItems} />
  );

  const standaloneBreadcrumb = useMemo(
    () =>
      !renderPageHeader && !isAiMode ? (
        <HeaderBreadcrumb items={breadcrumbItems} />
      ) : null,
    [renderPageHeader, isAiMode, breadcrumbItems]
  );

  const showHeaderSearch = isAiMode;

  const { searchInputProps } = useListSearchInput({
    searchQuery: domainListing.urlState.searchQuery,
    onSearchChange: domainListing.handleSearchChange,
  });

  const headerSearch = showHeaderSearch ? (
    <MarketplaceSearchInput
      placeholder={t('label.search-for-type', {
        type: t('label.domain-plural'),
      })}
      searchQuery={domainListing.urlState.searchQuery}
      onRefresh={domainListing.refetch}
      onSearchChange={domainListing.handleSearchChange}
    />
  ) : undefined;

  const canCreateDomain = permissions.domain?.Create || false;

  const { pageHeader } = usePageHeader({
    titleKey: 'label.domain-plural',
    descriptionMessageKey: 'message.domain-description',
    createPermission: canCreateDomain,
    addButtonLabelKey: 'label.add-domain',
    addButtonTestId: 'add-domain',
    onAddClick: openDrawer,
    learningPageId: LEARNING_PAGE_IDS.DOMAIN,
    variant: isAiMode ? 'search' : undefined,
    search: headerSearch,
    breadcrumb: headerBreadcrumb,
  });

  const { titleAndCount } = useTitleAndCount({
    titleKey: 'label.domain',
    count: domainListing.totalEntities,
    loading: domainListing.loading,
  });

  const isTreeView = view === PageViewMode.Tree;
  const listCardStyle = getDomainListCardStyle(isAiMode, isTreeView);
  const { renderDomainCard } = useDomainCardTemplates();

  const { allColumns, renderCell } = useDomainTableColumns({
    onEntityClick: domainListing.actionHandlers.onEntityClick,
  });
  const {
    columns: domainColumns,
    renderCell: renderDomainCell,
    columnCustomize,
  } = useCustomizableListingColumns({
    entityType: EntityType.DOMAIN,
    preferenceKey: DOMAIN_LIST_COLUMNS_PREFERENCE_KEY,
    entities: domainListing.entities,
    columns: allColumns,
    renderCell,
  });

  const selectedDomainEntities = useMemo(
    () =>
      domainListing.entities.filter((entity) =>
        domainListing.selectedEntities.includes(entity.id)
      ),
    [domainListing.entities, domainListing.selectedEntities]
  );

  const { deleteIconButton, deleteModal } = useDelete({
    entityType: 'domains',
    entityLabel: 'Domain',
    selectedEntities: selectedDomainEntities,
    onDeleteComplete: () => {
      domainListing.clearSelection();
      refreshAllDomains();
    },
  });

  const isSearchOrFilterActive = useCallback(
    () => hasActiveSearchOrFilter(domainListing.urlState),
    [domainListing.urlState]
  );

  const content = useMemo(() => {
    if (isTreeView) {
      return (
        <div className="tw:min-h-0 tw:flex-1 tw:overflow-y-auto tw:px-6 tw:pb-6">
          <DomainTreeView
            customPropertyFilter={domainListing.urlState.customPropertyFilter}
            filters={domainListing.urlState.filters}
            openAddDomainDrawer={openDrawer}
            refreshToken={treeRefreshToken}
            searchQuery={domainListing.urlState.searchQuery}
            onClearSearch={domainListing.handleClearAll}
          />
        </div>
      );
    }

    if (!domainListing.loading && isEmpty(domainListing.entities)) {
      if (isSearchOrFilterActive()) {
        return (
          <div className="tw:relative tw:min-h-70 tw:h-full">
            <NoSearchResultsPlaceholder
              actions={[
                {
                  color: 'primary',
                  key: 'clear-filters',
                  label: t('label.clear-entity', { entity: t('label.all') }),
                  onPress: domainListing.handleClearAll,
                },
              ]}
              description={t('message.check-spelling-or-try-different-term')}
              icon={<NoSearch />}
              title={t('label.no-matching-results')}
            />
          </div>
        );
      }

      return (
        <div className="tw:relative tw:min-h-70">
          <NoDataPlaceholder
            actions={
              permissions.domain?.Create
                ? [
                    {
                      color: 'primary',
                      iconLeading: Plus,
                      key: 'add-domain',
                      label: t('label.add-entity', {
                        entity: t('label.domain'),
                      }),
                      onPress: openDrawer,
                    },
                  ]
                : undefined
            }
            description={t('label.no-domains-yet-description')}
            icon={<Globe01 className="tw:text-fg-brand-primary" />}
            title={t('label.no-domains-yet')}
          />
        </div>
      );
    }

    const pagination = domainListing.totalEntities > 0 && (
      <Box
        className="tw:border-t tw:border-secondary tw:p-3 tw:shrink-0"
        justify="center">
        <NextPrevious
          isNumberBased
          currentPage={domainListing.currentPage}
          pageSize={domainListing.pageSize}
          paging={{ total: domainListing.totalEntities }}
          pagingHandler={({ currentPage }) =>
            domainListing.handlePageChange(currentPage)
          }
        />
      </Box>
    );

    if (view === PageViewMode.Table) {
      return (
        <>
          <EntityListingTable
            ariaLabel={t('label.domain')}
            columns={domainColumns}
            containerClassName="tw:min-h-0 tw:flex-1 tw:overflow-y-auto"
            entities={domainListing.entities}
            loading={domainListing.loading}
            renderCell={renderDomainCell}
            selectedEntities={domainListing.selectedEntities}
            onEntityClick={domainListing.actionHandlers.onEntityClick}
            onSelect={domainListing.handleSelect}
            onSelectAll={domainListing.handleSelectAll}
          />
          {pagination}
        </>
      );
    }

    return (
      <>
        <EntityCardView
          className="tw:min-h-0 tw:flex-1 tw:overflow-y-auto tw:grid-cols-[repeat(auto-fill,minmax(380px,1fr))]"
          entities={domainListing.entities}
          loading={domainListing.loading}
          renderCard={renderDomainCard}
          onEntityClick={domainListing.actionHandlers.onEntityClick}
        />
        {pagination}
      </>
    );
  }, [
    isTreeView,
    domainListing.loading,
    domainListing.entities,
    domainListing.selectedEntities,
    domainListing.actionHandlers,
    domainListing.urlState.filters,
    domainListing.urlState.searchQuery,
    domainListing.currentPage,
    domainListing.pageSize,
    domainListing.totalEntities,
    domainListing.handlePageChange,
    domainListing.handleClearAll,
    domainListing.urlState.customPropertyFilter,
    isSearchOrFilterActive,
    view,
    domainColumns,
    renderDomainCell,
    renderDomainCard,
    treeRefreshToken,
    openDrawer,
    refreshAllDomains,
    t,
    permissions.domain?.Create,
  ]);

  return (
    <Box
      className={classNames('tw:min-h-0 tw:flex-1', {
        'tw:h-[var(--om-page-height)]': isTreeView && !isAiMode,
      })}
      direction="col">
      {standaloneBreadcrumb}
      {renderPageHeader
        ? renderPageHeader({
            onAddClick: openDrawer,
            createPermission: canCreateDomain,
            count: domainListing.totalEntities,
            breadcrumb: headerBreadcrumb,
            search: headerSearch,
          })
        : pageHeader}

      <Card
        className={classNames(
          'tw:flex tw:min-h-0 tw:flex-1 tw:flex-col',
          listCardStyle.className,
          {
            'tw:mb-5': !isAiMode,
            // Compact layout pads 8px; AI content sits on the 16px gutter.
            'tw:mx-2': isAiMode,
          }
        )}
        variant={listCardStyle.variant}>
        <Box
          className="tw:px-6 tw:py-4 tw:border-b tw:border-secondary"
          direction="col"
          gap={4}>
          <Box align="center" direction="row" gap={5} wrap="wrap">
            {!showHeaderSearch && (
              <>
                {titleAndCount}
                <Input className="tw:max-w-86" {...searchInputProps} />
              </>
            )}
            {quickFilters}
            <ListingCustomPropertyFilter
              entityType={EntityType.DOMAIN}
              value={domainListing.urlState.customPropertyFilter}
              onApply={domainListing.handleCustomPropertyFilterChange}
            />
            <Box align="center" className="tw:ml-auto" direction="row" gap={5}>
              {view === PageViewMode.Table && columnCustomize}
              <ViewToggle
                value={view}
                views={[
                  PageViewMode.Table,
                  PageViewMode.Card,
                  PageViewMode.Tree,
                ]}
                onChange={handleViewChange}
              />
              {deleteIconButton}
            </Box>
          </Box>
          {filterSelectionDisplay}
        </Box>
        {content}
      </Card>
      {deleteModal}
      {formDrawer}
    </Box>
  );
};

const DomainListPageWithLayout: FC<DomainListPageProps> = (props) => {
  const isAiMode = useIsAiMode();

  return (
    <PageLayoutV1
      className={isAiMode ? 'tw:h-auto!' : undefined}
      fullHeight={isAiMode}
      pageTitle={props.pageTitle}
      variant={isAiMode ? 'compact' : 'default'}>
      <DomainListPage {...props} />
    </PageLayoutV1>
  );
};

export { DomainListPage };

export default DomainListPageWithLayout;
