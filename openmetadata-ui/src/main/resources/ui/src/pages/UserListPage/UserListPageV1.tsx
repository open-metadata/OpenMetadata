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
  ButtonUtility,
  Grid,
  SimpleModal,
  Toggle,
  Typography,
} from '@openmetadata/ui-core-components';
import { Restore, Trash01 } from '@openmetadata/ui-core-components/icons';
import { AxiosError } from 'axios';
import { capitalize, isEmpty } from 'lodash';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Link, Navigate, useNavigate } from 'react-router-dom';
import DeleteEntityModal from '../../components/common/DeleteWidget/DeleteEntityModal';
import CreatePlaceholder from '../../components/common/EmptyPlaceholder/CreatePlaceholder';
import NoSearchResultsPlaceholder from '../../components/common/EmptyPlaceholder/NoSearchResultsPlaceholder';
import { PagingHandlerParams } from '../../components/common/NextPrevious/NextPrevious.interface';
import { ColumnsType } from '../../components/common/Table/Table.interface';
import Table from '../../components/common/Table/TableV2';
import TitleBreadcrumb from '../../components/common/TitleBreadcrumb/TitleBreadcrumb.component';
import { TitleBreadcrumbProps } from '../../components/common/TitleBreadcrumb/TitleBreadcrumb.interface';
import PageHeader from '../../components/PageHeader/PageHeader.component';
import PageLayoutV1 from '../../components/PageLayoutV1/PageLayoutV1';
import AddAdmin from '../../components/Settings/Users/AddAdmin/AddAdmin';
import { WILD_CARD_CHAR } from '../../constants/char.constants';
import { INITIAL_PAGING_VALUE, ROUTES } from '../../constants/constants';
import {
  GlobalSettingOptions,
  GlobalSettingsMenuCategory,
} from '../../constants/GlobalSettings.constants';
import { ADMIN_ONLY_ACTION } from '../../constants/HelperTextUtil';
import { LEARNING_PAGE_IDS } from '../../constants/Learning.constants';
import { PAGE_HEADERS } from '../../constants/PageHeaders.constant';
import { useLimitStore } from '../../context/LimitsProvider/useLimitsStore';
import { EntityType, TabSpecificField } from '../../enums/entity.enum';
import { SearchIndex } from '../../enums/search.enum';
import { User } from '../../generated/entity/teams/user';
import { Include } from '../../generated/type/include';
import LimitWrapper from '../../hoc/LimitWrapper';
import { useAuth } from '../../hooks/authHooks';
import { useCurrentUserPreferences } from '../../hooks/currentUserStore/useCurrentUserStore';
import { usePaging } from '../../hooks/paging/usePaging';
import { useTableFilters } from '../../hooks/useTableFilters';
import { searchQuery } from '../../rest/searchAPI';
import { getUsers, restoreUser, UsersQueryParams } from '../../rest/userAPI';
import { getLayoutGutter } from '../../utils/common/layout.utils';
import { getEntityName } from '../../utils/EntityNameUtils';
import { getSettingPageEntityBreadCrumb } from '../../utils/GlobalSettingsUtils';
import { Transi18next } from '../../utils/i18next/LocalUtil';
import { getSettingPath } from '../../utils/RouterUtils';
import { getTermQuery } from '../../utils/SearchPureUtils';
import { showErrorToast, showSuccessToast } from '../../utils/ToastUtils';
import { useRequiredParams } from '../../utils/useRequiredParams';
import { commonUserDetailColumns } from '../../utils/Users.util';

const extractSource = <T,>({ _source }: { _source: T }): T => _source;

const UserListPageV1 = () => {
  const { t } = useTranslation();
  const { tab } = useRequiredParams<{ tab: GlobalSettingOptions }>();
  const {
    preferences: { globalPageSize },
  } = useCurrentUserPreferences();
  const navigate = useNavigate();
  const isAdminPage = useMemo(() => tab === GlobalSettingOptions.ADMINS, [tab]);
  const { isAdminUser } = useAuth();
  const [isDataLoading, setIsDataLoading] = useState<boolean>(true);
  const [userList, setUserList] = useState<User[]>([]);
  const [selectedUser, setSelectedUser] = useState<User>();
  const [showDeleteModal, setShowDeleteModal] = useState(false);
  const [showReactiveModal, setShowReactiveModal] = useState(false);

  const [isLoading, setIsLoading] = useState(false);
  const latestListRequestRef = useRef(0);
  const {
    filters: { isDeleted, user: searchValue },
    setFilters,
  } = useTableFilters({
    isDeleted: false,
    user: '',
  });

  const showRestore = isDeleted && !isDataLoading;

  const { getResourceLimit } = useLimitStore();
  const {
    currentPage,
    handlePageChange,
    handlePageSizeChange,
    handlePagingChange,
    pagingCursor,
    pageSize,
    paging,
    showPagination,
  } = usePaging();

  const breadcrumbs: TitleBreadcrumbProps['titleLinks'] = useMemo(
    () =>
      getSettingPageEntityBreadCrumb(
        GlobalSettingsMenuCategory.MEMBERS,
        capitalize(tab)
      ),
    [tab]
  );

  /**
   * Fetches a page of the list. Resolves to its users, or to `undefined` when
   * the request failed or a newer one superseded it (its response is dropped,
   * so a late answer never overwrites the list on screen).
   */
  const fetchUsersList = async (
    params: UsersQueryParams
  ): Promise<User[] | undefined> => {
    const requestId = ++latestListRequestRef.current;
    const isLatest = () => requestId === latestListRequestRef.current;
    let users: User[] | undefined;
    setIsDataLoading(true);
    try {
      const { data, paging: userPaging } = await getUsers({
        isBot: false,
        fields: [
          TabSpecificField.PROFILE,
          TabSpecificField.TEAMS,
          TabSpecificField.ROLES,
        ].join(','),
        limit: pageSize,
        ...params,
      });
      if (isLatest()) {
        users = data;
        setUserList(data);
        handlePagingChange(userPaging);
      }
    } catch (error) {
      if (isLatest()) {
        showErrorToast(
          error as AxiosError,
          t('server.entity-fetch-error', {
            entity: t('label.user'),
          })
        );
      }
    }
    if (isLatest()) {
      setIsDataLoading(false);
    }

    return users;
  };

  const userQuerySearch = (
    currentSearchId: number,
    text = WILD_CARD_CHAR,
    currentPage = 1,
    isAdmin = false,
    isDeleted = false
  ) => {
    return new Promise<Array<User>>((resolve) => {
      const searchText = text === WILD_CARD_CHAR ? text : `*${text}*`;

      const queryFilter = getTermQuery({
        isAdmin: String(isAdmin),
        isBot: 'false',
      });

      searchQuery({
        query: searchText,
        pageNumber: currentPage,
        pageSize,
        queryFilter,
        searchIndex: SearchIndex.USER,
        includeDeleted: isDeleted,
      })
        .then((res) => {
          if (currentSearchId === latestListRequestRef.current) {
            const data = res.hits.hits.map(extractSource);
            handlePagingChange({
              total: res.hits.total.value,
            });
            resolve(data);
          } else {
            resolve([]);
          }
        })
        .catch((err: AxiosError) => {
          if (currentSearchId === latestListRequestRef.current) {
            showErrorToast(
              err,
              t('server.entity-fetch-error', {
                entity: t('label.user'),
              })
            );
          }
          resolve([]);
        });
    });
  };

  const getSearchedUsers = (value: string, pageNumber: number) => {
    setIsDataLoading(true);

    const requestId = ++latestListRequestRef.current;
    userQuerySearch(requestId, value, pageNumber, isAdminPage, isDeleted).then(
      (resUsers) => {
        if (requestId !== latestListRequestRef.current) {
          return;
        }
        setUserList(resUsers);
        setIsDataLoading(false);
      }
    );
  };

  const handleUserPageChange = useCallback(
    ({ cursorType, currentPage }: PagingHandlerParams) => {
      if (searchValue) {
        handlePageChange(currentPage);
      } else if (cursorType && paging[cursorType]) {
        handlePageChange(
          currentPage,
          { cursorType, cursorValue: paging[cursorType] },
          pageSize
        );
      }
    },
    [
      isAdminPage,
      paging,
      pageSize,
      setFilters,
      handlePageChange,
      fetchUsersList,
      getSearchedUsers,
      isDeleted,
    ]
  );

  const handleShowDeletedUserChange = (value: boolean) => {
    handlePageChange(
      INITIAL_PAGING_VALUE,
      { cursorType: null, cursorValue: undefined },
      globalPageSize
    );
    // Clear search value, on Toggle delete
    setFilters({ isDeleted: value || null });
  };

  const handleSearch = useCallback(
    (value: string) => {
      setFilters({ user: isEmpty(value) ? null : value });
      handlePageChange(INITIAL_PAGING_VALUE, {
        cursorType: null,
        cursorValue: undefined,
      });
    },
    [handlePageChange, setFilters]
  );

  useEffect(() => {
    // Perform reset
    setIsDataLoading(true);
  }, [isAdminPage]);

  useEffect(() => {
    if (searchValue) {
      getSearchedUsers(searchValue, currentPage);
    }
  }, [searchValue, currentPage, isDeleted]);

  const fetchCurrentUsersPage = () => {
    const { cursorType, cursorValue } = pagingCursor ?? {};

    return fetchUsersList({
      isAdmin: isAdminPage,
      include: isDeleted ? Include.Deleted : Include.NonDeleted,
      ...(cursorType && cursorValue ? { [cursorType]: cursorValue } : {}),
    });
  };

  /**
   * A delete or restore changes no filter, so no effect refetches the list.
   * With a search, clearing it brings back the list from page 1. Without one,
   * refetch the page on screen; if that page is now empty (its only user left
   * the list), go back to the first page. The e2e helpers rely on the list
   * refetch: ADR:2026-12-03-users-list-refresh-after-delete-clears-search-or-refetches-page.
   */
  const refreshUserList = async () => {
    if (searchValue) {
      handleSearch('');
    } else {
      const users = await fetchCurrentUsersPage();
      if (users?.length === 0 && currentPage > INITIAL_PAGING_VALUE) {
        handlePageChange(INITIAL_PAGING_VALUE, {
          cursorType: null,
          cursorValue: undefined,
        });
      }
    }
  };

  useEffect(() => {
    if (!searchValue) {
      fetchCurrentUsersPage();
    }
  }, [pageSize, isAdminPage, searchValue, isDeleted, pagingCursor]);

  const handleAddNewUser = () => {
    navigate(ROUTES.CREATE_USER, {
      state: { isAdminPage },
      replace: false,
    });
  };

  const handleReactiveUser = async () => {
    if (!selectedUser) {
      return;
    }
    setIsLoading(true);

    try {
      const data = await restoreUser(selectedUser.id);
      if (data) {
        refreshUserList();
        showSuccessToast(
          t('message.entity-restored-success', { entity: t('label.user') })
        );
        setShowReactiveModal(false);
      } else {
        throw t('server.entity-updating-error', { entity: t('label.user') });
      }
    } catch (error) {
      showErrorToast(
        error as AxiosError,
        t('server.entity-updating-error', { entity: t('label.user') })
      );
    } finally {
      setIsLoading(false);
    }
    setSelectedUser(undefined);
  };

  const columns: ColumnsType<User> = useMemo(() => {
    const commonFields = isAdminPage
      ? commonUserDetailColumns().filter((col) => col.key !== 'roles')
      : commonUserDetailColumns();

    return [
      ...commonFields,
      {
        title: t('label.action-plural'),
        dataIndex: 'actions',
        key: 'actions',
        width: 90,
        render: (_, record) => (
          <Box
            inline
            align="center"
            className="layout-space layout-space-horizontal w-full justify-center action-icons"
            gap={2}
            itemClassName="layout-space-item">
            {showRestore && (
              <ButtonUtility
                data-testid={`restore-user-btn-${record.name}`}
                icon={Restore}
                isDisabled={!isAdminUser}
                size="lg"
                tooltip={
                  isAdminUser
                    ? t('label.restore-entity', {
                        entity: t('label.user'),
                      })
                    : t(ADMIN_ONLY_ACTION)
                }
                tooltipPlacement={isAdminUser ? 'bottom' : 'left'}
                onClick={() => {
                  setSelectedUser(record);
                  setShowReactiveModal(true);
                }}
              />
            )}
            <ButtonUtility
              data-testid={`delete-user-btn-${record.name}`}
              icon={Trash01}
              isDisabled={!isAdminUser}
              size="lg"
              tooltip={
                isAdminUser
                  ? t('label.delete-entity', {
                      entity: t('label.user'),
                    })
                  : t(ADMIN_ONLY_ACTION)
              }
              tooltipPlacement={isAdminUser ? 'bottom' : 'left'}
              onClick={() => {
                setSelectedUser(record);
                setShowDeleteModal(true);
              }}
            />
          </Box>
        ),
      },
    ];
  }, [showRestore]);

  const errorPlaceHolder = useMemo(
    () => (
      <div className="tw:relative tw:h-full tw:w-full tw:min-h-60 tw:rounded-xl tw:bg-surface">
        <CreatePlaceholder
          data-testid={`create-error-placeholder-${t('label.user')}`}
          heading={t('label.user')}
          permission={isAdminUser}
          permissionValue={t('label.create-entity', {
            entity: t('label.user'),
          })}
          onCreate={handleAddNewUser}
        />
      </div>
    ),
    [isAdminUser]
  );

  const emptyPlaceHolderText = useMemo(() => {
    if (searchValue) {
      return (
        <Transi18next
          i18nKey={
            isAdminPage
              ? 'message.no-admin-available-with-name'
              : 'message.no-user-available-with-name'
          }
          renderElement={
            <Link
              to={getSettingPath(
                GlobalSettingsMenuCategory.MEMBERS,
                isAdminPage
                  ? GlobalSettingOptions.USERS
                  : GlobalSettingOptions.ADMINS
              )}
            />
          }
          values={{
            searchText: searchValue,
          }}
        />
      );
    }

    return (
      <Transi18next
        i18nKey={
          isAdminPage
            ? 'message.no-admin-available-with-filters'
            : 'message.no-user-available-with-filters'
        }
        renderElement={
          <Link
            to={getSettingPath(
              GlobalSettingsMenuCategory.MEMBERS,
              isAdminPage
                ? GlobalSettingOptions.USERS
                : GlobalSettingOptions.ADMINS
            )}
          />
        }
      />
    );
  }, [isAdminPage, searchValue]);

  const tablePlaceholder = useMemo(() => {
    const shouldShowErrorPlaceHolder =
      isEmpty(userList) && !isDeleted && !isDataLoading && !searchValue;

    return shouldShowErrorPlaceHolder ? (
      errorPlaceHolder
    ) : (
      <div className="tw:relative tw:h-full tw:w-full tw:min-h-60 tw:rounded-xl tw:bg-surface">
        <NoSearchResultsPlaceholder
          data-testid="search-error-placeholder"
          description={emptyPlaceHolderText}
        />
      </div>
    );
  }, [
    userList,
    isDeleted,
    isDataLoading,
    searchValue,
    errorPlaceHolder,
    emptyPlaceHolderText,
  ]);

  const searchProps = useMemo(
    () => ({
      placeholder: `${t('label.search-for-type', {
        type: t('label.user'),
      })}...`,
      searchValue: searchValue,
      typingInterval: 350,
      onSearch: handleSearch,
    }),
    [searchValue, handleSearch]
  );

  if (
    ![GlobalSettingOptions.USERS, GlobalSettingOptions.ADMINS].includes(tab)
  ) {
    // This component is not accessible for the given tab
    return <Navigate to={ROUTES.NOT_FOUND} />;
  }

  return (
    <PageLayoutV1 pageTitle={t('label.user-plural')}>
      <Grid
        className="layout-row layout-grid user-listing p-b-md"
        data-testid="user-list-v1-component"
        style={{ ...getLayoutGutter(0, 16) }}>
        <Grid.Item className="layout-column" span={24}>
          <TitleBreadcrumb titleLinks={breadcrumbs} />
        </Grid.Item>
        <Grid.Item className="layout-column" span={12}>
          <PageHeader
            data={
              isAdminPage
                ? {
                    header: t(PAGE_HEADERS.ADMIN.header),
                    subHeader: t(PAGE_HEADERS.ADMIN.subHeader),
                  }
                : {
                    header: t(PAGE_HEADERS.USERS.header),
                    subHeader: t(PAGE_HEADERS.USERS.subHeader),
                  }
            }
            learningPageId={LEARNING_PAGE_IDS.USERS}
            title={t('label.user')}
          />
        </Grid.Item>
        <Grid.Item className="layout-column" span={12}>
          <Box
            inline
            align="center"
            className="layout-space layout-space-horizontal w-full justify-end"
            gap={4}
            itemClassName="layout-space-item">
            {isAdminUser &&
              (isAdminPage ? (
                <AddAdmin
                  onCreate={handleAddNewUser}
                  onPromoted={() => {
                    if (
                      isDeleted ||
                      searchValue ||
                      currentPage !== INITIAL_PAGING_VALUE
                    ) {
                      setFilters({
                        isDeleted: null,
                        user: null,
                        currentPage: null,
                        cursorType: null,
                        cursorValue: null,
                      });
                    } else {
                      void fetchCurrentUsersPage();
                    }
                  }}
                />
              ) : (
                <LimitWrapper resource="user">
                  <Button
                    color="primary"
                    data-testid="add-user"
                    onClick={handleAddNewUser}>
                    {t('label.add-entity', { entity: t('label.user') })}
                  </Button>
                </LimitWrapper>
              ))}
          </Box>
        </Grid.Item>

        <Grid.Item className="layout-column" span={24}>
          <Table
            className="user-list-table"
            columns={columns}
            customPaginationProps={{
              currentPage,
              isLoading: isDataLoading,
              showPagination,
              isNumberBased: Boolean(searchValue),
              pageSize,
              paging,
              pagingHandler: handleUserPageChange,
              onShowSizeChange: handlePageSizeChange,
            }}
            data-testid="user-list-table"
            dataSource={userList}
            extraTableFilters={
              <span className="tw:inline-flex tw:items-center">
                <Toggle
                  data-testid="show-deleted"
                  isSelected={isDeleted}
                  onChange={handleShowDeletedUserChange}
                />
                <Typography className="m-l-xs">{t('label.deleted')}</Typography>
              </span>
            }
            loading={isDataLoading}
            locale={{
              emptyText: tablePlaceholder,
            }}
            pagination={false}
            rowKey="id"
            searchProps={searchProps}
            size="small"
          />
        </Grid.Item>

        <SimpleModal
          data-testid="restore-user-modal"
          isDismissable={false}
          isOkLoading={isLoading}
          isOpen={showReactiveModal}
          okText={t('label.restore')}
          title={t('label.restore-entity', {
            entity: t('label.user'),
          })}
          onCancel={() => {
            setShowReactiveModal(false);
            setSelectedUser(undefined);
          }}
          onOk={handleReactiveUser}>
          <p>
            {t('message.are-you-want-to-restore', {
              entity: getEntityName(selectedUser),
            })}
          </p>
        </SimpleModal>

        <DeleteEntityModal
          afterDeleteAction={async () => {
            refreshUserList();
            // Update current count when Create / Delete operation performed
            await getResourceLimit('user', true, true);
          }}
          allowSoftDelete={!isDeleted}
          entityId={selectedUser?.id || ''}
          entityName={getEntityName(selectedUser)}
          entityType={EntityType.USER}
          visible={showDeleteModal}
          onCancel={() => {
            setShowDeleteModal(false);
            setSelectedUser(undefined);
          }}
        />
      </Grid>
    </PageLayoutV1>
  );
};

export default UserListPageV1;
