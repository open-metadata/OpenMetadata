/*
 *  Copyright 2026 Collate.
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
import { EntityType } from '../../../../enums/entity.enum';
import { CatalogKind } from './catalogItem.types';

/** What each kind of item is called. */
export const CATALOG_KIND_LABELS: Record<CatalogKind, string> = {
  table: 'label.data-asset',
  metric: 'label.metric',
  term: 'label.glossary-term',
  lineage: 'label.lineage',
  quality: 'label.data-quality',
};

/** What a block and its picker say, for each kind. */
export const CATALOG_KIND_WORDS: Record<
  CatalogKind,
  Record<'all' | 'choose' | 'none' | 'search', string>
> = {
  table: {
    all: 'message.all-data-assets',
    choose: 'message.choose-a-data-asset',
    none: 'message.no-data-asset-chosen',
    search: 'message.search-data-assets',
  },
  metric: {
    all: 'message.all-metrics',
    choose: 'message.choose-a-metric',
    none: 'message.no-metric-chosen',
    search: 'message.search-metrics',
  },
  term: {
    all: 'message.all-glossary-terms',
    choose: 'message.choose-a-glossary-term',
    none: 'message.no-glossary-term-chosen',
    search: 'message.search-glossary-terms',
  },
  lineage: {
    all: 'message.all-data-assets',
    choose: 'message.choose-an-asset-for-lineage',
    none: 'message.no-data-asset-chosen',
    search: 'message.search-data-assets',
  },
  quality: {
    all: 'label.suggested',
    choose: 'message.choose-a-table-for-tests',
    none: 'message.no-table-chosen',
    search: 'message.search-tables-with-tests',
  },
};

/**
 * The data assets a block can show, in the order of the picker's tabs: where the API has them and
 * what several are called. Columns are not here because they have no id of their own.
 */
export const CATALOG_ASSETS = {
  [EntityType.TABLE]: { path: 'tables', label: 'label.table-plural' },
  [EntityType.DASHBOARD]: {
    path: 'dashboards',
    label: 'label.dashboard-plural',
  },
  [EntityType.PIPELINE]: { path: 'pipelines', label: 'label.pipeline-plural' },
  [EntityType.MLMODEL]: { path: 'mlmodels', label: 'label.ml-model-plural' },
  [EntityType.TOPIC]: { path: 'topics', label: 'label.topic-plural' },
  [EntityType.CONTAINER]: {
    path: 'containers',
    label: 'label.container-plural',
  },
  [EntityType.AI_APPLICATION]: {
    path: 'aiApplications',
    label: 'label.ai-application-plural',
  },
  [EntityType.LLM_MODEL]: {
    path: 'llmModels',
    label: 'label.llm-model-plural',
  },
  [EntityType.MCP_SERVER]: {
    path: 'mcpServers',
    label: 'label.mcp-server-plural',
  },
  [EntityType.PROMPT_TEMPLATE]: {
    path: 'promptTemplates',
    label: 'label.prompt-template-plural',
  },
  [EntityType.AI_SKILL]: { path: 'aiSkills', label: 'label.ai-skill-plural' },
  [EntityType.DATA_PRODUCT]: {
    path: 'dataProducts',
    label: 'label.data-product-plural',
  },
  [EntityType.CHART]: { path: 'charts', label: 'label.chart-plural' },
  [EntityType.DASHBOARD_DATA_MODEL]: {
    path: 'dashboard/datamodels',
    label: 'label.data-model-plural',
  },
  [EntityType.STORED_PROCEDURE]: {
    path: 'storedProcedures',
    label: 'label.stored-procedure-plural',
  },
  [EntityType.DATABASE_SCHEMA]: {
    path: 'databaseSchemas',
    label: 'label.database-schema-plural',
  },
  [EntityType.DATABASE]: { path: 'databases', label: 'label.database-plural' },
  [EntityType.SEARCH_INDEX]: {
    path: 'searchIndexes',
    label: 'label.search-index-plural',
  },
  [EntityType.API_COLLECTION]: {
    path: 'apiCollections',
    label: 'label.api-collection-plural',
  },
  [EntityType.API_ENDPOINT]: {
    path: 'apiEndpoints',
    label: 'label.api-endpoint-plural',
  },
  [EntityType.DIRECTORY]: {
    path: 'drives/directories',
    label: 'label.directory-plural',
  },
  [EntityType.FILE]: { path: 'drives/files', label: 'label.file-plural' },
  [EntityType.SPREADSHEET]: {
    path: 'drives/spreadsheets',
    label: 'label.spreadsheet-plural',
  },
  [EntityType.WORKSHEET]: {
    path: 'drives/worksheets',
    label: 'label.worksheet-plural',
  },
} as const;
