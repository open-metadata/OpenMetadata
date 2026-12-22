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
export const GLOSSARY_ROUTE = '/glossary';

export enum SidebarItem {
  EXPLORE = 'explore',
  OBSERVABILITY = 'observability',
  DATA_QUALITY = 'data-quality',
  INCIDENT_MANAGER = 'incident-manager',
  OBSERVABILITY_ALERT = 'observability-alert',
  DATA_INSIGHT = 'data-insight',
  DOMAIN = 'domain',
  GOVERNANCE = 'governance',
  GLOSSARY = 'glossary',
  ONTOLOGY_EXPLORER = 'ontology-explorer',
  DATA_MARKETPLACE_SECTION = 'data-marketplace-section',
  DATA_PRODUCT = 'data-product',
  TAGS = 'tags',
  INSIGHTS = 'data-insight',
  SETTINGS = 'settings',
  LOGOUT = 'logout',
  METRICS = 'metrics',
  LINEAGE = 'lineage',
  COLUMN_BULK_OPERATIONS = 'column-bulk-operations',
  DATA_MARKETPLACE = 'data-marketplace',
  WORKFLOWS = 'workflows',
  CONTEXT_CENTER = 'context-center',
  ARTICLE = 'articles',
}

export const SIDEBAR_LIST_ITEMS = {
  [SidebarItem.DATA_QUALITY]: [
    SidebarItem.OBSERVABILITY,
    SidebarItem.DATA_QUALITY,
  ],
  [SidebarItem.INCIDENT_MANAGER]: [
    SidebarItem.OBSERVABILITY,
    SidebarItem.INCIDENT_MANAGER,
  ],
  [SidebarItem.OBSERVABILITY_ALERT]: [
    SidebarItem.OBSERVABILITY,
    SidebarItem.OBSERVABILITY_ALERT,
  ],
  [SidebarItem.GLOSSARY]: [SidebarItem.GOVERNANCE, SidebarItem.GLOSSARY],
  [SidebarItem.ONTOLOGY_EXPLORER]: [
    SidebarItem.GOVERNANCE,
    SidebarItem.ONTOLOGY_EXPLORER,
  ],
  [SidebarItem.TAGS]: [SidebarItem.GOVERNANCE, SidebarItem.TAGS],
  [SidebarItem.METRICS]: [SidebarItem.GOVERNANCE, SidebarItem.METRICS],
  [SidebarItem.DATA_MARKETPLACE]: [
    SidebarItem.DATA_MARKETPLACE_SECTION,
    SidebarItem.DATA_MARKETPLACE,
  ],
  [SidebarItem.DOMAIN]: [
    SidebarItem.DATA_MARKETPLACE_SECTION,
    SidebarItem.DOMAIN,
  ],
  [SidebarItem.DATA_PRODUCT]: [
    SidebarItem.DATA_MARKETPLACE_SECTION,
    SidebarItem.DATA_PRODUCT,
  ],
  [SidebarItem.COLUMN_BULK_OPERATIONS]: [
    SidebarItem.GOVERNANCE,
    SidebarItem.COLUMN_BULK_OPERATIONS,
  ],
  [SidebarItem.WORKFLOWS]: [SidebarItem.GOVERNANCE, SidebarItem.WORKFLOWS],
  [SidebarItem.ARTICLE]: [SidebarItem.CONTEXT_CENTER, SidebarItem.ARTICLE],

  // Profile Dropdown
  'user-name': ['dropdown-profile', 'user-name'],
};

// OSS app-mode sidebar default order; every item fits, so there is no "More".
export const APP_MODE_SIDEBAR_DEFAULT_NAV_KEYS = [
  'home',
  'explore',
  'connections',
  'observability',
  'govern',
  'marketplace',
  'context-center',
  'ai-registry',
  'lineage',
];

// Collate app-mode sidebar default visible order; the rest overflow under "More".
export const COLLATE_APP_MODE_SIDEBAR_DEFAULT_VISIBLE_NAV_KEYS = [
  'chat',
  'home',
  'explore',
  'connections',
  'govern',
  'observability',
  'dashboards',
  'automations',
  'marketplace',
  'context-center',
];
