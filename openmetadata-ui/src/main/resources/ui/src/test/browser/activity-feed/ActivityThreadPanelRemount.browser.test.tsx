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

/**
 * Regression for the activity-feed drawer (`ActivityThreadPanel`) infinite-scroll
 * break: when a task/conversation card is opened (list -> detail) and the user
 * presses Back, the sentinel `<div ref>` is unmounted and remounted (a brand-new
 * DOM node) while `useElementInView`'s host stays mounted. With a stable
 * `observerOptions` constant the hook's observer effect must re-run and
 * re-observe the new node, or pagination stays dead for the rest of the drawer
 * session.
 *
 * End-to-end check (real Chromium + real IntersectionObserver + MSW): open an
 * article's activity drawer, load conversation page 2 by scrolling the sentinel,
 * open a conversation (sentinel unmounts), press Back (sentinel remounts), scroll
 * again and assert page 3 loads.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { ConversationSource } from '../../../generated/entity/feed/conversation';
import { makeArticle, servePages } from '../fixtures/knowledgePages';
import { ADMIN } from '../fixtures/personas';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';

const ARTICLE = makeArticle(1, {
  name: 'pw_drawer_article',
  fullyQualifiedName: 'pw_drawer_article',
  displayName: 'PW Drawer Article',
});

const AUTHOR = {
  id: 'author-1',
  type: 'user' as const,
  name: 'admin',
  displayName: 'Admin',
};

const conversation = (i: number) => ({
  id: `conversation-${i}`,
  about: `<#E::knowledgePage::${ARTICLE.fullyQualifiedName}::description>`,
  entityRef: {
    id: ARTICLE.id,
    type: 'knowledgePage',
    name: ARTICLE.name,
    fullyQualifiedName: ARTICLE.fullyQualifiedName,
  },
  createdBy: AUTHOR,
  message: `Conversation ${i} message`,
  source: ConversationSource.User,
  reactions: [],
  replies: [],
  replyCount: 0,
  resolved: false,
  createdAt: Date.UTC(2026, 0, i),
  updatedAt: Date.UTC(2026, 0, i),
});

// 15 cards per page exceeds the 900px-tall test viewport, so the sentinel sits
// below the fold and each page is gated on an explicit scroll. Without that,
// the sentinel stays in view and react-query auto-loads every page on page 1's
// scroll — masking the remount bug for both old and new hook.
const PAGE_SIZE = 15;
const conversationsPage = (start: number, after?: string) => ({
  data: Array.from({ length: PAGE_SIZE }, (_, k) => conversation(start + k)),
  paging: after ? { after, total: 45 } : { total: 45 },
});

/** GET /api/v1/conversations returns paged keyset-cursored responses, recorded. */
const serveConversations = () => {
  const requests: URL[] = [];
  worker.use(
    http.get('/api/v1/users/name/:name', () => HttpResponse.json(ADMIN.user)),
    http.get('/api/v1/conversations', ({ request }) => {
      const url = new URL(request.url);
      requests.push(url);
      const after = url.searchParams.get('after');

      if (after === 'cursor-2') {
        return HttpResponse.json(conversationsPage(16, 'cursor-3'));
      }
      if (after === 'cursor-3') {
        // Last page: no further cursor.
        return HttpResponse.json({ data: [conversation(31)], paging: {} });
      }

      return HttpResponse.json(conversationsPage(1, 'cursor-2'));
    })
  );

  return requests;
};

/** Scrolls the drawer sentinel into the viewport so IntersectionObserver fires.
 * Browser-mode tests run in the page, so `document` is available directly. */
const scrollSentinelIntoView = async () => {
  document.getElementById('observer-element')?.scrollIntoView({ block: 'end' });
  await networkIdle();
};

const waitForConversation = async (i: number) => {
  await expect
    .element(
      page.getByTestId('message-container').filter({
        hasText: `Conversation ${i} message`,
      }),
      { timeout: scaled(30_000) }
    )
    .toBeVisible();
};

describe(
  'Activity feed drawer remount pagination',
  suiteTimeout(180_000),
  () => {
    test(
      're-observes the sentinel after opening a conversation and pressing Back',
      async () => {
        servePages([ARTICLE]);
        const requests = serveConversations();

        await renderApp(
          `/context-center/articles/${ARTICLE.fullyQualifiedName}`,
          ADMIN.user
        );

        // Wait for the article header, then open the activity drawer.
        await expect
          .element(page.getByTestId('article-detail-header'), {
            timeout: scaled(60_000),
          })
          .toBeVisible();

        await userEvent.click(page.getByTestId('conversation'));

        // Drawer opens on the Conversations tab; page 1 loads. The sentinel div
        // is zero-height when the list is loaded, so assert presence, not visibility.
        await waitForConversation(1);

        await expect
          .element(page.getByTestId('observer-element'))
          .toBeInTheDocument();

        // Scroll the sentinel into the viewport -> page 2 (after=cursor-2) loads.
        await scrollSentinelIntoView();
        await waitForConversation(16);

        expect(requests.map((url) => url.searchParams.get('after'))).toContain(
          'cursor-2'
        );
        // Page 3 must NOT have loaded yet: the sentinel is below the fold after
        // page 2, so it will only load on the post-remount scroll. If page 3
        // already fired here, the test is not isolating the remount bug.
        expect(
          requests.map((url) => url.searchParams.get('after'))
        ).not.toContain('cursor-3');

        // Open the first conversation (Reply) -> detail view; sentinel unmounts.
        await userEvent.click(page.getByTestId('reply-button').first());

        await expect
          .element(page.getByTestId('thread-back'), { timeout: scaled(30_000) })
          .toBeVisible();
        await expect
          .element(page.getByTestId('observer-element'))
          .not.toBeInTheDocument();

        // Press Back -> list re-renders with a remounted sentinel.
        await userEvent.click(page.getByTestId('thread-back'));
        await waitForConversation(1);

        await expect
          .element(page.getByTestId('observer-element'), {
            timeout: scaled(30_000),
          })
          .toBeInTheDocument();

        // Scroll the new sentinel into view -> page 3 (after=cursor-3) loads.
        // Pre-fix the remounted sentinel is never re-observed, so this never fires.
        await scrollSentinelIntoView();
        await waitForConversation(31);

        expect(requests.map((url) => url.searchParams.get('after'))).toContain(
          'cursor-3'
        );
      },
      scaled(150_000)
    );
  }
);
