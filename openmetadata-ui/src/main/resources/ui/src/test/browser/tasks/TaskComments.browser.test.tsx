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
 * Comments in a task's side panel on an asset's Tasks tab: anyone may comment,
 * the author edits and deletes their own comment, an admin deletes anyone's,
 * and others get no actions. That the server enforces the same author/admin
 * rules is TaskCommentsIT's job.
 */
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { TaskComment } from '../../../generated/entity/tasks/task';
import { ADMIN, Persona } from '../fixtures/personas';
import { sentSearches, USERS } from '../entity-matrix/entityMatrix';
import { suiteTimeout } from '../timeouts';
import { taskOf } from './taskServer';
import {
  ABOUT,
  commentCard,
  commentOnTask,
  openCommentEditor,
  openTask,
  openTasksTab,
  personaOf,
  plain,
  refOf,
  taskPanel,
} from './tasksTab';

const ASSIGNEE = personaOf('pw_comment_assignee', 11);
const OTHER = personaOf('pw_comment_other', 12);

const commentBy = (
  i: number,
  persona: Persona,
  message: string
): TaskComment => ({
  id: `7d3e4f5c-0000-4000-8000-0000000009${String(i).padStart(2, '0')}`,
  message,
  author: refOf(persona),
  createdAt: Date.UTC(2026, 1, i),
});

const assignedTask = (comments: TaskComment[] = []) =>
  taskOf(1, ABOUT, { assignees: [refOf(ASSIGNEE)], comments });

const openPanelAs = async (persona: Persona, comments: TaskComment[] = []) => {
  const task = assignedTask(comments);
  const server = await openTasksTab(persona, [task], [refOf(ASSIGNEE)]);
  await openTask(task);

  return { task, server };
};

const actionsOf = (text: string) =>
  commentCard(text).getByTestId('conversation-actions');

describe('Comments in a task’s panel', suiteTimeout(300_000), () => {
  test.each([
    ['the assignee', ASSIGNEE],
    ['someone not assigned', OTHER],
    ['an admin', ADMIN],
  ])('%s comments and sees the comment', async (who, persona) => {
    const { task, server } = await openPanelAs(persona);

    await commentOnTask(server, `Comment from ${who}`);

    expect(server.comments[0].id).toBe(task.id);
    await expect.element(commentCard(`Comment from ${who}`)).toBeVisible();
  });

  test('comments already on the task show in the panel', async () => {
    await openPanelAs(ADMIN, [
      commentBy(1, ASSIGNEE, 'Test comment for UI display'),
    ]);

    await expect
      .element(commentCard('Test comment for UI display'))
      .toBeVisible();
  });

  test('the author is offered edit and delete', async () => {
    await openPanelAs(ASSIGNEE, [commentBy(1, ASSIGNEE, 'Mine to change')]);

    await userEvent.click(actionsOf('Mine to change'));

    const items = page.getByRole('menuitem');
    await expect.element(items.nth(1)).toBeVisible();

    expect(items.elements().map((item) => item.textContent?.trim())).toEqual([
      'Edit',
      'Delete',
    ]);
  });

  test('the comment actions work from the keyboard alone', async () => {
    await openPanelAs(ASSIGNEE, [commentBy(1, ASSIGNEE, 'Keyboard probe')]);
    const trigger = actionsOf('Keyboard probe');
    await expect.element(trigger).toBeVisible();

    (trigger.element() as HTMLElement).focus();

    await expect.element(trigger).toHaveFocus();

    await userEvent.keyboard('{Enter}');

    await expect
      .element(page.getByRole('menuitem', { name: 'Edit' }))
      .toHaveFocus();

    await userEvent.keyboard('{ArrowDown}{Enter}');

    await expect.element(page.getByTestId('save-button')).toBeVisible();
  });

  test('the author edits their comment', async () => {
    const comment = commentBy(1, ASSIGNEE, 'Original comment');
    const { task, server } = await openPanelAs(ASSIGNEE, [comment]);

    await userEvent.click(actionsOf('Original comment'));
    await userEvent.click(page.getByRole('menuitem', { name: 'Edit' }));
    const editor = taskPanel()
      .getByTestId('feed-reply-card')
      .getByTestId('editor-wrapper')
      .getByCSS('.ql-editor');
    await expect.element(editor).toHaveTextContent('Original comment');
    await userEvent.click(editor);
    await userEvent.keyboard(
      '{ControlOrMeta>}a{/ControlOrMeta}Updated comment text'
    );
    await userEvent.click(
      taskPanel().getByTestId('feed-reply-card').getByTestId('send-button')
    );

    await expect.poll(() => server.editedComments).toHaveLength(1);

    expect(server.editedComments[0]).toMatchObject({
      id: task.id,
      commentId: comment.id,
    });
    expect(plain(server.editedComments[0].message)).toBe(
      'Updated comment text'
    );
    await expect
      .element(commentCard('Updated comment text'))
      .toBeVisible();
    await expect
      .element(commentCard('Original comment'))
      .not.toBeInTheDocument();
  });

  test.each([
    ['the author', ASSIGNEE],
    ['an admin who did not write it', ADMIN],
  ])('%s deletes a comment after confirming', async (_, persona) => {
    const comment = commentBy(1, ASSIGNEE, 'Deletable comment');
    const { task, server } = await openPanelAs(persona, [comment]);

    await userEvent.click(actionsOf('Deletable comment'));
    await userEvent.click(page.getByRole('menuitem', { name: 'Delete' }));
    await userEvent.click(page.getByTestId('save-button'));

    await expect
      .poll(() => server.deletedComments)
      .toEqual([{ id: task.id, commentId: comment.id }]);
    await expect
      .element(commentCard('Deletable comment'))
      .not.toBeInTheDocument();
  });

  test('someone who neither wrote it nor is an admin gets no actions', async () => {
    await openPanelAs(OTHER, [
      commentBy(1, ASSIGNEE, 'Not my comment'),
      commentBy(2, OTHER, 'My own comment'),
    ]);

    // Their own comment's actions show the card's actions have rendered.
    await expect.element(actionsOf('My own comment')).toBeVisible();
    await expect
      .element(actionsOf('Not my comment'))
      .not.toBeInTheDocument();
  });

  test('a long comment is trimmed with a View more / View less toggle', async () => {
    const head = 'overflow-head';
    const tail = 'overflow-tail';
    const long = `${head} ${'This comment is written to overflow the preview limit on the task comment body. '.repeat(
      8
    )}${tail}`;
    await openPanelAs(ASSIGNEE, [commentBy(1, ASSIGNEE, long)]);
    const card = commentCard(head);
    await expect.element(card).toBeVisible();

    await expect.element(card.getByText(tail)).not.toBeInTheDocument();

    await userEvent.click(card.getByTestId('read-more-button'));

    await expect.element(card.getByTestId('read-less-button')).toBeVisible();
    await expect.element(card.getByText(tail)).toBeVisible();
  });

  describe('@mentions', () => {
    // The table page serves these users to every search it sends.
    const MENTIONED = USERS[0];

    test('typing @ lists users to mention', async () => {
      await openPanelAs(ADMIN);
      const from = sentSearches().length;
      await openCommentEditor();

      await userEvent.keyboard(`@${MENTIONED.name}`);

      await expect
        .element(page.getByCSS(`[data-value="@${MENTIONED.name}"]`))
        .toBeVisible();

      expect(
        sentSearches()
          .slice(from)
          .some((q) => q.get('q')?.includes(MENTIONED.name))
      ).toBe(true);
    });

    test('picking a user posts the comment with a mention of them', async () => {
      const { server } = await openPanelAs(ADMIN);
      await openCommentEditor();

      await userEvent.keyboard(`@${MENTIONED.name}`);
      await userEvent.click(
        page.getByCSS(`[data-value="@${MENTIONED.name}"]`)
      );
      await userEvent.keyboard(' please review this task');
      await userEvent.click(taskPanel().getByTestId('send-button'));

      await expect.poll(() => server.comments).toHaveLength(1);

      const message = plain(server.comments[0].message);

      expect(message).toContain(`<#E::user::${MENTIONED.name}|`);
      expect(message).toContain('please review this task');
    });
  });
});
