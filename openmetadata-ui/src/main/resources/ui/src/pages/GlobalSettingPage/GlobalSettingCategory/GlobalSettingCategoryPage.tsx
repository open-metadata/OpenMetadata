/*
 *  Copyright 2024 Collate.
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
import { Box, Button, Grid, Tooltip } from '@openmetadata/ui-core-components';
import { getLayoutGutter } from '../../../utils/common/layout.utils';

import { isEmpty } from 'lodash';
import { useCallback, useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import { useLocation, useNavigate } from 'react-router-dom';
import ButtonSkeleton from '../../../components/common/Skeleton/CommonSkeletons/ControlElements/ControlElements.component';
import TitleBreadcrumb from '../../../components/common/TitleBreadcrumb/TitleBreadcrumb.component';
import { TitleBreadcrumbProps } from '../../../components/common/TitleBreadcrumb/TitleBreadcrumb.interface';
import PolicyEnforcementSection from '../../../components/discovery/personal-space/Profile/tabs/access-control/PolicyEnforcementSection';
import PageHeader from '../../../components/PageHeader/PageHeader.component';
import PageLayoutV1 from '../../../components/PageLayoutV1/PageLayoutV1';
import SettingItemCard from '../../../components/Settings/SettingItemCard/SettingItemCard.component';
import {
  GlobalSettingOptions,
  GlobalSettingsMenuCategory,
} from '../../../constants/GlobalSettings.constants';
import { NO_PERMISSION_FOR_ACTION } from '../../../constants/HelperTextUtil';
import { ALL_SERVICES_CATEGORY } from '../../../constants/Services.constant';
import { useAirflowStatus } from '../../../context/AirflowStatusProvider/AirflowStatusProvider';
import { usePermissionProvider } from '../../../context/PermissionProvider/PermissionProvider';
import { ELASTIC_SEARCH_RE_INDEX_PAGE_TABS } from '../../../enums/ElasticSearch.enum';
import { TeamType } from '../../../generated/entity/teams/team';
import LimitWrapper from '../../../hoc/LimitWrapper';
import { useAuth } from '../../../hooks/authHooks';
import { useApplicationStore } from '../../../hooks/useApplicationStore';
import connectionsRouterClassBase from '../../../utils/ConnectionsRouterClassBase';
import globalSettingsClassBase from '../../../utils/GlobalSettingsClassBase';
import {
  getSettingPageEntityBreadCrumb,
  SettingMenuItem,
} from '../../../utils/GlobalSettingsUtils';
import {
  getSettingPath,
  getSettingsPathWithFqn,
  getTeamsWithFqnPath,
} from '../../../utils/RouterUtils';
import { canCreateAnyServiceCategory } from '../../../utils/ServicePureUtils';
import { useRequiredParams } from '../../../utils/useRequiredParams';

const GlobalSettingCategoryPage = () => {
  const { t } = useTranslation();
  const { isFetchingStatus } = useAirflowStatus();
  const navigate = useNavigate();
  const { settingCategory } = useRequiredParams<{
    settingCategory: GlobalSettingsMenuCategory;
  }>();
  const { permissions } = usePermissionProvider();
  const { isAdminUser } = useAuth();
  const authProvider = useApplicationStore(
    (state) => state.authConfig?.provider
  );

  const { pathname } = useLocation();
  const isEmbedded = pathname.startsWith('/askCollate');
  // This landing page spans every service category, so the wizard opens on the `all` sentinel:
  // every category's connectors in one grid, none pre-selected.
  const handleAddServiceClick = () => {
    navigate(
      connectionsRouterClassBase.getAddServicePath(ALL_SERVICES_CATEGORY)
    );
  };

  const breadcrumbs: TitleBreadcrumbProps['titleLinks'] = useMemo(() => {
    const crumbs = getSettingPageEntityBreadCrumb(settingCategory);
    if (isEmbedded) {
      const categoryName = crumbs[crumbs.length - 1]?.name ?? '';

      return [
        {
          name: t('label.ask-collate'),
          url: '/askCollate',
        },
        {
          name: t('label.connection-plural'),
          url: '/askCollate/connections',
        },
        {
          name: categoryName,
          url: '',
          activeTitle: true,
        },
      ];
    }

    return crumbs;
  }, [settingCategory, isEmbedded, t]);

  const settingCategoryData: SettingMenuItem | undefined = useMemo(() => {
    let categoryItem = globalSettingsClassBase
      .getGlobalSettingsMenuWithPermission(
        permissions,
        isAdminUser,
        authProvider
      )
      .find((item) => item.key === settingCategory);

    if (categoryItem) {
      categoryItem = {
        ...categoryItem,
        items: categoryItem?.items?.filter((item) => item.isProtected),
      };
    }

    return categoryItem;
  }, [settingCategory, permissions, isAdminUser, authProvider]);

  // Being able to create any one category is enough for this page's button — checking a single
  // hardcoded category would hide it from a user who can only create, say, API services.
  const addServicePermission = useMemo(
    () => !isEmpty(permissions) && canCreateAnyServiceCategory(permissions),
    [permissions]
  );

  const handleSettingItemClick = useCallback((key: string) => {
    const [category, option] = key.split('.');

    switch (option) {
      case GlobalSettingOptions.TEAMS:
        // `teams` is an option under both Members (the hierarchy, which opens on
        // Organization) and Custom Properties (the property definitions page), so the
        // category has to disambiguate — the option alone no longer identifies the target.
        if (category === GlobalSettingsMenuCategory.MEMBERS) {
          navigate(getTeamsWithFqnPath(TeamType.Organization));
        } else {
          navigate(getSettingPath(category, option));
        }

        break;
      case GlobalSettingOptions.ONLINE_USERS:
        navigate(getSettingPath(category, option));

        break;
      case GlobalSettingOptions.SEARCH:
        if (category === GlobalSettingsMenuCategory.PREFERENCES) {
          navigate(
            getSettingsPathWithFqn(
              category,
              option,
              ELASTIC_SEARCH_RE_INDEX_PAGE_TABS.ON_DEMAND
            )
          );
        } else {
          navigate(getSettingPath(category, option));
        }

        break;
      default:
        if (
          connectionsRouterClassBase.isEmbeddedMode() &&
          category === GlobalSettingsMenuCategory.SERVICES
        ) {
          navigate(connectionsRouterClassBase.getSettingsServicesPath(option));
        } else {
          navigate(getSettingPath(category, option));
        }

        break;
    }
  }, []);

  return (
    <PageLayoutV1 pageTitle={t('label.setting-plural')}>
      {isEmbedded && <div className="tw:h-4" />}
      <Grid
        className="layout-row layout-grid"
        style={{ ...getLayoutGutter(0, 20) }}>
        <Grid.Item className="layout-column" span={24}>
          <TitleBreadcrumb titleLinks={breadcrumbs} />
        </Grid.Item>

        <Grid.Item className="layout-column" span={24}>
          <Box
            align="center"
            className="layout-space layout-space-horizontal w-full d-flex justify-between"
            gap={2}
            itemClassName="layout-space-item">
            <PageHeader
              data={{
                header: settingCategoryData?.category,
                subHeader: settingCategoryData?.description ?? '',
              }}
            />
            {settingCategoryData?.key ===
              GlobalSettingsMenuCategory.SERVICES && (
              <>
                {isFetchingStatus ? (
                  <ButtonSkeleton size="default" />
                ) : (
                  <Tooltip
                    placement="left"
                    title={
                      addServicePermission
                        ? t('label.add-entity', {
                            entity: t('label.service'),
                          })
                        : t(NO_PERMISSION_FOR_ACTION)
                    }>
                    {addServicePermission && (
                      <LimitWrapper resource="dataAssets">
                        <Button
                          className="m-b-xs"
                          data-testid="add-service-button"
                          type="primary"
                          onClick={handleAddServiceClick}>
                          {t('label.add-new-entity', {
                            entity: t('label.service'),
                          })}
                        </Button>
                      </LimitWrapper>
                    )}
                  </Tooltip>
                )}
              </>
            )}
          </Box>
        </Grid.Item>

        <Grid.Item className="layout-column" span={24}>
          <Grid
            className={`layout-row layout-grid ${settingCategoryData?.key}`}
            style={{ ...getLayoutGutter(20, 20) }}>
            {settingCategoryData?.items?.map((category, index) => (
              <Grid.Item
                className="layout-column tw:col-span-24 tw:min-[576px]:col-span-24 tw:min-[768px]:col-span-12 tw:min-[992px]:col-span-8"
                key={category?.key}>
                <SettingItemCard
                  className="global-setting-card"
                  data={category}
                  index={index}
                  onClick={handleSettingItemClick}
                />
              </Grid.Item>
            ))}
          </Grid>
        </Grid.Item>

        {settingCategory === GlobalSettingsMenuCategory.ACCESS &&
          isAdminUser && (
            <Grid.Item className="layout-column" span={24}>
              <PolicyEnforcementSection className="tw:pt-2" />
            </Grid.Item>
          )}
      </Grid>
    </PageLayoutV1>
  );
};

export default GlobalSettingCategoryPage;
