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
  Button,
  Card,
  Tabs,
  Tooltip,
  Typography,
} from '@openmetadata/ui-core-components';
import {
  ChevronLeft,
  Clock,
  LinkExternal01,
  Restore,
  SlashCircle01,
  Trash01,
  User01,
} from '@openmetadata/ui-core-components/icons';
import { IChangeEvent } from '@rjsf/core';
import { RJSFSchema } from '@rjsf/utils';
import { AxiosError } from 'axios';
import { compare } from 'fast-json-patch';
import { isEmpty } from 'lodash';
import React, { useCallback, useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import { GlobalSettingOptions } from '../../../../constants/GlobalSettings.constants';
import { useLimitStore } from '../../../../context/LimitsProvider/useLimitsStore';
import { TabSpecificField } from '../../../../enums/entity.enum';
import {
  App,
  ScheduleTimeline,
  ScheduleType,
} from '../../../../generated/entity/applications/app';
import { EntityReference } from '../../../../generated/entity/type';
import { Include } from '../../../../generated/type/include';
import { useAuth } from '../../../../hooks/authHooks';
import { usePaging } from '../../../../hooks/paging/usePaging';
import { useFqn } from '../../../../hooks/useFqn';
import {
  configureApp,
  deployApp,
  getApplicationByName,
  patchApplication,
  restoreApp,
  triggerOnDemandApp,
  uninstallApp,
} from '../../../../rest/applicationAPI';
import {
  isCacheWarmupApplication,
  isMcpApplication,
} from '../../../../utils/ApplicationUtils';
import { getRelativeTime } from '../../../../utils/date-time/DateTimeUtils';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import { formatFormDataForSubmit } from '../../../../utils/JSONSchemaFormUtils';
import { getSettingPath } from '../../../../utils/RouterUtils';
import { getSafeHttpUrl } from '../../../../utils/StringUtils';
import { showErrorToast, showSuccessToast } from '../../../../utils/ToastUtils';
import NoDataPlaceholder from '../../../common/EmptyPlaceholder/NoDataPlaceholder';
import {
  ManageMenu,
  ManageMenuItem,
} from '../../../common/EntityPageInfos/ManageButton/ManageMenu';
import Loader from '../../../common/Loader/Loader';
import { ManageButtonItemLabel } from '../../../common/ManageButtonContentItem/ManageButtonContentItem.component';
import TabsLabel from '../../../common/TabsLabel/TabsLabel.component';
import ConfirmationModal from '../../../Modals/ConfirmationModal/ConfirmationModal';
import PageLayoutV1 from '../../../PageLayoutV1/PageLayoutV1';
import McpClientsTable from '../../../platform/settings/mcp/McpClientsTable/McpClientsTable';
import McpConnectionsTable from '../../../platform/settings/mcp/McpConnectionsTable/McpConnectionsTable';
import { useApplicationsProvider } from '../ApplicationsProvider/ApplicationsProvider';
import AppLiveIndexing from '../AppLiveIndexing/AppLiveIndexing.component';
import AppLogo from '../AppLogo/AppLogo.component';
import AppRunsHistory from '../AppRunsHistory/AppRunsHistory.component';
import AppSchedule from '../AppSchedule/AppSchedule.component';
import { ApplicationTabs } from '../MarketPlaceAppDetails/MarketPlaceAppDetails.interface';
import McpApplicationConfiguration from '../McpApplicationConfiguration/McpApplicationConfiguration';
import { AppAction } from './AppDetails.interface';
import applicationsClassBase from './ApplicationsClassBase';

// The MCP app stores no configuration of its own. Its settings live in the `mcpConfiguration`
// system setting, which is admin-only, so its tab uses a dedicated component and is hidden
// from non-admins rather than letting them submit a request the server will reject.
// Extracted so these checks don't add to the cyclomatic complexity of the
// `tabs` memo that calls them.
const getShowMcpConfigTab = (
  appData: App | undefined,
  isAdminUser: boolean | undefined,
  jsonSchema: RJSFSchema | undefined
) => Boolean(isMcpApplication(appData?.name) && isAdminUser && jsonSchema);

const getShowAppConfigTab = (
  appData: App | undefined,
  showMcpConfigTab: boolean,
  jsonSchema: RJSFSchema | undefined,
  isRuntimeDisabled: boolean
) => {
  const hasAppConfiguration =
    !showMcpConfigTab &&
    appData?.appConfiguration &&
    appData.allowConfiguration;

  return Boolean(hasAppConfiguration && jsonSchema && !isRuntimeDisabled);
};

const AppDetails = () => {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const { fqn } = useFqn();
  const [appData, setAppData] = useState<App>();
  const [showActions, setShowActions] = useState(false);
  const [showDeleteModel, setShowDeleteModel] = useState(false);
  const [jsonSchema, setJsonSchema] = useState<RJSFSchema>();
  const [isSchemaLoadFailed, setIsSchemaLoadFailed] = useState(false);
  const [action, setAction] = useState<AppAction | null>(null);
  const [loadingState, setLoadingState] = useState<Record<string, boolean>>({
    isFetchLoading: true,
    isDeployLoading: false,
    isRunLoading: false,
    isSaveLoading: false,
  });
  const { getResourceLimit } = useLimitStore();
  const { plugins } = useApplicationsProvider();
  const { isAdminUser } = useAuth();
  const connectionsPaging = usePaging();
  const isRuntimeDisabled = useMemo(
    () => appData?.enabled === false && !appData.deleted,
    [appData]
  );
  const runtimeDisabledReason = useMemo(
    () =>
      isRuntimeDisabled && isCacheWarmupApplication(appData?.name)
        ? t('message.cache-service-not-configured-message')
        : undefined,
    [isRuntimeDisabled, appData?.name, t]
  );
  const isAppUnavailable = useMemo(
    () => Boolean(appData?.deleted) || isRuntimeDisabled,
    [appData?.deleted, isRuntimeDisabled]
  );

  const fetchAppDetails = useCallback(async () => {
    setLoadingState((prev) => ({ ...prev, isFetchLoading: true }));
    try {
      const data = await getApplicationByName(fqn, {
        fields: [TabSpecificField.OWNERS, TabSpecificField.PIPELINES],
        include: Include.All,
      });
      setAppData(data);

      try {
        const schema = await applicationsClassBase.importSchema(fqn);
        setJsonSchema(schema);
        setIsSchemaLoadFailed(false);
      } catch {
        setJsonSchema(undefined);
        setIsSchemaLoadFailed(true);
        showErrorToast(
          t('server.no-application-schema-found', { appName: fqn })
        );
      }
    } catch (error) {
      showErrorToast(error as AxiosError);
    } finally {
      setLoadingState((prev) => ({ ...prev, isFetchLoading: false }));
    }
  }, [fqn, setLoadingState, t]);

  const onBrowseAppsClick = useCallback(() => {
    navigate(getSettingPath(GlobalSettingOptions.APPLICATIONS));
  }, [navigate]);

  const handleRestore = useCallback(async () => {
    if (appData) {
      try {
        await restoreApp(appData.id);
        showSuccessToast(
          t('message.entity-enabled-success', {
            entity: t('label.application'),
          }),
          2000
        );
      } catch (err) {
        showErrorToast(err as AxiosError);
      } finally {
        onBrowseAppsClick();
      }
    }
  }, [appData, onBrowseAppsClick, t]);

  const onConfirmAction = useCallback(async () => {
    try {
      setLoadingState((prev) => ({ ...prev, isSaveLoading: true }));
      if (action === AppAction.ENABLE) {
        await handleRestore();
      } else {
        await uninstallApp(
          appData?.fullyQualifiedName ?? '',
          action === AppAction.UNINSTALL
        );

        showSuccessToast(
          action === AppAction.DISABLE
            ? t('message.app-disabled-successfully')
            : t('message.app-uninstalled-successfully')
        );

        // Update current count when Create / Delete operation performed
        await getResourceLimit('app', true, true);

        onBrowseAppsClick();
      }
    } catch (err) {
      showErrorToast(err as AxiosError);
    } finally {
      setLoadingState((prev) => ({ ...prev, isSaveLoading: false }));
    }
  }, [
    action,
    appData,
    getResourceLimit,
    handleRestore,
    onBrowseAppsClick,
    setLoadingState,
    t,
  ]);

  const manageButtonContent: ManageMenuItem[] = useMemo(
    () => [
      ...(appData?.deleted
        ? ([
            {
              label: (
                <ManageButtonItemLabel
                  description={t('message.restore-action-description', {
                    entityType: getEntityName(appData),
                  })}
                  icon={Restore}
                  id="restore-button"
                  name={t('label.restore')}
                />
              ),
              onClick: (e) => {
                e.domEvent.stopPropagation();
                setShowActions(false);
                setAction(AppAction.ENABLE);
                setShowDeleteModel(true);
              },
              key: 'restore-button',
            },
          ] as ManageMenuItem[])
        : [
            {
              label: (
                <ManageButtonItemLabel
                  description={t('message.disable-app', {
                    app: getEntityName(appData),
                  })}
                  icon={SlashCircle01 as SvgComponent}
                  id="disable-button"
                  name={t('label.disable')}
                />
              ),
              key: 'disable-button',
              onClick: () => {
                setShowDeleteModel(true);
                setShowActions(false);
                setAction(AppAction.DISABLE);
              },
            },
          ]),
      ...(appData?.system
        ? []
        : [
            {
              label: (
                <ManageButtonItemLabel
                  description={t('message.uninstall-app', {
                    app: getEntityName(appData),
                  })}
                  icon={Trash01}
                  id="uninstall-button"
                  name={t('label.uninstall')}
                />
              ),
              key: 'uninstall-button',
              onClick: () => {
                setShowDeleteModel(true);
                setShowActions(false);
                setAction(AppAction.UNINSTALL);
              },
            },
          ]),
    ],
    [appData, t]
  );

  const onConfigSave = useCallback(
    async (data: IChangeEvent & { ingestionRunner?: EntityReference }) => {
      if (appData) {
        setLoadingState((prev) => ({ ...prev, isSaveLoading: true }));

        const { formData, ingestionRunner } = data;

        const updatedFormData = formatFormDataForSubmit(formData);
        const updatedData = {
          ...appData,
          appConfiguration: updatedFormData,
          ...(ingestionRunner && { ingestionRunner }),
        };

        const jsonPatch = compare(appData, updatedData);

        try {
          const response = await patchApplication(appData.id, jsonPatch);
          // call configure endpoint also to update configuration
          await configureApp(appData.fullyQualifiedName ?? '', updatedFormData);
          setAppData(response);
          showSuccessToast(
            t('message.entity-saved-successfully', {
              entity: t('label.configuration'),
            })
          );
        } catch (error) {
          showErrorToast(error as AxiosError);
        } finally {
          setLoadingState((prev) => ({ ...prev, isSaveLoading: false }));
        }
      }
    },
    [appData, t]
  );

  const onAppScheduleSave = useCallback(
    async (cron: string, timezone?: string) => {
      if (appData) {
        const updatedData = {
          ...appData,
          appSchedule: {
            scheduleTimeline: isEmpty(cron)
              ? ScheduleTimeline.None
              : ScheduleTimeline.Custom,
            ...(cron ? { cronExpression: cron } : {}),
            ...(timezone ? { timezone } : {}),
          },
        };

        const jsonPatch = compare(appData, updatedData);

        try {
          const response = await patchApplication(appData.id, jsonPatch);
          setAppData(response);
          showSuccessToast(
            t('message.entity-saved-successfully', {
              entity: t('label.schedule'),
            })
          );
        } catch (error) {
          showErrorToast(error as AxiosError);
        }
      }
    },
    [appData, t]
  );

  const onDemandTrigger = useCallback(async () => {
    try {
      setLoadingState((prev) => ({ ...prev, isRunLoading: true }));
      await triggerOnDemandApp(appData?.fullyQualifiedName ?? '');
      showSuccessToast(
        t('message.application-action-successfully', {
          action: t('label.triggered-lowercase'),
        })
      );
    } catch (error) {
      showErrorToast(error as AxiosError);
    } finally {
      setLoadingState((prev) => ({ ...prev, isRunLoading: false }));
    }
  }, [appData?.fullyQualifiedName, t]);

  const onDeployTrigger = useCallback(async () => {
    try {
      setLoadingState((prev) => ({ ...prev, isDeployLoading: true }));
      await deployApp(appData?.fullyQualifiedName ?? '');
      showSuccessToast(
        t('message.application-action-successfully', {
          action: t('label.deploy'),
        })
      );
      fetchAppDetails();
    } catch (error) {
      showErrorToast(error as AxiosError);
    } finally {
      setLoadingState((prev) => ({ ...prev, isDeployLoading: false }));
    }
  }, [appData?.fullyQualifiedName, fetchAppDetails, t]);

  // Check if there's a plugin app details component for this app
  const pluginAppDetailsComponent = useMemo(() => {
    if (!appData?.name || !plugins.length) {
      return null;
    }

    const plugin = plugins.find((p) => p.name === appData.name);

    return plugin?.getAppDetails?.(appData) || null;
  }, [appData?.name, plugins]);

  const tabs = useMemo(() => {
    const showScheduleTab = appData?.scheduleType !== ScheduleType.NoSchedule;
    const showMcpConfigTab = getShowMcpConfigTab(
      appData,
      isAdminUser,
      jsonSchema
    );
    const showAppConfigTab = getShowAppConfigTab(
      appData,
      showMcpConfigTab,
      jsonSchema,
      isRuntimeDisabled
    );

    // Each build* helper below is its own function scope, so its internal
    // branch doesn't add to this memo's cyclomatic complexity. Pure
    // extraction of the tab-building logic — same conditions, same order,
    // same output.
    const buildConfigurationTab = () => {
      if (!showMcpConfigTab && !showAppConfigTab) {
        return [];
      }

      const ApplicationConfigurationComponent =
        applicationsClassBase.getApplicationConfigurationComponent();

      return [
        {
          label: (
            <TabsLabel
              id={ApplicationTabs.CONFIGURATION}
              name={t('label.configuration')}
            />
          ),
          key: ApplicationTabs.CONFIGURATION,
          children: showMcpConfigTab ? (
            <McpApplicationConfiguration
              appName={appData?.name ?? ''}
              jsonSchema={jsonSchema as RJSFSchema}
            />
          ) : (
            <ApplicationConfigurationComponent
              appData={appData as App}
              isLoading={loadingState.isSaveLoading}
              jsonSchema={jsonSchema as RJSFSchema}
              onConfigSave={onConfigSave}
            />
          ),
        },
      ];
    };

    const buildMcpClientsTab = () => {
      if (!showMcpConfigTab) {
        return [];
      }

      return [
        {
          label: (
            <TabsLabel
              id={ApplicationTabs.CONNECTIONS}
              name={t('label.connection-plural')}
            />
          ),
          key: ApplicationTabs.CONNECTIONS,
          children: <McpConnectionsTable paging={connectionsPaging} />,
        },
        {
          label: (
            <TabsLabel
              id={ApplicationTabs.REGISTERED_CLIENTS}
              name={t('label.mcp-registered-clients')}
            />
          ),
          key: ApplicationTabs.REGISTERED_CLIENTS,
          children: <McpClientsTable />,
        },
      ];
    };

    const buildScheduleTab = () => {
      if (!showScheduleTab) {
        return [];
      }

      return [
        {
          label: (
            <TabsLabel
              id={ApplicationTabs.SCHEDULE}
              name={t('label.schedule')}
            />
          ),
          key: ApplicationTabs.SCHEDULE,
          children: (
            <div className="bg-white p-lg border-default border-radius-sm">
              {appData && (
                <AppSchedule
                  appData={appData}
                  disabled={isRuntimeDisabled}
                  disabledReason={runtimeDisabledReason}
                  jsonSchema={jsonSchema as RJSFSchema}
                  loading={{
                    isRunLoading: loadingState.isRunLoading,
                    isDeployLoading: loadingState.isDeployLoading,
                  }}
                  onDemandTrigger={onDemandTrigger}
                  onDeployTrigger={onDeployTrigger}
                  onSave={onAppScheduleSave}
                />
              )}
            </div>
          ),
        },
      ];
    };

    const buildRecentRunsTab = () => {
      if (isAppUnavailable || !showScheduleTab) {
        return [];
      }

      return [
        {
          label: (
            <TabsLabel
              id={ApplicationTabs.RECENT_RUNS}
              name={t('label.recent-run-plural')}
            />
          ),
          key: ApplicationTabs.RECENT_RUNS,
          children: (
            <AppRunsHistory
              appData={appData}
              jsonSchema={jsonSchema as RJSFSchema}
            />
          ),
        },
      ];
    };

    const buildLiveIndexingTab = () => {
      if (isAppUnavailable || appData?.name !== 'SearchIndexingApplication') {
        return [];
      }

      return [
        {
          label: (
            <TabsLabel
              id={ApplicationTabs.LIVE_INDEXING}
              name={t('label.live-indexing')}
            />
          ),
          key: ApplicationTabs.LIVE_INDEXING,
          children: <AppLiveIndexing appData={appData} />,
        },
      ];
    };

    return [
      ...buildScheduleTab(),
      ...buildConfigurationTab(),
      ...buildMcpClientsTab(),
      ...buildRecentRunsTab(),
      ...buildLiveIndexingTab(),
    ];
  }, [
    appData,
    connectionsPaging,
    isAdminUser,
    isAppUnavailable,
    isRuntimeDisabled,
    jsonSchema,
    loadingState.isDeployLoading,
    loadingState.isRunLoading,
    loadingState.isSaveLoading,
    onAppScheduleSave,
    onConfigSave,
    onDemandTrigger,
    onDeployTrigger,
    runtimeDisabledReason,
    t,
  ]);

  const actionText = useMemo(() => {
    switch (action) {
      case AppAction.ENABLE:
        return t('label.enable-lowercase');
      case AppAction.DISABLE:
        return t('label.disable-lowercase');
      case AppAction.UNINSTALL:
        return t('label.uninstall-lowercase');
      default:
        return '';
    }
  }, [action, t]);

  useEffect(() => {
    fetchAppDetails();
  }, [fqn]);

  // Each render* helper below is its own function scope, so its internal
  // branch doesn't add to AppDetails' own cyclomatic complexity. Pure
  // extraction of the JSX that used to live inline.
  const renderRuntimeDisabledBadge = () => {
    if (!isRuntimeDisabled) {
      return null;
    }

    return (
      <Tooltip
        arrow
        excludeTriggerFromTabOrder
        title={runtimeDisabledReason}
        triggerClassName="tw:inline-flex">
        <div
          className="deleted-badge-button text-xs flex-center app-runtime-disabled-badge tw:mx-0 tw:-mt-1 tw:mb-2 tw:w-max"
          data-testid="runtime-disabled-badge">
          <SlashCircle01 className="tw:flex tw:mr-1 tw:shrink-0" size={12} />
          {t('label.disabled')}
        </div>
      </Tooltip>
    );
  };

  const renderDeveloperUrl = () => {
    const developerUrl = getSafeHttpUrl(appData?.developerUrl);
    if (!developerUrl) {
      return null;
    }

    return (
      <div className="flex-center gap-2">
        <LinkExternal01 className="tw:shrink-0" size={14} />
        <Typography>
          <a
            className="text-xs"
            href={developerUrl}
            rel="noopener noreferrer"
            target="_blank">
            <Box
              inline
              align="center"
              className="layout-space layout-space-horizontal"
              gap={2}
              itemClassName="layout-space-item">
              {t('label.visit-developer-website')}
            </Box>
          </a>
        </Typography>
      </div>
    );
  };

  const renderAppDetailsBody = () => {
    if (pluginAppDetailsComponent) {
      // Render plugin's custom app details component
      return React.createElement(pluginAppDetailsComponent);
    }

    // An app with no schedule and no editable configuration (e.g. AIChatApplication) has
    // no tabs; without this the empty tab-list card renders as a blank strip. A schema that
    // failed to load also leaves no configuration tab, so say that rather than claim the app
    // has nothing to manage.
    if (isEmpty(tabs)) {
      return (
        <Card className="tw:relative tw:min-h-60">
          <NoDataPlaceholder
            data-testid="no-data-placeholder"
            description={
              isSchemaLoadFailed
                ? t('server.no-application-schema-found', { appName: fqn })
                : t('message.app-no-settings-to-manage', {
                    app: getEntityName(appData),
                  })
            }
          />
        </Card>
      );
    }

    // Render default tabs interface
    return (
      <Tabs
        className="tw:gap-3"
        data-testid="tabs"
        defaultSelectedKey={tabs[0]?.key}>
        <Tabs.List size="sm" type="underline" variant="card">
          {tabs.map(({ key, label }) => (
            <Tabs.Item id={key} key={key}>
              {label}
            </Tabs.Item>
          ))}
        </Tabs.List>
        {tabs.map(({ key, children }) => (
          <Tabs.Panel id={key} key={key}>
            {children}
          </Tabs.Panel>
        ))}
      </Tabs>
    );
  };

  if (loadingState.isFetchLoading) {
    return <Loader />;
  }

  return (
    <PageLayoutV1
      className="app-details-page-layout"
      pageTitle={getEntityName(appData) || t('label.application-plural')}>
      <Box>
        <div className="d-flex tw:min-w-0 tw:flex-auto">
          <Button
            color="tertiary"
            iconLeading={ChevronLeft}
            size="xs"
            onClick={onBrowseAppsClick}>
            <Typography className="font-medium">
              {t('label.browse-app-plural')}
            </Typography>
          </Button>
        </div>
        <div className="tw:flex-[0_0_360px]">
          <div className="d-flex gap-2 justify-end">
            <ManageMenu
              isOpen={showActions}
              items={manageButtonContent}
              label={t('label.manage-entity', {
                entity: t('label.application'),
              })}
              triggerClassName="m-l-xs"
              onOpenChange={setShowActions}
            />
          </div>
        </div>
      </Box>
      <Box direction="col">
        <div>
          <Box
            inline
            align="center"
            className="layout-space layout-space-horizontal app-details-header w-full tw:*:last:w-full"
            gap={6}
            itemClassName="layout-space-item">
            <AppLogo appName={appData?.fullyQualifiedName ?? ''} />

            <div className="w-full">
              <Typography as="h4">{getEntityName(appData)}</Typography>
              {renderRuntimeDisabledBadge()}

              <div className="d-flex items-center flex-wrap gap-6">
                <Box
                  inline
                  align="center"
                  className="layout-space layout-space-horizontal"
                  gap={2}
                  itemClassName="layout-space-item">
                  <Clock className="tw:shrink-0" size={14} />
                  <Typography className="text-xs" color="secondary">
                    {`${t('label.installed')} ${getRelativeTime(
                      appData?.updatedAt
                    )}`}
                  </Typography>
                </Box>

                <Box
                  inline
                  align="center"
                  className="layout-space layout-space-horizontal"
                  gap={2}
                  itemClassName="layout-space-item">
                  <User01 className="tw:shrink-0" size={14} />
                  <Typography className="text-xs" color="secondary">
                    {t('label.developed-by-developer', {
                      developer: appData?.developer,
                    })}
                  </Typography>
                </Box>

                {renderDeveloperUrl()}
              </div>
            </div>
          </Box>
        </div>
        <div>{renderAppDetailsBody()}</div>
      </Box>

      <ConfirmationModal
        bodyText={t('message.are-you-sure-action-property', {
          action: actionText,
          propertyName: getEntityName(appData),
        })}
        cancelText={t('label.cancel')}
        confirmText={t('label.ok')}
        header={t('message.are-you-sure')}
        isLoading={loadingState.isSaveLoading}
        visible={showDeleteModel}
        onCancel={() => setShowDeleteModel(false)}
        onConfirm={onConfirmAction}
      />
    </PageLayoutV1>
  );
};

export default AppDetails;
