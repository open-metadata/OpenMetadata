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
import { CreateInlineReview } from '../generated/api/feed/createInlineReview';
import { DecideInlineReviews } from '../generated/api/feed/decideInlineReviews';
import { InlineReviewDecision } from '../generated/api/feed/inlineReviewDecision';
import { OpenReviewCount } from '../generated/api/feed/openReviewCount';
import { ReviewAgent } from '../generated/api/feed/reviewAgent';
import { InlineReview } from '../generated/entity/feed/inlineReview';
import APIClient from './axiosClient';

const getReviewsPath = (entityType: EntityType, entityId: string) =>
  `/inlineReviews/${entityType}/${entityId}`;

export const getInlineReviews = async (
  entityType: EntityType,
  entityId: string
) => {
  const response = await APIClient.get<InlineReview[]>(
    getReviewsPath(entityType, entityId)
  );

  return response.data;
};

/** How many comments and suggestions wait for a decision; an entity with none is left out. */
export const getOpenReviewCounts = async (
  entityType: EntityType,
  entityIds: string[]
) => {
  const params = new URLSearchParams(entityIds.map((id) => ['entityId', id]));
  const response = await APIClient.get<OpenReviewCount[]>(
    `/inlineReviews/${entityType}/openCounts`,
    { params }
  );

  return response.data;
};

export const postInlineReview = async (
  entityType: EntityType,
  entityId: string,
  data: CreateInlineReview
) => {
  const response = await APIClient.post<InlineReview>(
    getReviewsPath(entityType, entityId),
    data
  );

  return response.data;
};

export const postInlineReviewReply = async (
  entityType: EntityType,
  entityId: string,
  reviewId: string,
  message: string
) => {
  const response = await APIClient.post<InlineReview>(
    `${getReviewsPath(entityType, entityId)}/${reviewId}/replies`,
    { message }
  );

  return response.data;
};

export const getReviewAgent = async () => {
  const response = await APIClient.get<ReviewAgent>('/inlineReviews/agent');

  return response.data;
};

/** Gives the caller's own comment to the agent, which answers it with a suggestion. */
export const askAgentForSuggestion = async (
  entityType: EntityType,
  entityId: string,
  commentId: string
) => {
  const response = await APIClient.post<InlineReview>(
    `${getReviewsPath(entityType, entityId)}/${commentId}/agentSuggestion`
  );

  return response.data;
};

export const decideInlineReviews = async (
  entityType: EntityType,
  entityId: string,
  data: DecideInlineReviews
) => {
  const response = await APIClient.put<InlineReviewDecision>(
    `${getReviewsPath(entityType, entityId)}/decisions`,
    data
  );

  return response.data;
};
