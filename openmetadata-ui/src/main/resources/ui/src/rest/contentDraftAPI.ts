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
import { SaveContentDraft } from '../generated/api/data/saveContentDraft';
import { ContentDraft } from '../generated/type/contentDraft';
import { KnowledgePage } from '../interface/knowledge-center.interface';
import APIClient from './axiosClient';

const getDraftPath = (entityType: EntityType, entityId: string) =>
  `/contentDrafts/${entityType}/${entityId}`;

export const getContentDraft = async (
  entityType: EntityType,
  entityId: string
) => {
  const response = await APIClient.get<ContentDraft>(
    getDraftPath(entityType, entityId)
  );

  return response.data;
};

export const saveContentDraft = async (
  entityType: EntityType,
  entityId: string,
  data: SaveContentDraft
) => {
  const response = await APIClient.put<ContentDraft>(
    getDraftPath(entityType, entityId),
    data
  );

  return response.data;
};

export const publishContentDraft = async (
  entityType: EntityType,
  entityId: string,
  revision: string
) => {
  const response = await APIClient.post<KnowledgePage>(
    `${getDraftPath(entityType, entityId)}/publish`,
    { revision }
  );

  return response.data;
};

export const discardContentDraft = async (
  entityType: EntityType,
  entityId: string
) => {
  await APIClient.delete(getDraftPath(entityType, entityId));
};

/** The Markdown an agent gets when it reads this article. */
export const getArticleMarkdown = async (id: string) => {
  const response = await APIClient.get<string>(
    `/contextCenter/pages/${id}/markdown`,
    { headers: { Accept: 'text/markdown' }, responseType: 'text' }
  );

  return response.data;
};
