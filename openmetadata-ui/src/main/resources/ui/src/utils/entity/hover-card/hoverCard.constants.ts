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
import type { ContextCardFamily } from '@openmetadata/ui-core-components';
import { EntityType } from '../../../enums/entity.enum';

/**
 * The design's family for every type, so a type with no hover-card config
 * still gets its family colour on the minimal card. Unlisted types are
 * services and hierarchy (gray-blue), the neutral family.
 */
export const HOVER_CARD_FAMILY_BY_TYPE: Partial<
  Record<string, ContextCardFamily>
> = {
  [EntityType.TABLE]: 'data',
  [EntityType.TABLE_COLUMN]: 'data',
  [EntityType.TOPIC]: 'data',
  [EntityType.DASHBOARD]: 'data',
  [EntityType.CHART]: 'data',
  [EntityType.PIPELINE]: 'data',
  [EntityType.CONTAINER]: 'data',
  [EntityType.SEARCH_INDEX]: 'data',
  [EntityType.DASHBOARD_DATA_MODEL]: 'data',
  [EntityType.STORED_PROCEDURE]: 'data',
  [EntityType.API_ENDPOINT]: 'data',
  [EntityType.API_COLLECTION]: 'data',
  [EntityType.QUERY]: 'data',
  [EntityType.METRIC]: 'data',
  [EntityType.MLMODEL]: 'data',
  [EntityType.DIRECTORY]: 'data',
  [EntityType.FILE]: 'data',
  [EntityType.SPREADSHEET]: 'data',
  [EntityType.WORKSHEET]: 'data',
  [EntityType.GLOSSARY]: 'governance',
  [EntityType.GLOSSARY_TERM]: 'governance',
  [EntityType.CLASSIFICATION]: 'governance',
  [EntityType.TAG]: 'governance',
  [EntityType.DOMAIN]: 'governance',
  [EntityType.DATA_PRODUCT]: 'governance',
  [EntityType.DATA_CONTRACT]: 'governance',
  [EntityType.POLICY]: 'governance',
  [EntityType.ONTOLOGY_CONCEPT]: 'governance',
  [EntityType.USER]: 'people',
  [EntityType.TEAM]: 'people',
  [EntityType.ROLE]: 'people',
  [EntityType.PERSONA]: 'people',
  [EntityType.TEST_CASE]: 'quality',
  [EntityType.TEST_SUITE]: 'quality',
  [EntityType.TEST_DEFINITION]: 'quality',
  [EntityType.INCIDENT]: 'quality',
  [EntityType.KPI]: 'quality',
  [EntityType.EVENT_SUBSCRIPTION]: 'quality',
  [EntityType.ALERT]: 'quality',
  [EntityType.DATA_INSIGHT_CHART]: 'quality',
  [EntityType.DATA_INSIGHT_CUSTOM_CHART]: 'quality',
  [EntityType.BOT]: 'ai',
  [EntityType.LLM_MODEL]: 'ai',
  [EntityType.MCP_SERVER]: 'ai',
  [EntityType.AI_APPLICATION]: 'ai',
  [EntityType.PROMPT_TEMPLATE]: 'ai',
  [EntityType.CONTEXT_MEMORY]: 'ai',
  [EntityType.APPLICATION]: 'app',
  [EntityType.APP_MARKET_PLACE_DEFINITION]: 'app',
  [EntityType.KNOWLEDGE_PAGE]: 'app',
  [EntityType.TASK]: 'app',
  [EntityType.ANNOUNCEMENT]: 'app',
  [EntityType.LEARNING_RESOURCE]: 'app',
};

export const DEFAULT_HOVER_CARD_FAMILY: ContextCardFamily = 'service';

/** The entity itself rarely changes while a page is open; hovering again reuses it. */
export const HOVER_CARD_ENTITY_STALE_TIME_MS = 5 * 60_000;

/** Test results and profiles move faster, so a live fact is re-checked after a minute. */
export const HOVER_CARD_FACT_STALE_TIME_MS = 60_000;

/** An unused card is dropped from the query cache after this; see the cache decision record. */
export const HOVER_CARD_GC_TIME_MS = 10 * 60_000;

export const HOVER_CARD_QUERY_KEY = 'entity-hover-card';

/** Fields for types without a config: what the old popover asked for, so their requests do not change. */
export const MINIMAL_HOVER_CARD_FIELDS = 'tags,owners';
