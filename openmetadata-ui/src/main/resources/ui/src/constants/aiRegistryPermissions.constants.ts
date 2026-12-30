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
import { EntityType } from '../enums/entity.enum';
import { ResourceEntity } from '../enums/permissions.enum';
import type { RegistryAssetType } from '../rest/aiRegistryAPI';

export const REGISTRY_ENTITY_TYPES: Record<RegistryAssetType, EntityType> = {
  aiApplication: EntityType.AI_APPLICATION,
  llmModel: EntityType.LLM_MODEL,
  mcpServer: EntityType.MCP_SERVER,
  promptTemplate: EntityType.PROMPT_TEMPLATE,
  aiSkill: EntityType.AI_SKILL,
};

export const REGISTRY_RESOURCES: Record<RegistryAssetType, ResourceEntity> = {
  aiApplication: ResourceEntity.AI_APPLICATION,
  llmModel: ResourceEntity.LLM_MODEL,
  mcpServer: ResourceEntity.MCP_SERVER,
  promptTemplate: ResourceEntity.PROMPT_TEMPLATE,
  aiSkill: ResourceEntity.AI_SKILL,
};
