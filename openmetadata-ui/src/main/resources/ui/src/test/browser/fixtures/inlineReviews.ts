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

import { http, HttpResponse } from 'msw';
import { SaveContentDraft } from '../../../generated/api/data/saveContentDraft';
import { CreateInlineReview } from '../../../generated/api/feed/createInlineReview';
import { DecideInlineReviews } from '../../../generated/api/feed/decideInlineReviews';
import {
  InlineReview,
  Kind,
  Status,
} from '../../../generated/entity/feed/inlineReview';
import { KnowledgePage } from '../../../interface/knowledge-center.interface';
import { worker } from '../msw';
import { uid } from './entities';
import { ADMIN_USER } from './user';

const AUTHOR = { id: ADMIN_USER.id, type: 'user', name: ADMIN_USER.name };

/** An open comment as `GET /inlineReviews/page/{id}` returns it. */
export const makeComment = (
  index: number,
  quote: string,
  overrides: Partial<InlineReview> = {}
): InlineReview => ({
  id: uid('a771c4e1', index),
  entityId: '',
  kind: Kind.Comment,
  status: Status.Open,
  anchor: { quote },
  author: AUTHOR,
  createdAt: Date.now(),
  message: `Comment ${index}`,
  replies: [],
  ...overrides,
});

export const makeSuggestion = (
  index: number,
  quote: string,
  replacement: string,
  overrides: Partial<InlineReview> = {}
): InlineReview =>
  makeComment(index, quote, {
    kind: Kind.Suggestion,
    replacement,
    message: undefined,
    ...overrides,
  });

export interface ReviewsServer {
  creates: CreateInlineReview[];
  decisions: DecideInlineReviews[];
  /** How many writes failed. */
  getFailedCount: () => number;
  /** Makes every write fail as it does without a connection. */
  setOffline: (isOffline: boolean) => void;
  /** Answers decisions the way the server does when the text changed in the meantime. */
  refuseDecisions: () => void;
}

/**
 * Serves the comments and suggestions of one article the way InlineReviewResource does. A
 * decision that comes with a text saves it through `saveDraft`, in the same step.
 */
export const serveInlineReviews = (
  article: KnowledgePage,
  initial: InlineReview[] = [],
  saveDraft: (draft: SaveContentDraft) => unknown = () => undefined
): ReviewsServer => {
  let reviews = initial;
  let isOffline = false;
  let isRefusing = false;
  let failedCount = 0;
  const creates: CreateInlineReview[] = [];
  const decisions: DecideInlineReviews[] = [];
  const path = `/api/v1/inlineReviews/page/${article.id}`;

  worker.use(
    http.get('/api/v1/inlineReviews/agent', () =>
      HttpResponse.json({ available: false })
    ),
    http.post(`${path}/:id/agentSuggestion`, ({ params }) => {
      const comment = reviews.find(({ id }) => id === params.id);
      const suggestion: InlineReview = {
        ...makeSuggestion(200, comment?.anchor.quote ?? '', 'agent words'),
        byAgent: true,
        message: 'The agent says why.',
      };
      reviews = [...reviews, suggestion];

      return HttpResponse.json(suggestion, { status: 201 });
    }),
    http.get(path, () => HttpResponse.json(reviews)),
    http.post(path, async ({ request }) => {
      if (isOffline) {
        failedCount += 1;

        return HttpResponse.error();
      }
      const create = (await request.json()) as CreateInlineReview;
      creates.push(create);
      const created: InlineReview = {
        ...makeComment(100 + creates.length, create.anchor.quote),
        message: undefined,
        ...create,
      };
      reviews = [...reviews, created];

      return HttpResponse.json(created, { status: 201 });
    }),
    http.post(`${path}/:id/replies`, async ({ params, request }) => {
      const { message } = (await request.json()) as { message: string };
      reviews = reviews.map((review) =>
        review.id === params.id
          ? {
              ...review,
              replies: [
                ...(review.replies ?? []),
                {
                  id: uid('a771c4e2', (review.replies?.length ?? 0) + 1),
                  author: AUTHOR,
                  createdAt: Date.now(),
                  message,
                },
              ],
            }
          : review
      );

      return HttpResponse.json(reviews.find(({ id }) => id === params.id));
    }),
    http.put(`${path}/decisions`, async ({ request }) => {
      if (isRefusing) {
        failedCount += 1;

        return HttpResponse.json({ code: 412 }, { status: 412 });
      }
      const decision = (await request.json()) as DecideInlineReviews;
      decisions.push(decision);
      const draft = decision.draft && saveDraft(decision.draft);
      reviews = reviews.map((review) =>
        decision.ids.includes(review.id)
          ? { ...review, status: decision.status, decidedAt: Date.now() }
          : review
      );

      return HttpResponse.json({
        reviews: reviews.filter(({ id }) => decision.ids.includes(id)),
        draft,
      });
    })
  );

  return {
    creates,
    decisions,
    getFailedCount: () => failedCount,
    setOffline: (next) => {
      isOffline = next;
    },
    refuseDecisions: () => {
      isRefusing = true;
    },
  };
};
