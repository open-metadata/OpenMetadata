/*
 *  Copyright 2022 Collate.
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
  Button as CoreButton,
  Card,
  Grid,
  Tooltip,
  Typography,
} from '@openmetadata/ui-core-components';
import { AxiosError } from 'axios';
import { isEmpty, isEqual, map, startCase } from 'lodash';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Link, useNavigate } from 'react-router-dom';
import {
  GRID_PAGE_SIZE_OPTIONS,
  INITIAL_PAGING_VALUE,
  LIST_PAGE_SIZE_OPTIONS,
  pagingObject,
} from '../../../constants/constants';
import { NO_PERMISSION_FOR_ACTION } from '../../../constants/HelperTextUtil';
import { LEARNING_PAGE_IDS } from '../../../constants/Learning.constants';
import { PAGE_HEADERS } from '../../../constants/PageHeaders.constant';
import {
  getServiceEmptyStateConfig,
  SERVICE_EMPTY_STATE_ICON_CLASS,
} from '../../../constants/ServiceEmptyState.constant';
import { OPEN_METADATA } from '../../../constants/Services.constant';
import { TABLE_COLUMNS_KEYS } from '../../../constants/TableKeys.constants';
import { useAirflowStatus } from '../../../context/AirflowStatusProvider/AirflowStatusProvider';
import { usePermissionProvider } from '../../../context/PermissionProvider/PermissionProvider';
import { ServiceCategory } from '../../../enums/service.enum';
import { Operation } from '../../../generated/entity/policies/policy';
import { Include } from '../../../generated/type/include';
import { Paging } from '../../../generated/type/paging';
import LimitWrapper from '../../../hoc/LimitWrapper';
import { usePaging } from '../../../hooks/paging/usePaging';
import { useTableFilters } from '../../../hooks/useTableFilters';
import { DatabaseServiceSearchSource } from '../../../interface/search.interface';
import { ServicesType } from '../../../interface/service.interface';
import { getServices, searchService } from '../../../rest/serviceAPI';
import { getLayoutGutter } from '../../../utils/common/layout.utils';
import connectionsRouterClassBase from '../../../utils/ConnectionsRouterClassBase';
import { getEntityName } from '../../../utils/EntityNameUtils';
import {
  highlightSearchText,
  renderHighlightedText,
} from '../../../utils/EntitySearchUtils';
import { getColumnSorter } from '../../../utils/EntitySortUtils';
import { shouldShowPager } from '../../../utils/PaginationUtils';
import {
  checkPermission,
  isForbiddenError,
} from '../../../utils/PermissionsUtils';
import { getServiceDetailsPath } from '../../../utils/RouterUtils';
import {
  getResourceEntityFromServiceCategory,
  getServiceTypesFromServiceCategory,
} from '../../../utils/ServicePureUtils';
import serviceUtilClassBase from '../../../utils/ServiceUtilClassBase';
import { getOptionalFields } from '../../../utils/ServiceUtils';
import {
  columnFilterIcon,
  ownerTableObject,
} from '../../../utils/TableColumn.util';
import { showErrorToast } from '../../../utils/ToastUtils';
import { DomainFilterChip } from '../../common/DomainFilterChip/DomainFilterChip.component';
import NoDataPlaceholder from '../../common/EmptyPlaceholder/NoDataPlaceholder';
import PermissionPlaceholder from '../../common/EmptyPlaceholder/PermissionPlaceholder';
import { ListView } from '../../common/ListView/ListView.component';
import { ListViewOptions } from '../../common/ListView/ListView.interface';
import { PagingHandlerParams } from '../../common/NextPrevious/NextPrevious.interface';
import RichTextEditorPreviewerV1 from '../../common/RichTextEditor/RichTextEditorPreviewerV1';
import RichTextEditorPreviewerNew from '../../common/RichTextEditor/RichTextEditorPreviewNew';
import ButtonSkeleton from '../../common/Skeleton/CommonSkeletons/ControlElements/ControlElements.component';
import { ColumnsType, TableProps } from '../../common/Table/Table.interface';
import { ColumnFilter } from '../../Database/ColumnFilter/ColumnFilter.component';
import PageHeader from '../../PageHeader/PageHeader.component';
import { NO_URL_FILTERS } from './Services.constants';

interface ServicesProps {
  serviceName: ServiceCategory;
}

const Services = ({ serviceName }: ServicesProps) => {
  const { t } = useTranslation();
  const { isFetchingStatus } = useAirflowStatus();

  const navigate = useNavigate();
  const handleAddServiceClick = useCallback(() => {
    navigate(connectionsRouterClassBase.getAddServicePath(serviceName));
  }, [navigate, serviceName]);

  const [isLoading, setIsLoading] = useState(true);
  // A resource-level conditional View grant opens this page, but the list call still 403s when the
  // backend cannot honour the condition at list time; show the permission placeholder then.
  const [isForbidden, setIsForbidden] = useState(false);
  const latestServiceRequest = useRef(0);
  const [serviceDetails, setServiceDetails] = useState<ServicesType[]>([]);
  const [searchTerm, setSearchTerm] = useState('');
  const [serviceTypeFilter, setServiceTypeFilter] =
    useState<Array<ServicesType['serviceType']>>();
  const [currentView, setCurrentView] = useState(ListViewOptions.TABLE);
  const isCardView = currentView === ListViewOptions.CARD;
  const pageSizeOptions = isCardView
    ? GRID_PAGE_SIZE_OPTIONS
    : LIST_PAGE_SIZE_OPTIONS;
  const {
    paging,
    handlePagingChange,
    currentPage,
    handlePageChange,
    pageSize,
    handlePageSizeChange,
    pagingCursor,
  } = usePaging(undefined, pageSizeOptions);

  const { setFilters: setPagingUrlParams } = useTableFilters(NO_URL_FILTERS);

  const handleViewChange = useCallback(
    (view: ListViewOptions) => {
      setCurrentView(view);
      setPagingUrlParams({
        currentPage: null,
        cursorType: null,
        cursorValue: null,
        pageSize: null,
      });
    },
    [setPagingUrlParams]
  );
  const [deleted, setDeleted] = useState<boolean>(false);
  const { permissions } = usePermissionProvider();

  const serviceQueryFilter = useMemo(() => {
    const mustClauses: object[] = [];

    if (searchTerm) {
      const escapedTerm = searchTerm.replaceAll(/[*?\\]/g, String.raw`\$&`);
      mustClauses.push({
        bool: {
          should: [
            { wildcard: { 'name.keyword': `*${escapedTerm}*` } },
            { wildcard: { 'displayName.keyword': `*${escapedTerm}*` } },
          ],
          minimum_should_match: 1,
        },
      });
    }

    if (serviceTypeFilter && !isEmpty(serviceTypeFilter)) {
      mustClauses.push({
        bool: {
          should: serviceTypeFilter.map((type) => ({
            term: { serviceType: type },
          })),
          minimum_should_match: 1,
        },
      });
    }

    return mustClauses.length
      ? { query: { bool: { must: mustClauses } } }
      : undefined;
  }, [searchTerm, serviceTypeFilter]);

  const searchIndex = useMemo(() => {
    return serviceUtilClassBase.getSearchIndexFromEntityType(serviceName);
  }, [serviceName]);

  useEffect(() => {
    setSearchTerm('');
    setServiceTypeFilter([]);
  }, [serviceName]);

  const getServiceDetails = useCallback(
    async ({
      currentPage,
      after,
      before,
      queryFilter,
    }: {
      limit?: number;
      currentPage?: number;
      after?: string;
      before?: string;
      queryFilter?: Record<string, unknown>;
    }) => {
      const requestId = ++latestServiceRequest.current;
      setIsLoading(true);
      try {
        let services = [];
        let servicePaging: Paging;
        if (isEmpty(queryFilter)) {
          const { data, paging } = await getServices({
            serviceName,
            limit: pageSize,
            after,
            before,
            include: deleted ? Include.Deleted : Include.NonDeleted,
          });

          services = data;
          servicePaging = paging;
        } else {
          const {
            hits: { hits, total },
          } = await searchService({
            searchIndex,
            limit: pageSize,
            currentPage,
            queryFilter,
            deleted,
          });

          services = hits.map(
            ({ _source }) => _source as DatabaseServiceSearchSource
          );
          servicePaging = { total: total.value };
        }

        if (requestId !== latestServiceRequest.current) {
          return;
        }

        handlePagingChange(servicePaging);
        setIsForbidden(false);
        setServiceDetails(
          serviceName === ServiceCategory.METADATA_SERVICES
            ? services.filter(
                (service) => service.fullyQualifiedName !== OPEN_METADATA
              )
            : services
        );
      } catch (error) {
        if (requestId !== latestServiceRequest.current) {
          return;
        }
        setIsForbidden(isForbiddenError(error));
        setServiceDetails([]);
        handlePagingChange(pagingObject);
        showErrorToast(
          error as AxiosError,
          t('server.entity-fetch-error', { entity: t('label.service-plural') })
        );
      } finally {
        if (requestId === latestServiceRequest.current) {
          setIsLoading(false);
        }
      }
    },
    [searchIndex, serviceName, deleted, pageSize]
  );

  const handleServicePageChange = useCallback(
    ({ cursorType, currentPage }: PagingHandlerParams) => {
      if (!isEmpty(serviceQueryFilter)) {
        handlePageChange(currentPage);
      } else if (cursorType) {
        handlePageChange(
          currentPage,
          { cursorType, cursorValue: paging[cursorType] },
          pageSize
        );
      }
    },
    [serviceQueryFilter, paging, pageSize, handlePageChange]
  );

  const addServicePermission = useMemo(
    () =>
      !isEmpty(permissions) &&
      checkPermission(
        Operation.Create,
        getResourceEntityFromServiceCategory(serviceName),
        permissions
      ),
    [permissions, serviceName]
  );

  const handleDeletedSwitchChange = useCallback(() => {
    handlePageChange(INITIAL_PAGING_VALUE, {
      cursorType: null,
      cursorValue: undefined,
    });
    setDeleted((prevValue) => !prevValue);
  }, [handlePageChange]);

  const getServicePageHeader = useCallback(() => {
    const pageHeaderByCategory: Partial<
      Record<ServiceCategory, (typeof PAGE_HEADERS)[keyof typeof PAGE_HEADERS]>
    > = {
      [ServiceCategory.DATABASE_SERVICES]: PAGE_HEADERS.DATABASES_SERVICES,
      [ServiceCategory.DASHBOARD_SERVICES]: PAGE_HEADERS.DASHBOARD_SERVICES,
      [ServiceCategory.MESSAGING_SERVICES]: PAGE_HEADERS.MESSAGING_SERVICES,
      [ServiceCategory.METADATA_SERVICES]: PAGE_HEADERS.METADATA_SERVICES,
      [ServiceCategory.ML_MODEL_SERVICES]: PAGE_HEADERS.ML_MODELS_SERVICES,
      [ServiceCategory.PIPELINE_SERVICES]: PAGE_HEADERS.PIPELINES_SERVICES,
      [ServiceCategory.STORAGE_SERVICES]: PAGE_HEADERS.STORAGE_SERVICES,
      [ServiceCategory.SEARCH_SERVICES]: PAGE_HEADERS.SEARCH_SERVICES,
      [ServiceCategory.API_SERVICES]: PAGE_HEADERS.API_SERVICES,
      [ServiceCategory.SECURITY_SERVICES]: PAGE_HEADERS.SECURITY_SERVICES,
      [ServiceCategory.DRIVE_SERVICES]: PAGE_HEADERS.DRIVE_SERVICES,
    };

    const pageHeader =
      pageHeaderByCategory[serviceName] ?? PAGE_HEADERS.DATABASES_SERVICES;

    return {
      header: t(pageHeader.header),
      subHeader: t(pageHeader.subHeader),
    };
  }, [serviceName, t]);

  const noDataPlaceholder = useMemo(() => {
    // A search or filter that matched nothing is not a first-run state — telling the user to
    // connect their first service there would be wrong, so it keeps the plain no-data message. The
    // deleted view is the same kind of narrowing: "no deleted services" says nothing about whether
    // the category has any.
    if (!isEmpty(searchTerm) || serviceQueryFilter || deleted) {
      return (
        <div className="tw:relative tw:h-full tw:w-full tw:min-h-60 tw:rounded-xl tw:bg-surface">
          <NoDataPlaceholder data-testid="no-data-placeholder" />
        </div>
      );
    }

    const {
      icon: EmptyStateIcon,
      titleKey,
      descriptionKey,
    } = getServiceEmptyStateConfig(serviceName);

    return (
      // EmptyPlaceholder fills its nearest positioned ancestor, so the host has to be relative.
      <div
        className="tw:relative tw:min-h-[400px]"
        data-testid="services-empty-placeholder">
        <NoDataPlaceholder
          description={t(descriptionKey)}
          // `footer` rather than `actions` so the button keeps the same LimitWrapper the header
          // button has — service creation is limit-gated wherever the action appears.
          footer={
            addServicePermission && (
              <LimitWrapper resource="dataAssets">
                {/* Not `add-service-button` — that testid belongs to the header button, which is
                    on screen at the same time, so reusing it would make the selector ambiguous. */}
                <Button
                  color="primary"
                  data-testid="add-placeholder-button"
                  size="md"
                  onPress={handleAddServiceClick}>
                  {t('label.add-new-entity', { entity: t('label.service') })}
                </Button>
              </LimitWrapper>
            )
          }
          icon={<EmptyStateIcon className={SERVICE_EMPTY_STATE_ICON_CLASS} />}
          title={t(titleKey)}
        />
      </div>
    );
  }, [
    addServicePermission,
    serviceName,
    searchTerm,
    serviceQueryFilter,
    deleted,
    handleAddServiceClick,
    t,
  ]);

  const serviceTypeFilters = useMemo(() => {
    return map(getServiceTypesFromServiceCategory(serviceName), (value) => ({
      text: startCase(value),
      value,
    }));
  }, [serviceName]);

  const customPaginationTableProps = useMemo(
    () => ({
      showPagination: shouldShowPager(serviceDetails),
      currentPage,
      isLoading,
      isNumberBased: !isEmpty(searchTerm) || !isEmpty(serviceTypeFilter),
      pageSize,
      pageSizeOptions,
      paging,
      pagingHandler: handleServicePageChange,
      onShowSizeChange: handlePageSizeChange,
    }),
    [
      serviceDetails,
      currentPage,
      isLoading,
      searchTerm,
      serviceTypeFilter,
      pageSize,
      pageSizeOptions,
      paging,
      handleServicePageChange,
      handlePageSizeChange,
    ]
  );

  const getServiceLogoElement = useCallback(
    (service: ServicesType, className: string) => (
      <img
        alt={getEntityName(service)}
        className={className}
        src={serviceUtilClassBase.getServiceTypeLogo(service)}
      />
    ),
    []
  );

  const columns: ColumnsType<ServicesType> = useMemo(
    () => [
      {
        title: t('label.name'),
        dataIndex: TABLE_COLUMNS_KEYS.NAME,
        key: TABLE_COLUMNS_KEYS.NAME,
        width: 200,
        sorter: getColumnSorter<ServicesType, 'name'>('name'),
        render: (name, record) => (
          <div className="d-flex gap-2 items-center">
            {getServiceLogoElement(record, 'w-4')}
            <Link
              className="max-two-lines"
              data-testid={`service-name-${name}`}
              to={getServiceDetailsPath(
                record.fullyQualifiedName ?? record.name,
                serviceName
              )}>
              {renderHighlightedText(
                highlightSearchText(getEntityName(record), searchTerm)
              )}
            </Link>
          </div>
        ),
      },
      {
        title: t('label.description'),
        dataIndex: TABLE_COLUMNS_KEYS.DESCRIPTION,
        key: TABLE_COLUMNS_KEYS.DESCRIPTION,
        width: 200,
        render: (description) =>
          description ? (
            <RichTextEditorPreviewerNew
              className="max-two-lines"
              markdown={highlightSearchText(description, searchTerm)}
            />
          ) : (
            <span className="text-grey-muted">{t('label.no-description')}</span>
          ),
      },
      {
        title: t('label.type'),
        dataIndex: TABLE_COLUMNS_KEYS.SERVICE_TYPE,
        key: TABLE_COLUMNS_KEYS.SERVICE_TYPE,
        width: 200,
        filterDropdown: ColumnFilter,
        filterIcon: columnFilterIcon,
        filtered: !isEmpty(serviceTypeFilter),
        filteredValue: serviceTypeFilter,
        filters: serviceTypeFilters,
        render: (serviceType) => (
          <span className="font-normal text-grey-body">
            {renderHighlightedText(
              highlightSearchText(serviceType, searchTerm)
            )}
          </span>
        ),
      },
      ...ownerTableObject<ServicesType>(),
    ],
    [t, serviceName, searchTerm, serviceTypeFilter, serviceTypeFilters]
  );

  const serviceCardRenderer = (service: ServicesType) => {
    return (
      <Grid.Item
        className="layout-column tw:col-span-24 tw:min-[992px]:col-span-8 tw:min-[1200px]:col-span-6"
        key={service.name}>
        <Card className="w-full" size="sm">
          <Card.Content>
            <div
              className="d-flex justify-between text-grey-muted"
              data-testid="service-card">
              <Grid
                className="layout-row layout-grid"
                style={{ ...getLayoutGutter(0, 6) }}>
                <Grid.Item className="layout-column" span={24}>
                  <Link
                    className="no-underline"
                    to={getServiceDetailsPath(
                      service.fullyQualifiedName ?? service.name,
                      serviceName
                    )}>
                    <Typography
                      className="text-base text-grey-body font-medium truncate w-48 d-inline-block"
                      data-testid={`service-name-${service.name}`}
                      title={getEntityName(service)}>
                      {getEntityName(service)}
                    </Typography>
                  </Link>
                  <div
                    className="p-t-xs text-grey-body break-all description-text"
                    data-testid="service-description">
                    {service.description ? (
                      <RichTextEditorPreviewerV1
                        className="max-two-lines"
                        enableSeeMoreVariant={false}
                        markdown={service.description}
                      />
                    ) : (
                      <span className="text-grey-muted">
                        {t('label.no-description')}
                      </span>
                    )}
                  </div>
                  {getOptionalFields(service, serviceName)}
                </Grid.Item>
                <Grid.Item className="layout-column" span={24}>
                  <div className="m-b-xss" data-testid="service-type">
                    <span className="m-b-0">{`${t('label.type')}:`}</span>
                    <span className="font-normal m-l-xss text-grey-body">
                      {service.serviceType}
                    </span>
                  </div>
                </Grid.Item>
              </Grid>

              <div className="d-flex flex-col justify-between flex-none">
                <div className="d-flex justify-end" data-testid="service-icon">
                  {getServiceLogoElement(service, 'h-7')}
                </div>
              </div>
            </div>
          </Card.Content>
        </Card>
      </Grid.Item>
    );
  };

  const handleServiceSearch = useCallback(
    async (search: string) => {
      handlePageChange(INITIAL_PAGING_VALUE, {
        cursorType: null,
        cursorValue: undefined,
      });
      setSearchTerm(search);
    },
    [getServiceDetails]
  );

  useEffect(() => {
    const {
      cursorType,
      cursorValue,
      currentPage: cursorPage,
    } = pagingCursor ?? {};

    // A filter reset can update local paging before the URL catches up.
    if (Number(cursorPage ?? currentPage) !== currentPage) {
      return;
    }

    if (cursorType && cursorValue) {
      getServiceDetails({
        limit: pageSize,
        currentPage,
        queryFilter: serviceQueryFilter,
        [cursorType as 'before' | 'after']: cursorValue,
      });

      return;
    }
    getServiceDetails({
      limit: pageSize,
      currentPage,
      queryFilter: serviceQueryFilter,
    });
  }, [
    searchIndex,
    pageSize,
    serviceName,
    searchTerm,
    serviceQueryFilter,
    deleted,
    currentPage,
    pagingCursor,
  ]);

  const handleTableChange: TableProps<ServicesType>['onChange'] = (
    _pagination,
    filters
  ) => {
    const nextServiceTypeFilter = (filters.serviceType ??
      []) as ServicesType['serviceType'][];

    if (!isEqual(nextServiceTypeFilter, serviceTypeFilter ?? [])) {
      handlePageChange(INITIAL_PAGING_VALUE, {
        cursorType: null,
        cursorValue: undefined,
      });
    }
    setServiceTypeFilter(nextServiceTypeFilter);
  };

  if (isForbidden) {
    return (
      <div className="tw:relative tw:h-full tw:w-full tw:min-h-60 tw:rounded-xl tw:bg-surface">
        <PermissionPlaceholder
          data-testid="permission-error-placeholder"
          permissionValue={t('label.view-entity', {
            entity: startCase(serviceName),
          })}
        />
      </div>
    );
  }

  return (
    <Grid
      className="layout-row layout-grid justify-center"
      data-testid="services-container"
      style={{ ...getLayoutGutter(16, 16) }}>
      <Grid.Item className="layout-column" span={24}>
        <Box
          inline
          align="center"
          className="layout-space layout-space-horizontal w-full justify-between m-b-lg"
          data-testid="header"
          gap={2}
          itemClassName="layout-space-item">
          <PageHeader
            data={getServicePageHeader()}
            learningPageId={LEARNING_PAGE_IDS.SERVICES}
          />
          {isFetchingStatus ? (
            <ButtonSkeleton size="default" />
          ) : (
            <Tooltip
              arrow
              excludeTriggerFromTabOrder
              placement="left"
              title={
                addServicePermission
                  ? t('label.add-entity', {
                      entity: t('label.service'),
                    })
                  : t(NO_PERMISSION_FOR_ACTION)
              }
              triggerClassName="tw:inline-flex">
              {addServicePermission && (
                <LimitWrapper resource="dataAssets">
                  <CoreButton
                    className="m-b-xs"
                    color="primary"
                    data-testid="add-service-button"
                    size="sm"
                    onPress={handleAddServiceClick}>
                    {t('label.add-new-entity', {
                      entity: t('label.service'),
                    })}
                  </CoreButton>
                </LimitWrapper>
              )}
            </Tooltip>
          )}
        </Box>
        <DomainFilterChip />
      </Grid.Item>
      <Grid.Item className="layout-column" span={24}>
        <ListView<ServicesType>
          cardRenderer={serviceCardRenderer}
          currentView={currentView}
          customPaginationProps={customPaginationTableProps}
          deleted={deleted}
          handleDeletedSwitchChange={handleDeletedSwitchChange}
          searchProps={{
            onSearch: handleServiceSearch,
            search: searchTerm,
          }}
          tableProps={{
            columns,
            dataSource: serviceDetails,
            rowKey: 'fullyQualifiedName',
            loading: isLoading,
            locale: {
              emptyText: noDataPlaceholder,
            },
            pagination: false,
            size: 'small',
            onChange: handleTableChange,
          }}
          onViewChange={handleViewChange}
        />
      </Grid.Item>
    </Grid>
  );
};

export default Services;
