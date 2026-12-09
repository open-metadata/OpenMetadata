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
 * playwright/e2e/Features/ActivityFeed.spec.ts, the "activity + conversation
 * merge (regression #25894)" and "conversation actions" suites: a table's
 * Activity Feeds & Tasks › All lists its change events and its conversations
 * together, newest first and selected, counted once; replies and reactions go
 * to the item they were made on. What the server stores, and that replies to
 * two activities stay apart, are ActivityResourceIT's and
 * ConversationResourceIT's job.
 */
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { ADMIN } from '../fixtures/personas';
import { networkIdle } from '../network';
import { userRef } from '../tasks/taskServer';
import { ABOUT } from '../tasks/tasksTab';
import { scaled, suiteTimeout } from '../timeouts';
import {
  activityOf,
  conversationOf,
  FeedServer,
  serveFeed,
} from './feedServer';
import {
  feedList,
  openFeedTab,
  openTable,
  pickReaction,
  settled,
} from './feedTab';

const ME = userRef(ADMIN.user);
// Oldest to newest: the activity is the newest item, so it is auto-selected.
const CONVERSATION = conversationOf(1, ABOUT, ME, {
  message: 'Merge regression conversation',
});
const CONVERSATION_2 = conversationOf(2, ABOUT, ME, {
  message: 'Second regression conversation',
});
const ACTIVITY = activityOf(3, ABOUT, ME, {
  summary: 'Merge regression activity',
  newValue: 'Merge regression activity',
});

const cardOf = (text: string) => feedList().filter({ hasText: text });
const activityPanel = () => page.getByCSS('#activity-panel');

const openMerged = async (): Promise<FeedServer> => {
  const feed = serveFeed([ACTIVITY], [CONVERSATION, CONVERSATION_2], ME);
  await openTable();
  await openFeedTab();

  // Both kinds arrive from separate requests; wait for both before acting.
  await expect.element(cardOf(CONVERSATION.message ?? '')).toBeVisible();
  await expect.element(cardOf(ACTIVITY.summary ?? '')).toBeVisible();

  return feed;
};

describe('A table’s merged activity feed', suiteTimeout(150_000), () => {
  test('All shows both the change event and the conversations', async () => {
    await openMerged();

    expect(feedList().elements()).toHaveLength(3);
  });

  test('a change event, once selected, shows its reply editor', async () => {
    await openMerged();

    await userEvent.click(cardOf(ACTIVITY.summary ?? ''));

    await expect
      .element(activityPanel().getByTestId('comments-input-field'))
      .toBeVisible();
  });

  test('replying to a conversation posts one reply to that thread only', async () => {
    const feed = await openMerged();
    await userEvent.click(cardOf(CONVERSATION.message ?? ''));
    await userEvent.click(page.getByTestId('comments-input-field').last());
    const editor = page
      .getByTestId('editor-wrapper')
      .getByCSS('[contenteditable="true"].ql-editor');

    await expect.element(editor).toBeVisible();

    await userEvent.click(editor);
    await userEvent.keyboard('Isolated reply');
    await userEvent.click(page.getByTestId('send-button'));

    await expect
      .element(page.getByText('Isolated reply').first())
      .toBeVisible();

    await networkIdle();

    expect(feed.writes).toEqual([
      `POST /conversations/${CONVERSATION.id}/replies`,
    ]);
    expect(feed.replies(CONVERSATION_2.id)).toEqual([]);
    expect(feedList().elements()).toHaveLength(3);
  });

  test('the Tasks tab does not fetch the activity list', async () => {
    const feed = await openMerged();
    const listReads = () =>
      feed.activityReads.filter((query) => query.get('limit') !== '0');

    expect(listReads()).toHaveLength(1);

    await userEvent.click(
      page
        .getByTestId('global-setting-left-panel')
        .getByRole('button', { name: /tasks/i })
    );

    await expect
      .element(page.getByText(/Great News/i), { timeout: scaled(30_000) })
      .toBeVisible();

    await networkIdle();

    expect(listReads()).toHaveLength(1);
  });

  test('the All badge, the tab header and the list agree on the count', async () => {
    await openMerged();

    await expect
      .element(
        page.getByTestId('left-panel-all-count').getByTestId('filter-count')
      )
      .toHaveTextContent(/^3$/);
    await expect
      .element(
        page
          .getByRole('tab', { name: /activity feeds & tasks/i })
          .getByTestId('count')
      )
      .toHaveTextContent(/^3$/);
  });

  test('the newest item is selected on load', async () => {
    await openMerged();

    await expect
      .element(feedList().first().getByCSS('.is-active'))
      .toBeVisible();

    expect(
      page
        .getByCSS('#feedData [data-testid="message-container"] .is-active')
        .elements()
    ).toHaveLength(1);
    await expect
      .element(feedList().first())
      .toHaveTextContent(ACTIVITY.summary ?? '');
  });

  test('reacting to an activity updates its reactions in the right panel', async () => {
    const feed = await openMerged();
    await userEvent.click(cardOf(ACTIVITY.summary ?? ''));

    await expect.element(activityPanel()).toBeVisible();

    await userEvent.click(activityPanel().getByTestId('add-reactions').first());
    await pickReaction('hooray');

    await expect
      .element(activityPanel().getByTestId('feed-reaction-container'))
      .toHaveTextContent('🎉');

    expect(feed.writes).toEqual([
      `PUT /activity/${ACTIVITY.id}/reaction/hooray`,
    ]);
  });

  test('a conversation’s menu offers only Edit and Delete, and its comment icon opens the reply drawer', async () => {
    await openMerged();
    const card = cardOf(CONVERSATION.message ?? '');

    await userEvent.click(card.getByTestId('conversation-actions'));

    await expect.element(page.getByRole('menuitem').first()).toBeVisible();

    expect(
      page
        .getByRole('menuitem')
        .elements()
        .map((item) => item.textContent)
    ).toEqual(['Edit', 'Delete']);

    await userEvent.keyboard('{Escape}');

    await expect.element(page.getByRole('menuitem')).not.toBeInTheDocument();

    await userEvent.click(card.getByTestId('reply-button'));
    const drawer = page.getByTestId('activity-feed-drawer');

    await expect
      .element(drawer.getByTestId('comments-input-field'))
      .toBeVisible();

    await settled();

    expect(drawer.getByCSS('[contenteditable="true"]').elements()).toEqual([]);

    await userEvent.click(drawer.getByTestId('comments-input-field'));

    await expect
      .element(drawer.getByCSS('[contenteditable="true"]'))
      .toHaveFocus();
  });
});
