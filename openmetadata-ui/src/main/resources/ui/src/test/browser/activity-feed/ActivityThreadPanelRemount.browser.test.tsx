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
// Enough pages that one is always left to load after Back. When a page lands,
// the observer can still report the sentinel in view, and then one more page
// loads on its own.
const PAGE_COUNT = 10;

const conversationsPage = (pageNumber: number) => ({
  data: Array.from({ length: PAGE_SIZE }, (_, k) =>
    conversation((pageNumber - 1) * PAGE_SIZE + k + 1)
  ),
  paging:
    pageNumber < PAGE_COUNT
      ? { after: `cursor-${pageNumber + 1}`, total: PAGE_SIZE * PAGE_COUNT }
      : { total: PAGE_SIZE * PAGE_COUNT },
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

      return HttpResponse.json(
        conversationsPage(after ? Number(after.replace('cursor-', '')) : 1)
      );
    })
  );

  return requests;
};

const nextPageRequestCount = (requests: URL[]) =>
  requests.filter((url) => url.searchParams.get('after')).length;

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

        expect(nextPageRequestCount(requests)).toBeGreaterThan(0);

        // Open the first conversation (Reply) -> detail view; sentinel unmounts.
        await userEvent.click(page.getByTestId('reply-button').first());

        await expect
          .element(page.getByTestId('thread-back'), { timeout: scaled(30_000) })
          .toBeVisible();
        await expect
          .element(page.getByTestId('observer-element'))
          .not.toBeInTheDocument();

        // The detail view has no sentinel, so no page can load from here on.
        // Only a re-observed sentinel after Back can add a request.
        await networkIdle();
        const requestsBeforeBack = nextPageRequestCount(requests);

        // Press Back -> list re-renders with a remounted sentinel.
        await userEvent.click(page.getByTestId('thread-back'));
        await waitForConversation(1);

        await expect
          .element(page.getByTestId('observer-element'), {
            timeout: scaled(30_000),
          })
          .toBeInTheDocument();

        // Scroll the new sentinel into view -> the next page loads.
        // Pre-fix the remounted sentinel is never re-observed, so this never fires.
        await scrollSentinelIntoView();

        await expect
          .poll(() => nextPageRequestCount(requests), {
            timeout: scaled(30_000),
          })
          .toBeGreaterThan(requestsBeforeBack);
      },
      scaled(150_000)
    );
  }
);
