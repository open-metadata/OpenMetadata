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

import {
  Avatar,
  Box,
  Card,
  Input,
  Typography,
} from '@openmetadata/ui-core-components';
import {
  DataProduct as DataProductIcon,
  NoSearch,
  Plus,
} from '@openmetadata/ui-core-components/icons';
import classNames from 'classnames';
import { isEmpty } from 'lodash';
import {
  FC,
  MouseEvent,
  ReactNode,
  useCallback,
  useMemo,
  useState,
} from 'react';
import { useTranslation } from 'react-i18next';
import { ROUTES } from '../../constants/constants';
import { LEARNING_PAGE_IDS } from '../../constants/Learning.constants';
import { VIEW_MODE_PAGE } from '../../constants/platform/personaAppLayout.constants';
import { DATA_PRODUCT_LIST_COLUMNS_PREFERENCE_KEY } from '../../constants/TableKeys.constants';
import { usePermissionProvider } from '../../context/PermissionProvider/PermissionProvider';
import { EntityType } from '../../enums/entity.enum';
import { DataProduct } from '../../generated/entity/domains/dataProduct';
import { PageViewMode } from '../../generated/type/personaPreferences';
import { useSavedPageSize } from '../../hooks/paging/useSavedPageSize';
import { usePersonaViewMode } from '../../hooks/platform/usePersonaViewMode';
import { useIsAiMode } from '../../hooks/useAppMode';
import { useMarketplaceStore } from '../../hooks/useMarketplaceStore';
import dataProductClassBase from '../../utils/DataProduct/DataProductClassBase';
import { getEntityName } from '../../utils/EntityNameUtils';
import { getEntityAvatarProps } from '../../utils/IconUtils';
import { getViewPageSizeOptions } from '../../utils/PaginationUtils';
import { renderBreakableTooltip } from '../../utils/TooltipUtils';
import { useDelete } from '../common/atoms/actions/useDelete';
import {
  CLIPPED_NAME_CLASS,
  NAME_CELL_CLIP_CLASS,
  renderDomainClassificationTagsCell,
  renderDomainExpertsCell,
  renderDomainGlossaryTagsCell,
  renderDomainOwnersCell,
  renderDomainsCell,
} from '../common/atoms/domain/ui/domainFieldRenderers';
import { useCustomizableListingColumns } from '../common/atoms/domain/ui/useCustomizableListingColumns';
import { useDataProductFilters } from '../common/atoms/domain/ui/useDataProductFilters';
import { useDomainCardTemplates } from '../common/atoms/domain/ui/useDomainCardTemplates';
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
import { ColumnDef } from '../common/EntityListingTable/EntityListingTable.interface';
import HeaderBreadcrumb from '../common/HeaderBreadcrumb/HeaderBreadcrumb.component';
import NextPrevious from '../common/NextPrevious/NextPrevious';
import ViewToggle from '../common/ViewToggle/ViewToggle';
import MarketplaceSearchInput from '../DataMarketplace/MarketplaceSearchInput/MarketplaceSearchInput.component';
import PageLayoutV1 from '../PageLayoutV1/PageLayoutV1';
import { DataProductListPageProps } from './DataProductListPage.interface';
import { useDataProductCreateDrawer } from './hooks/useDataProductCreateDrawer';
import { useDataProductListingData } from './hooks/useDataProductListingData';

const renderDataProductNameCell = (
  entity: DataProduct,
  onEntityClick?: (entity: DataProduct) => void
): ReactNode => {
  const entityName = getEntityName(entity);
  const showName =
    entity.displayName && entity.name && entity.displayName !== entity.name;

  const handleNameClick = (event: MouseEvent<HTMLDivElement>) => {
    event.stopPropagation();
    onEntityClick?.(entity);
  };

  return (
    <Box
      align="center"
      className={NAME_CELL_CLIP_CLASS}
      data-testid="entity-name"
      direction="row"
      gap={3}
      onClick={handleNameClick}>
      <Avatar size="md" {...getEntityAvatarProps(entity)} />
      <Box className="tw:min-w-0" direction="col">
        <Typography
          className={CLIPPED_NAME_CLASS}
          ellipsis={{ tooltip: renderBreakableTooltip(entityName) }}
          size="text-sm"
          weight="medium">
          {entityName}
        </Typography>
        {showName && (
          <Typography
            className={CLIPPED_NAME_CLASS}
            ellipsis={{ tooltip: renderBreakableTooltip(entity.name) }}
            size="text-xs">
            {entity.name}
          </Typography>
        )}
      </Box>
    </Box>
  );
};

const DataProductListPage = ({
  renderPageHeader,
}: DataProductListPageProps) => {
  const { isMarketplace, dataProductBasePath } = useMarketplaceStore();
  const { t } = useTranslation();
  const isAiMode = useIsAiMode();
  const personaView = usePersonaViewMode(VIEW_MODE_PAGE.DataProducts);
  const [selectedView, setView] = useState<PageViewMode>();
  const view = selectedView ?? personaView;
  const listingPageSizeOptions = getViewPageSizeOptions(view);
  const { savedPageSize: listingPageSize } = useSavedPageSize(
    listingPageSizeOptions
  );
  const dataProductListing = useDataProductListingData({
    enableNlq: isAiMode,
    pageSize: listingPageSize,
    pageSizeOptions: listingPageSizeOptions,
  });
  const { resetPaging } = dataProductListing;
  const handleViewChange = useCallback(
    (nextView: PageViewMode) => {
      setView(nextView);
      resetPaging?.();
    },
    [resetPaging]
  );
  const { permissions } = usePermissionProvider();
  const { quickFilters, defaultFilters } = useDataProductFilters({
    aggregations: dataProductListing.aggregations || undefined,
    parsedFilters: dataProductListing.parsedFilters,
    onFilterChange: dataProductListing.handleFilterChange,
  });

  const { filterSelectionDisplay } = useFilterSelection({
    urlState: dataProductListing.urlState,
    filterConfigs: defaultFilters,
    parsedFilters: dataProductListing.parsedFilters,
    onClearAll: dataProductListing.handleClearFilters,
    onFilterChange: dataProductListing.handleFilterChange,
  });

  const refreshDataProducts = useCallback(() => {
    dataProductListing.refetch();
  }, [dataProductListing]);

  const { formDrawer, openDrawer } =
    useDataProductCreateDrawer(refreshDataProducts);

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
      {
        label: t('label.data-product-plural'),
        href: dataProductBasePath,
      },
    ],
    [dataProductBasePath, isMarketplace, t]
  );

  const headerBreadcrumb = (
    <HeaderBreadcrumb noMargin items={breadcrumbItems} />
  );

  const showHeaderSearch = isAiMode;

  const { searchInputProps } = useListSearchInput({
    searchQuery: dataProductListing.urlState.searchQuery,
    onSearchChange: dataProductListing.handleSearchChange,
  });

  const headerSearch = showHeaderSearch ? (
    <MarketplaceSearchInput
      placeholder={t('label.search-for-type', {
        type: t('label.data-product-plural'),
      })}
      searchQuery={dataProductListing.urlState.searchQuery}
      onRefresh={dataProductListing.refetch}
      onSearchChange={dataProductListing.handleSearchChange}
    />
  ) : undefined;

  const { pageHeader } = usePageHeader({
    titleKey: 'label.data-product-plural',
    descriptionMessageKey: 'message.data-product-description',
    createPermission: permissions.dataProduct?.Create || false,
    addButtonLabelKey: 'label.add-data-product',
    onAddClick: openDrawer,
    learningPageId: LEARNING_PAGE_IDS.DATA_PRODUCT,
    variant: isAiMode ? 'search' : undefined,
    search: headerSearch,
    breadcrumb: headerBreadcrumb,
  });

  const { titleAndCount } = useTitleAndCount({
    titleKey: 'label.data-product',
    count: dataProductListing.totalEntities,
    loading: dataProductListing.loading,
  });

  const { renderDataProductCard } = useDomainCardTemplates();

  const extraColumns = useMemo(
    () => dataProductClassBase.getListingExtraColumns(),
    []
  );

  const allColumns: ColumnDef[] = useMemo(
    () => [
      { id: 'name', label: t('label.data-product') },
      { id: 'owners', label: t('label.owner') },
      { id: 'glossaryTerms', label: t('label.glossary-term-plural') },
      { id: 'domains', label: t('label.domain-plural') },
      { id: 'tags', label: t('label.tag-plural') },
      { id: 'experts', label: t('label.expert-plural') },
      ...extraColumns.map(({ id, labelKey }) => ({ id, label: t(labelKey) })),
    ],
    [t, extraColumns]
  );

  const renderCell = useCallback(
    (entity: DataProduct, columnId: string): ReactNode => {
      switch (columnId) {
        case 'name':
          return renderDataProductNameCell(
            entity,
            dataProductListing.actionHandlers.onEntityClick
          );
        case 'owners':
          return renderDomainOwnersCell(entity, {
            showDashPlaceholder: true,
          });
        case 'glossaryTerms':
          return renderDomainGlossaryTagsCell(entity);
        case 'domains':
          return renderDomainsCell(entity);
        case 'tags':
          return renderDomainClassificationTagsCell(entity);
        case 'experts':
          return renderDomainExpertsCell(entity, {
            showDashPlaceholder: true,
          });
        default:
          return (
            extraColumns
              .find((column) => column.id === columnId)
              ?.render(entity) ?? null
          );
      }
    },
    [dataProductListing.actionHandlers.onEntityClick, extraColumns]
  );

  const {
    columns: dataProductColumns,
    renderCell: renderDataProductCell,
    columnCustomize,
  } = useCustomizableListingColumns({
    entityType: EntityType.DATA_PRODUCT,
    preferenceKey: DATA_PRODUCT_LIST_COLUMNS_PREFERENCE_KEY,
    entities: dataProductListing.entities,
    columns: allColumns,
    renderCell,
  });

  const selectedDataProductEntities = useMemo(
    () =>
      dataProductListing.entities.filter((entity) =>
        dataProductListing.selectedEntities.includes(entity.id)
      ),
    [dataProductListing.entities, dataProductListing.selectedEntities]
  );

  const { deleteIconButton, deleteModal } = useDelete({
    entityType: 'dataProducts',
    entityLabel: 'Data Product',
    selectedEntities: selectedDataProductEntities,
    onDeleteComplete: () => {
      dataProductListing.clearSelection();
      dataProductListing.refetch();
    },
  });

  const isSearchOrFilterActive = useCallback(
    () => hasActiveSearchOrFilter(dataProductListing.urlState),
    [dataProductListing.urlState]
  );

  const content = useMemo(() => {
    if (!dataProductListing.loading && isEmpty(dataProductListing.entities)) {
      if (isSearchOrFilterActive()) {
        return (
          <div className="tw:relative tw:min-h-70 tw:h-full">
            <NoSearchResultsPlaceholder
              actions={[
                {
                  color: 'primary',
                  key: 'clear-filters',
                  label: t('label.clear-entity', { entity: t('label.all') }),
                  onPress: dataProductListing.handleClearAll,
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
        <div
          className="tw:relative tw:min-h-70"
          data-testid="no-data-placeholder">
          <NoDataPlaceholder
            actions={
              permissions.dataProduct?.Create
                ? [
                    {
                      color: 'primary',
                      iconLeading: Plus,
                      key: 'add-data-product',
                      label: t('label.add-entity', {
                        entity: t('label.data-product'),
                      }),
                      onPress: openDrawer,
                    },
                  ]
                : undefined
            }
            description={t('label.no-data-products-yet-description')}
            icon={<DataProductIcon className="tw:text-fg-brand-primary" />}
            title={t('label.no-data-products-yet')}
          />
        </div>
      );
    }

    const pagination = dataProductListing.totalEntities > 0 && (
      <Box
        className="tw:border-t tw:border-secondary tw:p-3 tw:shrink-0"
        justify="center">
        <NextPrevious
          isNumberBased
          currentPage={dataProductListing.currentPage}
          pageSize={dataProductListing.pageSize}
          paging={{ total: dataProductListing.totalEntities }}
          pagingHandler={({ currentPage }) =>
            dataProductListing.handlePageChange(currentPage)
          }
        />
      </Box>
    );

    if (view === PageViewMode.Table) {
      return (
        <>
          <EntityListingTable
            ariaLabel={t('label.data-product')}
            columns={dataProductColumns}
            containerClassName="tw:min-h-0 tw:flex-1 tw:overflow-y-auto"
            entities={dataProductListing.entities}
            loading={dataProductListing.loading}
            renderCell={renderDataProductCell}
            selectedEntities={dataProductListing.selectedEntities}
            onEntityClick={dataProductListing.actionHandlers.onEntityClick}
            onSelect={dataProductListing.handleSelect}
            onSelectAll={dataProductListing.handleSelectAll}
          />
          {pagination}
        </>
      );
    }

    return (
      <>
        <EntityCardView
          className="tw:min-h-0 tw:flex-1 tw:overflow-y-auto tw:grid-cols-[repeat(auto-fill,minmax(380px,1fr))]"
          entities={dataProductListing.entities}
          loading={dataProductListing.loading}
          renderCard={renderDataProductCard}
          onEntityClick={dataProductListing.actionHandlers.onEntityClick}
        />
        {pagination}
      </>
    );
  }, [
    dataProductListing.loading,
    dataProductListing.entities,
    dataProductListing.selectedEntities,
    dataProductListing.actionHandlers,
    dataProductListing.currentPage,
    dataProductListing.pageSize,
    dataProductListing.totalEntities,
    dataProductListing.handlePageChange,
    dataProductListing.handleClearAll,
    isSearchOrFilterActive,
    view,
    dataProductColumns,
    renderDataProductCell,
    renderDataProductCard,
    openDrawer,
    t,
    permissions.dataProduct?.Create,
  ]);

  const renderHeader = () => (
    <>
      {!renderPageHeader && !isAiMode && (
        <HeaderBreadcrumb items={breadcrumbItems} />
      )}
      {renderPageHeader
        ? renderPageHeader({
            onAddClick: openDrawer,
            createPermission: permissions.dataProduct?.Create || false,
            count: dataProductListing.totalEntities,
            breadcrumb: headerBreadcrumb,
            search: headerSearch,
          })
        : pageHeader}
    </>
  );

  return (
    <>
      {renderHeader()}

      <Card
        className={classNames('tw:flex tw:min-h-0 tw:flex-1 tw:flex-col', {
          'tw:mb-5': !isAiMode,
          // Compact layout pads 8px; AI content sits on the 16px gutter.
          'tw:mx-2': isAiMode,
        })}
        variant={isAiMode ? 'default' : 'elevated'}>
        <Box
          className="tw:px-6 tw:py-4 tw:border-b tw:border-secondary"
          direction="col"
          gap={4}>
          <Box align="center" direction="row" gap={5} wrap="wrap">
            {!showHeaderSearch && titleAndCount}
            {!showHeaderSearch && (
              <Input className="tw:max-w-86" {...searchInputProps} />
            )}
            {quickFilters}
            <ListingCustomPropertyFilter
              entityType={EntityType.DATA_PRODUCT}
              value={dataProductListing.urlState.customPropertyFilter}
              onApply={dataProductListing.handleCustomPropertyFilterChange}
            />
            <Box align="center" className="tw:ml-auto" direction="row" gap={5}>
              {view === PageViewMode.Table && columnCustomize}
              <ViewToggle value={view} onChange={handleViewChange} />
              {deleteIconButton}
            </Box>
          </Box>
          {filterSelectionDisplay}
        </Box>
        {content}
      </Card>
      {deleteModal}
      {formDrawer}
    </>
  );
};

const DataProductListPageWithLayout: FC<DataProductListPageProps> = (props) => {
  const isAiMode = useIsAiMode();

  return (
    <PageLayoutV1
      className={isAiMode ? 'tw:h-auto!' : undefined}
      fullHeight={isAiMode}
      pageTitle={props.pageTitle}
      variant={isAiMode ? 'compact' : 'default'}>
      <DataProductListPage {...props} />
    </PageLayoutV1>
  );
};

export { DataProductListPage };

export default DataProductListPageWithLayout;
