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
import { Operation } from '../../../generated/entity/policies/policy';
import { Role } from '../../../generated/entity/teams/role';
import { Paging } from '../../../generated/type/paging';
import { usePaging } from '../../../hooks/paging/usePaging';
import { getRoles } from '../../../rest/rolesAPIV1';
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

const RolesListPage = () => {
  const navigate = useNavigate();
  const { t } = useTranslation();
  const [roles, setRoles] = useState<Role[]>([]);
  const [isLoading, setIsLoading] = useState<boolean>(false);
  // A conditional ViewAll on `role` (e.g. the Owner rule's `isOwner()`) opens this page via the
  // route guard, but `GET /roles` cannot honour that condition at list time and returns 403; show
  // the permission placeholder rather than the misleading "create a role" empty state.
  const [isForbidden, setIsForbidden] = useState<boolean>(false);
  const [selectedRole, setSelectedRole] = useState<Role>();
  const [isDeleting, setIsDeleting] = useState<boolean>(false);
  const {
    currentPage,
    pageSize,
    paging,
    handlePageChange,
    handlePageSizeChange,
    handlePagingChange,
    showPagination,
    pagingCursor,
  } = usePaging();

  const { permissions } = usePermissionProvider();

  const addRolePermission = useMemo(() => {
    return (
      !isEmpty(permissions) &&
      checkPermission(Operation.Create, ResourceEntity.ROLE, permissions)
    );
  }, [permissions]);
  const viewPolicyPermission = useMemo(() => {
    return (
      !isEmpty(permissions) &&
      userPermissions?.hasViewPermissions(ResourceEntity.POLICY, permissions)
    );
  }, [permissions]);

  const deleteRolePermission = useMemo(() => {
    return (
      !isEmpty(permissions) &&
      checkPermission(Operation.Delete, ResourceEntity.ROLE, permissions)
    );
  }, [permissions]);

  const breadcrumbs: TitleBreadcrumbProps['titleLinks'] = useMemo(
    () =>
      getSettingPageEntityBreadCrumb(
        GlobalSettingsMenuCategory.ACCESS,
        t('label.role-plural').toString()
      ),
    [t]
  );

  const columns: ColumnsType<Role> = useMemo(() => {
    return [
      {
        title: t('label.name').toString(),
        dataIndex: 'name',
        width: '200px',
        key: 'name',
        render: (_, record) => (
          <Link
            className="link-hover"
            data-testid="role-name"
            to={getRoleWithFqnPath(record.fullyQualifiedName ?? '')}>
            {getEntityName(record)}
          </Link>
        ),
      },
      ...descriptionTableObject<Role>(),
      {
        title: t('label.policy-plural').toString(),
        dataIndex: 'policies',
        width: '250px',
        key: 'policies',
        render: (_, record) => {
          const listLength = record.policies?.length ?? 0;
          const hasMore = listLength > LIST_CAP;

          return record.policies?.length ? (
            <Box
              inline
              align="center"
              className="layout-space layout-space-horizontal"
              data-testid="policy-link"
              gap={1}
              itemClassName="layout-space-item"
              wrap="wrap">
              {record.policies.slice(0, LIST_CAP).map((policy) =>
                viewPolicyPermission ? (
                  <Link
                    key={uniqueId()}
                    to={getPolicyWithFqnPath(policy.fullyQualifiedName || '')}>
                    {getEntityName(policy)}
                  </Link>
                ) : (
                  <Tooltip
                    arrow
                    excludeTriggerFromTabOrder
                    key={uniqueId()}
                    title={t(NO_PERMISSION_TO_VIEW)}
                    triggerClassName="tw:inline-flex">
                    {getEntityName(policy)}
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
                      {record.policies.slice(LIST_CAP).map((policy) =>
                        viewPolicyPermission ? (
                          <Link
                            key={uniqueId()}
                            to={getPolicyWithFqnPath(
                              policy.fullyQualifiedName || ''
                            )}>
                            {getEntityName(policy)}
                          </Link>
                        ) : (
                          <Tooltip
                            arrow
                            excludeTriggerFromTabOrder
                            key={uniqueId()}
                            title={t(NO_PERMISSION_TO_VIEW)}
                            triggerClassName="tw:inline-flex">
                            {getEntityName(policy)}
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
              isDisabled={!deleteRolePermission}
              size="lg"
              tooltip={
                deleteRolePermission
                  ? t('label.delete-entity', {
                      entity: t('label.role-plural').toString(),
                    })
                  : t(NO_PERMISSION_FOR_ACTION)
              }
              tooltipPlacement="left"
              onClick={() => setSelectedRole(record)}
            />
          );
        },
      },
    ];
  }, [deleteRolePermission, t, viewPolicyPermission]);

  const fetchRoles = useCallback(
    async (paging?: Partial<Paging>) => {
      setIsLoading(true);
      try {
        const data = await getRoles(
          'policies',
          paging?.after,
          paging?.before,
          undefined,
          pageSize
        );

        setIsForbidden(false);
        setRoles(data.data || []);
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
    fetchRoles();
  }, [fetchRoles]);

  const handleRoleDelete = useCallback(async () => {
    setIsDeleting(true);
    const isSuccess = await hardDeleteEntity(
      getEntityName(selectedRole).toString(),
      selectedRole?.id ?? '',
      EntityType.ROLE
    );
    if (isSuccess) {
      handleAfterDeleteAction();
    }
    setSelectedRole(undefined);
    setIsDeleting(false);
  }, [selectedRole, handleAfterDeleteAction]);

  const handleAddRole = () => {
    navigate(ROUTES.ADD_ROLE);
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
      fetchRoles({ [cursorType]: cursorValue });
    } else {
      fetchRoles();
    }
  }, [fetchRoles, pagingCursor]);

  if (isForbidden) {
    return (
      <PageLayoutV1 pageTitle={t('label.role-plural').toString()}>
        <div className="tw:relative tw:h-full tw:w-full tw:min-h-60 tw:rounded-xl tw:bg-surface">
          <PermissionPlaceholder
            data-testid="permission-error-placeholder"
            permissionValue={t('label.view-entity', {
              entity: t('label.role-plural'),
            })}
          />
        </div>
      </PageLayoutV1>
    );
  }

  return (
    <PageLayoutV1 pageTitle={t('label.role-plural').toString()}>
      <Grid
        className="layout-row layout-grid roles-list-container"
        data-testid="roles-list-container"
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
                header: t(PAGE_HEADERS.ROLES.header),
                subHeader: t(PAGE_HEADERS.ROLES.subHeader),
              }}
              learningPageId={LEARNING_PAGE_IDS.ROLES}
              title={t('label.role')}
            />

            {addRolePermission && (
              <Button
                color="primary"
                data-testid="add-role"
                onClick={handleAddRole}>
                {t('label.add-entity', { entity: t('label.role').toString() })}
              </Button>
            )}
          </Box>
        </Grid.Item>
        <Grid.Item className="layout-column" span={24}>
          <Table
            columns={columns}
            containerClassName="roles-list-table"
            customPaginationProps={{
              currentPage,
              isLoading,
              showPagination,
              pageSize,
              paging,
              pagingHandler: handlePaging,
              onShowSizeChange: handlePageSizeChange,
            }}
            data-testid="roles-list-table"
            dataSource={roles}
            loading={isLoading}
            locale={{
              emptyText: (
                <div className="tw:relative tw:h-full tw:w-full tw:min-h-60 tw:rounded-xl tw:bg-surface">
                  <CreatePlaceholder
                    data-testid={`create-error-placeholder-${t(
                      'label.role'
                    ).toString()}`}
                    heading={t('label.role').toString()}
                    permission={addRolePermission}
                    permissionValue={t('label.create-entity', {
                      entity: t('label.role'),
                    })}
                    onCreate={handleAddRole}
                  />
                </div>
              ),
            }}
            pagination={false}
            rowKey="name"
            size="small"
          />
          {selectedRole && (
            <DeleteModal
              entityTitle={getEntityName(selectedRole).toString()}
              isDeleting={isDeleting}
              message={t('message.permanently-delete-common-message', {
                entity: getEntityName(selectedRole).toString().toLowerCase(),
              })}
              open={!isUndefined(selectedRole)}
              onCancel={() => setSelectedRole(undefined)}
              onDelete={handleRoleDelete}
            />
          )}
        </Grid.Item>
      </Grid>
    </PageLayoutV1>
  );
};

export default RolesListPage;
