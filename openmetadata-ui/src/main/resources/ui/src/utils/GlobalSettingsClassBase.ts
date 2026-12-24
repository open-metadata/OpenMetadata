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
  AnnouncementColored,
  DefaultAppMode,
  DefaultTime,
  File06,
  GlossaryTerm,
} from '@openmetadata/ui-core-components/icons';
import { ReactComponent as AdminIcon } from '../assets/svg/admin-colored.svg';
import { ReactComponent as APICollectionIcon } from '../assets/svg/api-collection-colored.svg';
import { ReactComponent as APIEndpointIcon } from '../assets/svg/api-endpoints-colored.svg';
import { ReactComponent as IconAPI } from '../assets/svg/apis-colored.svg';
import { ReactComponent as ApplicationIcon } from '../assets/svg/application-colored.svg';
import { ReactComponent as BotIcon } from '../assets/svg/bot-colored.svg';
import { ReactComponent as ChartIcon } from '../assets/svg/chart-colored.svg';
import { ReactComponent as ColumnIcon } from '../assets/svg/column-colored.svg';
import { ReactComponent as DashboardIcon } from '../assets/svg/dashboard-colored-new.svg';
import { ReactComponent as DashboardDataModelIcon } from '../assets/svg/dashboard-data-models-colored.svg';
import { ReactComponent as DataAssetRulesIcon } from '../assets/svg/data-asset-rules.svg';
import { ReactComponent as DataAssetsIcon } from '../assets/svg/data-assets-colored-new.svg';
import { ReactComponent as DataProductIcon } from '../assets/svg/data-product-colored.svg';
import { ReactComponent as DatabaseIcon } from '../assets/svg/database-colored-new.svg';
import { ReactComponent as SchemaIcon } from '../assets/svg/database-schema-colored.svg';
import { ReactComponent as DirectoryIcon } from '../assets/svg/directory-colored-new.svg';
import { ReactComponent as DomainIcon } from '../assets/svg/domain-colored.svg';
import { ReactComponent as DriveServiceIcon } from '../assets/svg/drive-service-colored-new.svg';
import { ReactComponent as EmailIcon } from '../assets/svg/email-colored.svg';
import { ReactComponent as FileIcon } from '../assets/svg/file-colored-new.svg';
import { ReactComponent as GlossaryIcon } from '../assets/svg/glossary-term-colored-new.svg';
import { ReactComponent as HealthIcon } from '../assets/svg/health-check.svg';
import { ReactComponent as LearningIcon } from '../assets/svg/learning-colored.svg';
import { ReactComponent as LineageIcon } from '../assets/svg/lineage-colored.svg';
import { ReactComponent as LoginIcon } from '../assets/svg/login-colored.svg';
import { ReactComponent as MessagingIcon } from '../assets/svg/messaging-colored-new.svg';
import { ReactComponent as MetadataIcon } from '../assets/svg/metadata-colored-new.svg';
import { ReactComponent as MetricIcon } from '../assets/svg/metric-colored-new.svg';
import { ReactComponent as MlModelIcon } from '../assets/svg/ml-models-colored-new.svg';
import { ReactComponent as NotificationAlertIcon } from '../assets/svg/notification-alert-colored-new.svg';
import { ReactComponent as PersonasIcon } from '../assets/svg/persona-colored.svg';
import { ReactComponent as PipelineIcon } from '../assets/svg/pipelines-colored-new.svg';
import { ReactComponent as PoliciesIcon } from '../assets/svg/policies-colored-new.svg';
import { ReactComponent as OpenMetadataIcon } from '../assets/svg/preferences-omd.svg';
import { ReactComponent as ProfilerConfigIcon } from '../assets/svg/profiler-configuration-colored.svg';
import { ReactComponent as QueryIcon } from '../assets/svg/query-colored-new.svg';
import { ReactComponent as RolesIcon } from '../assets/svg/roles-colored-new.svg';
import { ReactComponent as SearchIconV1 } from '../assets/svg/search-colored-new.svg';
import { ReactComponent as SearchIndexIcon } from '../assets/svg/search-index-colored-new.svg';
import { ReactComponent as AccessControlIcon } from '../assets/svg/setting-access-control.svg';
import { ReactComponent as CustomProperties } from '../assets/svg/setting-custom-properties.svg';
import { ReactComponent as DataObservability } from '../assets/svg/setting-data-observability.svg';
import { ReactComponent as ManagementIcon } from '../assets/svg/setting-management.svg';
import { ReactComponent as NotificationsIcon } from '../assets/svg/setting-notification.svg';
import { ReactComponent as ServiceIcon } from '../assets/svg/setting-services-omd.svg';
import { ReactComponent as SSOIcon } from '../assets/svg/settings-sso.svg';
import { ReactComponent as SpreadsheetIcon } from '../assets/svg/spreadsheet-colored-new.svg';
import { ReactComponent as StorageIcon } from '../assets/svg/storage-colored-new.svg';
import { ReactComponent as StoredProcedureIcon } from '../assets/svg/stored-procedures-colored-new.svg';
import { ReactComponent as TableIcon } from '../assets/svg/table-colored-new.svg';
import { ReactComponent as TagIcon } from '../assets/svg/tags-colored.svg';
import { ReactComponent as TeamsIcon } from '../assets/svg/teams-colored.svg';
import { ReactComponent as AppearanceIcon } from '../assets/svg/theme-colored-new.svg';
import { ReactComponent as LinkIcon } from '../assets/svg/url-link-colored.svg';
import { ReactComponent as UsersIcon } from '../assets/svg/user-colored.svg';
import { ReactComponent as WorksheetIcon } from '../assets/svg/worksheet-colored-new.svg';
import type { SettingMenuItem } from './GlobalSettingsUtils';

import { ReactComponent as GovernanceIcon } from '../assets/svg/governance.svg';
import { ReactComponent as WorkflowsSettingsIcon } from '../assets/svg/ic-workflow-settings.svg';
import { ReactComponent as PreferencesSearchIcon } from '../assets/svg/preferences-search.svg';
import {
  GlobalSettingOptions,
  GlobalSettingsMenuCategory,
} from '../constants/GlobalSettings.constants';
import { UIPermission } from '../context/PermissionProvider/PermissionProvider.interface';
import { ResourceEntity } from '../enums/permissions.enum';
import { Operation } from '../generated/entity/policies/accessControl/resourcePermission';
import { AuthProvider } from '../generated/settings/settings';
import { checkPermission, userPermissions } from '../utils/PermissionsUtils';
import { isLoginConfigurationApplicable } from './AuthProvider.util';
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

  public getServiceIcon() {
    return ServiceIcon;
  }

  public getPreferenceIcon() {
    return OpenMetadataIcon;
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
            icon: IconAPI,
          },
          {
            label: t('label.database-plural'),
            description: t('message.page-sub-header-for-databases'),
            isProtected: userPermissions.hasViewPermissions(
              ResourceEntity.DATABASE_SERVICE,
              permissions
            ),
            key: `${GlobalSettingsMenuCategory.SERVICES}.${GlobalSettingOptions.DATABASES}`,
            icon: DatabaseIcon,
          },
          {
            label: t('label.messaging'),
            description: t('message.page-sub-header-for-messagings'),
            isProtected: userPermissions.hasViewPermissions(
              ResourceEntity.MESSAGING_SERVICE,
              permissions
            ),
            key: `${GlobalSettingsMenuCategory.SERVICES}.${GlobalSettingOptions.MESSAGING}`,
            icon: MessagingIcon,
          },
          {
            label: t('label.dashboard-plural'),
            description: t('message.page-sub-header-for-dashboards'),
            isProtected: userPermissions.hasViewPermissions(
              ResourceEntity.DASHBOARD_SERVICE,
              permissions
            ),
            key: `${GlobalSettingsMenuCategory.SERVICES}.${GlobalSettingOptions.DASHBOARDS}`,
            icon: DashboardIcon,
          },
          {
            label: t('label.pipeline-plural'),
            description: t('message.page-sub-header-for-pipelines'),
            isProtected: userPermissions.hasViewPermissions(
              ResourceEntity.PIPELINE_SERVICE,
              permissions
            ),
            key: `${GlobalSettingsMenuCategory.SERVICES}.${GlobalSettingOptions.PIPELINES}`,
            icon: PipelineIcon,
          },
          {
            label: t('label.ml-model-plural'),
            description: t('message.page-sub-header-for-ml-models'),
            isProtected: userPermissions.hasViewPermissions(
              ResourceEntity.ML_MODEL_SERVICE,
              permissions
            ),
            key: `${GlobalSettingsMenuCategory.SERVICES}.${GlobalSettingOptions.MLMODELS}`,
            icon: MlModelIcon,
          },
          {
            label: t('label.storage'),
            description: t('message.page-sub-header-for-storages'),
            isProtected: userPermissions.hasViewPermissions(
              ResourceEntity.STORAGE_SERVICE,
              permissions
            ),
            key: `${GlobalSettingsMenuCategory.SERVICES}.${GlobalSettingOptions.STORAGES}`,
            icon: StorageIcon,
          },
          {
            label: t('label.search-engine-plural'),
            description: t('message.page-sub-header-for-search'),
            isProtected: userPermissions.hasViewPermissions(
              ResourceEntity.SEARCH_SERVICE,
              permissions
            ),
            key: `${GlobalSettingsMenuCategory.SERVICES}.${GlobalSettingOptions.SEARCH}`,
            icon: SearchIconV1,
          },
          {
            label: t('label.catalog-plural'),
            description: t('message.page-sub-header-for-metadata'),
            isProtected: userPermissions.hasViewPermissions(
              ResourceEntity.METADATA_SERVICE,
              permissions
            ),
            key: `${GlobalSettingsMenuCategory.SERVICES}.${GlobalSettingOptions.METADATA}`,
            icon: MetadataIcon,
          },
          {
            label: t('label.drive-plural'),
            description: t('message.page-sub-header-for-drive'),
            isProtected: userPermissions.hasViewPermissions(
              ResourceEntity.DRIVE_SERVICE,
              permissions
            ),
            key: `${GlobalSettingsMenuCategory.SERVICES}.${GlobalSettingOptions.DRIVES}`,
            icon: DriveServiceIcon,
          },
          {
            label: t('label.data-observability'),
            description: t('message.page-sub-header-for-data-observability'),
            isProtected: true,
            key: `${GlobalSettingsMenuCategory.SERVICES}.${GlobalSettingOptions.DATA_OBSERVABILITY}`,
            icon: DataObservability,
          },
        ],
      },
      {
        category: t('label.application-plural'),
        isProtected: Boolean(isAdminUser),
        key: GlobalSettingOptions.APPLICATIONS,
        icon: ApplicationIcon,
        description: t('message.application-to-improve-data'),
      },
      {
        category: t('label.notification-plural'),
        key: GlobalSettingsMenuCategory.NOTIFICATIONS,
        icon: NotificationsIcon,
        description: t('message.notification-description'),
        isProtected: userPermissions.hasViewPermissions(
          ResourceEntity.EVENT_SUBSCRIPTION,
          permissions
        ),
        items: [
          {
            category: t('label.alert-plural'),
            key: `${GlobalSettingsMenuCategory.NOTIFICATIONS}.${GlobalSettingOptions.ALERTS}`,
            icon: NotificationAlertIcon,
            description: t('message.notification-description'),
            isProtected: userPermissions.hasViewPermissions(
              ResourceEntity.EVENT_SUBSCRIPTION,
              permissions
            ),
          },
          {
            category: t('label.announcement-plural'),
            key: `${GlobalSettingsMenuCategory.NOTIFICATIONS}.${GlobalSettingOptions.ANNOUNCEMENTS}`,
            icon: AnnouncementColored,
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
        icon: ManagementIcon,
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
            icon: TeamsIcon,
          },
          {
            label: t('label.user-plural'),
            description: t('message.page-sub-header-for-users'),
            isProtected: userPermissions.hasViewPermissions(
              ResourceEntity.USER,
              permissions
            ),
            key: `${GlobalSettingsMenuCategory.MEMBERS}.${GlobalSettingOptions.USERS}`,
            icon: UsersIcon,
          },
          {
            label: t('label.admin-plural'),
            description: t('message.page-sub-header-for-admins'),
            isProtected: userPermissions.hasViewPermissions(
              ResourceEntity.USER,
              permissions
            ),
            key: `${GlobalSettingsMenuCategory.MEMBERS}.${GlobalSettingOptions.ADMINS}`,
            icon: AdminIcon,
          },
          {
            label: t('label.online-user-plural'),
            description: t('message.page-sub-header-for-online-users'),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.MEMBERS}.${GlobalSettingOptions.ONLINE_USERS}`,
            icon: UsersIcon,
          },
        ],
      },
      {
        category: t('label.access-control'),
        key: GlobalSettingsMenuCategory.ACCESS,
        icon: AccessControlIcon,
        description: t('message.access-control-description'),
        items: [
          {
            label: t('label.role-plural'),
            description: t('message.page-sub-header-for-roles'),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.ACCESS}.${GlobalSettingOptions.ROLES}`,
            icon: RolesIcon,
          },
          {
            label: t('label.policy-plural'),
            description: t('message.page-sub-header-for-policies'),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.ACCESS}.${GlobalSettingOptions.POLICIES}`,
            icon: PoliciesIcon,
          },
          {
            label: t('label.permission-debugger'),
            description: t('message.page-sub-header-for-permission-debugger'),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.ACCESS}.${GlobalSettingOptions.PERMISSION_DEBUGGER}`,
            icon: AccessControlIcon,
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
            icon: ManagementIcon,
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
            icon: AppearanceIcon,
          },
          {
            label: t('label.email'),
            description: t('message.email-configuration-message'),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.EMAIL}`,
            icon: EmailIcon,
          },
          {
            label: t('label.login-configuration'),
            description: t('message.page-sub-header-for-login-configuration'),
            isProtected: Boolean(isAdminUser) && isLoginConfigVisible,
            key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.LOGIN_CONFIGURATION}`,
            icon: LoginIcon,
          },
          {
            label: t('label.health-check'),
            description: t(
              'message.page-sub-header-for-om-health-configuration'
            ),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.OM_HEALTH}`,
            icon: HealthIcon,
          },
          {
            label: t('label.profiler-configuration'),
            description: t(
              'message.page-sub-header-for-profiler-configuration'
            ),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.PROFILER_CONFIGURATION}`,
            icon: ProfilerConfigIcon,
          },
          {
            label: t('label.data-quality'),
            description: t('message.page-sub-header-for-data-quality-settings'),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.DATA_QUALITY}`,
            icon: ProfilerConfigIcon,
          },
          {
            label: t('label.search'),
            description: t('message.page-sub-header-for-search-setting'),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.SEARCH_SETTINGS}`,
            icon: PreferencesSearchIcon,
            items: [
              {
                label: t('label.table-plural'),
                description: t('message.search-settings-for-entity', {
                  entity: t('label.table-plural'),
                }),
                isProtected: Boolean(isAdminUser),
                key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.SEARCH_SETTINGS}.${GlobalSettingOptions.TABLES}`,
                icon: TableIcon,
              },
              {
                label: t('label.dashboard-plural'),
                description: t('message.search-settings-for-entity', {
                  entity: t('label.dashboard-plural'),
                }),
                isProtected: Boolean(isAdminUser),
                key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.SEARCH_SETTINGS}.${GlobalSettingOptions.DASHBOARDS}`,
                icon: DashboardIcon,
              },
              {
                label: t('label.pipeline-plural'),
                description: t('message.search-settings-for-entity', {
                  entity: t('label.pipeline-plural'),
                }),
                isProtected: Boolean(isAdminUser),
                key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.SEARCH_SETTINGS}.${GlobalSettingOptions.PIPELINES}`,
                icon: PipelineIcon,
              },
              {
                label: t('label.topic-plural'),
                description: t('message.search-settings-for-entity', {
                  entity: t('label.topic-plural'),
                }),
                isProtected: Boolean(isAdminUser),
                key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.SEARCH_SETTINGS}.${GlobalSettingOptions.TOPICS}`,
                icon: MessagingIcon,
              },
              {
                label: t('label.glossary-term'),
                description: t('message.search-settings-for-entity', {
                  entity: t('label.glossary-term'),
                }),
                isProtected: Boolean(isAdminUser),
                key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.SEARCH_SETTINGS}.${GlobalSettingOptions.GLOSSARY_TERM}`,
                icon: GlossaryIcon,
              },
              {
                label: t('label.api-endpoint'),
                description: t('message.search-settings-for-entity', {
                  entity: t('label.api-endpoint'),
                }),
                isProtected: Boolean(isAdminUser),
                key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.SEARCH_SETTINGS}.${GlobalSettingOptions.API_ENDPOINTS}`,
                icon: APIEndpointIcon,
              },
              {
                label: t('label.dashboard-data-model-plural'),
                description: t('message.search-settings-for-entity', {
                  entity: t('label.dashboard-data-model-plural'),
                }),
                isProtected: Boolean(isAdminUser),
                key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.SEARCH_SETTINGS}.${GlobalSettingOptions.DASHBOARD_DATA_MODEL}`,
                icon: DashboardDataModelIcon,
              },
              {
                label: t('label.stored-procedure-plural'),
                description: t('message.search-settings-for-entity', {
                  entity: t('label.stored-procedure-plural'),
                }),
                isProtected: Boolean(isAdminUser),
                key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.SEARCH_SETTINGS}.${GlobalSettingOptions.STORED_PROCEDURES}`,
                icon: StoredProcedureIcon,
              },
              {
                label: t('label.container-plural'),
                description: t('message.search-settings-for-entity', {
                  entity: t('label.container-plural'),
                }),
                isProtected: Boolean(isAdminUser),
                key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.SEARCH_SETTINGS}.${GlobalSettingOptions.CONTAINERS}`,
                icon: StorageIcon,
              },
              {
                label: t('label.ml-model-plural'),
                description: t('message.search-settings-for-entity', {
                  entity: t('label.ml-model-plural'),
                }),
                isProtected: Boolean(isAdminUser),
                key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.SEARCH_SETTINGS}.${GlobalSettingOptions.MLMODELS}`,
                icon: MlModelIcon,
              },
              {
                label: t('label.data-product-plural'),
                description: t('message.search-settings-for-entity', {
                  entity: t('label.data-product-plural'),
                }),
                isProtected: Boolean(isAdminUser),
                key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.SEARCH_SETTINGS}.${GlobalSettingOptions.DATA_PRODUCT}`,
                icon: DataAssetsIcon,
              },
              {
                label: t('label.query'),
                description: t('message.search-settings-for-entity', {
                  entity: t('label.query'),
                }),
                isProtected: Boolean(isAdminUser),
                key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.SEARCH_SETTINGS}.${GlobalSettingOptions.QUERY}`,
                icon: QueryIcon,
              },
              {
                label: t('label.tag-plural'),
                description: t('message.search-settings-for-entity', {
                  entity: t('label.tag-plural'),
                }),
                isProtected: Boolean(isAdminUser),
                key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.SEARCH_SETTINGS}.${GlobalSettingOptions.TAGS}`,
                icon: TagIcon,
              },
              {
                label: t('label.database-plural'),
                description: t('message.search-settings-for-entity', {
                  entity: t('label.database-plural'),
                }),
                isProtected: Boolean(isAdminUser),
                key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.SEARCH_SETTINGS}.${GlobalSettingOptions.DATABASES}`,
                icon: DatabaseIcon,
              },
              {
                label: t('label.database-schema'),
                description: t('message.search-settings-for-entity', {
                  entity: t('label.database-schema'),
                }),
                isProtected: Boolean(isAdminUser),
                key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.SEARCH_SETTINGS}.${GlobalSettingOptions.DATABASE_SCHEMA}`,
                icon: SchemaIcon,
              },
              {
                label: t('label.domain-plural'),
                description: t('message.search-settings-for-entity', {
                  entity: t('label.domain-plural'),
                }),
                isProtected: Boolean(isAdminUser),
                key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.SEARCH_SETTINGS}.${GlobalSettingOptions.DOMAINS}`,
                icon: DomainIcon,
              },
              {
                label: t('label.metric-plural'),
                description: t('message.search-settings-for-entity', {
                  entity: t('label.metric-plural'),
                }),
                isProtected: Boolean(isAdminUser),
                key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.SEARCH_SETTINGS}.${GlobalSettingOptions.METRICS}`,
                icon: MetricIcon,
              },
              {
                label: t('label.search-index-plural'),
                description: t('message.search-settings-for-entity', {
                  entity: t('label.search-index-plural'),
                }),
                isProtected: Boolean(isAdminUser),
                key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.SEARCH_SETTINGS}.${GlobalSettingOptions.SEARCH_INDEXES}`,
                icon: SearchIndexIcon,
              },
              {
                label: t('label.directory-plural'),
                description: t('message.search-settings-for-entity', {
                  entity: t('label.directory-plural'),
                }),
                isProtected: Boolean(isAdminUser),
                key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.SEARCH_SETTINGS}.${GlobalSettingOptions.DIRECTORIES}`,
                icon: DirectoryIcon,
              },
              {
                label: t('label.file-plural'),
                description: t('message.search-settings-for-entity', {
                  entity: t('label.file-plural'),
                }),
                isProtected: Boolean(isAdminUser),
                key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.SEARCH_SETTINGS}.${GlobalSettingOptions.FILES}`,
                icon: FileIcon,
              },
              {
                label: t('label.spreadsheet-plural'),
                description: t('message.search-settings-for-entity', {
                  entity: t('label.spreadsheet-plural'),
                }),
                isProtected: Boolean(isAdminUser),
                key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.SEARCH_SETTINGS}.${GlobalSettingOptions.SPREADSHEETS}`,
                icon: SpreadsheetIcon,
              },
              {
                label: t('label.worksheet-plural'),
                description: t('message.search-settings-for-entity', {
                  entity: t('label.worksheet-plural'),
                }),
                isProtected: Boolean(isAdminUser),
                key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.SEARCH_SETTINGS}.${GlobalSettingOptions.WORKSHEETS}`,
                icon: WorksheetIcon,
              },
              {
                label: t('label.column-plural'),
                description: t('message.search-settings-for-entity', {
                  entity: t('label.column-plural'),
                }),
                isProtected: Boolean(isAdminUser),
                key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.SEARCH_SETTINGS}.${GlobalSettingOptions.COLUMN}`,
                icon: ColumnIcon,
              },
            ].sort((a, b) => a.label.localeCompare(b.label)),
          },
          {
            label: t('label.lineage'),
            description: t(
              'message.page-sub-header-for-lineage-config-setting'
            ),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.LINEAGE_CONFIG}`,
            icon: LineageIcon,
          },
          {
            label: t('label.brand-name-url'),
            description: t('message.om-url-configuration-message'),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.OM_URL_CONFIG}`,
            icon: LinkIcon,
          },
          {
            label: t('label.data-asset-rules'),
            description: t('message.data-asset-rules-message'),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.DATA_ASSET_RULES}`,
            icon: DataAssetRulesIcon,
            isBeta: true,
          },
          {
            label: t('label.learning-resources'),
            description: t('message.learning-resources-management-description'),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.LEARNING_RESOURCES}`,
            icon: LearningIcon,
          },
          {
            label: t('label.default-app-mode'),
            description: t('message.default-app-mode-description'),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.APP_MODE}`,
            icon: DefaultAppMode,
            iconColor: 'blue',
          },
          {
            label: t('label.glossary'),
            description: t('message.glossary-tag-propagation-description'),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.GLOSSARY}`,
            icon: GlossaryTerm,
            iconColor: 'blue',
          },
          {
            label: t('label.default-time-format'),
            description: t('message.default-time-format-description'),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.PREFERENCES}.${GlobalSettingOptions.TIME_FORMAT}`,
            icon: DefaultTime,
            iconColor: 'blue',
          },
        ],
      },
      {
        category: t('label.custom-property-plural'),
        key: GlobalSettingsMenuCategory.CUSTOM_PROPERTIES,
        icon: CustomProperties,
        description: t('message.custom-properties-description'),
        items: [
          {
            label: t('label.api-collection-plural'),
            description: t('message.define-custom-property-for-entity', {
              entity: t('label.api-collection'),
            }),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.CUSTOM_PROPERTIES}.${GlobalSettingOptions.API_COLLECTIONS}`,
            icon: APICollectionIcon,
          },
          {
            label: t('label.api-endpoint-plural'),
            description: t('message.define-custom-property-for-entity', {
              entity: t('label.api-endpoint'),
            }),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.CUSTOM_PROPERTIES}.${GlobalSettingOptions.API_ENDPOINTS}`,
            icon: APIEndpointIcon,
          },
          {
            label: t('label.data-product-plural'),
            description: t('message.define-custom-property-for-entity', {
              entity: t('label.data-product'),
            }),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.CUSTOM_PROPERTIES}.${GlobalSettingOptions.DATA_PRODUCT}`,
            icon: DataProductIcon,
          },
          {
            label: t('label.dashboard-data-model-plural'),
            description: t('message.define-custom-property-for-entity', {
              entity: t('label.dashboard-data-model-plural'),
            }),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.CUSTOM_PROPERTIES}.${GlobalSettingOptions.DASHBOARD_DATA_MODEL}`,
            icon: DashboardDataModelIcon,
          },
          {
            label: t('label.database-plural'),
            description: t('message.define-custom-property-for-entity', {
              entity: t('label.database'),
            }),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.CUSTOM_PROPERTIES}.${GlobalSettingOptions.DATABASES}`,
            icon: DatabaseIcon,
          },
          {
            label: t('label.database-schema-plural'),
            description: t('message.define-custom-property-for-entity', {
              entity: t('label.database-schema'),
            }),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.CUSTOM_PROPERTIES}.${GlobalSettingOptions.DATABASE_SCHEMA}`,
            icon: SchemaIcon,
          },
          {
            label: t('label.metric-plural'),
            description: t('message.define-custom-property-for-entity', {
              entity: t('label.metric'),
            }),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.CUSTOM_PROPERTIES}.${GlobalSettingOptions.METRICS}`,
            icon: MetricIcon,
          },
          {
            label: t('label.table-plural'),
            description: t('message.define-custom-property-for-entity', {
              entity: t('label.table-plural'),
            }),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.CUSTOM_PROPERTIES}.${GlobalSettingOptions.TABLES}`,
            icon: TableIcon,
          },
          {
            label: t('label.stored-procedure-plural'),
            description: t('message.define-custom-property-for-entity', {
              entity: t('label.stored-procedure-plural'),
            }),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.CUSTOM_PROPERTIES}.${GlobalSettingOptions.STORED_PROCEDURES}`,
            icon: StoredProcedureIcon,
          },
          {
            label: t('label.dashboard-plural'),
            description: t('message.define-custom-property-for-entity', {
              entity: t('label.dashboard-plural'),
            }),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.CUSTOM_PROPERTIES}.${GlobalSettingOptions.DASHBOARDS}`,
            icon: DashboardIcon,
          },
          {
            label: t('label.pipeline-plural'),
            description: t('message.define-custom-property-for-entity', {
              entity: t('label.pipeline-plural'),
            }),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.CUSTOM_PROPERTIES}.${GlobalSettingOptions.PIPELINES}`,
            icon: PipelineIcon,
          },
          {
            label: t('label.topic-plural'),
            description: t('message.define-custom-property-for-entity', {
              entity: t('label.topic-plural'),
            }),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.CUSTOM_PROPERTIES}.${GlobalSettingOptions.TOPICS}`,
            icon: MessagingIcon,
          },
          {
            label: t('label.container-plural'),
            description: t('message.define-custom-property-for-entity', {
              entity: t('label.container-plural'),
            }),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.CUSTOM_PROPERTIES}.${GlobalSettingOptions.CONTAINERS}`,
            icon: StorageIcon,
          },
          {
            label: t('label.ml-model-plural'),
            description: t('message.define-custom-property-for-entity', {
              entity: t('label.ml-model-plural'),
            }),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.CUSTOM_PROPERTIES}.${GlobalSettingOptions.MLMODELS}`,
            icon: MlModelIcon,
          },
          {
            label: t('label.search-index-plural'),
            description: t('message.define-custom-property-for-entity', {
              entity: t('label.search-index-plural'),
            }),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.CUSTOM_PROPERTIES}.${GlobalSettingOptions.SEARCH_INDEXES}`,
            icon: SearchIndexIcon,
          },
          {
            label: t('label.column-plural'),
            description: t('message.define-custom-property-for-column'),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.CUSTOM_PROPERTIES}.${GlobalSettingOptions.COLUMN}`,
            icon: ColumnIcon,
          },
          {
            label: t('label.glossary-term-plural'),
            description: t('message.define-custom-property-for-entity', {
              entity: t('label.glossary-term'),
            }),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.CUSTOM_PROPERTIES}.${GlobalSettingOptions.GLOSSARY_TERM}`,
            icon: GlossaryIcon,
          },
          {
            label: t('label.domain-plural'),
            description: t('message.define-custom-property-for-entity', {
              entity: t('label.domain'),
            }),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.CUSTOM_PROPERTIES}.${GlobalSettingOptions.DOMAINS}`,
            icon: DomainIcon,
          },
          {
            label: t('label.chart-plural'),
            description: t('message.define-custom-property-for-entity', {
              entity: t('label.chart-plural'),
            }),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.CUSTOM_PROPERTIES}.${GlobalSettingOptions.CHARTS}`,
            icon: ChartIcon,
          },
          {
            label: t('label.directory-plural'),
            description: t('message.define-custom-property-for-entity', {
              entity: t('label.directory-plural'),
            }),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.CUSTOM_PROPERTIES}.${GlobalSettingOptions.DIRECTORIES}`,
            icon: DirectoryIcon,
          },
          {
            label: t('label.file-plural'),
            description: t('message.define-custom-property-for-entity', {
              entity: t('label.file-plural'),
            }),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.CUSTOM_PROPERTIES}.${GlobalSettingOptions.FILES}`,
            icon: FileIcon,
          },
          {
            label: t('label.spreadsheet-plural'),
            description: t('message.define-custom-property-for-entity', {
              entity: t('label.spreadsheet-plural'),
            }),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.CUSTOM_PROPERTIES}.${GlobalSettingOptions.SPREADSHEETS}`,
            icon: SpreadsheetIcon,
          },
          {
            label: t('label.worksheet-plural'),
            description: t('message.define-custom-property-for-entity', {
              entity: t('label.worksheet-plural'),
            }),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.CUSTOM_PROPERTIES}.${GlobalSettingOptions.WORKSHEETS}`,
            icon: WorksheetIcon,
          },
          {
            label: t('label.article-plural'),
            description: t('message.define-custom-property-for-entity', {
              entity: t('label.article-plural'),
            }),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.CUSTOM_PROPERTIES}.${GlobalSettingOptions.ARTICLES}`,
            icon: File06,
            iconColor: 'green' as const,
          },
          {
            label: t('label.team-plural'),
            description: t('message.define-custom-property-for-entity', {
              entity: t('label.team-plural'),
            }),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.CUSTOM_PROPERTIES}.${GlobalSettingOptions.TEAMS}`,
            icon: TeamsIcon,
          },
          {
            label: t('label.user-plural'),
            description: t('message.define-custom-property-for-entity', {
              entity: t('label.user-plural'),
            }),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.CUSTOM_PROPERTIES}.${GlobalSettingOptions.USERS}`,
            icon: UsersIcon,
          },
        ].sort((a, b) => a.label.localeCompare(b.label)),
      },
      {
        category: t('label.bot-plural'),
        description: t('message.page-sub-header-for-bots'),
        isProtected: Boolean(isAdminUser),
        key: GlobalSettingOptions.BOTS,
        icon: BotIcon,
      },
      {
        category: t('label.persona-plural'),
        description: t('message.page-sub-header-for-persona'),
        isProtected: Boolean(isAdminUser),
        key: GlobalSettingOptions.PERSONA,
        icon: PersonasIcon,
      },
      {
        category: t('label.sso'),
        isProtected: Boolean(isAdminUser),
        key: GlobalSettingOptions.SSO,
        icon: SSOIcon,
        description: t('message.sso-configuration-directly-from-the-ui'),
      },
      {
        category: t('label.governance'),
        key: GlobalSettingsMenuCategory.GOVERNANCE,
        icon: GovernanceIcon,
        description: t('message.governance-settings-description'),
        items: [
          {
            label: t('label.glossary-term-relation-plural'),
            description: t(
              'message.glossary-term-relation-settings-description'
            ),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.GOVERNANCE}.${GlobalSettingOptions.GLOSSARY_TERM_RELATIONS}`,
            icon: GlossaryIcon,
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
            icon: WorkflowsSettingsIcon,
          },
          {
            label: t('label.intake-form-plural'),
            description: t('message.intake-form-plural-description'),
            isProtected: Boolean(isAdminUser),
            key: `${GlobalSettingsMenuCategory.GOVERNANCE}.${GlobalSettingOptions.INTAKE_FORMS}`,
            icon: GovernanceIcon,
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
