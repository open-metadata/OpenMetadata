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
import { EntityType } from '../enums/entity.enum';
import { ExplorePageTabs } from '../enums/Explore.enum';
import { SearchIndex } from '../enums/search.enum';

export const AI_REGISTRY_ASSETS_BY_INDEX = {
  [SearchIndex.AI_APPLICATION]: {
    entityType: EntityType.AI_APPLICATION,
    settingsPath: 'aiApplications',
    searchIndex: SearchIndex.AI_APPLICATION,
    labelKey: 'label.ai-application',
    tab: ExplorePageTabs.AI_APPLICATION,
  },
  [SearchIndex.LLM_MODEL]: {
    entityType: EntityType.LLM_MODEL,
    settingsPath: 'llmModels',
    searchIndex: SearchIndex.LLM_MODEL,
    labelKey: 'label.llm-model',
    tab: ExplorePageTabs.LLM_MODEL,
  },
  [SearchIndex.MCP_SERVER]: {
    entityType: EntityType.MCP_SERVER,
    settingsPath: 'mcpServers',
    searchIndex: SearchIndex.MCP_SERVER,
    labelKey: 'label.mcp-server',
    tab: ExplorePageTabs.MCP_SERVER,
  },
  [SearchIndex.PROMPT_TEMPLATE]: {
    entityType: EntityType.PROMPT_TEMPLATE,
    settingsPath: 'promptTemplates',
    searchIndex: SearchIndex.PROMPT_TEMPLATE,
    labelKey: 'label.prompt-template',
    tab: ExplorePageTabs.PROMPT_TEMPLATE,
  },
  [SearchIndex.AI_SKILL]: {
    entityType: EntityType.AI_SKILL,
    settingsPath: 'aiSkills',
    searchIndex: SearchIndex.AI_SKILL,
    labelKey: 'label.ai-skill',
    tab: ExplorePageTabs.AI_SKILL,
  },
} as const;

export const AI_REGISTRY_ASSETS = Object.values(AI_REGISTRY_ASSETS_BY_INDEX);

export type AIRegistryEntityType =
  (typeof AI_REGISTRY_ASSETS)[number]['entityType'];

export const isAIRegistryEntityType = (
  value: string
): value is AIRegistryEntityType =>
  AI_REGISTRY_ASSETS.some(({ entityType }) => entityType === value);
