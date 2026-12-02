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
  Badge,
  Box,
  Button,
  ButtonUtility,
  Grid,
  Popover,
  PopoverTrigger,
  Tooltip,
} from '@openmetadata/ui-core-components';
import { Trash01 } from '@openmetadata/ui-core-components/icons';
import { AxiosError } from 'axios';
import { isEmpty, isUndefined, uniqueId } from 'lodash';
import { useCallback, useEffect, useMemo, useState } from 'react';
import { Button as AriaButton } from 'react-aria-components';
import { useTranslation } from 'react-i18next';
import { Link, useNavigate } from 'react-router-dom';
import DeleteModal from '../../../components/common/DeleteModal/DeleteModal';
import CreatePlaceholder from '../../../components/common/EmptyPlaceholder/CreatePlaceholder';
import PermissionPlaceholder from '../../../components/common/EmptyPlaceholder/PermissionPlaceholder';
import { PagingHandlerParams } from '../../../components/common/NextPrevious/NextPrevious.interface';
import { ColumnsType } from '../../../components/common/Table/Table.interface';
import Table from '../../../components/common/Table/TableV2';
import TitleBreadcrumb from '../../../components/common/TitleBreadcrumb/TitleBreadcrumb.component';
import { TitleBreadcrumbProps } from '../../../components/common/TitleBreadcrumb/TitleBreadcrumb.interface';
import PageHeader from '../../../components/PageHeader/PageHeader.component';
import PageLayoutV1 from '../../../components/PageLayoutV1/PageLayoutV1';
import { ROUTES } from '../../../constants/constants';
import { GlobalSettingsMenuCategory } from '../../../constants/GlobalSettings.constants';
import {
  NO_PERMISSION_FOR_ACTION,
  NO_PERMISSION_TO_VIEW,
} from '../../../constants/HelperTextUtil';
import { LEARNING_PAGE_IDS } from '../../../constants/Learning.constants';
import { PAGE_HEADERS } from '../../../constants/PageHeaders.constant';
import { usePermissionProvider } from '../../../context/PermissionProvider/PermissionProvider';
import { EntityType } from '../../../enums/entity.enum';
import { ResourceEntity } from '../../../enums/permissions.enum';
import { Operation, Policy } from '../../../generated/entity/policies/policy';
import { Paging } from '../../../generated/type/paging';
import { usePaging } from '../../../hooks/paging/usePaging';
import { getPolicies } from '../../../rest/rolesAPIV1';
import { getLayoutGutter } from '../../../utils/common/layout.utils';
import { hardDeleteEntity } from '../../../utils/DeleteWidget/DeleteWidgetUtils';
import { getEntityName } from '../../../utils/EntityNameUtils';
import { getSettingPageEntityBreadCrumb } from '../../../utils/GlobalSettingsUtils';
import {
  checkPermission,
  isForbiddenError,
  LIST_CAP,
  userPermissions,
} from '../../../utils/PermissionsUtils';
import {
  getPolicyWithFqnPath,
  getRoleWithFqnPath,
} from '../../../utils/RouterUtils';
import { descriptionTableObject } from '../../../utils/TableColumn.util';
import { showErrorToast } from '../../../utils/ToastUtils';

const PoliciesListPage = () => {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const [selectedPolicy, setSelectedPolicy] = useState<Policy>();
  const [policies, setPolicies] = useState<Policy[]>([]);
  const [isLoading, setIsLoading] = useState<boolean>(true);
  // A conditional ViewAll on `policy` opens this page via the route guard, but `GET /policies`
  // cannot honour the condition at list time and returns 403; show the permission placeholder
  // rather than the misleading "create a policy" empty state.
  const [isForbidden, setIsForbidden] = useState<boolean>(false);
  const [isDeleting, setIsDeleting] = useState<boolean>(false);
  const {
    currentPage,
    handlePageChange,
    paging,
    handlePagingChange,
    pageSize,
    handlePageSizeChange,
    showPagination,
    pagingCursor,
  } = usePaging();

  const { permissions } = usePermissionProvider();

  const addPolicyPermission = useMemo(() => {
    return (
      !isEmpty(permissions) &&
      checkPermission(Operation.Create, ResourceEntity.POLICY, permissions)
    );
  }, [permissions]);
  const deletePolicyPermission = useMemo(() => {
    return (
      !isEmpty(permissions) &&
      checkPermission(Operation.Delete, ResourceEntity.POLICY, permissions)
    );
  }, [permissions]);

  const viewRolePermission = useMemo(() => {
    return (
      !isEmpty(permissions) &&
      userPermissions?.hasViewPermissions(ResourceEntity.ROLE, permissions)
    );
  }, [permissions]);

  const breadcrumbs: TitleBreadcrumbProps['titleLinks'] = useMemo(
    () =>
      getSettingPageEntityBreadCrumb(
        GlobalSettingsMenuCategory.ACCESS,
        t('label.policy-plural')
      ),
    [t]
  );

  const columns: ColumnsType<Policy> = useMemo(() => {
    return [
      {
        title: t('label.name').toString(),
        dataIndex: 'name',
        width: '200px',
        key: 'name',
        render: (_, record) => (
          <Link
            className="link-hover"
            data-testid="policy-name"
            to={
              record.fullyQualifiedName
                ? getPolicyWithFqnPath(record.fullyQualifiedName)
                : ''
            }>
            {getEntityName(record)}
          </Link>
        ),
      },
      ...descriptionTableObject<Policy>(),
      {
        title: t('label.role-plural').toString(),
        dataIndex: 'roles',
        width: '250px',
        key: 'roles',
        render: (_, record) => {
          const listLength = record.roles?.length ?? 0;
          const hasMore = listLength > LIST_CAP;

          return record.roles?.length ? (
            <Box
              inline
              align="center"
              className="layout-space layout-space-horizontal"
              data-testid="role-link"
              gap={1}
              itemClassName="layout-space-item"
              wrap="wrap">
              {record.roles.slice(0, LIST_CAP).map((role) =>
                viewRolePermission ? (
                  <Link
                    key={uniqueId()}
                    to={getRoleWithFqnPath(role.fullyQualifiedName ?? '')}>
                    {getEntityName(role)}
                  </Link>
                ) : (
                  <Tooltip
                    arrow
                    excludeTriggerFromTabOrder
                    key={uniqueId()}
                    title={t(NO_PERMISSION_TO_VIEW)}
                    triggerClassName="tw:inline-flex">
                    {getEntityName(role)}
                  </Tooltip>
                )
              )}
              {hasMore && (
                <PopoverTrigger>
                  <AriaButton
                    className="tw:cursor-pointer tw:rounded-md tw:outline-focus-ring tw:focus-visible:outline-2"
                    data-testid="plus-more-count">
                    <Badge
                      className="tw:inline-flex tw:mr-2 m-l-xss"
                      color="gray"
                      size="sm"
                      type="color">{`+${listLength - LIST_CAP} more`}</Badge>
                  </AriaButton>
                  <Popover
                    arrow
                    containerClassName="tw:w-40 tw:px-4 tw:py-3"
                    placement="bottom">
                    <Box
                      inline
                      align="center"
                      className="layout-space layout-space-horizontal"
                      gap={1}
                      itemClassName="layout-space-item"
                      wrap="wrap">
                      {record.roles.slice(LIST_CAP).map((role) =>
                        viewRolePermission ? (
                          <Link
                            key={uniqueId()}
                            to={getRoleWithFqnPath(
                              role.fullyQualifiedName || ''
                            )}>
                            {getEntityName(role)}
                          </Link>
                        ) : (
                          <Tooltip
                            arrow
                            excludeTriggerFromTabOrder
                            key={uniqueId()}
                            title={t(NO_PERMISSION_TO_VIEW)}
                            triggerClassName="tw:inline-flex">
                            {getEntityName(role)}
                          </Tooltip>
                        )
                      )}
                    </Box>
                  </Popover>
                </PopoverTrigger>
              )}
            </Box>
          ) : (
            '-- '
          );
        },
      },
      {
        title: t('label.action-plural').toString(),
        dataIndex: 'actions',
        width: '80px',
        align: 'center',
        key: 'actions',
        render: (_, record) => {
          return (
            <ButtonUtility
              data-testid={`delete-action-${getEntityName(record)}`}
              icon={Trash01}
              isDisabled={!deletePolicyPermission}
              size="lg"
              tooltip={
                deletePolicyPermission
                  ? t('label.delete-entity', {
                      entity: t('label.policy'),
                    })
                  : t(NO_PERMISSION_FOR_ACTION)
              }
              tooltipPlacement="left"
              onClick={() => setSelectedPolicy(record)}
            />
          );
        },
      },
    ];
  }, [deletePolicyPermission, t, viewRolePermission]);

  const fetchPolicies = useCallback(
    async (paging?: Partial<Paging>) => {
      setIsLoading(true);
      try {
        const data = await getPolicies(
          'roles',
          paging?.after,
          paging?.before,
          pageSize
        );

        setIsForbidden(false);
        setPolicies(data.data || []);
        handlePagingChange(data.paging);
      } catch (error) {
        setIsForbidden(isForbiddenError(error));
        showErrorToast(error as AxiosError);
      } finally {
        setIsLoading(false);
      }
    },
    [handlePagingChange, pageSize]
  );

  const handleAfterDeleteAction = useCallback(() => {
    fetchPolicies();
  }, [fetchPolicies]);

  const handlePolicyDelete = useCallback(async () => {
    setIsDeleting(true);
    const isSuccess = await hardDeleteEntity(
      getEntityName(selectedPolicy),
      selectedPolicy?.id ?? '',
      EntityType.POLICY
    );
    if (isSuccess) {
      handleAfterDeleteAction();
    }
    setSelectedPolicy(undefined);
    setIsDeleting(false);
  }, [selectedPolicy, handleAfterDeleteAction]);

  const handleAddPolicy = () => {
    navigate(ROUTES.ADD_POLICY);
  };

  const handlePaging = ({ currentPage, cursorType }: PagingHandlerParams) => {
    if (cursorType && paging) {
      handlePageChange(
        currentPage,
        { cursorType, cursorValue: paging[cursorType] },
        pageSize
      );
    }
  };

  useEffect(() => {
    const { cursorType, cursorValue } = pagingCursor ?? {};

    if (cursorType && cursorValue) {
      fetchPolicies({ [cursorType]: cursorValue });
    } else {
      fetchPolicies();
    }
  }, [fetchPolicies, pagingCursor]);

  if (isForbidden) {
    return (
      <PageLayoutV1 pageTitle={t('label.policy-plural')}>
        <div className="tw:relative tw:h-full tw:w-full tw:min-h-60 tw:rounded-xl tw:bg-surface">
          <PermissionPlaceholder
            data-testid="permission-error-placeholder"
            permissionValue={t('label.view-entity', {
              entity: t('label.policy-plural'),
            })}
          />
        </div>
      </PageLayoutV1>
    );
  }

  return (
    <PageLayoutV1 pageTitle={t('label.policy-plural')}>
      <Grid
        className="layout-row layout-grid policies-list-container"
        data-testid="policies-list-container"
        style={{ ...getLayoutGutter(0, 16) }}>
        <Grid.Item className="layout-column" span={24}>
          <TitleBreadcrumb titleLinks={breadcrumbs} />
        </Grid.Item>
        <Grid.Item className="layout-column" span={24}>
          <Box
            inline
            align="center"
            className="layout-space layout-space-horizontal w-full justify-between"
            gap={2}
            itemClassName="layout-space-item">
            <PageHeader
              data={{
                header: t(PAGE_HEADERS.POLICIES.header),
                subHeader: t(PAGE_HEADERS.POLICIES.subHeader),
              }}
              learningPageId={LEARNING_PAGE_IDS.POLICIES}
              title={t('label.policy')}
            />

            {addPolicyPermission && (
              <Button
                color="primary"
                data-testid="add-policy"
                onClick={handleAddPolicy}>
                {t('label.add-entity', { entity: t('label.policy') })}
              </Button>
            )}
          </Box>
        </Grid.Item>
        <Grid.Item className="layout-column" span={24}>
          <Table
            columns={columns}
            containerClassName="policies-list-table"
            customPaginationProps={{
              currentPage,
              isLoading,
              showPagination,
              pageSize,
              paging,
              pagingHandler: handlePaging,
              onShowSizeChange: handlePageSizeChange,
            }}
            data-testid="policies-list-table"
            dataSource={policies}
            loading={isLoading}
            locale={{
              emptyText: (
                <div className="tw:relative tw:h-full tw:w-full tw:min-h-60 tw:rounded-xl tw:bg-surface">
                  <CreatePlaceholder
                    data-testid={`create-error-placeholder-${t(
                      'label.policy'
                    )}`}
                    heading={t('label.policy')}
                    permission={addPolicyPermission}
                    permissionValue={t('label.create-entity', {
                      entity: t('label.policy'),
                    })}
                    onCreate={handleAddPolicy}
                  />
                </div>
              ),
            }}
            pagination={false}
            rowKey="id"
            size="small"
          />
          {selectedPolicy && deletePolicyPermission && (
            <DeleteModal
              entityTitle={getEntityName(selectedPolicy)}
              isDeleting={isDeleting}
              message={t('message.permanently-delete-common-message', {
                entity: getEntityName(selectedPolicy)?.toLowerCase?.() ?? '',
              })}
              open={!isUndefined(selectedPolicy)}
              onCancel={() => setSelectedPolicy(undefined)}
              onDelete={handlePolicyDelete}
            />
          )}
        </Grid.Item>
      </Grid>
    </PageLayoutV1>
  );
};

export default PoliciesListPage;
