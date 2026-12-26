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
import { ContentDraft } from '../../../generated/type/contentDraft';
import { KnowledgePage } from '../../../interface/knowledge-center.interface';
import { worker } from '../msw';

export interface DraftsServer {
  /** Each save the server accepted, in order. */
  saves: SaveContentDraft[];
  /** Saves a text that came with another request, and returns the draft it leaves. */
  save: (save: SaveContentDraft) => ContentDraft;
  /** The revision of each publish request. */
  published: string[];
  /** Saves a text as another person would, without this page knowing. */
  saveElsewhere: (content: string) => void;
  /** Refuses every save from now on as a lost connection would, until called with false. */
  setOffline: (isOffline: boolean) => void;
  /** Has a workflow hold what is published from now on until someone approves it. */
  holdForApproval: () => void;
}

/** Answers with no unpublished text, comments or suggestions, for tests about something else. */
export const serveNoContentDrafts = () =>
  worker.use(
    http.get('/api/v1/inlineReviews/agent', () =>
      HttpResponse.json({ available: false })
    ),
    http.get('/api/v1/inlineReviews/page/:id', () => HttpResponse.json([])),
    http.get('/api/v1/contentDrafts/page/:id', ({ params }) =>
      HttpResponse.json({
        entityId: params.id,
        base: 'published-0',
        publishedBase: 'published-0',
        content: '',
      })
    )
  );

/** The server cannot give the unpublished text of any article. */
export const failContentDrafts = () =>
  worker.use(
    http.get('/api/v1/contentDrafts/page/:id', () =>
      HttpResponse.json({ code: 500, message: 'Failed' }, { status: 500 })
    )
  );

/**
 * Serves the unpublished text of one article the way ContentDraftResource does: every save gives
 * a new revision, a save on an old one is refused with 412, and publishing ends the draft.
 */
export const serveContentDraft = (article: KnowledgePage): DraftsServer => {
  let publishedText = article.description ?? '';
  let publishCount = 0;
  let isOffline = false;
  let isHeld = false;
  let draft:
    | { content: string; base: string; startedAt: number; updatedAt: number }
    | undefined;
  const saves: SaveContentDraft[] = [];
  const published: string[] = [];
  const publishedBase = () => `published-${publishCount}`;
  const revision = () => (draft ? `revision-${saves.length}` : undefined);
  const current = (): ContentDraft => ({
    entityId: article.id,
    base: draft?.base ?? publishedBase(),
    content: draft?.content ?? publishedText,
    publishedBase: publishedBase(),
    revision: revision(),
    startedAt: draft?.startedAt,
    updatedAt: draft?.updatedAt,
  });
  const store = (save: SaveContentDraft) => {
    saves.push(save);
    const updatedAt = Date.now();
    draft = {
      content: save.content,
      base: save.base,
      startedAt: draft?.startedAt ?? updatedAt,
      updatedAt,
    };

    return current();
  };
  const path = `/api/v1/contentDrafts/page/${article.id}`;

  worker.use(
    http.get(path, () => HttpResponse.json(current())),
    http.put(path, async ({ request }) => {
      if (isOffline) {
        return HttpResponse.error();
      }
      const save = (await request.json()) as SaveContentDraft;
      if (save.revision !== revision()) {
        return HttpResponse.json(
          { code: 412, message: 'The draft was changed' },
          { status: 412 }
        );
      }

      return HttpResponse.json(store(save));
    }),
    http.post(`${path}/publish`, async ({ request }) => {
      const body = (await request.json()) as { revision: string };
      published.push(body.revision);
      if (isHeld) {
        return HttpResponse.json(current(), { status: 202 });
      }
      publishedText = draft?.content ?? publishedText;
      publishCount += 1;
      draft = undefined;

      return HttpResponse.json(current());
    }),
    http.delete(path, () => {
      draft = undefined;

      return new HttpResponse(null, { status: 204 });
    })
  );

  return {
    saves,
    save: store,
    saveElsewhere: (content) => void store({ content, base: publishedBase() }),
    published,
    setOffline: (next) => {
      isOffline = next;
    },
    holdForApproval: () => {
      isHeld = true;
    },
  };
};
