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
  CheckCircle02,
  SuccessfulTests,
  XCircle,
} from '@openmetadata/ui-core-components/icons';
import { CSSProperties } from 'react';
import { Status } from '../generated/entity/applications/appRunRecord';
import i18n from '../utils/i18next/LocalUtil';
import {
  GlobalSettingOptions,
  GlobalSettingsMenuCategory,
} from './GlobalSettings.constants';

export const KNOWLEDGE_CENTER_CLASSIFICATION = 'KnowledgeCenter';
export const CREATE_PAGE_HASH = 'create';
export const SHORT_DELAY = 3000;
export const LONG_DELAY = 10000;

export const LITE_GRAY_COLOR = '#DBE0EB';
export const TEXT_BODY_COLOR = '#37352F';
export const TEXT_GREY_MUTED = '#757575';
export const SUCCESS_COLOR = '#008376';
export const DE_ACTIVE_COLOR = '#6B7280';
export const GRAPH_BACKGROUND_COLOR = '#E9EAEB';
export const GRAYED_OUT_COLOR = '#959595';
export const BORDER_COLOR = '#0000001a';
export const BLACK_COLOR = '#000000';
export const WHITE_COLOR = '#ffffff';
export const LIGHT_GREEN_COLOR = '#4CAF50';

export const DEFAULT_CHART_OPACITY = 1;
export const HOVER_CHART_OPACITY = 0.3;

export const LOGGED_IN_USER_STORAGE_KEY = 'loggedInUsers';
export const DOMAIN_STORAGE_KEY = 'om_domains';
export const DEFAULT_DOMAIN_VALUE = 'All Domains';
// Marks a request whose results must not be narrowed to the selected navbar domain; the
// domain-filter interceptor reads and removes it before the request is sent.
export const SKIP_DOMAIN_FILTER_HEADER = 'X-Skip-Domain-Filter';
export const DOMAIN_ONLY_ACCESS_ROLE = 'DomainOnlyAccessRole';
export const REFRESH_TOKEN_KEY = 'refreshToken';

export const USER_DATA_SIZE = 5;
export const INITIAL_PAGING_VALUE = 1;
// usePaging keeps these in the query string. A paging action sets the page in state first and in
// the URL in a later (transition) render, so a list that parses its filters from the query string
// must leave these out, or the URL catching up refetches with the filters alone.
export const PAGING_URL_PARAMS = [
  'currentPage',
  'pageSize',
  'cursorType',
  'cursorValue',
];
export const JSON_TAB_SIZE = 2;
export const KNOWLEDGE_LIST_LENGTH = 8;
export const PAGE_SIZE = 10;
export const PAGE_SIZE_BASE = 15;
export const PAGE_SIZE_MEDIUM = 25;
export const PAGE_SIZE_LARGE = 50;
// ADR:2026-10-13-ui-page-sizes-lists-15-25-50-grids-12-24-48
export const LIST_PAGE_SIZE_OPTIONS = [
  PAGE_SIZE_BASE,
  PAGE_SIZE_MEDIUM,
  PAGE_SIZE_LARGE,
];
export const GRID_PAGE_SIZE_BASE = 12;
export const GRID_PAGE_SIZE_OPTIONS = [GRID_PAGE_SIZE_BASE, 24, 48];
// Installed and marketplace apps are a small set, so their grids use one fixed
// large page with no size picker (ADR:2026-10-13-ui-page-sizes-lists-15-25-50-grids-12-24-48).
export const APPLICATIONS_PAGE_SIZE_OPTIONS = [48];
export const PAGE_SIZE_EXTRA_LARGE = 100;
export const AGGREGATE_PAGE_SIZE_LARGE = 1000;
export const ES_MAX_PAGE_SIZE = 10000;
export const API_RES_MAX_SIZE = 100000;
export const LIST_SIZE = 5;
export const TAG_LIST_SIZE = 3;
export const ADD_USER_CONTAINER_HEIGHT = 250;
export const MAX_NAME_LENGTH = 256;
export const EXPORT_ALL_ASSETS_LIMIT = 200000;
export const INGESTION_PROGRESS_START_VAL = 20;
export const INGESTION_PROGRESS_END_VAL = 80;
export const DEPLOYED_PROGRESS_VAL = 100;
export const DESCRIPTION_MAX_PREVIEW_CHARACTERS = 350;
// ADR:2026-12-08-description-previews-cut-at-fixed-character-limits-with-an-inline-toggle
export const ENTITY_DESCRIPTION_MAX_PREVIEW_CHARACTERS = 600;
export const SUMMARY_DESCRIPTION_MAX_PREVIEW_CHARACTERS = 120;
export const MAX_CHAR_LIMIT_ENTITY_SUMMARY = 130;
export const TEST_CASE_FEED_GRAPH_HEIGHT = 250;
export const ONE_MINUTE_IN_MILLISECOND = 60000;
export const TWO_MINUTE_IN_MILLISECOND = 120000;
export const ONE_HOUR_MS = 3600000; // 1 hour in milliseconds
export const SCROLL_TRIGGER_THRESHOLD = 200;
export const INITIAL_PAGING_STATE = {
  offset: 0,
  limit: PAGE_SIZE_BASE,
  total: 0,
};

export const LAST_VERSION_FETCH_TIME_KEY = 'versionFetchTime';
export const LOCALSTORAGE_RECENTLY_VIEWED = `recentlyViewedData`;
export const LOCALSTORAGE_RECENTLY_SEARCHED = `recentlySearchedData`;
export const VERSION = 'VERSION';
export const TERM_ADMIN = 'Admin';
export const TERM_USER = 'User';
export const DISABLED = 'disabled';

export const NO_DATA_PLACEHOLDER = '--';
export const PIPE_SYMBOL = '|';
export const NO_DATA = '-';
export const STAR_OMD_USER = 'STAR_OMD_USER';
export const AIRFLOW_HYBRID = 'Hybrid';
export const COLLATE_SAAS = 'CollateSaaS';
export const COLLATE_SAAS_RUNNER = 'Collate SaaS Runner';
export const RUNNER = 'ingestionRunner';

export const ERROR500 = i18n.t('message.something-went-wrong');

export const PLACEHOLDER_ROUTE_INGESTION_TYPE = ':ingestionType';
export const PLACEHOLDER_ROUTE_INGESTION_FQN = ':ingestionFQN';
export const PLACEHOLDER_ROUTE_SERVICE_CAT = ':serviceCategory';
export const PLACEHOLDER_ROUTE_TAB = ':tab';
export const PLACEHOLDER_ROUTE_SUB_TAB = ':subTab';
export const PLACEHOLDER_ROUTE_FQN = ':fqn';
export const PLACEHOLDER_ROUTE_ID = ':id';
export const PLACEHOLDER_ROUTE_VERSION = ':version';
export const PLACEHOLDER_ROUTE_ENTITY_TYPE = ':entityType';

export const PLACEHOLDER_ROUTE_QUERY_ID = ':queryId';
export const PLACEHOLDER_WEBHOOK_NAME = ':webhookName';
export const PLACEHOLDER_TASK_ID = ':taskId';
export const PLACEHOLDER_SETTING_CATEGORY = ':settingCategory';
export const PLACEHOLDER_USER_BOT = ':bot';
export const PLACEHOLDER_WEBHOOK_TYPE = ':webhookType';
export const PLACEHOLDER_RULE_NAME = ':ruleName';
export const PLACEHOLDER_ACTION = ':action';
export const PLACEHOLDER_ROUTE_DIMENSION_KEY = ':dimensionKey';

export const pagingObject = { after: '', before: '', total: 0 };

export const ES_UPDATE_DELAY = 500;

export const DESCRIPTION_LENGTH = 100;

export const CHART_WIDGET_DAYS_DURATION = 14;

export const LEGACY_INGESTIONS_TAB = 'ingestions';

export const ROUTES = {
  HOME: '/',
  CALLBACK: '/callback',
  SILENT_CALLBACK: '/silent-callback',
  NOT_FOUND: '/404',
  FORBIDDEN: '/403',
  UNAUTHORISED: '/unauthorised',
  LOGOUT: '/logout',
  PLATFORM_LINEAGE: '/lineage',
  PLATFORM_LINEAGE_WITH_FQN: `/lineage/${PLACEHOLDER_ROUTE_ENTITY_TYPE}/${PLACEHOLDER_ROUTE_FQN}`,
  MY_DATA: '/my-data',
  REPORTS: '/reports',
  EXPLORE: '/explore',
  EXPLORE_WITH_TAB: `/explore/${PLACEHOLDER_ROUTE_TAB}`,
  AI_REGISTRY: '/ai-registry',
  AI_REGISTRY_DETAIL: `/ai-registry/${PLACEHOLDER_ROUTE_ENTITY_TYPE}/${PLACEHOLDER_ROUTE_FQN}`,
  ONTOLOGY_EXPLORER: '/governance/ontology',
  SPARQL_PLAYGROUND: '/governance/sparql',
  WORKFLOWS: '/workflows',
  WORKFLOWS_WITH_FQN_TAB: `/workflows/${PLACEHOLDER_ROUTE_FQN}/${PLACEHOLDER_ROUTE_TAB}`,
  SQL_BUILDER: '/sql-builder',
  SETTINGS: `/settings`,
  KNOWLEDGE_CENTER_PAGE: '/knowledge-center',
  KNOWLEDGE_CENTER: '/knowledge-center',
  KNOWLEDGE_PAGE_VERSION: `/knowledge-center/${PLACEHOLDER_ROUTE_FQN}/versions/${PLACEHOLDER_ROUTE_VERSION}`,
  CONTEXT_CENTER: '/context-center',
  CONTEXT_CENTER_WITH_TAB: `/context-center/${PLACEHOLDER_ROUTE_TAB}`,
  CONTEXT_CENTER_OVERVIEW: '/context-center/overview',
  CONTEXT_CENTER_ARTICLES: '/context-center/articles',
  CONTEXT_CENTER_NEW_ARTICLE: '/context-center/new-article',
  CONTEXT_CENTER_ARTICLE_DETAIL: `/context-center/articles/${PLACEHOLDER_ROUTE_FQN}`,
  CONTEXT_CENTER_ARTICLE_DETAIL_WITH_TAB: `/context-center/articles/${PLACEHOLDER_ROUTE_FQN}/${PLACEHOLDER_ROUTE_TAB}`,
  CONTEXT_CENTER_ARTICLE_DETAIL_WITH_SUB_TAB: `/context-center/articles/${PLACEHOLDER_ROUTE_FQN}/${PLACEHOLDER_ROUTE_TAB}/${PLACEHOLDER_ROUTE_SUB_TAB}`,
  CONTEXT_CENTER_ARTICLE_VERSION: `/context-center/articles/${PLACEHOLDER_ROUTE_FQN}/versions/${PLACEHOLDER_ROUTE_VERSION}`,
  CONTEXT_CENTER_DOCUMENTS: '/context-center/documents',
  CONTEXT_CENTER_DOCUMENT_DETAIL: `/context-center/documents/${PLACEHOLDER_ROUTE_ID}`,
  CONTEXT_CENTER_FILTER: '/context-center/filter',
  CONTEXT_CENTER_MEMORIES: '/context-center/memories',
  CONTEXT_CENTER_INTEGRATIONS: '/context-center/integrations',
  CONTEXT_CENTER_AI_CONTEXT: '/context-center/ai-context',
  CONTEXT_CENTER_AI_CONTEXT_DETAIL: `/context-center/ai-context/${PLACEHOLDER_ROUTE_FQN}`,
  CONTEXT_CENTER_ARCHIVE: '/context-center/archive',
  SETTINGS_WITH_CATEGORY: `/settings/${PLACEHOLDER_SETTING_CATEGORY}`,
  SETTINGS_WITH_CATEGORY_FQN: `/settings/${PLACEHOLDER_SETTING_CATEGORY}/${PLACEHOLDER_ROUTE_FQN}`,
  SETTINGS_WITH_TAB: `/settings/${PLACEHOLDER_SETTING_CATEGORY}/${PLACEHOLDER_ROUTE_TAB}`,
  SETTINGS_WITH_TAB_FQN: `/settings/${PLACEHOLDER_SETTING_CATEGORY}/${PLACEHOLDER_ROUTE_TAB}/${PLACEHOLDER_ROUTE_FQN}`,
  SETTINGS_WITH_TAB_FQN_ACTION: `/settings/${PLACEHOLDER_SETTING_CATEGORY}/${PLACEHOLDER_ROUTE_TAB}/${PLACEHOLDER_ROUTE_FQN}/${PLACEHOLDER_ACTION}`,
  SETTINGS_EDIT_EMAIL_CONFIG: `/settings/OpenMetadata/email/edit-email-configuration`,
  STORE: '/store',
  FEEDS: '/feeds',
  DUMMY: '/dummy',
  SERVICE: `/service/${PLACEHOLDER_ROUTE_SERVICE_CAT}/${PLACEHOLDER_ROUTE_FQN}`,
  SERVICE_VERSION: `/service/${PLACEHOLDER_ROUTE_SERVICE_CAT}/${PLACEHOLDER_ROUTE_FQN}/versions/${PLACEHOLDER_ROUTE_VERSION}`,
  SERVICE_WITH_TAB: `/service/${PLACEHOLDER_ROUTE_SERVICE_CAT}/${PLACEHOLDER_ROUTE_FQN}/${PLACEHOLDER_ROUTE_TAB}`,
  SERVICE_WITH_SUB_TAB: `/service/${PLACEHOLDER_ROUTE_SERVICE_CAT}/${PLACEHOLDER_ROUTE_FQN}/${PLACEHOLDER_ROUTE_TAB}/${PLACEHOLDER_ROUTE_SUB_TAB}`,
  ADD_SERVICE: `/${PLACEHOLDER_ROUTE_SERVICE_CAT}/add-service`,
  EDIT_SERVICE_CONNECTION: `/service/${PLACEHOLDER_ROUTE_SERVICE_CAT}/${PLACEHOLDER_ROUTE_FQN}/${PLACEHOLDER_ROUTE_TAB}/edit-connection`,
  SERVICES_WITH_TAB: `/services/${PLACEHOLDER_ROUTE_SERVICE_CAT}`,
  ADD_INGESTION: `/service/${PLACEHOLDER_ROUTE_SERVICE_CAT}/${PLACEHOLDER_ROUTE_FQN}/add-ingestion/${PLACEHOLDER_ROUTE_INGESTION_TYPE}`,
  EDIT_INGESTION: `/service/${PLACEHOLDER_ROUTE_SERVICE_CAT}/${PLACEHOLDER_ROUTE_FQN}/edit-ingestion/${PLACEHOLDER_ROUTE_INGESTION_FQN}/${PLACEHOLDER_ROUTE_INGESTION_TYPE}`,
  USERS: '/users',
  SCORECARD: '/scorecard',
  SWAGGER: '/docs',
  TAGS: '/tags',
  TAG_DETAILS: `/tags/${PLACEHOLDER_ROUTE_FQN}`,
  TAG_ITEM: `/tag/${PLACEHOLDER_ROUTE_FQN}`,
  TAG_ITEM_WITH_TAB: `/tag/${PLACEHOLDER_ROUTE_FQN}/${PLACEHOLDER_ROUTE_TAB}`,
  TAG_ITEM_WITH_SUB_TAB: `/tag/${PLACEHOLDER_ROUTE_FQN}/${PLACEHOLDER_ROUTE_TAB}/${PLACEHOLDER_ROUTE_SUB_TAB}`,
  TAG_VERSION: `/tags/${PLACEHOLDER_ROUTE_FQN}/versions/${PLACEHOLDER_ROUTE_VERSION}`,
  SIGNUP: '/signup',
  REGISTER: '/register',
  SIGNIN: '/signin',
  FORGOT_PASSWORD: '/forgot-password',
  RESET_PASSWORD: '/users/password/reset',
  ACCOUNT_ACTIVATION: '/users/registrationConfirmation',
  AUTH_CALLBACK: '/auth/callback',

  ENTITY_DETAILS: `/${PLACEHOLDER_ROUTE_ENTITY_TYPE}/${PLACEHOLDER_ROUTE_FQN}`,
  ENTITY_DETAILS_WITH_TAB: `/${PLACEHOLDER_ROUTE_ENTITY_TYPE}/${PLACEHOLDER_ROUTE_FQN}/${PLACEHOLDER_ROUTE_TAB}`,
  ENTITY_DETAILS_WITH_SUB_TAB: `/${PLACEHOLDER_ROUTE_ENTITY_TYPE}/${PLACEHOLDER_ROUTE_FQN}/${PLACEHOLDER_ROUTE_TAB}/${PLACEHOLDER_ROUTE_SUB_TAB}`,
  ENTITY_VERSION_DETAILS: `/${PLACEHOLDER_ROUTE_ENTITY_TYPE}/${PLACEHOLDER_ROUTE_FQN}/versions/${PLACEHOLDER_ROUTE_VERSION}`,
  ENTITY_VERSION_DETAILS_WITH_TAB: `/${PLACEHOLDER_ROUTE_ENTITY_TYPE}/${PLACEHOLDER_ROUTE_FQN}/versions/${PLACEHOLDER_ROUTE_VERSION}/${PLACEHOLDER_ROUTE_TAB}`,
  DATA_CONTRACT_VERSION: `/dataContract/${PLACEHOLDER_ROUTE_FQN}/versions/${PLACEHOLDER_ROUTE_VERSION}`,

  CREATE_USER: '/create-user',
  CREATE_USER_WITH_BOT: `/create-user/${PLACEHOLDER_USER_BOT}`,
  USER_PROFILE: `/users/${PLACEHOLDER_ROUTE_FQN}`,
  USER_PROFILE_WITH_TAB: `/users/${PLACEHOLDER_ROUTE_FQN}/${PLACEHOLDER_ROUTE_TAB}`,
  USER_PROFILE_WITH_SUB_TAB: `/users/${PLACEHOLDER_ROUTE_FQN}/${PLACEHOLDER_ROUTE_TAB}/${PLACEHOLDER_ROUTE_SUB_TAB}`,

  ROLES: '/roles',
  ADD_WEBHOOK: '/add-webhook/',
  ADD_WEBHOOK_WITH_TYPE: `/add-webhook/${PLACEHOLDER_WEBHOOK_TYPE}`,
  EDIT_WEBHOOK: `/webhook/${PLACEHOLDER_WEBHOOK_NAME}`,

  ADD_APPLICATION: '/add-application',
  MARKETPLACE: '/marketplace',
  MARKETPLACE_APP_DETAILS: `/marketplace/apps/${PLACEHOLDER_ROUTE_FQN}`,
  MARKETPLACE_APP_INSTALL: `/marketplace/apps/${PLACEHOLDER_ROUTE_FQN}/install`,

  DATA_MARKETPLACE_SECTION: '/data-marketplace-section',
  DATA_MARKETPLACE: '/data-marketplace',
  DATA_MARKETPLACE_DATA_ACCESS_REQUESTS:
    '/data-marketplace/data-access-requests',

  APP_DETAILS: `/apps/${PLACEHOLDER_ROUTE_FQN}`,
  APP_DETAILS_WITH_TAB: `/apps/${PLACEHOLDER_ROUTE_FQN}/${PLACEHOLDER_ROUTE_TAB}`,

  DOMAIN: '/domain',
  DOMAIN_DETAILS: `/domain/${PLACEHOLDER_ROUTE_FQN}`,
  DOMAIN_DETAILS_WITH_TAB: `/domain/${PLACEHOLDER_ROUTE_FQN}/${PLACEHOLDER_ROUTE_TAB}`,
  DOMAIN_DETAILS_WITH_SUBTAB: `/domain/${PLACEHOLDER_ROUTE_FQN}/${PLACEHOLDER_ROUTE_TAB}/${PLACEHOLDER_ROUTE_SUB_TAB}`,
  DOMAIN_VERSION: `/domain/${PLACEHOLDER_ROUTE_FQN}/versions/${PLACEHOLDER_ROUTE_VERSION}`,

  ADD_DOMAIN: '/domain/add',

  DATA_PRODUCT: '/dataProduct',
  ADD_DATA_PRODUCT: '/dataProduct/add',

  GLOSSARY: '/glossary',
  ADD_GLOSSARY: '/glossary/add',
  GLOSSARY_DETAILS: `/glossary/${PLACEHOLDER_ROUTE_FQN}`,
  GLOSSARY_DETAILS_WITH_ACTION: `/glossary/${PLACEHOLDER_ROUTE_FQN}/action/${PLACEHOLDER_ACTION}`,
  ADD_GLOSSARY_TERMS: `/glossary/${PLACEHOLDER_ROUTE_FQN}/add-term`,
  GLOSSARY_DETAILS_WITH_TAB: `/glossary/${PLACEHOLDER_ROUTE_FQN}/${PLACEHOLDER_ROUTE_TAB}`,
  GLOSSARY_DETAILS_WITH_SUBTAB: `/glossary/${PLACEHOLDER_ROUTE_FQN}/${PLACEHOLDER_ROUTE_TAB}/${PLACEHOLDER_ROUTE_SUB_TAB}`,
  GLOSSARY_VERSION: `/glossary/${PLACEHOLDER_ROUTE_ID}/versions/${PLACEHOLDER_ROUTE_VERSION}`,
  GLOSSARY_TERMS_VERSION: `/glossary-term/${PLACEHOLDER_ROUTE_ID}/versions/${PLACEHOLDER_ROUTE_VERSION}`,
  GLOSSARY_TERMS_VERSION_TAB: `/glossary-term/${PLACEHOLDER_ROUTE_ID}/versions/${PLACEHOLDER_ROUTE_VERSION}/${PLACEHOLDER_ROUTE_TAB}`,
  BOTS_PROFILE: `/bots/${PLACEHOLDER_ROUTE_FQN}`,

  // Query Routes
  QUERY_FULL_SCREEN_VIEW: `/query-view/${PLACEHOLDER_ROUTE_FQN}/${PLACEHOLDER_ROUTE_QUERY_ID}`,
  ADD_QUERY: `/query/${PLACEHOLDER_ROUTE_FQN}/add-query`,

  // Tasks Routes
  REQUEST_DESCRIPTION: `/request-description/${PLACEHOLDER_ROUTE_ENTITY_TYPE}/${PLACEHOLDER_ROUTE_FQN}`,
  REQUEST_TAGS: `/request-tags/${PLACEHOLDER_ROUTE_ENTITY_TYPE}/${PLACEHOLDER_ROUTE_FQN}`,
  UPDATE_DESCRIPTION: `/update-description/${PLACEHOLDER_ROUTE_ENTITY_TYPE}/${PLACEHOLDER_ROUTE_FQN}`,
  UPDATE_TAGS: `/update-tags/${PLACEHOLDER_ROUTE_ENTITY_TYPE}/${PLACEHOLDER_ROUTE_FQN}`,
  TASK_DETAIL: `/tasks/${PLACEHOLDER_TASK_ID}`,

  ACTIVITY_PUSH_FEED: '/api/v1/push/feed',
  ADD_ROLE: '/settings/access/roles/add-role',
  ADD_POLICY: '/settings/access/policies/add-policy',
  ADD_POLICY_RULE: `/settings/access/policies/${PLACEHOLDER_ROUTE_FQN}/add-rule`,
  EDIT_POLICY_RULE: `/settings/access/policies/${PLACEHOLDER_ROUTE_FQN}/edit-rule/${PLACEHOLDER_RULE_NAME}`,
  AUDIT_LOGS: '/settings/access/audit-logs',

  // test suites
  TEST_SUITES_WITH_FQN: `/test-suites/${PLACEHOLDER_ROUTE_FQN}`,
  TEST_SUITES_ADD_INGESTION: `/test-suites/${PLACEHOLDER_ROUTE_FQN}/add-ingestion`,
  TEST_SUITES_EDIT_INGESTION: `/test-suites/${PLACEHOLDER_ROUTE_FQN}/edit-ingestion/${PLACEHOLDER_ROUTE_INGESTION_FQN}`,

  // data quality
  DATA_QUALITY: '/data-quality',
  DATA_QUALITY_WITH_TAB: `/data-quality/${PLACEHOLDER_ROUTE_TAB}`,
  DATA_QUALITY_WITH_SUB_TAB: `/data-quality/${PLACEHOLDER_ROUTE_TAB}/${PLACEHOLDER_ROUTE_SUB_TAB}`,

  INCIDENT_MANAGER: '/incident-manager',

  // test case
  TEST_CASE_DETAILS: `/test-case/${PLACEHOLDER_ROUTE_FQN}`,
  TEST_CASE_DETAILS_WITH_TAB: `/test-case/${PLACEHOLDER_ROUTE_FQN}/${PLACEHOLDER_ROUTE_TAB}`,
  TEST_CASE_VERSION: `/test-case/${PLACEHOLDER_ROUTE_FQN}/versions/${PLACEHOLDER_ROUTE_VERSION}`,
  TEST_CASE_DETAILS_WITH_TAB_VERSION: `/test-case/${PLACEHOLDER_ROUTE_FQN}/versions/${PLACEHOLDER_ROUTE_VERSION}/${PLACEHOLDER_ROUTE_TAB}`,
  TEST_CASE_DIMENSIONS: `/test-case/${PLACEHOLDER_ROUTE_FQN}/dimensions/${PLACEHOLDER_ROUTE_DIMENSION_KEY}`,
  TEST_CASE_DIMENSIONS_WITH_TAB: `/test-case/${PLACEHOLDER_ROUTE_FQN}/dimensions/${PLACEHOLDER_ROUTE_DIMENSION_KEY}/${PLACEHOLDER_ROUTE_TAB}`,

  DATA_INSIGHT: `/data-insights`,
  DATA_INSIGHT_WITH_TAB: `/data-insights/${PLACEHOLDER_ROUTE_TAB}`,
  KPI_LIST: `/data-insights/kpi`,
  ADD_KPI: `/data-insights/kpi/add-kpi`,
  EDIT_KPI: `/data-insights/kpi/edit-kpi/${PLACEHOLDER_ROUTE_FQN}`,

  SETTINGS_EDIT_CUSTOM_LOGIN_CONFIG: `/settings/OpenMetadata/loginConfiguration/edit-custom-login-configuration`,
  SETTINGS_OM_URL_CONFIG: `/settings/OpenMetadata/openMetadataBaseUrlConfiguration/edit-open-metadata-url-configuration`,

  CUSTOMIZE_PAGE: `/customize-page/${PLACEHOLDER_ROUTE_FQN}/:pageFqn`,

  CHART_DETAILS: `/chart/${PLACEHOLDER_ROUTE_FQN}`,
  CHART_DETAILS_WITH_TAB: `/chart/${PLACEHOLDER_ROUTE_FQN}/${PLACEHOLDER_ROUTE_TAB}`,

  // Observability
  OBSERVABILITY: '/observability',
  OBSERVABILITY_ALERTS: '/observability/alerts',
  OBSERVABILITY_ALERT_DETAILS_WITH_TAB: `/observability/alert/${PLACEHOLDER_ROUTE_FQN}/${PLACEHOLDER_ROUTE_TAB}`,
  ADD_OBSERVABILITY_ALERTS: '/observability/alerts/add',
  EDIT_OBSERVABILITY_ALERTS: `/observability/alerts/edit/${PLACEHOLDER_ROUTE_FQN}`,
  TEST_LIBRARY: '/test-library',

  // Notification Alerts
  NOTIFICATIONS: `/settings/${GlobalSettingsMenuCategory.NOTIFICATIONS}`,
  NOTIFICATION_ALERT_LIST: `/settings/${GlobalSettingsMenuCategory.NOTIFICATIONS}/${GlobalSettingOptions.ALERTS}`,
  NOTIFICATION_ALERT_DETAILS_WITH_TAB: `/settings/${GlobalSettingsMenuCategory.NOTIFICATIONS}/${GlobalSettingOptions.ALERTS}/${PLACEHOLDER_ROUTE_FQN}/${PLACEHOLDER_ROUTE_TAB}`,
  EDIT_NOTIFICATION_ALERTS: `/settings/${GlobalSettingsMenuCategory.NOTIFICATIONS}/${GlobalSettingOptions.EDIT_NOTIFICATION}/${PLACEHOLDER_ROUTE_FQN}`,
  SETTINGS_ANNOUNCEMENTS: `/settings/${GlobalSettingsMenuCategory.NOTIFICATIONS}/${GlobalSettingOptions.ANNOUNCEMENTS}`,
  SETTINGS_ANNOUNCEMENT_ADD: `/settings/${GlobalSettingsMenuCategory.NOTIFICATIONS}/${GlobalSettingOptions.ANNOUNCEMENTS}/add`,
  SETTINGS_ANNOUNCEMENT_EDIT: `/settings/${GlobalSettingsMenuCategory.NOTIFICATIONS}/${GlobalSettingOptions.ANNOUNCEMENTS}/edit/${PLACEHOLDER_ROUTE_ID}`,
  SETTINGS_ANNOUNCEMENT_DUPLICATE: `/settings/${GlobalSettingsMenuCategory.NOTIFICATIONS}/${GlobalSettingOptions.ANNOUNCEMENTS}/duplicate/${PLACEHOLDER_ROUTE_ID}`,

  // Metric Entity
  METRICS: '/metrics',

  // Entity Import
  ENTITY_IMPORT: `/bulk/import/${PLACEHOLDER_ROUTE_ENTITY_TYPE}/${PLACEHOLDER_ROUTE_FQN}`,

  // Entity Bulk Edit
  BULK_EDIT_ENTITY: `/bulk/edit`,
  BULK_EDIT_ENTITY_WITH_FQN: `/bulk/edit/${PLACEHOLDER_ROUTE_ENTITY_TYPE}/${PLACEHOLDER_ROUTE_FQN}`,

  // Settings
  SETTINGS_SSO: '/settings/sso',
  SETTINGS_DEFAULT_TIME_FORMAT: '/settings/default-time-format',
};

export const SOCKET_EVENTS = {
  ACTIVITY_FEED: 'activityFeed',
  TASK_CHANNEL: 'taskChannel',
  MENTION_CHANNEL: 'mentionChannel',
  JOB_STATUS: 'jobStatus',
  CSV_EXPORT_CHANNEL: 'csvExportChannel',
  SEARCH_INDEX_JOB_BROADCAST_CHANNEL: 'searchIndexJobStatus',
  RDF_INDEX_JOB_BROADCAST_CHANNEL: 'rdfIndexJobStatus',
  DATA_INSIGHTS_JOB_BROADCAST_CHANNEL: 'dataInsightsJobStatus',
  CACHE_WARMUP_JOB_BROADCAST_CHANNEL: 'cacheWarmupJobStatus',
  BULK_ASSETS_CHANNEL: 'bulkAssetsChannel',
  CSV_IMPORT_CHANNEL: 'csvImportChannel',
  BACKGROUND_JOB_CHANNEL: 'backgroundJobStatus',
  DELETE_ENTITY_CHANNEL: 'deleteEntityChannel',
  MOVE_GLOSSARY_TERM_CHANNEL: 'moveGlossaryTermChannel',
  CHART_DATA_STREAM: 'chartDataStream',
  QUERY_RUNNER_CHANNEL: 'queryRunnerChannel',
  TOKEN_EXPIRED_CHANNEL: 'tokenExpiredChannel',
};

export const CACHE_WARMUP_APPLICATION_NAME = 'CacheWarmupApplication';

export const MCP_APPLICATION_NAME = 'McpApplication';

export const IN_PAGE_SEARCH_ROUTES: Record<string, Array<string>> = {
  '/database/': [i18n.t('message.in-this-database')],
};

export const NOTIFICATION_READ_TIMER = 2500;
export const TIER_CATEGORY = 'Tier';
export const CERTIFICATION_CATEGORY = 'Certification';

export const ENTITY_PATH = {
  tables: 'table',
  topics: 'topic',
  dashboards: 'dashboard',
  pipelines: 'pipeline',
  mlmodels: 'mlmodel',
  containers: 'container',
  tags: 'tag',
  glossaries: 'glossary',
  searchIndexes: 'searchIndex',
  storedProcedures: 'storedProcedure',
  glossaryTerm: 'glossaryTerm',
  databases: 'database',
  databaseSchemas: 'databaseSchema',
  dashboardDataModels: 'dashboardDataModel',
  apiCollections: 'apiCollection',
  apiEndpoints: 'apiEndpoint',
  dataProducts: 'dataProduct',
  metrics: 'metric',
  dataAssets: 'dataAsset',
  query: 'query',
  testCases: 'testCase',
  domains: 'domain',
  charts: 'chart',
  directories: 'directory',
  files: 'file',
  spreadsheets: 'spreadsheet',
  worksheets: 'worksheet',
  articles: 'page',
  dataProductsTab: 'dataProductsTab',
  column: 'tableColumn',
  topicFields: 'topicField',
  aiApplications: 'aiApplication',
  aiSkills: 'aiSkill',
  llmModels: 'llmModel',
  mcpServers: 'mcpServer',
  agentExecutions: 'agentExecution',
  mcpExecutions: 'mcpExecution',
  promptTemplates: 'promptTemplate',
  teams: 'team',
  users: 'user',
};

export const SUPPORTED_FORMAT_MAP = {
  date: ['yyyy-MM-dd', 'dd-MM-yyyy', 'MM-dd-yyyy', 'yyyy/MM/dd', 'dd/MM/yyyy'],
  dateTime: [
    'yyyy-MM-dd HH:mm:ss',
    'dd-MM-yyyy HH:mm:ss',
    'MM-dd-yyyy HH:mm:ss',
    'yyyy/MM/dd HH:mm:ss',
    'dd/MM/yyyy HH:mm:ss',
  ],
  time: ['HH:mm:ss', 'HH:mm', 'mm:ss'],
};

export const ENTITY_REFERENCE_OPTIONS = [
  {
    label: i18n.t('label.table'),
    value: 'table',
  },
  {
    label: i18n.t('label.topic'),
    value: 'topic',
  },
  {
    label: i18n.t('label.dashboard'),
    value: 'dashboard',
  },
  {
    label: i18n.t('label.pipeline'),
    value: 'pipeline',
  },
  {
    label: i18n.t('label.ml-model'),
    value: 'mlmodel',
  },
  {
    label: i18n.t('label.container'),
    value: 'container',
  },
  {
    label: i18n.t('label.search-index'),
    value: 'searchIndex',
  },
  {
    label: i18n.t('label.stored-procedure'),
    value: 'storedProcedure',
  },
  {
    label: i18n.t('label.glossary-term'),
    value: 'glossaryTerm',
  },
];

export const ERROR_MESSAGE = {
  alreadyExist: 'already exists',
  mutuallyExclusive: 'mutually exclusive',
};

export const ICON_DIMENSION = {
  width: 14,
  height: 14,
  fontSize: 14,
};
export const ICON_DIMENSION_USER_PAGE = {
  width: 16,
  height: 16,
  fontSize: 16,
};

export const DATA_ASSET_ICON_DIMENSION = {
  height: 18,
  width: 18,
  fontSize: 18,
};

export const COMMON_ICON_STYLES: CSSProperties = {
  verticalAlign: 'middle',
};

export const APPLICATION_JSON_CONTENT_TYPE_HEADER = {
  headers: { 'Content-type': 'application/json' },
};

export const STATUS_ICON = {
  success: CheckCircle02,
  failed: XCircle,
  completed: SuccessfulTests,
};

export const STATUS_ICON_CLASS: Partial<
  Record<keyof typeof STATUS_ICON, string>
> = {
  success: 'tw:text-utility-green-500',
  failed: 'tw:text-utility-error-600',
};

export const STATUS_LABEL = {
  [Status.Active]: 'Active',
  [Status.ActiveError]: 'Active With Error',
  [Status.Completed]: 'Completed',
  [Status.Failed]: 'Failed',
  [Status.Running]: 'Running',
  [Status.Started]: 'Started',
  [Status.Stopped]: 'Stopped',
  [Status.Success]: 'Success',
  [Status.Pending]: 'Pending',
};

export const INITIAL_TABLE_FILTERS = {
  showDeletedTables: false,
};

export const INITIAL_CHART_FILTERS = {
  showDeletedCharts: false,
};

export const MAX_VISIBLE_OWNERS_FOR_FEED_TAB = 4;
export const MAX_VISIBLE_OWNERS_FOR_FEED_CARD = 2;

export const BREADCRUMB_SEPARATOR = '/';

export const FULLSCREEN_QUERY_PARAM_KEY = 'fullscreen';
