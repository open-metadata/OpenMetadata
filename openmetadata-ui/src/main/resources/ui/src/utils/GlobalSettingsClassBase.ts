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
import {
  ActivityOwnerChanged,
  Announcement02,
  AuditLogs,
  Bell01,
  Bot,
  BrandUrl,
  Customize,
  DataAssetRules,
  DataQuality,
  DefaultAppMode,
  DefaultTime,
  File06,
  GlossaryTerm,
  GridView,
  HealthCheck,
  IntakeForms,
  KnowledgePanels,
  LearningResources,
  Lock01,
  Mail,
  Metric,
  OnlineUsers,
  PermissionDebugger,
  Persona,
  PlatformLineage,
  Policy,
  ProfilerConfiguration,
  Role,
  SearchSettings,
  Services,
  SingleSignOn,
  Sliders02,
  Teams,
  Theme,
  User01,
  Users01,
  Workflow,
} from '@openmetadata/ui-core-components/icons';
import { AI_REGISTRY_ASSETS } from '../constants/aiRegistry.constants';
import { getEntitySettingIcon } from '../constants/Assets.constants';
import {
  GlobalSettingOptions,
  GlobalSettingsMenuCategory,
} from '../constants/GlobalSettings.constants';
import { UIPermission } from '../context/PermissionProvider/PermissionProvider.interface';
import { EntityType } from '../enums/entity.enum';
import { ResourceEntity } from '../enums/permissions.enum';
import { Operation } from '../generated/entity/policies/accessControl/resourcePermission';
import { AuthProvider } from '../generated/settings/settings';
import type { LimitConfig } from '../interface/platform/limits.interface';
import { checkPermission, userPermissions } from '../utils/PermissionsUtils';
import { isLoginConfigurationApplicable } from './AuthProvider.util';
import type { SettingMenuItem } from './GlobalSettingsUtils';
import { t } from './i18next/LocalUtil';

class GlobalSettingsClassBase {
  settingCategories: Record<string, { name: string; url: string }> = {
    [GlobalSettingsMenuCategory.SERVICES]: {
      name: t('label.service-plural'),
      url: GlobalSettingsMenuCategory.SERVICES,
    },
    [GlobalSettingsMenuCategory.NOTIFICATIONS]: {
      name: t('label.notification-plural'),
      url: GlobalSettingsMenuCategory.NOTIFICATIONS,
    },
    [GlobalSettingsMenuCategory.MEMBERS]: {
      name: t('label.member-plural'),
      url: GlobalSettingsMenuCategory.MEMBERS,
    },
    [GlobalSettingsMenuCategory.ACCESS]: {
      name: t('label.access-control'),
      url: GlobalSettingsMenuCategory.ACCESS,
    },
    [GlobalSettingsMenuCategory.PREFERENCES]: {
      name: t('label.preference-plural'),
      url: GlobalSettingsMenuCategory.PREFERENCES,
    },
    [GlobalSettingOptions.SEARCH_SETTINGS]: {
      name: t('label.search'),
      url: `${GlobalSettingsMenuCategory.PREFERENCES}/${GlobalSettingOptions.SEARCH_SETTINGS}`,
    },
    [GlobalSettingsMenuCategory.CUSTOM_PROPERTIES]: {
      name: t('label.custom-property-plural'),
      url: GlobalSettingsMenuCategory.CUSTOM_PROPERTIES,
    },
    [GlobalSettingsMenuCategory.BOTS]: {
      name: t('label.bot-plural'),
      url: GlobalSettingsMenuCategory.BOTS,
    },
    [GlobalSettingsMenuCategory.APPLICATIONS]: {
      name: t('label.application-plural'),
      url: GlobalSettingsMenuCategory.APPLICATIONS,
    },
    [GlobalSettingsMenuCategory.PERSONA]: {
      name: t('label.persona'),
      url: GlobalSettingsMenuCategory.PERSONA,
    },
    [GlobalSettingsMenuCategory.SSO]: {
      name: t('label.sso'),
      url: GlobalSettingsMenuCategory.SSO,
    },
    [GlobalSettingsMenuCategory.GOVERNANCE]: {
      name: t('label.governance'),
      url: GlobalSettingsMenuCategory.GOVERNANCE,
    },
    [GlobalSettingOptions.WORKFLOW_DEFINITIONS]: {
      name: t('label.workflow-plural'),
      url: `${GlobalSettingsMenuCategory.GOVERNANCE}/${GlobalSettingOptions.WORKFLOW_DEFINITIONS}`,
    },
  };

  protected updateSettingCategories(
    categories: Record<string, { name: string; url: string }>
  ) {
    this.settingCategories = categories;
  }

  /**
   * Overridden where SMTP is managed centrally (Collate SaaS).
   * ADR:2026-12-22-downstream-builds-hide-email-settings-through-a-class-base-hook
   */
  public isEmailSettingsHidden(_limitConfig?: LimitConfig | null): boolean {
    return false;
  }

  public getServiceIcon(): SvgComponent {
    return Services;
  }

  public getPreferenceIcon(): SvgComponent {
    return Sliders02;
  }

  /**
   * getSidebarItems
   *
   * `authProvider` gates the login configuration entry. It is optional so callers that only want
   * another category keep working unchanged; omitting it leaves the entry visible, because showing
   * an inert settings page is a cosmetic fault whereas hiding a live one takes working settings
   * away from admins. The two pages that actually render the entry pass it.
   */
  public getGlobalSettingsMenuWithPermission(
    permissions: UIPermission,
    isAdminUser?: boolean,
    authProvider?: AuthProvider
  ): Array<SettingMenuItem> {
    const isLoginConfigVisible =
      authProvider === undefined ||
      isLoginConfigurationApplicable(authProvider);

    return [
      {
        category: t('label.service-plural'),
        key: GlobalSettingsMenuCategory.SERVICES,
        icon: this.getServiceIcon(),
        description: t('message.service-description'),
        items: [
          {
            label: t('label.api-uppercase-plural'),
            description: t('message.page-sub-header-for-apis'),
            isProtected: userPermissions.hasViewPermissions(
              ResourceEntity.API_SERVICE,
              permissions
            ),
            key: `${GlobalSettingsMenuCategory.SERVICES}.${GlobalSettingOptions.APIS}`,
            ...getEntitySettingIcon(EntityType.API_SERVICE),
          },
          {
            label: t('label.database-plural'),
            description: t('message.page-sub-header-for-databases'),
            isProtected: userPermissions.hasViewPermissions(
              ResourceEntity.DATABASE_SERVICE,
              permissions
            ),
            key: `${GlobalSettingsMenuCategory.SERVICES}.${GlobalSettingOptions.DATABASES}`,
            ...getEntitySettingIcon(EntityType.DATABASE_SERVICE),
          },
          {
            label: t('label.messaging'),
            description: t('message.page-sub-header-for-messagings'),
            isProtected: userPermissions.hasViewPermissions(
              ResourceEntity.MESSAGING_SERVICE,
              permissions
            ),
            key: `${GlobalSettingsMenuCategory.SERVICES}.${GlobalSettingOptions.MESSAGING}`,
            ...getEntitySettingIcon(EntityType.MESSAGING_SERVICE),
          },
          {
            label: t('label.dashboard-plural'),
            description: t('message.page-sub-header-for-dashboards'),
            isProtected: userPermissions.hasViewPermissions(
              ResourceEntity.DASHBOARD_SERVICE,
              permissions
            ),
            key: `${GlobalSettingsMenuCategory.SERVICES}.${GlobalSettingOptions.DASHBOARDS}`,
            ...getEntitySettingIcon(EntityType.DASHBOARD_SERVICE),
          },
          {
            label: t('label.pipeline-plural'),
            description: t('message.page-sub-header-for-pipelines'),
            isProtected: userPermissions.hasViewPermissions(
              ResourceEntity.PIPELINE_SERVICE,
              permissions
            ),
            key: `${GlobalSettingsMenuCategory.SERVICES}.${GlobalSettingOptions.PIPELINES}`,
            ...getEntitySettingIcon(EntityType.PIPELINE_SERVICE),
          },
          {
            label: t('label.ml-model-plural'),
            description: t('message.page-sub-header-for-ml-models'),
            isProtected: userPermissions.hasViewPermissions(
              ResourceEntity.ML_MODEL_SERVICE,
              permissions
            ),
            key: `${GlobalSettingsMenuCategory.SERVICES}.${GlobalSettingOptions.MLMODELS}`,
            ...getEntitySettingIcon(EntityType.MLMODEL_SERVICE),
          },
          {
            label: t('label.storage'),
            description: t('message.page-sub-header-for-storages'),
            isProtected: userPermissions.hasViewPermissions(
              ResourceEntity.STORAGE_SERVICE,
              permissions
            ),
            key: `${GlobalSettingsMenuCategory.SERVICES}.${GlobalSettingOptions.STORAGES}`,
            ...getEntitySettingIcon(EntityType.STORAGE_SERVICE),
          },
          {
            label: t('label.search-engine-plural'),
            description: t('message.page-sub-header-for-search'),
            isProtected: userPermissions.hasViewPermissions(
              ResourceEntity.SEARCH_SERVICE,
              permissions
            ),
            key: `${GlobalSettingsMenuCategory.SERVICES}.${GlobalSettingOptions.SEARCH}`,
            ...getEntitySettingIcon(EntityType.SEARCH_SERVICE),
          },
          {
            label: t('label.catalog-plural'),
            description: t('message.page-sub-header-for-metadata'),
            isProtected: userPermissions.hasViewPermissions(
              ResourceEntity.METADATA_SERVICE,
              permissions
            ),
            key: `${GlobalSettingsMenuCategory.SERVICES}.${GlobalSettingOptions.METADATA}`,
            ...getEntitySettingIcon(EntityType.METADATA_SERVICE),
          },
          {
            label: t('label.drive-plural'),
            description: t('message.page-sub-header-for-drive'),
            isProtected: userPermissions.hasViewPermissions(
              ResourceEntity.DRIVE_SERVICE,
              permissions
            ),
            key: `${GlobalSettingsMenuCategory.SERVICES}.${GlobalSettingOptions.DRIVES}`,
            ...getEntitySettingIcon(EntityType.DRIVE_SERVICE),
          },
          {
            label: t('label.data-observability'),
            description: t('message.page-sub-header-for-data-observability'),
            isProtected: true,
            key: `${GlobalSettingsMenuCategory.SERVICES}.${GlobalSettingOptions.DATA_OBSERVABILITY}`,
            ...getEntitySettingIcon('dataObservability'),
          },
        ],
      },
      {
        category: t('label.application-plural'),
        isProtected: Boolean(isAdminUser),
        key: GlobalSettingOptions.APPLICATIONS,
        icon: GridView,
        description: t('message.application-to-improve-data'),
      },
      {
        category: t('label.notification-plural'),
        key: GlobalSettingsMenuCategory.NOTIFICATIONS,
        icon: Bell01,
        description: t('message.notification-description'),
        isProtected: userPermissions.hasViewPermissions(
          ResourceEntity.EVENT_SUBSCRIPTION,
          permissions
        ),
        items: [
          {
            category: t('label.alert-plural'),
            key: `${GlobalSettingsMenuCategory.NOTIFICATIONS}.${GlobalSettingOptions.ALERTS}`,
            icon: Bell01,
            description: t('message.notification-description'),
            isProtected: userPermissions.hasViewPermissions(
              ResourceEntity.EVENT_SUBSCRIPTION,
              permissions
            ),
          },
          {
            category: t('label.announcement-plural'),
            key: `${GlobalSettingsMenuCategory.NOTIFICATIONS}.${GlobalSettingOptions.ANNOUNCEMENTS}`,
            icon: Announcement02,
            description: t('message.system-announcements-description'),
            // System announcements are written by admins alone — the server
            // allows no other user — so nobody else is shown the card.
            isProtected: Boolean(isAdminUser),
          },
        ],
      },
      {
        category: t('label.team-user-management'),
        key: GlobalSettingsMenuCategory.MEMBERS,
        icon: Users01,
        description: t('message.team-member-management-description'),
        items: [
          {
            label: t('label.team-plural'),
            description: t('message.page-sub-header-for-teams'),
            isProtected: userPermissions.hasViewPermissions(
              ResourceEntity.TEAM,
              permissions
            ),
            key: `${GlobalSettingsMenuCategory.MEMBERS}.${GlobalSettingOptions.TEAMS}`,
            icon: Teams,
          },
          {
            label: t('label.user-plural'),
            description: t('message.page-sub-header-for-users'),
            isProtected: userPermissions.hasViewPermissions(
              ResourceEntity.USER,
              permissions
            ),
            key: `${GlobalSettingsMenuCategory.MEMBERS}.${GlobalSettingOptions.USERS}`,
            icon: User01,
          },
          {
            label: t('label.admin-plural'),
            description: t('message.page-sub-header-for-admins'),
            isProtected: userPermissions.hasViewPermissions(
              ResourceEntity.USER,
              permissions
            ),
            key: `${GlobalSettingsMenuCategory.MEMBERS}.${GlobalSettingOptions.ADMINS}`,
            icon: ActivityOwnerChanged,
          },
          {
            label: t('label.online-user-plural'),
            description: t('message.page-sub-header-for-online-users'),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.MEMBERS}.${GlobalSettingOptions.ONLINE_USERS}`,
            icon: OnlineUsers,
          },
        ],
      },
      {
        category: t('label.access-control'),
        key: GlobalSettingsMenuCategory.ACCESS,
        icon: PermissionDebugger,
        description: t('message.access-control-description'),
        items: [
          {
            label: t('label.role-plural'),
            description: t('message.page-sub-header-for-roles'),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.ACCESS}.${GlobalSettingOptions.ROLES}`,
            icon: Role,
          },
          {
            label: t('label.policy-plural'),
            description: t('message.page-sub-header-for-policies'),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.ACCESS}.${GlobalSettingOptions.POLICIES}`,
            icon: Policy,
          },
          {
            label: t('label.permission-debugger'),
            description: t('message.page-sub-header-for-permission-debugger'),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.ACCESS}.${GlobalSettingOptions.PERMISSION_DEBUGGER}`,
            icon: PermissionDebugger,
          },
          {
            label: t('label.audit-log-plural'),
            description: t('message.page-sub-header-for-audit-logs'),
            isProtected: Boolean(
              isAdminUser ||
                checkPermission(
                  Operation.AuditLogs,
                  ResourceEntity.AUDIT_LOG,
                  permissions
                )
            ),
            key: `${GlobalSettingsMenuCategory.ACCESS}.${GlobalSettingOptions.AUDIT_LOGS}`,
            icon: AuditLogs,
          },
        ],
      },
      {
        category: t('label.preference-plural'),
        key: GlobalSettingsMenuCategory.PREFERENCES,
        icon: this.getPreferenceIcon(),
        description: t('message.customize-brand-description'),
        items: [
          {
            label: t('label.theme'),
            description: t('message.appearance-configuration-message'),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.APPEARANCE}`,
            icon: Theme,
          },
          {
            label: t('label.email'),
            description: t('message.email-configuration-message'),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.EMAIL}`,
            icon: Mail,
          },
          {
            label: t('label.login-configuration'),
            description: t('message.page-sub-header-for-login-configuration'),
            isProtected: Boolean(isAdminUser) && isLoginConfigVisible,
            key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.LOGIN_CONFIGURATION}`,
            icon: Lock01,
          },
          {
            label: t('label.health-check'),
            description: t(
              'message.page-sub-header-for-om-health-configuration'
            ),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.OM_HEALTH}`,
            icon: HealthCheck,
          },
          {
            label: t('label.profiler-configuration'),
            description: t(
              'message.page-sub-header-for-profiler-configuration'
            ),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.PROFILER_CONFIGURATION}`,
            icon: ProfilerConfiguration,
          },
          {
            label: t('label.data-quality'),
            description: t('message.page-sub-header-for-data-quality-settings'),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.DATA_QUALITY}`,
            icon: DataQuality,
          },
          {
            label: t('label.search'),
            description: t('message.page-sub-header-for-search-setting'),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.SEARCH_SETTINGS}`,
            icon: SearchSettings,
            items: [
              {
                label: t('label.table-plural'),
                description: t('message.search-settings-for-entity', {
                  entity: t('label.table-plural'),
                }),
                isProtected: Boolean(isAdminUser),
                key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.SEARCH_SETTINGS}.${GlobalSettingOptions.TABLES}`,
                ...getEntitySettingIcon(EntityType.TABLE),
              },
              {
                label: t('label.dashboard-plural'),
                description: t('message.search-settings-for-entity', {
                  entity: t('label.dashboard-plural'),
                }),
                isProtected: Boolean(isAdminUser),
                key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.SEARCH_SETTINGS}.${GlobalSettingOptions.DASHBOARDS}`,
                ...getEntitySettingIcon(EntityType.DASHBOARD),
              },
              {
                label: t('label.pipeline-plural'),
                description: t('message.search-settings-for-entity', {
                  entity: t('label.pipeline-plural'),
                }),
                isProtected: Boolean(isAdminUser),
                key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.SEARCH_SETTINGS}.${GlobalSettingOptions.PIPELINES}`,
                ...getEntitySettingIcon(EntityType.PIPELINE),
              },
              {
                label: t('label.topic-plural'),
                description: t('message.search-settings-for-entity', {
                  entity: t('label.topic-plural'),
                }),
                isProtected: Boolean(isAdminUser),
                key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.SEARCH_SETTINGS}.${GlobalSettingOptions.TOPICS}`,
                ...getEntitySettingIcon(EntityType.TOPIC),
              },
              {
                label: t('label.glossary-term'),
                description: t('message.search-settings-for-entity', {
                  entity: t('label.glossary-term'),
                }),
                isProtected: Boolean(isAdminUser),
                key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.SEARCH_SETTINGS}.${GlobalSettingOptions.GLOSSARY_TERM}`,
                ...getEntitySettingIcon(EntityType.GLOSSARY_TERM),
              },
              {
                label: t('label.api-endpoint'),
                description: t('message.search-settings-for-entity', {
                  entity: t('label.api-endpoint'),
                }),
                isProtected: Boolean(isAdminUser),
                key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.SEARCH_SETTINGS}.${GlobalSettingOptions.API_ENDPOINTS}`,
                ...getEntitySettingIcon(EntityType.API_ENDPOINT),
              },
              {
                label: t('label.dashboard-data-model-plural'),
                description: t('message.search-settings-for-entity', {
                  entity: t('label.dashboard-data-model-plural'),
                }),
                isProtected: Boolean(isAdminUser),
                key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.SEARCH_SETTINGS}.${GlobalSettingOptions.DASHBOARD_DATA_MODEL}`,
                ...getEntitySettingIcon(EntityType.DASHBOARD_DATA_MODEL),
              },
              {
                label: t('label.stored-procedure-plural'),
                description: t('message.search-settings-for-entity', {
                  entity: t('label.stored-procedure-plural'),
                }),
                isProtected: Boolean(isAdminUser),
                key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.SEARCH_SETTINGS}.${GlobalSettingOptions.STORED_PROCEDURES}`,
                ...getEntitySettingIcon(EntityType.STORED_PROCEDURE),
              },
              {
                label: t('label.container-plural'),
                description: t('message.search-settings-for-entity', {
                  entity: t('label.container-plural'),
                }),
                isProtected: Boolean(isAdminUser),
                key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.SEARCH_SETTINGS}.${GlobalSettingOptions.CONTAINERS}`,
                ...getEntitySettingIcon(EntityType.CONTAINER),
              },
              {
                label: t('label.ml-model-plural'),
                description: t('message.search-settings-for-entity', {
                  entity: t('label.ml-model-plural'),
                }),
                isProtected: Boolean(isAdminUser),
                key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.SEARCH_SETTINGS}.${GlobalSettingOptions.MLMODELS}`,
                ...getEntitySettingIcon(EntityType.MLMODEL),
              },
              {
                label: t('label.data-product-plural'),
                description: t('message.search-settings-for-entity', {
                  entity: t('label.data-product-plural'),
                }),
                isProtected: Boolean(isAdminUser),
                key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.SEARCH_SETTINGS}.${GlobalSettingOptions.DATA_PRODUCT}`,
                ...getEntitySettingIcon(EntityType.DATA_PRODUCT),
              },
              {
                label: t('label.query'),
                description: t('message.search-settings-for-entity', {
                  entity: t('label.query'),
                }),
                isProtected: Boolean(isAdminUser),
                key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.SEARCH_SETTINGS}.${GlobalSettingOptions.QUERY}`,
                ...getEntitySettingIcon(EntityType.QUERY),
              },
              {
                label: t('label.tag-plural'),
                description: t('message.search-settings-for-entity', {
                  entity: t('label.tag-plural'),
                }),
                isProtected: Boolean(isAdminUser),
                key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.SEARCH_SETTINGS}.${GlobalSettingOptions.TAGS}`,
                ...getEntitySettingIcon(EntityType.TAG),
              },
              {
                label: t('label.database-plural'),
                description: t('message.search-settings-for-entity', {
                  entity: t('label.database-plural'),
                }),
                isProtected: Boolean(isAdminUser),
                key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.SEARCH_SETTINGS}.${GlobalSettingOptions.DATABASES}`,
                ...getEntitySettingIcon(EntityType.DATABASE),
              },
              {
                label: t('label.database-schema'),
                description: t('message.search-settings-for-entity', {
                  entity: t('label.database-schema'),
                }),
                isProtected: Boolean(isAdminUser),
                key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.SEARCH_SETTINGS}.${GlobalSettingOptions.DATABASE_SCHEMA}`,
                ...getEntitySettingIcon(EntityType.DATABASE_SCHEMA),
              },
              {
                label: t('label.domain-plural'),
                description: t('message.search-settings-for-entity', {
                  entity: t('label.domain-plural'),
                }),
                isProtected: Boolean(isAdminUser),
                key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.SEARCH_SETTINGS}.${GlobalSettingOptions.DOMAINS}`,
                ...getEntitySettingIcon(EntityType.DOMAIN),
              },
              {
                label: t('label.metric-plural'),
                description: t('message.search-settings-for-entity', {
                  entity: t('label.metric-plural'),
                }),
                isProtected: Boolean(isAdminUser),
                key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.SEARCH_SETTINGS}.${GlobalSettingOptions.METRICS}`,
                ...getEntitySettingIcon(EntityType.METRIC),
              },
              {
                label: t('label.search-index-plural'),
                description: t('message.search-settings-for-entity', {
                  entity: t('label.search-index-plural'),
                }),
                isProtected: Boolean(isAdminUser),
                key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.SEARCH_SETTINGS}.${GlobalSettingOptions.SEARCH_INDEXES}`,
                ...getEntitySettingIcon(EntityType.SEARCH_INDEX),
              },
              {
                label: t('label.directory-plural'),
                description: t('message.search-settings-for-entity', {
                  entity: t('label.directory-plural'),
                }),
                isProtected: Boolean(isAdminUser),
                key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.SEARCH_SETTINGS}.${GlobalSettingOptions.DIRECTORIES}`,
                ...getEntitySettingIcon(EntityType.DIRECTORY),
              },
              {
                label: t('label.file-plural'),
                description: t('message.search-settings-for-entity', {
                  entity: t('label.file-plural'),
                }),
                isProtected: Boolean(isAdminUser),
                key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.SEARCH_SETTINGS}.${GlobalSettingOptions.FILES}`,
                ...getEntitySettingIcon(EntityType.FILE),
              },
              {
                label: t('label.spreadsheet-plural'),
                description: t('message.search-settings-for-entity', {
                  entity: t('label.spreadsheet-plural'),
                }),
                isProtected: Boolean(isAdminUser),
                key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.SEARCH_SETTINGS}.${GlobalSettingOptions.SPREADSHEETS}`,
                ...getEntitySettingIcon(EntityType.SPREADSHEET),
              },
              {
                label: t('label.worksheet-plural'),
                description: t('message.search-settings-for-entity', {
                  entity: t('label.worksheet-plural'),
                }),
                isProtected: Boolean(isAdminUser),
                key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.SEARCH_SETTINGS}.${GlobalSettingOptions.WORKSHEETS}`,
                ...getEntitySettingIcon(EntityType.WORKSHEET),
              },
              {
                label: t('label.column-plural'),
                description: t('message.search-settings-for-entity', {
                  entity: t('label.column-plural'),
                }),
                isProtected: Boolean(isAdminUser),
                key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.SEARCH_SETTINGS}.${GlobalSettingOptions.COLUMN}`,
                ...getEntitySettingIcon(EntityType.TABLE_COLUMN),
              },
              ...AI_REGISTRY_ASSETS.map(
                ({ entityType, labelKey, settingsPath }) => ({
                  label: t(`${labelKey}-plural`),
                  description: t('message.search-settings-for-entity', {
                    entity: t(labelKey),
                  }),
                  isProtected: Boolean(isAdminUser),
                  key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.SEARCH_SETTINGS}.${settingsPath}`,
                  ...getEntitySettingIcon(entityType),
                })
              ),
            ].sort((a, b) => a.label.localeCompare(b.label)),
          },
          {
            label: t('label.lineage'),
            description: t(
              'message.page-sub-header-for-lineage-config-setting'
            ),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.LINEAGE_CONFIG}`,
            icon: PlatformLineage,
          },
          {
            label: t('label.brand-name-url'),
            description: t('message.om-url-configuration-message'),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.OM_URL_CONFIG}`,
            icon: BrandUrl,
          },
          {
            label: t('label.data-asset-rules'),
            description: t('message.data-asset-rules-message'),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.DATA_ASSET_RULES}`,
            icon: DataAssetRules,
            isBeta: true,
          },
          {
            label: t('label.learning-resources'),
            description: t('message.learning-resources-management-description'),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.LEARNING_RESOURCES}`,
            icon: LearningResources,
          },
          {
            label: t('label.default-app-mode'),
            description: t('message.default-app-mode-description'),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.APP_MODE}`,
            icon: DefaultAppMode,
          },
          {
            label: t('label.glossary'),
            description: t('message.glossary-tag-propagation-description'),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.GLOSSARY}`,
            icon: GlossaryTerm,
          },
          {
            label: t('label.metric-plural'),
            description: t('message.metric-settings-description'),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.METRICS}`,
            icon: Metric,
          },
          {
            label: t('label.default-time-format'),
            description: t('message.default-time-format-description'),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.TIME_FORMAT}`,
            icon: DefaultTime,
          },
        ],
      },
      {
        category: t('label.custom-property-plural'),
        key: GlobalSettingsMenuCategory.CUSTOM_PROPERTIES,
        icon: Customize,
        description: t('message.custom-properties-description'),
        items: [
          {
            label: t('label.api-collection-plural'),
            description: t('message.define-custom-property-for-entity', {
              entity: t('label.api-collection'),
            }),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.CUSTOM_PROPERTIES}.${GlobalSettingOptions.API_COLLECTIONS}`,
            ...getEntitySettingIcon(EntityType.API_COLLECTION),
          },
          {
            label: t('label.api-endpoint-plural'),
            description: t('message.define-custom-property-for-entity', {
              entity: t('label.api-endpoint'),
            }),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.CUSTOM_PROPERTIES}.${GlobalSettingOptions.API_ENDPOINTS}`,
            ...getEntitySettingIcon(EntityType.API_ENDPOINT),
          },
          {
            label: t('label.data-product-plural'),
            description: t('message.define-custom-property-for-entity', {
              entity: t('label.data-product'),
            }),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.CUSTOM_PROPERTIES}.${GlobalSettingOptions.DATA_PRODUCT}`,
            ...getEntitySettingIcon(EntityType.DATA_PRODUCT),
          },
          {
            label: t('label.dashboard-data-model-plural'),
            description: t('message.define-custom-property-for-entity', {
              entity: t('label.dashboard-data-model-plural'),
            }),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.CUSTOM_PROPERTIES}.${GlobalSettingOptions.DASHBOARD_DATA_MODEL}`,
            ...getEntitySettingIcon(EntityType.DASHBOARD_DATA_MODEL),
          },
          {
            label: t('label.database-plural'),
            description: t('message.define-custom-property-for-entity', {
              entity: t('label.database'),
            }),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.CUSTOM_PROPERTIES}.${GlobalSettingOptions.DATABASES}`,
            ...getEntitySettingIcon(EntityType.DATABASE),
          },
          {
            label: t('label.database-schema-plural'),
            description: t('message.define-custom-property-for-entity', {
              entity: t('label.database-schema'),
            }),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.CUSTOM_PROPERTIES}.${GlobalSettingOptions.DATABASE_SCHEMA}`,
            ...getEntitySettingIcon(EntityType.DATABASE_SCHEMA),
          },
          {
            label: t('label.metric-plural'),
            description: t('message.define-custom-property-for-entity', {
              entity: t('label.metric'),
            }),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.CUSTOM_PROPERTIES}.${GlobalSettingOptions.METRICS}`,
            ...getEntitySettingIcon(EntityType.METRIC),
          },
          {
            label: t('label.table-plural'),
            description: t('message.define-custom-property-for-entity', {
              entity: t('label.table-plural'),
            }),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.CUSTOM_PROPERTIES}.${GlobalSettingOptions.TABLES}`,
            ...getEntitySettingIcon(EntityType.TABLE),
          },
          {
            label: t('label.stored-procedure-plural'),
            description: t('message.define-custom-property-for-entity', {
              entity: t('label.stored-procedure-plural'),
            }),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.CUSTOM_PROPERTIES}.${GlobalSettingOptions.STORED_PROCEDURES}`,
            ...getEntitySettingIcon(EntityType.STORED_PROCEDURE),
          },
          {
            label: t('label.dashboard-plural'),
            description: t('message.define-custom-property-for-entity', {
              entity: t('label.dashboard-plural'),
            }),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.CUSTOM_PROPERTIES}.${GlobalSettingOptions.DASHBOARDS}`,
            ...getEntitySettingIcon(EntityType.DASHBOARD),
          },
          {
            label: t('label.pipeline-plural'),
            description: t('message.define-custom-property-for-entity', {
              entity: t('label.pipeline-plural'),
            }),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.CUSTOM_PROPERTIES}.${GlobalSettingOptions.PIPELINES}`,
            ...getEntitySettingIcon(EntityType.PIPELINE),
          },
          {
            label: t('label.topic-plural'),
            description: t('message.define-custom-property-for-entity', {
              entity: t('label.topic-plural'),
            }),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.CUSTOM_PROPERTIES}.${GlobalSettingOptions.TOPICS}`,
            ...getEntitySettingIcon(EntityType.TOPIC),
          },
          {
            label: t('label.container-plural'),
            description: t('message.define-custom-property-for-entity', {
              entity: t('label.container-plural'),
            }),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.CUSTOM_PROPERTIES}.${GlobalSettingOptions.CONTAINERS}`,
            ...getEntitySettingIcon(EntityType.CONTAINER),
          },
          {
            label: t('label.ml-model-plural'),
            description: t('message.define-custom-property-for-entity', {
              entity: t('label.ml-model-plural'),
            }),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.CUSTOM_PROPERTIES}.${GlobalSettingOptions.MLMODELS}`,
            ...getEntitySettingIcon(EntityType.MLMODEL),
          },
          {
            label: t('label.search-index-plural'),
            description: t('message.define-custom-property-for-entity', {
              entity: t('label.search-index-plural'),
            }),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.CUSTOM_PROPERTIES}.${GlobalSettingOptions.SEARCH_INDEXES}`,
            ...getEntitySettingIcon(EntityType.SEARCH_INDEX),
          },
          {
            label: t('label.column-plural'),
            description: t('message.define-custom-property-for-column'),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.CUSTOM_PROPERTIES}.${GlobalSettingOptions.COLUMN}`,
            ...getEntitySettingIcon(EntityType.TABLE_COLUMN),
          },
          {
            label: t('label.schema-field-plural'),
            description: t('message.define-custom-property-for-entity', {
              entity: t('label.schema-field-plural'),
            }),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.CUSTOM_PROPERTIES}.${GlobalSettingOptions.TOPIC_FIELDS}`,
            ...getEntitySettingIcon(EntityType.TOPIC_FIELD),
          },
          {
            label: t('label.glossary-term-plural'),
            description: t('message.define-custom-property-for-entity', {
              entity: t('label.glossary-term'),
            }),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.CUSTOM_PROPERTIES}.${GlobalSettingOptions.GLOSSARY_TERM}`,
            ...getEntitySettingIcon(EntityType.GLOSSARY_TERM),
          },
          {
            label: t('label.domain-plural'),
            description: t('message.define-custom-property-for-entity', {
              entity: t('label.domain'),
            }),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.CUSTOM_PROPERTIES}.${GlobalSettingOptions.DOMAINS}`,
            ...getEntitySettingIcon(EntityType.DOMAIN),
          },
          {
            label: t('label.chart-plural'),
            description: t('message.define-custom-property-for-entity', {
              entity: t('label.chart-plural'),
            }),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.CUSTOM_PROPERTIES}.${GlobalSettingOptions.CHARTS}`,
            ...getEntitySettingIcon(EntityType.CHART),
          },
          {
            label: t('label.directory-plural'),
            description: t('message.define-custom-property-for-entity', {
              entity: t('label.directory-plural'),
            }),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.CUSTOM_PROPERTIES}.${GlobalSettingOptions.DIRECTORIES}`,
            ...getEntitySettingIcon(EntityType.DIRECTORY),
          },
          {
            label: t('label.file-plural'),
            description: t('message.define-custom-property-for-entity', {
              entity: t('label.file-plural'),
            }),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.CUSTOM_PROPERTIES}.${GlobalSettingOptions.FILES}`,
            ...getEntitySettingIcon(EntityType.FILE),
          },
          {
            label: t('label.spreadsheet-plural'),
            description: t('message.define-custom-property-for-entity', {
              entity: t('label.spreadsheet-plural'),
            }),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.CUSTOM_PROPERTIES}.${GlobalSettingOptions.SPREADSHEETS}`,
            ...getEntitySettingIcon(EntityType.SPREADSHEET),
          },
          {
            label: t('label.worksheet-plural'),
            description: t('message.define-custom-property-for-entity', {
              entity: t('label.worksheet-plural'),
            }),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.CUSTOM_PROPERTIES}.${GlobalSettingOptions.WORKSHEETS}`,
            ...getEntitySettingIcon(EntityType.WORKSHEET),
          },
          {
            label: t('label.article-plural'),
            description: t('message.define-custom-property-for-entity', {
              entity: t('label.article-plural'),
            }),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.CUSTOM_PROPERTIES}.${GlobalSettingOptions.ARTICLES}`,
            icon: File06,
            iconClassName:
              'tw:bg-utility-success-50 tw:text-utility-success-700',
          },
          {
            label: t('label.team-plural'),
            description: t('message.define-custom-property-for-entity', {
              entity: t('label.team-plural'),
            }),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.CUSTOM_PROPERTIES}.${GlobalSettingOptions.TEAMS}`,
            ...getEntitySettingIcon(EntityType.TEAM),
          },
          {
            label: t('label.user-plural'),
            description: t('message.define-custom-property-for-entity', {
              entity: t('label.user-plural'),
            }),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.CUSTOM_PROPERTIES}.${GlobalSettingOptions.USERS}`,
            ...getEntitySettingIcon(EntityType.USER),
          },
        ].sort((a, b) => a.label.localeCompare(b.label)),
      },
      {
        category: t('label.bot-plural'),
        description: t('message.page-sub-header-for-bots'),
        isProtected: Boolean(isAdminUser),
        key: GlobalSettingOptions.BOTS,
        icon: Bot,
      },
      {
        category: t('label.persona-plural'),
        description: t('message.page-sub-header-for-persona'),
        isProtected: Boolean(isAdminUser),
        key: GlobalSettingOptions.PERSONA,
        icon: Persona,
      },
      {
        category: t('label.sso'),
        isProtected: Boolean(isAdminUser),
        key: GlobalSettingOptions.SSO,
        icon: SingleSignOn,
        description: t('message.sso-configuration-directly-from-the-ui'),
      },
      {
        category: t('label.governance'),
        key: GlobalSettingsMenuCategory.GOVERNANCE,
        icon: Policy,
        description: t('message.governance-settings-description'),
        items: [
          {
            label: t('label.glossary-term-relation-plural'),
            description: t(
              'message.glossary-term-relation-settings-description'
            ),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.GOVERNANCE}.${GlobalSettingOptions.GLOSSARY_TERM_RELATIONS}`,
            icon: KnowledgePanels,
          },
          {
            label: t('label.workflow-plural'),
            description: t(
              'message.governance-workflow-definitions-description'
            ),
            isProtected:
              Boolean(isAdminUser) ||
              userPermissions.hasViewPermissions(
                ResourceEntity.WORKFLOW_DEFINITION,
                permissions
              ),
            key: `${GlobalSettingsMenuCategory.GOVERNANCE}.${GlobalSettingOptions.WORKFLOW_DEFINITIONS}`,
            icon: Workflow,
          },
          {
            label: t('label.intake-form-plural'),
            description: t('message.intake-form-plural-description'),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.GOVERNANCE}.${GlobalSettingOptions.INTAKE_FORMS}`,
            icon: IntakeForms,
          },
          // TODO: Re-enable Task Forms once the feature is ready
          // {
          //   label: 'Task Forms',
          //   description:
          //     'Manage the payload schemas and UI schemas used to create tasks.',
          //   isProtected: Boolean(isAdminUser),
          //   key: `${GlobalSettingsMenuCategory.GOVERNANCE}.${GlobalSettingOptions.TASK_FORMS}`,
          //   icon: GovernanceIcon,
          // },
        ],
      },
    ];
  }
}

const globalSettingsClassBase = new GlobalSettingsClassBase();

export default globalSettingsClassBase;

export { GlobalSettingsClassBase };
