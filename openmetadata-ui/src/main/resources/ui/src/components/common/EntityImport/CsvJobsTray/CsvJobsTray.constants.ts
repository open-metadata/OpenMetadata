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
import { SearchIndex } from '../../../../enums/search.enum';

// Window event that entity pages dispatch after starting a CSV export/import so
// the (lazily mounted) jobs tray refreshes. Kept in its own module so importing
// it does not pull the heavy CsvJobsTray component into the caller's bundle.
export const CSV_JOBS_REFRESH_EVENT = 'csv-jobs-refresh';

// One extra refresh a short while after an action fires the event above, to
// catch a job that only registers slightly afterwards. The import path in
// particular dispatches before its job exists, so a socket-less client that
// misses it on the immediate fetch would otherwise never start polling for it.
export const CSV_JOBS_POST_ACTION_REFRESH_MS = 2000;

// A job's entityType is the exported entity type, the search index an Explore
// export ran on, or `lineage` / `auditLog`. Types not listed show as startCase.
export const CSV_JOB_TYPE_LABEL_KEYS: Partial<Record<string, string>> = {
  [SearchIndex.ALL]: 'label.data-asset-plural',
  [SearchIndex.DATA_ASSET]: 'label.data-asset-plural',
  [SearchIndex.KNOWLEDGE_PAGE_INDEX]: 'label.page-plural',
  [EntityType.AI_APPLICATION]: 'label.ai-application-plural',
  [EntityType.AI_SKILL]: 'label.ai-skill-plural',
  [EntityType.API_COLLECTION]: 'label.api-collection-plural',
  [EntityType.API_ENDPOINT]: 'label.api-endpoint-plural',
  [EntityType.CHART]: 'label.chart-plural',
  [EntityType.CLASSIFICATION]: 'label.classification-plural',
  [EntityType.CONTAINER]: 'label.container-plural',
  [EntityType.DASHBOARD]: 'label.dashboard-plural',
  [EntityType.DASHBOARD_DATA_MODEL]: 'label.dashboard-data-model-plural',
  [EntityType.DATABASE]: 'label.database-plural',
  [EntityType.DATABASE_SCHEMA]: 'label.database-schema-plural',
  [EntityType.DATABASE_SERVICE]: 'label.database-service-plural',
  [EntityType.DATA_PRODUCT]: 'label.data-product-plural',
  [EntityType.DIRECTORY]: 'label.directory-plural',
  [EntityType.DOMAIN]: 'label.domain-plural',
  [EntityType.DRIVE_SERVICE]: 'label.drive-service-plural',
  [EntityType.FILE]: 'label.file-plural',
  [EntityType.GLOSSARY]: 'label.glossary-plural',
  [EntityType.GLOSSARY_TERM]: 'label.glossary-term-plural',
  [EntityType.LLM_MODEL]: 'label.llm-model-plural',
  [EntityType.MCP_SERVER]: 'label.mcp-server-plural',
  [EntityType.METRIC]: 'label.metric-plural',
  [EntityType.MLMODEL]: 'label.ml-model-plural',
  [EntityType.PIPELINE]: 'label.pipeline-plural',
  [EntityType.PROMPT_TEMPLATE]: 'label.prompt-template-plural',
  [EntityType.SEARCH_INDEX]: 'label.search-index-plural',
  [EntityType.SECURITY_SERVICE]: 'label.security-service-plural',
  [EntityType.SPREADSHEET]: 'label.spreadsheet-plural',
  [EntityType.STORED_PROCEDURE]: 'label.stored-procedure-plural',
  [EntityType.TABLE]: 'label.table-plural',
  [EntityType.TABLE_COLUMN]: 'label.column-plural',
  [EntityType.TAG]: 'label.tag-plural',
  [EntityType.TEAM]: 'label.team-plural',
  [EntityType.TEST_CASE]: 'label.test-case-plural',
  [EntityType.TOPIC]: 'label.topic-plural',
  [EntityType.USER]: 'label.user-plural',
  [EntityType.WORKSHEET]: 'label.worksheet-plural',
  auditLog: 'label.audit-log-plural',
  lineage: 'label.lineage',
};

// Job IDs the current user started in this browser-tab session via an export or
// import action. The tray must always surface these — even a fast job that
// finishes before the tray's first jobs fetch — so the stale-job guard (which
// hides jobs already terminal on first load, e.g. leftovers shown after a page
// refresh) never suppresses a job the user just triggered. Kept module-level so
// dispatch sites can record ownership without threading state into the lazily
// mounted tray.
const ownedCsvJobIds = new Set<string>();

export const markCsvJobOwned = (jobId?: string): void => {
  if (jobId) {
    ownedCsvJobIds.add(jobId);
  }
};

export const isCsvJobOwned = (jobId: string): boolean =>
  ownedCsvJobIds.has(jobId);
