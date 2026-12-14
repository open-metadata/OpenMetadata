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

import { Box, Tabs, Tooltip } from '@openmetadata/ui-core-components';
import { AxiosError } from 'axios';
import { noop } from 'lodash';
import { lazy, useCallback, useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import { ROUTES } from '../../../constants/constants';
import { useLimitStore } from '../../../context/LimitsProvider/useLimitsStore';
import { ResourceEntity } from '../../../context/PermissionProvider/PermissionProvider.interface';
import { AssetsOfEntity } from '../../../enums/Assets.enum';
import { EntityType } from '../../../enums/entity.enum';
import { User } from '../../../generated/entity/teams/user';
import { useAuth } from '../../../hooks/authHooks';
import { useApplicationStore } from '../../../hooks/useApplicationStore';
import useCustomLocation from '../../../hooks/useCustomLocation/useCustomLocation';
import { useEntityPermissions } from '../../../hooks/useEntityPermissions/useEntityPermissions';
import { useFqn } from '../../../hooks/useFqn';
import { restoreUser } from '../../../rest/userAPI';
import { getRenderedActiveTab } from '../../../utils/CustomizePage/CustomizePageEntityTabUtils';
import {
  EXTENSION_POINTS,
  TabContribution,
} from '../../../utils/ExtensionPointTypes';
import { DEFAULT_ENTITY_PERMISSION } from '../../../utils/PermissionsUtils';
import { getUserPath } from '../../../utils/RouterUtils';
import { showErrorToast, showSuccessToast } from '../../../utils/ToastUtils';
import { useRequiredParams } from '../../../utils/useRequiredParams';
import ActivityFeedProvider from '../../ActivityFeed/ActivityFeedProvider/ActivityFeedProvider';
import { ActivityFeedTab } from '../../ActivityFeed/ActivityFeedTab/ActivityFeedTab.component';
import {
  ActivityFeedLayoutType,
  ActivityFeedTabs,
} from '../../ActivityFeed/ActivityFeedTab/ActivityFeedTab.interface';
import withSuspenseFallback, {
  TAB_CONTENT_FALLBACK,
} from '../../AppRouter/withSuspenseFallback';
import {
  CustomPropertyProps,
  ExtentionEntitiesKeys,
} from '../../common/CustomPropertyTable/CustomPropertyTable.interface';
import { DomainLabel } from '../../common/DomainLabel/DomainLabel.component';
import TabsLabel from '../../common/TabsLabel/TabsLabel.component';
import { EntityDetailsObjectInterface } from '../../Explore/ExplorePage.interface';
import { AssetNoDataPlaceholderProps } from '../../Glossary/GlossaryTerms/tabs/AssetsTabs.interface';
import ProfileSectionUserDetailsCard from '../../ProfileCard/ProfileSectionUserDetailsCard.component';
import { useApplicationsProvider } from '../Applications/ApplicationsProvider/ApplicationsProvider';
import UserProfilePersonas from './UserProfilePersona/UserProfilePersona.component';
import { Props, UserPageTabs } from './Users.interface';
import UserProfileRoles from './UsersProfile/UserProfileRoles/UserProfileRoles.component';
import UserProfileTeams from './UsersProfile/UserProfileTeams/UserProfileTeams.component';

const AssetsTabs = withSuspenseFallback(
  lazy(() => import('../../Glossary/GlossaryTerms/tabs/AssetsTabs.component')),
  TAB_CONTENT_FALLBACK
);

const UserPermissions = withSuspenseFallback(
  lazy(
    () => import('./UsersProfile/UserPermissions/UserPermissions.component')
  ),
  TAB_CONTENT_FALLBACK
);

const AccessTokenCard = withSuspenseFallback(
  lazy(() => import('./AccessTokenCard/AccessTokenCard.component')),
  TAB_CONTENT_FALLBACK
);

const EntitySummaryPanel = withSuspenseFallback(
  lazy(
    () =>
      import('../../Explore/EntitySummaryPanel/EntitySummaryPanel.component')
  )
);

const CustomPropertyTable = withSuspenseFallback(
  lazy(() =>
    import('../../common/CustomPropertyTable/CustomPropertyTable').then(
      (module) => ({ default: module.CustomPropertyTable })
    )
  )
) as <T extends ExtentionEntitiesKeys>(
  props: CustomPropertyProps<T>
) => JSX.Element;

const Users = ({
  afterDeleteAction,
  userData,
  queryFilters,
  updateUserDetails,
}: Props) => {
  const { tab: activeTab = UserPageTabs.ACTIVITY, subTab } = useRequiredParams<{
    tab: UserPageTabs;
    subTab: ActivityFeedTabs;
  }>();
  const { fqn: decodedUsername } = useFqn();
  const { isAdminUser } = useAuth();
  const navigate = useNavigate();
  const location = useCustomLocation();
  const { currentUser } = useApplicationStore();
  const { extensionRegistry } = useApplicationsProvider();
  const [currentTab, setCurrentTab] = useState<UserPageTabs>(activeTab);
  const [previewAsset, setPreviewAsset] =
    useState<EntityDetailsObjectInterface>();

  const { t } = useTranslation();
  const { getResourceLimit } = useLimitStore();

  const [disableFields, setDisableFields] = useState<string[]>([]);

  const isLoggedInUser = useMemo(
    () => decodedUsername === currentUser?.name,
    [decodedUsername]
  );

  const initLimits = async () => {
    const limits = await getResourceLimit('user', false);

    setDisableFields(limits.configuredLimit.disabledFields ?? []);
  };

  const activeTabHandler = (activeKey: string) => {
    location.search = '';
    if (activeKey !== currentTab) {
      navigate({
        pathname: getUserPath(decodedUsername, activeKey),
        search: location.search,
      });
    }
    setCurrentTab(activeKey as UserPageTabs);
  };

  const handleAssetClick = useCallback(
    (asset?: EntityDetailsObjectInterface) => {
      setPreviewAsset(asset);
    },
    []
  );

  const handleTabRedirection = useCallback(() => {
    if (!isLoggedInUser && activeTab === UserPageTabs.ACCESS_TOKEN) {
      navigate({
        pathname: getUserPath(decodedUsername, UserPageTabs.ACTIVITY),
        search: location.search,
      });
    }
  }, [activeTab, decodedUsername, isLoggedInUser]);

  useEffect(() => {
    handleTabRedirection();
    initLimits();
  }, []);

  const { canViewCustomFields, canEditCustomFields } = useEntityPermissions(
    ResourceEntity.USER,
    decodedUsername,
    { deleted: userData.deleted }
  );

  const onUserExtensionUpdate = useCallback(
    async (updatedUser: User) => {
      await updateUserDetails(
        { extension: updatedUser.extension },
        'extension'
      );
    },
    [updateUserDetails]
  );

  const tabDataRender = useCallback(
    (props: {
      queryFilter: string | Record<string, unknown>;
      type: AssetsOfEntity;
      noDataPlaceholder: AssetNoDataPlaceholderProps;
    }) => (
      <Box className="user-page-layout" gap={5} key={currentTab} wrap="nowrap">
        <div className="tw:min-w-0 tw:flex-auto">
          <div className="user-layout-scroll tw:h-[calc(100vh-var(--navbar-height)-84px)] tw:overflow-y-scroll">
            <AssetsTabs
              isSummaryPanelOpen={Boolean(previewAsset)}
              permissions={{ ...DEFAULT_ENTITY_PERMISSION, Create: true }}
              onAddAsset={() => navigate(ROUTES.EXPLORE)}
              onAssetClick={handleAssetClick}
              {...props}
            />
          </div>
        </div>

        {previewAsset && (
          <div className="user-page-layout-right-panel tw:min-w-0 tw:flex-[0_0_400px]">
            <EntitySummaryPanel
              containerClassName="tw:border"
              entityDetails={previewAsset}
              handleClosePanel={() => setPreviewAsset(undefined)}
            />
          </div>
        )}
      </Box>
    ),
    [previewAsset, handleAssetClick, setPreviewAsset, currentTab]
  );
  useEffect(() => {
    if (
      subTab === ActivityFeedTabs.MENTIONS ||
      subTab === ActivityFeedTabs.TASKS
    ) {
      setCurrentTab(UserPageTabs.TASK);
    }
  }, [subTab]);
  const tabs: Array<{
    label: JSX.Element;
    key: string;
    children: JSX.Element;
    disabled?: boolean;
  }> = useMemo(
    () => [
      {
        label: (
          <TabsLabel
            id={UserPageTabs.ACTIVITY}
            isActive={currentTab === UserPageTabs.ACTIVITY}
            name={t('label.activity')}
          />
        ),
        key: UserPageTabs.ACTIVITY,
        children: (
          <ActivityFeedProvider user={userData.id}>
            <ActivityFeedTab
              bordered={false}
              entityType={EntityType.USER}
              isForFeedTab={false}
              layoutType={ActivityFeedLayoutType.TWO_PANEL}
              subTab={ActivityFeedTabs.ALL}
              onFeedUpdate={noop}
            />
          </ActivityFeedProvider>
        ),
      },
      {
        label: (
          <TabsLabel
            data-testid="user-profile-page-task-tab"
            id={UserPageTabs.TASK}
            isActive={currentTab === UserPageTabs.TASK}
            name={t('label.task-plural')}
          />
        ),
        key: UserPageTabs.TASK,
        children: (
          <ActivityFeedProvider user={userData.id}>
            <ActivityFeedTab
              bordered={false}
              entityType={EntityType.USER}
              isForFeedTab={false}
              subTab={ActivityFeedTabs.TASKS}
              onFeedUpdate={noop}
            />
          </ActivityFeedProvider>
        ),
      },
      {
        label: (
          <TabsLabel
            id={UserPageTabs.MY_DATA}
            isActive={activeTab === UserPageTabs.MY_DATA}
            name={t('label.my-data')}
          />
        ),
        key: UserPageTabs.MY_DATA,
        children: tabDataRender({
          queryFilter: queryFilters.myData,
          type: AssetsOfEntity.MY_DATA,
          noDataPlaceholder: {
            message: t('server.no-records-found'),
          },
        }),
      },
      {
        label: (
          <TabsLabel
            id={UserPageTabs.FOLLOWING}
            isActive={activeTab === UserPageTabs.FOLLOWING}
            name={t('label.following')}
          />
        ),
        key: UserPageTabs.FOLLOWING,
        children: tabDataRender({
          queryFilter: queryFilters.following,
          type: AssetsOfEntity.FOLLOWING,
          noDataPlaceholder: {
            message: t('server.no-records-found'),
          },
        }),
      },
      {
        label: (
          <TabsLabel
            id={UserPageTabs.PERMISSIONS}
            isActive={activeTab === UserPageTabs.PERMISSIONS}
            name={t('label.permissions')}
          />
        ),
        key: UserPageTabs.PERMISSIONS,
        children: (
          <UserPermissions
            isLoggedInUser={isLoggedInUser}
            username={userData.name}
          />
        ),
      },
      {
        label: (
          <TabsLabel
            id={UserPageTabs.CUSTOM_PROPERTIES}
            isActive={activeTab === UserPageTabs.CUSTOM_PROPERTIES}
            name={t('label.custom-property-plural')}
          />
        ),
        key: UserPageTabs.CUSTOM_PROPERTIES,
        children: (
          <CustomPropertyTable<EntityType.USER>
            entityDetails={userData}
            entityType={EntityType.USER}
            hasEditAccess={canEditCustomFields}
            hasPermission={canViewCustomFields}
            onEntityUpdate={onUserExtensionUpdate}
          />
        ),
      },
      ...(isLoggedInUser
        ? [
            {
              label: (
                <Tooltip
                  excludeTriggerFromTabOrder
                  isDisabled={!disableFields.includes('personalAccessToken')}
                  title="You have reached the limit"
                  triggerClassName="tw:inline-flex">
                  <TabsLabel
                    id={UserPageTabs.ACCESS_TOKEN}
                    isActive={activeTab === UserPageTabs.ACCESS_TOKEN}
                    name={t('label.access-token')}
                  />
                </Tooltip>
              ),
              disabled: disableFields.includes('personalAccessToken'),
              key: UserPageTabs.ACCESS_TOKEN,
              children: <AccessTokenCard isBot={false} />,
            },
          ]
        : []),
    ],
    [
      activeTab,
      currentTab,
      userData,
      decodedUsername,
      setPreviewAsset,
      tabDataRender,
      disableFields,
      subTab,
      isLoggedInUser,
      canViewCustomFields,
      canEditCustomFields,
      onUserExtensionUpdate,
    ]
  );

  // Get plugin-contributed tabs
  const pluginTabs: Array<{
    label: React.ReactNode;
    key: string;
    children: JSX.Element;
  }> = useMemo(() => {
    const extensionContext = {
      userData,
      isLoggedInUser,
      username: decodedUsername,
    };

    return extensionRegistry
      .getContributions<TabContribution>(EXTENSION_POINTS.PROFILE_TABS)
      .filter((tab) => {
        // Apply condition if provided
        if (tab.condition) {
          return tab.condition(extensionContext);
        }

        return !tab.isHidden;
      })
      .map((tab) => {
        const TabComponent = tab.component;

        return {
          label:
            typeof tab.label === 'string' ? (
              <TabsLabel
                id={tab.key}
                isActive={currentTab === tab.key}
                name={tab.label}
              />
            ) : (
              tab.label
            ),
          key: tab.key,
          children: <TabComponent {...extensionContext} />,
        };
      });
  }, [
    extensionRegistry,
    userData,
    isLoggedInUser,
    decodedUsername,
    currentTab,
  ]);

  // Combine core tabs with plugin tabs
  const allTabs: Array<{
    label: React.ReactNode;
    key: string;
    children: JSX.Element;
    disabled?: boolean;
  }> = useMemo(() => [...tabs, ...pluginTabs], [tabs, pluginTabs]);

  const handleRestoreUser = useCallback(async () => {
    try {
      await restoreUser(userData.id);
      afterDeleteAction(true);

      showSuccessToast(
        t('message.entity-restored-success', { entity: t('label.user') })
      );
    } catch (error) {
      showErrorToast(
        error as AxiosError,
        t('server.entity-updating-error', { entity: t('label.user') })
      );
    }
  }, [userData.id]);

  return (
    <div data-testid="user-profile">
      <Box gap={5} wrap="nowrap">
        <div className="tw:flex-[0_0_250px]">
          <div className="profile-section tw:h-[calc(100vh-var(--navbar-height)-20px)] tw:overflow-y-scroll">
            <ProfileSectionUserDetailsCard
              afterDeleteAction={afterDeleteAction}
              handleRestoreUser={handleRestoreUser}
              updateUserDetails={updateUserDetails}
              userData={userData}
            />
            <UserProfilePersonas
              updateUserDetails={updateUserDetails}
              userData={userData}
            />
            <DomainLabel
              multiple
              domains={userData?.domains ?? []}
              entityFqn={userData.fullyQualifiedName ?? ''}
              entityId={userData.id ?? ''}
              entityType={EntityType.USER}
              hasPermission={Boolean(isAdminUser) && !userData.deleted}
              textClassName="text-sm text-grey-muted"
              userData={userData}
              variant="card"
            />
            <UserProfileTeams
              isDeletedUser={userData.deleted}
              teams={userData.teams}
              updateUserDetails={updateUserDetails}
            />
            <UserProfileRoles
              isDeletedUser={userData.deleted}
              isUserAdmin={userData.isAdmin}
              updateUserDetails={updateUserDetails}
              userData={userData}
              userRoles={userData.roles}
            />
          </div>
        </div>
        <div className="tw:min-w-0 tw:flex-auto">
          {/* Full height so a tab whose content is an empty state can centre it
              in the visible column, not just under the tab bar. */}
          <Tabs
            className="tw:h-full tw:gap-3"
            data-testid="tabs"
            selectedKey={getRenderedActiveTab(allTabs, currentTab)}
            onSelectionChange={(key) => activeTabHandler(String(key))}>
            <Tabs.List size="sm" type="underline" variant="card">
              {allTabs.map((tab) => (
                <Tabs.Item id={tab.key} isDisabled={tab.disabled} key={tab.key}>
                  {tab.label}
                </Tabs.Item>
              ))}
            </Tabs.List>
            {allTabs.map((tab) => (
              <Tabs.Panel
                className="users-tabs-container tw:min-h-0 tw:flex-1"
                id={tab.key}
                key={tab.key}>
                {tab.children}
              </Tabs.Panel>
            ))}
          </Tabs>
        </div>
      </Box>
    </div>
  );
};

export default Users;
