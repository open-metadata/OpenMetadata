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
 * playwright/e2e/Features/ActivityAPI.spec.ts, the entity-page suites: a
 * table's change event renders with its actor and a link to the table; a
 * reaction is added and removed; the detail panel takes a comment, which is
 * posted to the activity's own replies, and a reply is edited, reacted to and
 * deleted there without reaching another activity about the same table. That
 * the server keeps each activity's replies apart, and stores reactions per
 * user, is ActivityResourceIT's job.
 */
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { ADMIN, Persona } from '../fixtures/personas';
import { networkIdle } from '../network';
import { userRef } from '../tasks/taskServer';
import { ABOUT, plain } from '../tasks/tasksTab';
import { suiteTimeout } from '../timeouts';
import { activityOf, FeedServer, serveFeed } from './feedServer';
import {
  feedList,
  openFeedTab,
  openTable,
  pickReaction,
  reactionChip,
  settled,
} from './feedTab';

const ADMIN_NAMED: Persona = {
  ...ADMIN,
  user: { ...ADMIN.user, displayName: 'Admin Display' },
};
const ME = userRef(ADMIN_NAMED.user);
const FIRST = activityOf(1, ABOUT, ME, {
  summary: 'First isolated activity',
  newValue: 'First isolated activity',
});
const SECOND = activityOf(2, ABOUT, ME, {
  summary: 'Second isolated activity',
  newValue: 'Second isolated activity',
});

// The leaf card: an open thread nests a second message-container for its composer.
const cardOf = (text: string) =>
  feedList()
    .filter({ hasText: text })
    .filter({ hasNot: page.getByTestId('comments-input-field') });
const panel = () => page.getByCSS('#activity-panel');
const replyCard = (text: string) =>
  page.getByTestId('feed-reply-card').filter({ hasText: text });

/** Opens the Edit / Delete menu of the reply showing `text`. */
const openActions = async (text: string) => {
  await userEvent.click(replyCard(text).getByTestId('conversation-actions'));

  await expect.element(page.getByRole('menuitem').first()).toBeVisible();

  await settled();
};

const openFeed = async (): Promise<FeedServer> => {
  const feed = serveFeed([FIRST, SECOND], [], ME);
  await openTable({ persona: ADMIN_NAMED });
  await openFeedTab();

  await expect.element(cardOf(FIRST.summary ?? '')).toBeVisible();
  await expect.element(cardOf(SECOND.summary ?? '')).toBeVisible();

  return feed;
};

const openActivity = async (text: string) => {
  await userEvent.click(cardOf(text));

  await expect.element(panel()).toHaveTextContent(text);
};

const postComment = async (feed: FeedServer, id: string, text: string) => {
  const posted = feed.replies(id).length;
  await userEvent.click(panel().getByTestId('comments-input-field'));
  const editor = panel()
    .getByTestId('editor-wrapper')
    .getByCSS('[contenteditable="true"].ql-editor');

  await expect.element(editor).toBeVisible();

  await userEvent.click(editor);
  await userEvent.keyboard(text);
  await userEvent.click(panel().getByTestId('send-button'));

  await expect.poll(() => feed.replies(id)).toHaveLength(posted + 1);
  await expect.element(replyCard(text)).toBeVisible();
};

describe('A table’s activity items', suiteTimeout(150_000), () => {
  test('a description change renders with a link to its actor and to the table', async () => {
    await openFeed();
    const card = cardOf(FIRST.summary ?? '');

    await expect.element(card).toHaveTextContent(/conversation/i);
    await expect
      .element(card.getByRole('link', { name: ME.name, exact: true }))
      .toHaveAttribute('href', `/users/${ME.name}`);

    const link = card.getByCSS('a[href*="/table/"]').first();

    await expect.element(link).toBeVisible();

    expect(link.element().getAttribute('href')).toContain(ABOUT.name);
  });

  test('a reaction is added and then removed', async () => {
    const feed = await openFeed();
    const card = cardOf(FIRST.summary ?? '');
    const thumbsUp = reactionChip(card, '+1');
    const react = async () => {
      await userEvent.click(
        card.getByTestId('feed-reaction-container').getByTestId('add-reactions')
      );
      await pickReaction('thumbsUp');
    };

    await react();

    await expect.element(thumbsUp).toBeVisible();

    await react();

    await expect.element(thumbsUp).not.toBeInTheDocument();

    expect(feed.writes).toEqual([
      `PUT /activity/${FIRST.id}/reaction/thumbsUp`,
      `DELETE /activity/${FIRST.id}/reaction/thumbsUp`,
    ]);
  });

  test('the detail panel shows the activity with a comment box', async () => {
    await openFeed();
    await openActivity(SECOND.summary ?? '');

    await expect
      .element(panel().getByTestId('comments-input-field'))
      .toBeVisible();
  });

  test('replies go to the activity’s own thread, and are edited, reacted to and deleted there', async () => {
    const feed = await openFeed();
    await openActivity(FIRST.summary ?? '');

    await postComment(feed, FIRST.id, 'First activity reply');
    await postComment(feed, FIRST.id, 'Subsequent activity reply');

    expect(feed.writes).toEqual([
      `POST /activity/${FIRST.id}/replies`,
      `POST /activity/${FIRST.id}/replies`,
    ]);

    // Edit the first reply.
    await openActions('First activity reply');
    await userEvent.click(page.getByRole('menuitem', { name: 'Edit' }));
    const editing = page
      .getByTestId('feed-reply-card')
      .filter({ has: page.getByTestId('edit-message-editor') });
    const editEditor = editing
      .getByTestId('editor-wrapper')
      .getByCSS('[contenteditable="true"]');

    await expect.element(editEditor).toHaveTextContent('First activity reply');

    await userEvent.click(editEditor);
    await userEvent.keyboard('{ControlOrMeta>}a{/ControlOrMeta}');
    await userEvent.keyboard('Edited activity reply');
    await userEvent.click(editing.getByTestId('send-button'));

    await expect.element(replyCard('Edited activity reply')).toBeVisible();

    const [edited, subsequent] = feed.replies(FIRST.id);

    expect(plain(edited.message)).toContain('Edited activity reply');

    // React to it; the tooltip names the reactor.
    await userEvent.click(
      replyCard('Edited activity reply').getByTestId('add-reactions')
    );
    await pickReaction('rocket');

    await expect
      .poll(() => feed.replies(FIRST.id)[0].reactions)
      .toHaveLength(1);

    await userEvent.hover(
      replyCard('Edited activity reply').getByTestId('emoji-button')
    );

    await expect
      .element(page.getByTestId('popover-content').last())
      .toHaveTextContent(/Admin Display/);

    // Delete it.
    await openActions('Edited activity reply');
    await userEvent.click(page.getByRole('menuitem', { name: 'Delete' }));
    const confirm = page.getByTestId('confirmation-modal');

    await expect.element(confirm).toBeVisible();

    await settled();

    await userEvent.click(confirm.getByTestId('save-button'));

    await expect.element(confirm).not.toBeInTheDocument();
    await expect
      .element(replyCard('Edited activity reply'))
      .not.toBeInTheDocument();
    await expect.element(replyCard('Subsequent activity reply')).toBeVisible();

    expect(feed.writes.slice(2)).toEqual([
      `PATCH /conversations/${FIRST.id}/replies/${edited.id}`,
      `PUT /conversations/${FIRST.id}/replies/${edited.id}/reaction/rocket`,
      `DELETE /conversations/${FIRST.id}/replies/${edited.id}`,
    ]);
    expect(feed.replies(FIRST.id).map((r) => r.id)).toEqual([subsequent.id]);

    // The other activity about the same table has none of them.
    await openActivity(SECOND.summary ?? '');
    await networkIdle();

    await expect
      .element(page.getByText('Subsequent activity reply'))
      .not.toBeInTheDocument();
    expect(feed.replies(SECOND.id)).toEqual([]);
  });
});
