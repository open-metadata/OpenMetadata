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
  /** Keeps failing writes waiting for their failure until the returned function is called. */
  holdFailures: () => () => void;
  /** Keeps new comments and suggestions waiting to be stored until the returned function is called. */
  holdCreates: () => () => void;
  /** Answers every new comment and suggestion with this status. */
  refuseCreates: (status: number) => void;
  /** Answers decisions as when the text changed in the meantime, or with `status`, until called. */
  refuseDecisions: (status?: number) => () => void;
  /** Rejects one as another person would, without this page knowing; deciding it again is refused. */
  rejectElsewhere: (id: string) => void;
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
  let failure = Promise.resolve();
  let storing = Promise.resolve();
  let decisionRefusal: number | undefined;
  let createRefusal: number | undefined;
  let decidedElsewhere: string | undefined;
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
      const quote = comment?.anchor.quote;
      const answer: InlineReview = quote
        ? {
            ...makeSuggestion(200, quote, 'agent words'),
            byAgent: true,
            message: 'The agent says why.',
          }
        : makeComment(200, '', {
            byAgent: true,
            message: 'The retention period is missing.',
          });
      reviews = [...reviews, answer];

      return HttpResponse.json([answer], { status: 201 });
    }),
    http.get(path, () => HttpResponse.json(reviews)),
    http.post(path, async ({ request }) => {
      if (isOffline) {
        failedCount += 1;
        await failure;

        return HttpResponse.error();
      }
      if (createRefusal) {
        failedCount += 1;

        return HttpResponse.json(
          { code: createRefusal, message: 'Not allowed' },
          { status: createRefusal }
        );
      }
      const create = (await request.json()) as CreateInlineReview;
      creates.push(create);
      const index = creates.length;
      await storing;
      const created: InlineReview = {
        ...makeComment(100 + index, create.anchor.quote),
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
      if (decisionRefusal) {
        failedCount += 1;
        await failure;

        return HttpResponse.json(
          { code: decisionRefusal, message: 'Not stored' },
          { status: decisionRefusal }
        );
      }
      const decision = (await request.json()) as DecideInlineReviews;
      const isDecided = reviews.some(
        ({ id, status }) =>
          decision.ids.includes(id) &&
          id === decidedElsewhere &&
          status !== Status.Open
      );
      if (isDecided) {
        failedCount += 1;

        return HttpResponse.json(
          { code: 409, message: 'This was already decided' },
          { status: 409 }
        );
      }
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
    holdFailures: () => {
      let release = () => undefined as void;
      failure = new Promise((resolve) => {
        release = resolve;
      });

      return () => release();
    },
    holdCreates: () => {
      let release = () => undefined as void;
      storing = new Promise((resolve) => {
        release = resolve;
      });

      return () => release();
    },
    refuseCreates: (status) => {
      createRefusal = status;
    },
    rejectElsewhere: (id) => {
      decidedElsewhere = id;
      reviews = reviews.map((review) =>
        review.id === id ? { ...review, status: Status.Rejected } : review
      );
    },
    refuseDecisions: (status = 412) => {
      decisionRefusal = status;

      return () => {
        decisionRefusal = undefined;
      };
    },
  };
};
