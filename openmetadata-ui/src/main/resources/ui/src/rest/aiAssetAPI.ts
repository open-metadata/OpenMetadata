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
import type { AIApplication } from '../generated/entity/ai/aiApplication';
import type { LlmModel } from '../generated/entity/ai/llmModel';
import type { MCPServer } from '../generated/entity/ai/mcpServer';
import type { PromptTemplate } from '../generated/entity/ai/promptTemplate';
import type { Include } from '../generated/type/include';
import { getEncodedFqn } from '../utils/StringUtils';
import APIClient from './axiosClient';

interface AiAssetParams {
  fields?: string;
  include?: Include;
}

const getAiAssetByName = async <T>(
  collection: string,
  fqn: string,
  params?: AiAssetParams
) => {
  const response = await APIClient.get<T>(
    `/${collection}/name/${getEncodedFqn(fqn)}`,
    { params }
  );

  return response.data;
};

export const getLlmModelByName = (fqn: string, params?: AiAssetParams) =>
  getAiAssetByName<LlmModel>('llmModels', fqn, params);

export const getMcpServerByName = (fqn: string, params?: AiAssetParams) =>
  getAiAssetByName<MCPServer>('mcpServers', fqn, params);

export const getAiApplicationByName = (fqn: string, params?: AiAssetParams) =>
  getAiAssetByName<AIApplication>('aiApplications', fqn, params);

export const getPromptTemplateByName = (fqn: string, params?: AiAssetParams) =>
  getAiAssetByName<PromptTemplate>('promptTemplates', fqn, params);
