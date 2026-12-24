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
import {
  EntityTabs,
  EntityType,
  TabSpecificField,
} from '../../../enums/entity.enum';
import type { Column, Table } from '../../../generated/entity/data/table';
import { Include } from '../../../generated/type/include';
import { getColumnByFQN } from '../../../rest/tableAPI';
import { getTableFQNFromColumnFQN } from '../../FqnUtils';
import { getEntityDetailsPath } from '../../RouterUtils';
import {
  AI_APPLICATION_HOVER_CARD_CONFIG,
  CONTEXT_MEMORY_HOVER_CARD_CONFIG,
  LLM_MODEL_HOVER_CARD_CONFIG,
  MCP_SERVER_HOVER_CARD_CONFIG,
  PROMPT_TEMPLATE_HOVER_CARD_CONFIG,
} from './aiHoverCard.configs';
import {
  ANNOUNCEMENT_HOVER_CARD_CONFIG,
  APP_HOVER_CARD_CONFIG,
  KNOWLEDGE_PAGE_HOVER_CARD_CONFIG,
  LEARNING_RESOURCE_HOVER_CARD_CONFIG,
  TASK_HOVER_CARD_CONFIG,
} from './appHoverCard.configs';
import {
  API_COLLECTION_HOVER_CARD_CONFIG,
  API_ENDPOINT_HOVER_CARD_CONFIG,
  CHART_HOVER_CARD_CONFIG,
  CONTAINER_HOVER_CARD_CONFIG,
  DASHBOARD_DATA_MODEL_HOVER_CARD_CONFIG,
  DASHBOARD_HOVER_CARD_CONFIG,
  DIRECTORY_HOVER_CARD_CONFIG,
  FILE_HOVER_CARD_CONFIG,
  METRIC_HOVER_CARD_CONFIG,
  MLMODEL_HOVER_CARD_CONFIG,
  PIPELINE_HOVER_CARD_CONFIG,
  QUERY_HOVER_CARD_CONFIG,
  SEARCH_INDEX_HOVER_CARD_CONFIG,
  SPREADSHEET_HOVER_CARD_CONFIG,
  STORED_PROCEDURE_HOVER_CARD_CONFIG,
  TOPIC_HOVER_CARD_CONFIG,
  WORKSHEET_HOVER_CARD_CONFIG,
} from './dataAssetHoverCard.configs';
import {
  CLASSIFICATION_HOVER_CARD_CONFIG,
  DATA_CONTRACT_HOVER_CARD_CONFIG,
  DATA_PRODUCT_HOVER_CARD_CONFIG,
  DOMAIN_HOVER_CARD_CONFIG,
  GLOSSARY_HOVER_CARD_CONFIG,
  GLOSSARY_TERM_HOVER_CARD_CONFIG,
  ONTOLOGY_CONCEPT_HOVER_CARD_CONFIG,
  POLICY_HOVER_CARD_CONFIG,
  TAG_HOVER_CARD_CONFIG,
} from './governanceHoverCard.configs';
import type { HoverCardConfig } from './hoverCard.types';
import {
  getColumnHoverCardView,
  getTableHoverCardView,
} from './hoverCard.utils';
import {
  BOT_HOVER_CARD_CONFIG,
  PERSONA_HOVER_CARD_CONFIG,
  ROLE_HOVER_CARD_CONFIG,
  TEAM_HOVER_CARD_CONFIG,
  USER_HOVER_CARD_CONFIG,
} from './peopleHoverCard.configs';
import {
  ALERT_HOVER_CARD_CONFIG,
  DATA_INSIGHT_CHART_HOVER_CARD_CONFIG,
  INCIDENT_HOVER_CARD_CONFIG,
  KPI_HOVER_CARD_CONFIG,
  TEST_CASE_HOVER_CARD_CONFIG,
  TEST_DEFINITION_HOVER_CARD_CONFIG,
  TEST_SUITE_HOVER_CARD_CONFIG,
} from './qualityHoverCard.configs';
import {
  createServiceHoverCardConfig,
  DATABASE_HOVER_CARD_CONFIG,
  DATABASE_SCHEMA_HOVER_CARD_CONFIG,
  INGESTION_PIPELINE_HOVER_CARD_CONFIG,
  SERVICE_HOVER_CARD_TYPES,
} from './serviceHoverCard.configs';

// The live facts load their builders on first use: see hoverCard.facts.
const loadFacts = () => import('./hoverCard.facts');

export const TABLE_HOVER_CARD_CONFIG: HoverCardConfig<Table> = {
  fields: [
    TabSpecificField.OWNERS,
    TabSpecificField.TAGS,
    TabSpecificField.DOMAINS,
    TabSpecificField.TESTSUITE,
  ].join(','),
  toCard: (table, fqn, t) =>
    getTableHoverCardView(table, fqn, t, EntityType.TABLE),
  liveFacts: [
    {
      id: 'tests',
      pills: () => [],
      load: (table, _fqn, t) => {
        const testSuiteId = table.testSuite?.id;

        return testSuiteId
          ? loadFacts().then((facts) =>
              facts.loadTableTestsFact(testSuiteId, t)
            )
          : null;
      },
    },
    {
      // The strip shows the most severe open incident. Only a table with
      // tests can have one.
      id: 'incidents',
      pills: () => [],
      load: (table, fqn, t) =>
        table.testSuite?.id
          ? loadFacts().then((facts) => facts.loadTableIncidentsFact(fqn, t))
          : null,
    },
    {
      id: 'profile',
      pills: (t) => [
        { id: 'rows', label: t('label.row-plural') },
        { id: 'columns', label: t('label.column-plural') },
        { id: 'last-profiled', label: t('label.last-profiled') },
      ],
      load: (_table, fqn, t) =>
        loadFacts().then((facts) => facts.loadTableProfileFact(fqn, t)),
    },
  ],
};

export const COLUMN_HOVER_CARD_CONFIG: HoverCardConfig<Column> = {
  fields: [TabSpecificField.TAGS, TabSpecificField.PROFILE].join(','),
  fetch: (fqn, fields) =>
    getColumnByFQN(fqn, {
      entityType: EntityType.TABLE,
      fields,
      include: Include.All,
    }),
  toCard: (column, fqn, t) =>
    getColumnHoverCardView(column, fqn, t, EntityType.TABLE_COLUMN),
  // A column has no page of its own: View more opens its table's schema tab.
  viewMoreHref: (fqn) =>
    getEntityDetailsPath(
      EntityType.TABLE,
      getTableFQNFromColumnFQN(fqn),
      EntityTabs.SCHEMA
    ),
};

/**
 * The hover-card configs OpenMetadata ships. `EntityUtilClassBase.getHoverCardConfig`
 * reads this; Collate registers its own types by overriding that method.
 * Each key holds the config for its own type, so widening the entity to
 * `unknown` is safe: a config only ever receives its own type's entity.
 */
export const HOVER_CARD_CONFIGS: Partial<Record<string, HoverCardConfig>> = {
  [EntityType.TABLE]: TABLE_HOVER_CARD_CONFIG as HoverCardConfig,
  [EntityType.TABLE_COLUMN]: COLUMN_HOVER_CARD_CONFIG as HoverCardConfig,
  [EntityType.TOPIC]: TOPIC_HOVER_CARD_CONFIG as HoverCardConfig,
  [EntityType.DASHBOARD]: DASHBOARD_HOVER_CARD_CONFIG as HoverCardConfig,
  [EntityType.CHART]: CHART_HOVER_CARD_CONFIG as HoverCardConfig,
  [EntityType.DASHBOARD_DATA_MODEL]:
    DASHBOARD_DATA_MODEL_HOVER_CARD_CONFIG as HoverCardConfig,
  [EntityType.PIPELINE]: PIPELINE_HOVER_CARD_CONFIG as HoverCardConfig,
  [EntityType.MLMODEL]: MLMODEL_HOVER_CARD_CONFIG as HoverCardConfig,
  [EntityType.CONTAINER]: CONTAINER_HOVER_CARD_CONFIG as HoverCardConfig,
  [EntityType.SEARCH_INDEX]: SEARCH_INDEX_HOVER_CARD_CONFIG as HoverCardConfig,
  [EntityType.STORED_PROCEDURE]:
    STORED_PROCEDURE_HOVER_CARD_CONFIG as HoverCardConfig,
  [EntityType.API_COLLECTION]:
    API_COLLECTION_HOVER_CARD_CONFIG as HoverCardConfig,
  [EntityType.API_ENDPOINT]: API_ENDPOINT_HOVER_CARD_CONFIG as HoverCardConfig,
  [EntityType.METRIC]: METRIC_HOVER_CARD_CONFIG as HoverCardConfig,
  [EntityType.QUERY]: QUERY_HOVER_CARD_CONFIG as HoverCardConfig,
  [EntityType.DIRECTORY]: DIRECTORY_HOVER_CARD_CONFIG as HoverCardConfig,
  [EntityType.FILE]: FILE_HOVER_CARD_CONFIG as HoverCardConfig,
  [EntityType.SPREADSHEET]: SPREADSHEET_HOVER_CARD_CONFIG as HoverCardConfig,
  [EntityType.WORKSHEET]: WORKSHEET_HOVER_CARD_CONFIG as HoverCardConfig,
  [EntityType.DATABASE]: DATABASE_HOVER_CARD_CONFIG as HoverCardConfig,
  [EntityType.DATABASE_SCHEMA]:
    DATABASE_SCHEMA_HOVER_CARD_CONFIG as HoverCardConfig,
  [EntityType.INGESTION_PIPELINE]:
    INGESTION_PIPELINE_HOVER_CARD_CONFIG as HoverCardConfig,
  [EntityType.DOMAIN]: DOMAIN_HOVER_CARD_CONFIG as HoverCardConfig,
  [EntityType.DATA_PRODUCT]: DATA_PRODUCT_HOVER_CARD_CONFIG as HoverCardConfig,
  [EntityType.GLOSSARY]: GLOSSARY_HOVER_CARD_CONFIG as HoverCardConfig,
  [EntityType.GLOSSARY_TERM]:
    GLOSSARY_TERM_HOVER_CARD_CONFIG as HoverCardConfig,
  [EntityType.CLASSIFICATION]:
    CLASSIFICATION_HOVER_CARD_CONFIG as HoverCardConfig,
  [EntityType.TAG]: TAG_HOVER_CARD_CONFIG as HoverCardConfig,
  [EntityType.DATA_CONTRACT]:
    DATA_CONTRACT_HOVER_CARD_CONFIG as HoverCardConfig,
  [EntityType.POLICY]: POLICY_HOVER_CARD_CONFIG as HoverCardConfig,
  [EntityType.ONTOLOGY_CONCEPT]:
    ONTOLOGY_CONCEPT_HOVER_CARD_CONFIG as HoverCardConfig,
  [EntityType.USER]: USER_HOVER_CARD_CONFIG as HoverCardConfig,
  [EntityType.TEAM]: TEAM_HOVER_CARD_CONFIG as HoverCardConfig,
  [EntityType.ROLE]: ROLE_HOVER_CARD_CONFIG as HoverCardConfig,
  [EntityType.PERSONA]: PERSONA_HOVER_CARD_CONFIG as HoverCardConfig,
  [EntityType.BOT]: BOT_HOVER_CARD_CONFIG as HoverCardConfig,
  [EntityType.TEST_CASE]: TEST_CASE_HOVER_CARD_CONFIG as HoverCardConfig,
  [EntityType.TEST_SUITE]: TEST_SUITE_HOVER_CARD_CONFIG as HoverCardConfig,
  [EntityType.TEST_DEFINITION]:
    TEST_DEFINITION_HOVER_CARD_CONFIG as HoverCardConfig,
  [EntityType.INCIDENT]: INCIDENT_HOVER_CARD_CONFIG as HoverCardConfig,
  [EntityType.DATA_INSIGHT_CUSTOM_CHART]:
    DATA_INSIGHT_CHART_HOVER_CARD_CONFIG as HoverCardConfig,
  [EntityType.KPI]: KPI_HOVER_CARD_CONFIG as HoverCardConfig,
  [EntityType.EVENT_SUBSCRIPTION]: ALERT_HOVER_CARD_CONFIG as HoverCardConfig,
  [EntityType.LLM_MODEL]: LLM_MODEL_HOVER_CARD_CONFIG as HoverCardConfig,
  [EntityType.MCP_SERVER]: MCP_SERVER_HOVER_CARD_CONFIG as HoverCardConfig,
  [EntityType.AI_APPLICATION]:
    AI_APPLICATION_HOVER_CARD_CONFIG as HoverCardConfig,
  [EntityType.PROMPT_TEMPLATE]:
    PROMPT_TEMPLATE_HOVER_CARD_CONFIG as HoverCardConfig,
  [EntityType.CONTEXT_MEMORY]:
    CONTEXT_MEMORY_HOVER_CARD_CONFIG as HoverCardConfig,
  [EntityType.APPLICATION]: APP_HOVER_CARD_CONFIG as HoverCardConfig,
  [EntityType.TASK]: TASK_HOVER_CARD_CONFIG as HoverCardConfig,
  [EntityType.ANNOUNCEMENT]: ANNOUNCEMENT_HOVER_CARD_CONFIG as HoverCardConfig,
  [EntityType.KNOWLEDGE_PAGE]:
    KNOWLEDGE_PAGE_HOVER_CARD_CONFIG as HoverCardConfig,
  [EntityType.LEARNING_RESOURCE]:
    LEARNING_RESOURCE_HOVER_CARD_CONFIG as HoverCardConfig,
  ...Object.fromEntries(
    SERVICE_HOVER_CARD_TYPES.map((entityType) => [
      entityType,
      createServiceHoverCardConfig(entityType) as HoverCardConfig,
    ])
  ),
};
