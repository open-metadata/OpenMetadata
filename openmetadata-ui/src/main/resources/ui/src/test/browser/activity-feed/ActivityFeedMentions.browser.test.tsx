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
 * playwright/e2e/Features/ActivityFeed.spec.ts, the "Mention notifications in
 * Notification Box" and "Chinese character encoding" suites: a reply
 * @mentions a user or #mentions an asset (with a Chinese name) from the
 * picker; the bell's Mentions tab names who mentioned the viewer and leads to
 * the asset's activity feed; a reaction's tooltip names the reactor. That a
 * reply's mention lists the conversation in the mentioned user's MENTIONS
 * feed is ConversationResourceIT's job.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import AuthenticatedAppRouter from '../../../components/AppRouter/AuthenticatedAppRouter';
import NavBar from '../../../components/NavBar/NavBar';
import { ReactionType } from '../../../generated/entity/feed/conversation';
import { USERS } from '../entity-matrix/entityMatrix';
import { ADMIN, Persona } from '../fixtures/personas';
import { serveSearch } from '../fixtures/search';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { currentUrl } from '../renderWithApp';
import { userRef } from '../tasks/taskServer';
import { ABOUT, plain } from '../tasks/tasksTab';
import { suiteTimeout } from '../timeouts';
import { conversationOf, FeedServer, serveFeed } from './feedServer';
import {
  feedList,
  openFeedTab,
  openTable,
  pickReaction,
  settled,
} from './feedTab';

const ME = userRef(ADMIN.user);
const REPLIER = userRef(USERS[0]);
const THREAD = 'Initial conversation thread for mention test';
const ENDPOINT = {
  id: '5e7d0e1a-0000-4000-8000-000000000001',
  name: '测试Endpoint-1',
  displayName: '测试Endpoint-1',
  fullyQualifiedName: 'pw_api_service.pw_collection.测试Endpoint-1',
  entityType: 'apiEndpoint',
  type: 'apiEndpoint',
};

const threadCard = () => feedList().filter({ hasText: THREAD });
const editor = () =>
  page
    .getByTestId('editor-wrapper')
    .getByCSS('[contenteditable="true"].ql-editor');

/** Opens the reply editor of the seeded thread. */
const openReplyEditor = async () => {
  await expect.element(threadCard()).toBeVisible();

  await userEvent.click(threadCard());
  await userEvent.click(page.getByTestId('comments-input-field').last());

  await expect.element(editor()).toBeVisible();

  await userEvent.click(editor());
};

const sendReply = async (feed: FeedServer, id: string) => {
  const posted = feed.replies(id).length;
  await userEvent.click(page.getByTestId('send-button'));

  await expect.poll(() => feed.replies(id)).toHaveLength(posted + 1);

  return feed.replies(id).at(-1)?.message ?? '';
};

const WITH_NAVBAR = (
  <>
    <NavBar />
    <AuthenticatedAppRouter />
  </>
);

describe('Mentions in the activity feed', suiteTimeout(150_000), () => {
  test('@mentioning a user in a reply posts the mention', async () => {
    const thread = conversationOf(1, ABOUT, ME, { message: THREAD });
    const feed = serveFeed([], [thread], ME);
    await openTable();
    await openFeedTab();
    await openReplyEditor();

    await userEvent.keyboard('Hey @');
    await userEvent.keyboard(USERS[1].name);
    const option = page.getByCSS(`[data-value="@${USERS[1].name}"]`);

    await expect.element(option.first()).toBeVisible();

    await userEvent.click(option.first());
    await userEvent.keyboard(', please look');
    const message = await sendReply(feed, thread.id);

    expect(message).toContain(`<#E::user::${USERS[1].name}|`);
    expect(plain(message)).toContain('please look');
  });

  test('#mentioning an asset with a Chinese name searches for it encoded and links it', async () => {
    const thread = conversationOf(1, ABOUT, ME, { message: THREAD });
    const feed = serveFeed([], [thread], ME);
    await openTable();
    const searches = serveSearch({
      dataAsset: [ENDPOINT],
      all: [ENDPOINT],
      apiEndpoint: [ENDPOINT],
    });
    await openFeedTab();
    await openReplyEditor();

    await userEvent.keyboard('Check #');
    await userEvent.keyboard(ENDPOINT.name);
    const option = page.getByCSS(
      `[data-value="#apiEndpoint/${ENDPOINT.name}"]`
    );

    await expect.element(option.first()).toBeVisible();

    expect(searches.some((q) => q.get('q')?.includes(ENDPOINT.name))).toBe(
      true
    );

    await userEvent.click(option.first());
    const message = await sendReply(feed, thread.id);

    // The link carries the name percent-encoded, so it survives the parser.
    expect(message).toContain(
      `<#E::apiEndpoint::pw_api_service.pw_collection.${encodeURIComponent(
        ENDPOINT.name
      )}|`
    );

    // The reply shows the asset by its decoded FQN, after a non-breaking space.
    const reply = page.getByTestId('feed-reply-card').filter({
      hasText: ENDPOINT.fullyQualifiedName,
    });

    await expect
      .element(reply.first().getByTestId('viewer-container'))
      .toHaveTextContent(
        new RegExp(`^Check\\s#${ENDPOINT.fullyQualifiedName}$`)
      );
  });

  test('the bell’s Mentions tab names who mentioned the viewer and opens the asset’s feed', async () => {
    const thread = conversationOf(1, ABOUT, ME, {
      message: THREAD,
      replies: [
        {
          id: '4e91e5ab-0000-4000-8000-000000000001',
          conversationId: conversationOf(1, ABOUT, ME).id,
          author: REPLIER,
          message: `Hey <#E::user::${ME.name}|[@${ME.name}](/users/${ME.name})>`,
          createdAt: Date.UTC(2026, 0, 2),
          updatedAt: Date.UTC(2026, 0, 2),
        },
      ],
      replyCount: 1,
    });
    const feed = serveFeed([], [thread], ME);
    worker.use(
      http.get('/api/v1/system/search/nlq', () => HttpResponse.json(false)),
      http.get('/api/v1/system/version', () =>
        HttpResponse.json({ version: '1.12.0' })
      )
    );
    await openTable({ router: WITH_NAVBAR });
    // Leave the table's feed so the link has somewhere to go.
    await userEvent.click(page.getByTestId('schema'));
    await networkIdle();

    await userEvent.click(page.getByTestId('task-notifications'));
    const box = page.getByCSS('.notification-box');

    await expect.element(box).toBeVisible();

    await settled();

    await userEvent.click(box.getByRole('tab', { name: /Mentions/ }));
    const item = box
      .getByRole('tabpanel', { name: 'Mentions' })
      .getByRole('listitem')
      .filter({ has: page.getByCSS('[data-testid^="notification-link-"]') });

    await expect.element(item).toHaveTextContent(REPLIER.name ?? '');

    expect(
      feed.conversationReads.some(
        (q) => q.get('filterType') === 'MENTIONS' && q.get('userId') === ME.id
      )
    ).toBe(true);
    expect(item.element().textContent).not.toContain(`${ME.name} `);

    await userEvent.click(item.getByCSS('[data-testid^="notification-link-"]'));

    await expect.poll(() => currentUrl()).toMatch(/\/activity_feed\/all/);
  });

  test('a reaction’s tooltip names the reactor by display name', async () => {
    const reactor: Persona = {
      ...ADMIN,
      user: { ...ADMIN.user, displayName: 'Updated Admin Name' },
    };
    const thread = conversationOf(1, ABOUT, ME, { message: THREAD });
    const feed = serveFeed(
      [],
      [thread],
      userRef({ ...reactor.user, displayName: 'Updated Admin Name' })
    );
    await openTable({ persona: reactor });
    await openFeedTab();
    const card = threadCard();

    await expect.element(card).toBeVisible();

    await userEvent.click(
      card
        .getByTestId('feed-card-footer')
        .filter({ has: page.getByTestId('reply-button') })
        .getByTestId('add-reactions')
    );
    await pickReaction('rocket');

    await expect
      .poll(() => feed.conversation(thread.id)?.reactions)
      .toEqual([
        expect.objectContaining({ reactionType: ReactionType.Rocket }),
      ]);

    await userEvent.hover(card.getByTestId('emoji-button').last());
    const tooltip = page.getByTestId('popover-content');

    await expect.element(tooltip).toHaveTextContent(/Updated Admin Name/);
    await expect.element(tooltip).toHaveTextContent(/reacted with/);
  });
});
