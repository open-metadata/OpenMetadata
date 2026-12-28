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
 * playwright/e2e/Features/FeedEditorDuplicateId.spec.ts: a feed editor is
 * rooted on its own `feed-editor-root` element, not a shared
 * `#om-quill-editor` id, so its emoji toggle opens and closes its own panel.
 * Here the editor is a reply's inline edit. The panel keeps one feed editor
 * open at a time: starting the edit collapses the composer to its input, and
 * opening the composer closes the edit.
 */
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { ADMIN } from '../fixtures/personas';
import { userRef } from '../tasks/taskServer';
import { ABOUT } from '../tasks/tasksTab';
import { suiteTimeout } from '../timeouts';
import { activityOf, serveFeed } from './feedServer';
import { feedList, openFeedTab, openTable, settled } from './feedTab';

const ME = userRef(ADMIN.user);
const ACTIVITY = activityOf(1, ABOUT, ME, {
  summary: 'Feed editor activity',
  newValue: 'Feed editor activity',
});
const REPLY = 'Feed editor reply';

const panel = () => page.getByCSS('#activity-panel');
const replyCard = () =>
  page.getByTestId('feed-reply-card').filter({ hasText: REPLY });

describe('Feed editor root', suiteTimeout(150_000), () => {
  test('a reply editor has its own root and its emoji panel opens and closes cleanly', async () => {
    const feed = serveFeed([ACTIVITY], [], ME);
    await openTable({ persona: ADMIN });
    await openFeedTab();
    await userEvent.click(
      feedList()
        .filter({ hasText: ACTIVITY.summary })
        .filter({ hasNot: page.getByTestId('comments-input-field') })
    );

    // Post a reply through the panel's composer, then edit it inline.
    await userEvent.click(panel().getByTestId('comments-input-field'));
    const composer = panel()
      .getByTestId('editor-wrapper')
      .getByCSS('[contenteditable="true"].ql-editor');
    await userEvent.click(composer);
    await userEvent.keyboard(REPLY);
    await userEvent.click(panel().getByTestId('send-button'));

    await expect.poll(() => feed.replies(ACTIVITY.id)).toHaveLength(1);

    await userEvent.click(replyCard().getByTestId('conversation-actions'));
    await settled();
    await userEvent.click(page.getByRole('menuitem', { name: 'Edit' }));
    const editing = page.getByTestId('edit-message-editor');
    const editor = editing.getByTestId('editor-wrapper');

    await expect.element(editor).toBeVisible();
    await expect.element(editor).toHaveClass('feed-editor-root');

    expect(document.querySelectorAll('#om-quill-editor')).toHaveLength(0);
    // Exactly the edit's editor; the composer is collapsed to its input.
    expect(document.querySelectorAll('.feed-editor-root')).toHaveLength(1);
    await expect
      .element(panel().getByTestId('comments-input-field'))
      .toBeVisible();

    await userEvent.click(editing.getByTestId('formatting-toggle'));
    const toggle = editor.getByCSS('.textarea-emoji-control.ql-list');
    await userEvent.click(toggle);

    await expect.element(editing.getByCSS('#textarea-emoji')).toBeVisible();

    await userEvent.click(toggle);

    await expect
      .element(editing.getByCSS('#textarea-emoji'))
      .not.toBeInTheDocument();
    // Opening the emoji panel sends nothing; only the one reply was written.
    expect(feed.replies(ACTIVITY.id)).toHaveLength(1);
  });
});
