/*
 *  Copyright 2025 Collate.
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

import type { Locator, Page } from '@playwright/test';
import { TableClass } from '../../../support/entity/TableClass';
import { expect, test } from '../../../support/fixtures/base';
import { UserClass } from '../../../support/user/UserClass';
import { performAdminLogin } from '../../../utils/admin';
import {
  addCommentToTask,
  CreatedTask,
  openEntityTasksTab,
  openTaskDetails,
} from '../../../utils/taskWorkflow';
import { waitForResponseWithStatus } from '../../../utils/waitHelpers';

/**
 * Comments written through a task's panel against the real server: the
 * assignee adds one, the author edits and deletes their own, and an admin
 * deletes someone else's. Who sees which comment action is page behaviour,
 * covered in src/test/browser/tasks/TaskComments.browser.test.tsx.
 */

test.describe('Task Comments - Add Comment', () => {
  let createdTask: CreatedTask;
  const assigneeUser = new UserClass();
  const table = new TableClass();

  test.beforeAll('Setup test data', async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);

    try {
      await assigneeUser.create(apiContext);

      await table.create(apiContext);
      await table.setOwner(apiContext, {
        id: assigneeUser.responseData.id,
        type: 'user',
      });

      // Create a task
      const taskResponse = await apiContext.post('/api/v1/tasks', {
        data: {
          name: `Test Task - ${Date.now()}`,
          about: `<#E::table::${table.entityResponseData?.fullyQualifiedName}>`,
          type: 'DescriptionUpdate',
          category: 'MetadataUpdate',
          assignees: [assigneeUser.responseData.name],
        },
      });
      createdTask = (await taskResponse.json()) as CreatedTask;
    } finally {
      await afterAction();
    }
  });

  test.afterAll('Cleanup test data', async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);

    try {
      await table.delete(apiContext);
      await assigneeUser.delete(apiContext);
    } finally {
      await afterAction();
    }
  });

  test('assignee should be able to add comment to task', async ({ page }) => {
    await assigneeUser.signIn(page);
    await table.visitEntityPage(page);

    await openEntityTasksTab(page);

    // Click on task to open detail drawer
    await openTaskDetails(page, createdTask);

    // Find comment input in drawer
    const drawer = page.locator('#task-panel');

    await expect(drawer).toBeVisible();
    await addCommentToTask(page, 'This is a test comment from assignee');

    // Verify comment appears
    await expect(
      drawer.getByText('This is a test comment from assignee')
    ).toBeVisible();
  });
});

test.describe('Task Comments - Edit/Delete', () => {
  let createdTask: CreatedTask;
  const adminUser = new UserClass();
  const assigneeUser = new UserClass();
  const table = new TableClass();

  test.beforeAll('Setup test data', async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);

    try {
      await adminUser.create(apiContext);
      await adminUser.setAdminRole(apiContext);
      await assigneeUser.create(apiContext);

      await table.create(apiContext);
      await table.setOwner(apiContext, {
        id: assigneeUser.responseData.id,
        type: 'user',
      });

      // Create task with comment
      const taskResponse = await apiContext.post('/api/v1/tasks', {
        data: {
          about: `<#E::table::${table.entityResponseData?.fullyQualifiedName}>`,
          type: 'DescriptionUpdate',
          category: 'MetadataUpdate',
          assignees: [assigneeUser.responseData.name],
        },
      });
      createdTask = (await taskResponse.json()) as CreatedTask;
      const task = createdTask;

      // Add a comment
      await apiContext.post(`/api/v1/tasks/${task.id}/comments`, {
        data: {
          message: 'Initial comment for edit/delete test',
        },
      });
    } finally {
      await afterAction();
    }
  });

  test.afterAll('Cleanup test data', async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);

    try {
      await table.delete(apiContext);
      await assigneeUser.delete(apiContext);
      await adminUser.delete(apiContext);
    } finally {
      await afterAction();
    }
  });

  test('should be able to edit own comment', async ({ page }) => {
    await adminUser.signIn(page);
    await table.visitEntityPage(page);

    await openEntityTasksTab(page);

    await openTaskDetails(page, createdTask);

    const drawer = page.locator('#task-panel');

    await expect(drawer).toBeVisible();
    // Only the author may edit, so this test has to own the comment it edits
    // rather than reaching for whatever card happens to be first.
    const original = `Original comment ${Date.now()}`;
    await addCommentToTask(page, original);

    const comment = drawer
      .locator('[data-testid="feed-reply-card"]')
      .filter({ hasText: original });

    await expect(comment).toBeVisible();
    await comment.getByTestId('conversation-actions').click();
    await page.getByRole('menuitem', { name: 'Edit' }).click();

    // Scoped to the editing card, not to `comment` - that locator filters on
    // the original text, which stops matching the moment the editor is
    // refilled. Qualifying with feed-reply-card keeps the panel's own comment
    // composer, which is the same editor component, out of the match.
    const editor = drawer.locator(
      '[data-testid="feed-reply-card"] [data-testid="activity-feed-editor-new"]'
    );
    const editInput = editor.locator('.ql-editor');

    await expect(editInput).toBeVisible();
    await editInput.fill('Updated comment text');

    const saveBtn = editor.getByTestId('send-button');
    const editResponse = waitForResponseWithStatus(
      page,
      (response) =>
        response.url().includes(`/api/v1/tasks/${createdTask.id}/comments/`) &&
        response.request().method() === 'PATCH',
      200
    );
    await saveBtn.click();
    await editResponse;

    await expect(drawer.getByText('Updated comment text')).toBeVisible();
  });

  /**
   * Shared by the two real delete tests below: opens the task's activity-feed
   * drawer as `user` and posts one comment from there, returning the task's id
   * (needed to match the DELETE response) and the comment's text (needed to
   * find the right `feed-reply-card`).
   */
  const postCommentAsUser = async (page: Page, message: string) => {
    await table.visitEntityPage(page);
    await openEntityTasksTab(page);

    await openTaskDetails(page, createdTask);

    const drawer = page.locator('#task-panel');
    await expect(drawer).toBeVisible();

    // The input is a trigger that opens the editor - it cannot be filled.
    const commentInput = drawer.getByTestId('comments-input-field');
    await expect(commentInput).toBeVisible();
    await commentInput.click();

    const editor = drawer.locator('[data-testid="editor-wrapper"] .ql-editor');
    await expect(editor).toBeVisible({ timeout: 15_000 });
    await editor.click();
    await editor.type(message);

    const sendBtn = drawer.getByTestId('send-button');
    const commentResponsePromise = page.waitForResponse(
      (response) =>
        response.url().includes('/api/v1/tasks/') &&
        response.url().includes('/comments') &&
        response.request().method() === 'POST'
    );
    await sendBtn.click();
    const commentResponse = await commentResponsePromise;
    // POST /tasks/{id}/comments returns the updated Task, not the new comment, so
    // the comment's own id has to come from the task's comments array. The server
    // appends, so the new comment is the last entry.
    const task = await commentResponse.json();
    const comments = task.comments ?? [];
    const taskCommentId = comments[comments.length - 1]?.id as string;

    await expect(drawer.getByText(message)).toBeVisible();

    return { drawer, taskCommentId };
  };

  /**
   * Deletes the comment identified by `message` from an already-open drawer,
   * waiting for the real DELETE response and asserting the comment is gone
   * from the DOM afterwards.
   */
  const deleteCommentViaUi = async (
    page: Page,
    drawer: Locator,
    message: string,
    taskCommentId: string
  ) => {
    const commentCard = drawer
      .getByTestId('feed-reply-card')
      .filter({ hasText: message });
    await expect(commentCard).toBeVisible();

    await commentCard.getByTestId('conversation-actions').click();
    await page.getByRole('menuitem', { name: 'Delete' }).click();

    // Asserted on the confirm button rather than the modal container: antd's
    // Modal does not forward `data-testid` to the rendered DOM.
    const confirmButton = page.getByTestId('save-button');
    await expect(confirmButton).toBeVisible();

    const deleteResponsePromise = page.waitForResponse(
      (response) =>
        response.url().includes(`/comments/${taskCommentId}`) &&
        response.request().method() === 'DELETE'
    );
    await confirmButton.click();
    const deleteResponse = await deleteResponsePromise;

    expect(deleteResponse.ok()).toBe(true);
    await expect(commentCard).not.toBeVisible();
    await expect(drawer.getByText(message)).not.toBeVisible();
  };

  test('should be able to delete own comment', async ({ page }) => {
    // assigneeUser is a regular (non-admin) user, so a successful delete here
    // exercises the author-match branch of canDelete, not the admin override.
    await assigneeUser.signIn(page);

    const message = `Author-deletable comment ${Date.now()}`;
    const { drawer, taskCommentId } = await postCommentAsUser(page, message);

    await deleteCommentViaUi(page, drawer, message, taskCommentId);
  });

  test('admin should be able to delete a comment they did not author', async ({
    page,
    browser,
  }) => {
    // Post as the non-admin assignee first, in a separate browser context so
    // this test doesn't depend on execution order relative to the one above.
    const authorContext = await browser.newContext();
    const authorPage = await authorContext.newPage();
    await assigneeUser.signIn(authorPage);

    const message = `Admin-deletable comment ${Date.now()}`;
    const { taskCommentId } = await postCommentAsUser(authorPage, message);
    await authorContext.close();

    await adminUser.signIn(page);
    const { drawer } = await postCommentAsUser(page, `unused-${Date.now()}`);
    // postCommentAsUser leaves an extra comment behind as a side effect of
    // reusing it purely for its navigation-to-the-open-drawer behavior; that
    // extra comment isn't asserted on and is left for afterAll to clean up
    // along with the rest of the table.

    await deleteCommentViaUi(page, drawer, message, taskCommentId);
  });
});
