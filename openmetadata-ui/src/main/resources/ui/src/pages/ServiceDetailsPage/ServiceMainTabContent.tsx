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
  Box,
  Grid,
  Toggle,
  Typography,
} from '@openmetadata/ui-core-components';
import { Assets, NoSearch } from '@openmetadata/ui-core-components/icons';
import NoDataPlaceholder from '../../components/common/EmptyPlaceholder/NoDataPlaceholder';
import NoSearchResultsPlaceholder from '../../components/common/EmptyPlaceholder/NoSearchResultsPlaceholder';
import { getLayoutGutter } from '../../utils/common/layout.utils';

import { AxiosError } from 'axios';
import { compare } from 'fast-json-patch';
import { isEmpty, isUndefined } from 'lodash';
import { EntityTags, ServiceTypes } from 'Models';
import QueryString from 'qs';
import {
  Dispatch,
  SetStateAction,
  useCallback,
  useEffect,
  useMemo,
  useState,
} from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import Description from '../../components/common/EntityDescription/Description';
import { PagingHandlerParams } from '../../components/common/NextPrevious/NextPrevious.interface';
import ResizablePanels from '../../components/common/ResizablePanels/ResizablePanels';
import { ColumnsType } from '../../components/common/Table/Table.interface';
import Table from '../../components/common/Table/TableV2';
import { GenericProvider } from '../../components/Customization/GenericProvider/GenericProvider';
import EntityRightPanel from '../../components/Entity/EntityRightPanel/EntityRightPanel';
import { EntityName } from '../../components/Modals/EntityNameModal/EntityNameModal.interface';
import { INITIAL_PAGING_VALUE } from '../../constants/constants';
import { CustomizeEntityType } from '../../constants/Customize.constants';
import { COMMON_RESIZABLE_PANEL_CONFIG } from '../../constants/ResizablePanel.constants';
import { TABLE_SCROLL_VALUE } from '../../constants/Table.constants';
import {
  COMMON_STATIC_TABLE_VISIBLE_COLUMNS,
  DEFAULT_SERVICE_TAB_VISIBLE_COLUMNS,
} from '../../constants/TableKeys.constants';
import { usePermissionProvider } from '../../context/PermissionProvider/PermissionProvider';
import { OperationPermission } from '../../context/PermissionProvider/PermissionProvider.interface';
import { EntityType } from '../../enums/entity.enum';
import { DataProduct } from '../../generated/entity/domains/dataProduct';
import { Paging } from '../../generated/type/paging';
import { UsePagingInterface } from '../../hooks/paging/usePaging';
import { useNameSort } from '../../hooks/useNameSort';
import { ServicePageData } from '../../interface/platform/service.interface';
import { ServicesType } from '../../interface/service.interface';
import { searchQuery } from '../../rest/searchAPI';
import { buildSchemaQueryFilter } from '../../utils/DatabaseSchemaDetailsUtils';
import { getBulkEditButton } from '../../utils/EntityBulkEdit/EntityBulkEditUtils';
import { getEntityBulkEditPath } from '../../utils/EntityPureUtils';
import { DISPLAY_NAME_SORT_FIELD } from '../../utils/EntitySortUtils';
import { getDerivedPermissionFlags } from '../../utils/PermissionDerivation';
import { DEFAULT_ENTITY_PERMISSION } from '../../utils/PermissionsUtils';
import {
  callServicePatchAPI,
  getServiceMainTabColumns,
} from '../../utils/ServiceMainTabContentUtils';
import {
  getCountLabel,
  getEntityTypeFromServiceCategory,
  getRootOnlyParentField,
  getSearchIndexForService,
} from '../../utils/ServicePureUtils';
import { getTagsWithoutTier, getTierTags } from '../../utils/TablePureUtils';
import { createTagObject } from '../../utils/TagsPureUtils';
import { showErrorToast } from '../../utils/ToastUtils';
import { useRequiredParams } from '../../utils/useRequiredParams';

interface ServiceMainTabContentProps {
  serviceName: string;
  servicePermission: OperationPermission;
  serviceDetails: ServicesType;
  onDescriptionUpdate: (updatedHTML: string) => Promise<void>;
  showDeleted: boolean;
  onShowDeletedChange: (value: boolean) => void;
  data: ServicePageData[];
  isServiceLoading: boolean;
  paging: Paging;
  currentPage: number;
  setFilters: (val: { [key: string]: string | undefined }) => void;
  saveUpdatedServiceData: (updatedData: ServicesType) => Promise<void>;
  pagingInfo: UsePagingInterface;
  isVersionPage?: boolean;
  /**
   * Whether the list panel sits in a card. A host that already frames the tab (the AI-mode
   * service page) passes false, and the table then stands as its own rounded card.
   */
  wrapInCard?: boolean;
  /** Skips the right panel for a host that renders its own (the AI-mode data assets tab). */
  hideRightPanel?: boolean;
  setIsServiceLoading: Dispatch<SetStateAction<boolean>>;
  onDataProductUpdate: (dataProducts: DataProduct[]) => Promise<void>;
}

function ServiceMainTabContent({
  serviceName,
  servicePermission,
  onDescriptionUpdate,
  showDeleted,
  onShowDeletedChange,
  data,
  isServiceLoading,
  paging,
  currentPage,
  serviceDetails,
  saveUpdatedServiceData,
  pagingInfo,
  isVersionPage = false,
  wrapInCard = true,
  hideRightPanel = false,
  onDataProductUpdate,
  setFilters,
  setIsServiceLoading,
}: Readonly<ServiceMainTabContentProps>) {
  const { t } = useTranslation();
  const { serviceCategory } = useRequiredParams<{
    serviceCategory: ServiceTypes;
  }>();
  const { permissions } = usePermissionProvider();
  const navigate = useNavigate();
  const [pageData, setPageData] = useState<ServicePageData[]>([]);

  const tier = getTierTags(serviceDetails?.tags ?? []);
  const tags = getTagsWithoutTier(serviceDetails?.tags ?? []);

  /**
   * Formulates updated tags and updates table entity data for API call
   * @param selectedTags
   */
  const onTagUpdate = async (selectedTags?: Array<EntityTags>) => {
    if (selectedTags) {
      const updatedTags = [...(tier ? [tier] : []), ...selectedTags];
      const updatedTable = { ...serviceDetails, tags: updatedTags };
      await saveUpdatedServiceData(updatedTable);
    }
  };

  const handleTagSelection = async (selectedTags: EntityTags[]) => {
    if (selectedTags) {
      const prevTags =
        tags?.filter((tag) =>
          selectedTags
            .map((selTag) => selTag.tagFQN)
            .includes(tag?.tagFQN as string)
        ) || [];
      const newTags = createTagObject(
        selectedTags.filter((tag) => {
          return !prevTags
            ?.map((prevTag) => prevTag.tagFQN)
            .includes(tag.tagFQN);
        })
      );

      await onTagUpdate([...prevTags, ...newTags]);
    }
  };

  const searchValue = useMemo(() => {
    const param = location.search;
    const searchData = QueryString.parse(
      param.startsWith('?') ? param.substring(1) : param
    );

    return searchData.schema as string | undefined;
  }, [location.search]);

  const resetToFirstPage = useCallback(
    () =>
      pagingInfo.handlePageChange(INITIAL_PAGING_VALUE, {
        cursorType: null,
        cursorValue: undefined,
      }),
    [pagingInfo.handlePageChange]
  );

  // REST lists by name, so a Name sort, like a search, reads its pages from the search index.
  const { nameSort, nameColumnSortOrder, handleNameSortChange } =
    useNameSort(resetToFirstPage);
  const isSearchPaged = Boolean(searchValue || nameSort);

  const handleDescriptionUpdate = useCallback(async (updatedHTML: string) => {
    try {
      await onDescriptionUpdate(updatedHTML);
    } catch {
      // Error
    }
  }, []);

  const handleDisplayNameUpdate = useCallback(
    async (entityData: EntityName, id?: string) => {
      try {
        const pageDataDetails = pageData.find((data) => data.id === id);
        if (!pageDataDetails) {
          return;
        }
        const updatedData = {
          ...pageDataDetails,
          displayName: entityData.displayName ?? undefined,
        };
        const jsonPatch = compare(pageDataDetails, updatedData);
        const response = await callServicePatchAPI(
          serviceCategory,
          pageDataDetails.id,
          jsonPatch
        );
        setPageData((prevData) =>
          prevData.map((data) => (data.id === id && response ? response : data))
        );
      } catch (error) {
        showErrorToast(error as AxiosError);
      }
    },
    [pageData, serviceCategory]
  );

  const editDisplayNamePermission = useMemo(() => {
    if (isVersionPage) {
      return false;
    }

    const servicePermissions = {
      databaseServices: permissions.databaseService,
      messagingServices: permissions.messagingService,
      dashboardServices: permissions.dashboardService,
      pipelineServices: permissions.pipelineService,
      mlmodelServices: permissions.mlmodelService,
      storageServices: permissions.storageService,
      searchServices: permissions.searchService,
      apiServices: permissions.apiService,
      driveServices: permissions.driveService,
    };

    const currentPermission =
      servicePermissions[serviceCategory as keyof typeof servicePermissions];

    // Resource-level permission (usePermissionProvider().permissions.<resourceType>) — itself
    // OperationPermission-shaped, so it runs through the same derivation as an entity-level or
    // consumer-prop permission object (Task 8 Batch 3 precedent, DatabaseSchemaTable.tsx). No
    // `deleted` argument: the old expression never gated on it.
    return getDerivedPermissionFlags(
      currentPermission ?? DEFAULT_ENTITY_PERMISSION
    ).canEditDisplayName;
  }, [permissions, serviceCategory, isVersionPage]);

  // Mirrors ServiceDetailsPage.fetchDatabases: that fetch only requests the
  // `usageSummary` field when `permissions.database.canViewUsage` is true, so
  // the column must be hidden for users without that permission — otherwise
  // every row's usage cell renders fabricated text ("0th pctile") from the
  // `?? 0` coercion on the omitted field. The flag here gates the column in
  // `getServiceMainTabColumns` exactly the way DatabaseSchemaTable already
  // gates its own Usage column on `viewUsagePermission`.
  const viewUsagePermission = useMemo(
    () =>
      getDerivedPermissionFlags(
        permissions.database ?? DEFAULT_ENTITY_PERMISSION
      ).canViewUsage,
    [permissions.database]
  );

  const tableColumn: ColumnsType<ServicePageData> = useMemo(
    () =>
      getServiceMainTabColumns(
        serviceCategory,
        editDisplayNamePermission,
        handleDisplayNameUpdate,
        searchValue,
        viewUsagePermission,
        nameColumnSortOrder
      ),
    [
      serviceCategory,
      handleDisplayNameUpdate,
      editDisplayNamePermission,
      searchValue,
      viewUsagePermission,
      nameColumnSortOrder,
    ]
  );

  const entityType = useMemo(
    () => getEntityTypeFromServiceCategory(serviceCategory),
    [serviceCategory]
  );

  const searchService = useCallback(
    async (searchValue: string, pageNumber: number = INITIAL_PAGING_VALUE) => {
      const index = getSearchIndexForService(serviceCategory);
      if (!index) {
        return;
      }
      try {
        setIsServiceLoading(true);
        const res = await searchQuery({
          pageNumber,
          pageSize: pagingInfo.pageSize,
          searchIndex: index,
          query: '',
          queryFilter: buildSchemaQueryFilter(
            'service.fullyQualifiedName.keyword',
            serviceDetails.fullyQualifiedName || '',
            searchValue,
            // A sort keeps the REST list's top level; a keyword search spans the whole service.
            searchValue ? undefined : getRootOnlyParentField(serviceCategory)
          ),
          includeDeleted: showDeleted,
          trackTotalHits: true,
          sortField: nameSort ? DISPLAY_NAME_SORT_FIELD : undefined,
          sortOrder: nameSort,
        });
        const items = res.hits.hits.map((h) => h._source as ServicePageData);
        const total = res.hits.total.value;
        setPageData(items);
        pagingInfo.handlePagingChange({ total });
      } catch (error) {
        showErrorToast(error as AxiosError);
      } finally {
        setIsServiceLoading(false);
      }
    },
    [
      getSearchIndexForService,
      pagingInfo.pageSize,
      pagingInfo.handlePagingChange,
      serviceDetails.fullyQualifiedName,
      serviceCategory,
      showDeleted,
      nameSort,
    ]
  );

  const onServiceSearch = useCallback(
    (value: string) => {
      setFilters({ schema: isEmpty(value) ? undefined : value });
      pagingInfo.handlePageChange(INITIAL_PAGING_VALUE, {
        cursorType: null,
        cursorValue: undefined,
      });
    },
    [searchService, pagingInfo]
  );

  const tablePaginationHandler = useCallback(
    ({ cursorType, currentPage }: PagingHandlerParams) => {
      if (isSearchPaged) {
        pagingInfo.handlePageChange(currentPage);
      } else if (cursorType) {
        pagingInfo.handlePageChange(
          currentPage,
          { cursorType, cursorValue: paging[cursorType] },
          pagingInfo.pageSize
        );
      }
    },
    [isSearchPaged, pagingInfo]
  );

  const searchProps = useMemo(
    () => ({
      placeholder: t('label.search-for-type', {
        type: getCountLabel(serviceCategory),
      }),
      typingInterval: 500,
      searchValue: searchValue,
      onSearch: onServiceSearch,
    }),
    [onServiceSearch, t, serviceCategory]
  );

  const handleEditTable = () => {
    navigate({
      pathname: getEntityBulkEditPath(
        EntityType.DATABASE_SERVICE,
        serviceDetails.fullyQualifiedName ?? ''
      ),
    });
  };

  // Consumer via the `servicePermission: OperationPermission` prop (Task 8 rule 2) — derive
  // named flags once instead of five separate raw/prioritized calls. `deleted` is passed
  // through: every edit flag here was already ANDed with `!serviceDetails.deleted` in the old
  // code (view flags are never deleted-gated by design, matching the old ViewCustomFields read).
  const flags = useMemo(
    () =>
      getDerivedPermissionFlags(
        servicePermission,
        Boolean(serviceDetails.deleted)
      ),
    [servicePermission, serviceDetails.deleted]
  );

  const {
    editTagsPermission,
    viewCustomPropertiesPermission,
    editGlossaryTermsPermission,
    editDescriptionPermission,
    editDataProductPermission,
  } = useMemo(
    () => ({
      editTagsPermission: flags.canEditTags,
      editGlossaryTermsPermission: flags.canEditGlossaryTerms,
      editDescriptionPermission: flags.canEditDescription,
      editDataProductPermission: flags.canEditAll,
      viewCustomPropertiesPermission: flags.canViewCustomFields,
    }),
    [flags]
  );

  useEffect(() => {
    setPageData(data);
  }, [data]);

  useEffect(() => {
    if (isSearchPaged) {
      searchService(searchValue ?? '', currentPage);
    }
  }, [searchValue, nameSort, currentPage, showDeleted]);

  return (
    <Box
      className="layout-row main-tab-content"
      style={{ ...getLayoutGutter(0, 16) }}
      wrap="nowrap">
      <Box
        className="layout-column tw:block tab-content-height-with-resizable-panel"
        style={{ maxWidth: '100%', flex: '0 0 100%' }}>
        <ResizablePanels
          firstPanel={{
            className: 'entity-resizable-panel-container',
            wrapInCard,
            children: (
              <Grid
                className="layout-row layout-grid"
                style={{ ...getLayoutGutter(16, 16) }}>
                <Grid.Item
                  className="layout-column"
                  data-testid="description-container"
                  span={24}>
                  <Description
                    description={serviceDetails.description}
                    entityName={serviceName}
                    entityType={entityType}
                    hasEditAccess={editDescriptionPermission}
                    showActions={!serviceDetails.deleted}
                    showCommentsIcon={false}
                    onDescriptionUpdate={handleDescriptionUpdate}
                  />
                </Grid.Item>
                <Grid.Item
                  className="layout-column"
                  data-testid="table-container"
                  span={24}>
                  <Box
                    inline
                    align="stretch"
                    className="layout-space w-full m-b-md"
                    direction="col"
                    gap={6}
                    itemClassName="layout-space-item">
                    <Table
                      columns={tableColumn}
                      containerClassName={
                        wrapInCard
                          ? undefined
                          : 'tw:rounded-xl tw:border-secondary'
                      }
                      customPaginationProps={{
                        currentPage,
                        isLoading: isServiceLoading,
                        isNumberBased: isSearchPaged,
                        showPagination:
                          !isUndefined(pagingInfo) && pagingInfo.showPagination,
                        pageSize: pagingInfo.pageSize,
                        paging,
                        pagingHandler: tablePaginationHandler,
                        onShowSizeChange: pagingInfo.handlePageSizeChange,
                      }}
                      data-testid="service-children-table"
                      dataSource={pageData}
                      defaultVisibleColumns={
                        DEFAULT_SERVICE_TAB_VISIBLE_COLUMNS
                      }
                      entityType={serviceCategory}
                      extraTableFilters={
                        <>
                          <span className="tw:inline-flex tw:items-center">
                            <Toggle
                              data-testid="show-deleted"
                              isSelected={showDeleted}
                              onChange={onShowDeletedChange}
                            />
                            <Typography className="m-l-xs">
                              {t('label.deleted')}
                            </Typography>
                          </span>

                          {entityType === EntityType.DATABASE_SERVICE &&
                            getBulkEditButton(
                              flags.canEditAll,
                              handleEditTable
                            )}
                        </>
                      }
                      loading={isServiceLoading}
                      locale={{
                        emptyText: (
                          <div className="tw:relative tw:min-h-42">
                            {searchValue ? (
                              <NoSearchResultsPlaceholder
                                description={t(
                                  'message.check-spelling-or-try-shorter-term'
                                )}
                                icon={<NoSearch />}
                                title={t('label.no-matching-result-plural')}
                              />
                            ) : (
                              <NoDataPlaceholder
                                icon={<Assets />}
                                title={t('message.no-entity-data-available', {
                                  entity: getCountLabel(serviceCategory),
                                })}
                              />
                            )}
                          </div>
                        ),
                      }}
                      pagination={false}
                      rowKey="id"
                      scroll={TABLE_SCROLL_VALUE}
                      searchProps={searchProps}
                      size="small"
                      staticVisibleColumns={COMMON_STATIC_TABLE_VISIBLE_COLUMNS}
                      onChange={handleNameSortChange}
                    />
                  </Box>
                </Grid.Item>
              </Grid>
            ),
            ...COMMON_RESIZABLE_PANEL_CONFIG.LEFT_PANEL,
          }}
          hideSecondPanel={hideRightPanel}
          secondPanel={{
            children: (
              <GenericProvider
                data={serviceDetails}
                permissions={servicePermission}
                type={entityType as CustomizeEntityType}
                onUpdate={saveUpdatedServiceData}>
                <div data-testid="entity-right-panel">
                  <EntityRightPanel
                    editDataProductPermission={editDataProductPermission}
                    editGlossaryTermsPermission={editGlossaryTermsPermission}
                    editTagPermission={editTagsPermission}
                    entityType={entityType}
                    selectedTags={tags}
                    showDataProductContainer={
                      entityType !== EntityType.METADATA_SERVICE
                    }
                    showTaskHandler={false}
                    viewCustomPropertiesPermission={
                      viewCustomPropertiesPermission
                    }
                    onDataProductUpdate={onDataProductUpdate}
                    onTagSelectionChange={handleTagSelection}
                  />
                </div>
              </GenericProvider>
            ),
            ...COMMON_RESIZABLE_PANEL_CONFIG.RIGHT_PANEL,
            className:
              'entity-resizable-right-panel-container entity-resizable-panel-container',
          }}
        />
      </Box>
    </Box>
  );
}

export default ServiceMainTabContent;
