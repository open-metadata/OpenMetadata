/*
 *  Copyright 2024 Collate.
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
import { APIRequestContext } from '@playwright/test';
import { migratedTo } from '../../constant/migration';
import { TableClass } from '../../support/entity/TableClass';
import { expect, test } from '../../support/fixtures/base';
import { UserClass } from '../../support/user/UserClass';
import { getTableFqn } from '../../utils/activityAPI';
import { okJson } from '../../utils/apiResponse';
import { getApiContext, redirectToHomePage } from '../../utils/common';
import { waitForPageLoaded } from '../../utils/polling';
import { getTaskCard } from '../../utils/task';
import { performUserLogin } from '../../utils/user';

const adminFile = 'playwright/.auth/admin.json';
test.use({ storageState: adminFile });

interface TaskData {
  id: string;
  taskId: string;
}

const createTaskViaAPI = async (
  apiContext: APIRequestContext,
  entityFQN: string,
  entityType: string,
  assigneeFQN: string
): Promise<TaskData> => {
  const response = await apiContext.post('/api/v1/tasks', {
    data: {
      name: `Test Task for Comments - ${Date.now()}`,
      category: 'MetadataUpdate',
      type: 'DescriptionUpdate',
      priority: 'Medium',
      about: `<#E::${entityType}::${entityFQN}>`,
      assignees: [assigneeFQN],
      payload: {
        suggestedValue: 'Test description',
        currentValue: '',
        field: 'description',
      },
    },
  });

  const task = await okJson<TaskData>(response, 'Create comment task');
  return { id: task.id, taskId: task.taskId };
};

const addCommentViaAPI = async (
  apiContext: APIRequestContext,
  taskId: string,
  message: string
): Promise<{ commentId: string }> => {
  const response = await apiContext.post(`/api/v1/tasks/${taskId}/comments`, {
    data: { message },
  });

  const task = await okJson<{ comments: { id: string; message: string }[] }>(
    response,
    'Add task comment'
  );
  const comments = task.comments ?? [];
  const comment = comments.find((entry) => entry.message === message);
  expect(comment).toBeDefined();
  return { commentId: comment!.id };
};

const deleteTaskViaAPI = async (
  apiContext: APIRequestContext,
  taskId: string
): Promise<void> => {
  await apiContext.delete(`/api/v1/tasks/${taskId}?hardDelete=true`);
};

test.describe('Task Comments - API Tests', () => {
  const adminUser = new UserClass();
  const regularUser = new UserClass();
  let table: TableClass;
  let apiContext: APIRequestContext;
  let afterAction: () => Promise<void>;

  test.beforeAll(async ({ browser }) => {
    const context = await browser.newContext({ storageState: adminFile });
    const page = await context.newPage();
    await page.goto('/', { waitUntil: 'domcontentloaded' });
    await page.waitForURL(
      (url) => url.pathname === '/' || url.pathname === '/my-data',
      { waitUntil: 'domcontentloaded' }
    );
    const result = await getApiContext(page);
    apiContext = result.apiContext;
    afterAction = result.afterAction;

    await adminUser.create(apiContext);
    await regularUser.create(apiContext);
    table = new TableClass();
    await table.create(apiContext);

    await page.close();
    await context.close();
  });

  test.afterAll(async () => {
    await table.delete(apiContext);
    await regularUser.delete(apiContext);
    await adminUser.delete(apiContext);
    await afterAction();
  });

  test(
    'Add comment to a task',
    migratedTo.javaIT('TaskCommentsIT#test_addComment_success'),
    async () => {
      const task = await createTaskViaAPI(
        apiContext,
        getTableFqn(table),
        'table',
        adminUser.responseData?.name ?? ''
      );

      try {
        const commentMessage = 'This is a test comment on the task';
        const response = await apiContext.post(
          `/api/v1/tasks/${task.id}/comments`,
          {
            data: { message: commentMessage },
          }
        );

        expect(response.ok()).toBeTruthy();
        const updatedTask = await response.json();

        expect(updatedTask.comments).toBeDefined();
        expect(updatedTask.comments.length).toBeGreaterThan(0);
        expect(updatedTask.comments[0].message).toBe(commentMessage);
        expect(updatedTask.commentCount).toBe(1);
      } finally {
        await deleteTaskViaAPI(apiContext, task.id);
      }
    }
  );

  test(
    'Add multiple comments to a task',
    migratedTo.javaIT('TaskCommentsIT#test_addMultipleComments_success'),
    async () => {
      const task = await createTaskViaAPI(
        apiContext,
        getTableFqn(table),
        'table',
        adminUser.responseData?.name ?? ''
      );

      try {
        const comments = [
          'First comment',
          'Second comment',
          'Third comment with more details',
        ];

        for (const message of comments) {
          const response = await apiContext.post(
            `/api/v1/tasks/${task.id}/comments`,
            {
              data: { message },
            }
          );
          expect(response.ok()).toBeTruthy();
        }

        const getResponse = await apiContext.get(
          `/api/v1/tasks/${task.id}?fields=comments`
        );
        const taskWithComments = await getResponse.json();

        expect(taskWithComments.comments.length).toBe(3);
        expect(taskWithComments.commentCount).toBe(3);
      } finally {
        await deleteTaskViaAPI(apiContext, task.id);
      }
    }
  );

  test(
    'Edit own comment - author can edit',
    migratedTo.javaIT('TaskCommentsIT#test_editOwnComment_success'),
    async () => {
      const task = await createTaskViaAPI(
        apiContext,
        getTableFqn(table),
        'table',
        adminUser.responseData?.name ?? ''
      );

      try {
        const { commentId } = await addCommentViaAPI(
          apiContext,
          task.id,
          'Original message'
        );

        const editResponse = await apiContext.patch(
          `/api/v1/tasks/${task.id}/comments/${commentId}`,
          {
            data: { message: 'Edited message' },
          }
        );

        expect(editResponse.ok()).toBeTruthy();
        const updatedTask = await editResponse.json();
        const editedComment = updatedTask.comments.find(
          (c: { id: string }) => c.id === commentId
        );
        expect(editedComment.message).toBe('Edited message');
      } finally {
        await deleteTaskViaAPI(apiContext, task.id);
      }
    }
  );

  test(
    'Delete own comment - author can delete',
    migratedTo.javaIT('TaskCommentsIT#test_deleteOwnComment_success'),
    async () => {
      const task = await createTaskViaAPI(
        apiContext,
        getTableFqn(table),
        'table',
        adminUser.responseData?.name ?? ''
      );

      try {
        const { commentId } = await addCommentViaAPI(
          apiContext,
          task.id,
          'Comment to be deleted'
        );

        const deleteResponse = await apiContext.delete(
          `/api/v1/tasks/${task.id}/comments/${commentId}`
        );

        expect(deleteResponse.ok()).toBeTruthy();
        const updatedTask = await deleteResponse.json();
        expect(updatedTask.comments.length).toBe(0);
        expect(updatedTask.commentCount).toBe(0);
      } finally {
        await deleteTaskViaAPI(apiContext, task.id);
      }
    }
  );

  test(
    'Admin can delete another user’s comment',
    migratedTo.javaIT('TaskCommentsIT#test_adminCanDeleteAnyComment_success'),
    async ({ browser }) => {
      const task = await createTaskViaAPI(
        apiContext,
        getTableFqn(table),
        'table',
        adminUser.responseData?.name ?? ''
      );

      const commenter = await performUserLogin(browser, regularUser);
      try {
        const { commentId } = await addCommentViaAPI(
          commenter.apiContext,
          task.id,
          'Comment by another user'
        );

        const deleteResponse = await apiContext.delete(
          `/api/v1/tasks/${task.id}/comments/${commentId}`
        );

        expect(deleteResponse.ok()).toBeTruthy();
        const stored = await okJson<{ comments: unknown[] }>(
          await apiContext.get(`/api/v1/tasks/${task.id}?fields=comments`),
          'Verify admin comment deletion'
        );
        expect(stored.comments).toHaveLength(0);
      } finally {
        await commenter.afterAction();
        await deleteTaskViaAPI(apiContext, task.id);
      }
    }
  );

  test(
    'Comment supports markdown formatting',
    migratedTo.javaIT('TaskCommentsIT#test_commentWithMarkdown_success'),
    async () => {
      const task = await createTaskViaAPI(
        apiContext,
        getTableFqn(table),
        'table',
        adminUser.responseData?.name ?? ''
      );

      try {
        const markdownMessage = `
# Header
- Bullet point 1
- Bullet point 2

**Bold text** and *italic text*

\`\`\`python
def hello():
    print("Hello, World!")
\`\`\`
      `.trim();

        const response = await apiContext.post(
          `/api/v1/tasks/${task.id}/comments`,
          {
            data: { message: markdownMessage },
          }
        );

        expect(response.ok()).toBeTruthy();
        const updatedTask = await response.json();
        expect(updatedTask.comments[0].message).toBe(markdownMessage);
      } finally {
        await deleteTaskViaAPI(apiContext, task.id);
      }
    }
  );

  test(
    'Comment with @mention syntax',
    migratedTo.javaIT('TaskCommentsIT#test_commentWithMention_success'),
    async () => {
      const task = await createTaskViaAPI(
        apiContext,
        getTableFqn(table),
        'table',
        adminUser.responseData?.name ?? ''
      );

      try {
        const mentionMessage = `Hey @${regularUser.responseData?.name}, please review this task.`;

        const response = await apiContext.post(
          `/api/v1/tasks/${task.id}/comments`,
          {
            data: { message: mentionMessage },
          }
        );

        expect(response.ok()).toBeTruthy();
        const updatedTask = await response.json();
        expect(updatedTask.comments[0].message).toBe(mentionMessage);
      } finally {
        await deleteTaskViaAPI(apiContext, task.id);
      }
    }
  );
});

test.describe('Task Comments - Permission Tests', () => {
  const adminUser = new UserClass();
  const regularUser1 = new UserClass();
  const regularUser2 = new UserClass();
  let table: TableClass;

  test.beforeAll(async ({ browser }) => {
    const context = await browser.newContext({ storageState: adminFile });
    const page = await context.newPage();
    await page.goto('/', { waitUntil: 'domcontentloaded' });
    await page.waitForURL(
      (url) => url.pathname === '/' || url.pathname === '/my-data',
      { waitUntil: 'domcontentloaded' }
    );
    const { apiContext, afterAction } = await getApiContext(page);

    await adminUser.create(apiContext);
    await regularUser1.create(apiContext);
    await regularUser2.create(apiContext);
    table = new TableClass();
    await table.create(apiContext);

    await afterAction();
    await page.close();
    await context.close();
  });

  test.afterAll(async ({ browser }) => {
    const context = await browser.newContext({ storageState: adminFile });
    const page = await context.newPage();
    await page.goto('/', { waitUntil: 'domcontentloaded' });
    await page.waitForURL(
      (url) => url.pathname === '/' || url.pathname === '/my-data',
      { waitUntil: 'domcontentloaded' }
    );
    const { apiContext, afterAction } = await getApiContext(page);

    await table.delete(apiContext);
    await regularUser2.delete(apiContext);
    await regularUser1.delete(apiContext);
    await adminUser.delete(apiContext);

    await afterAction();
    await page.close();
    await context.close();
  });

  test(
    'Non-author cannot edit comment - returns 403',
    migratedTo.javaIT('TaskCommentsIT#test_editOtherUserComment_forbidden'),
    async ({ browser }) => {
      const adminContext = await browser.newContext({
        storageState: adminFile,
      });
      const adminPage = await adminContext.newPage();
      await adminPage.goto('/', { waitUntil: 'domcontentloaded' });
      await adminPage.waitForURL(
        (url) => url.pathname === '/' || url.pathname === '/my-data',
        { waitUntil: 'domcontentloaded' }
      );
      const { apiContext: adminApiContext, afterAction } = await getApiContext(
        adminPage
      );

      const task = await createTaskViaAPI(
        adminApiContext,
        getTableFqn(table),
        'table',
        adminUser.responseData?.name ?? ''
      );

      let user1ApiContext;
      let user1AfterAction;
      try {
        const { commentId } = await addCommentViaAPI(
          adminApiContext,
          task.id,
          'Comment by admin'
        );

        // Authenticate user1 via browser-based login
        const user1Auth = await performUserLogin(browser, regularUser1);
        user1ApiContext = user1Auth.apiContext;
        user1AfterAction = user1Auth.afterAction;

        const editResponse = await user1ApiContext.patch(
          `/api/v1/tasks/${task.id}/comments/${commentId}`,
          {
            data: { message: 'Trying to edit admin comment' },
          }
        );

        expect(editResponse.status()).toBe(403);
      } finally {
        await deleteTaskViaAPI(adminApiContext, task.id);
        await afterAction();
        if (user1AfterAction) await user1AfterAction();
        await adminPage.close();
        await adminContext.close();
      }
    }
  );

  test(
    'Non-author non-admin cannot delete comment - returns 403',
    migratedTo.javaIT('TaskCommentsIT#test_deleteOtherUserComment_forbidden'),
    async ({ browser }) => {
      const adminContext = await browser.newContext({
        storageState: adminFile,
      });
      const adminPage = await adminContext.newPage();
      await adminPage.goto('/', { waitUntil: 'domcontentloaded' });
      await adminPage.waitForURL(
        (url) => url.pathname === '/' || url.pathname === '/my-data',
        { waitUntil: 'domcontentloaded' }
      );
      const { apiContext: adminApiContext, afterAction } = await getApiContext(
        adminPage
      );

      const task = await createTaskViaAPI(
        adminApiContext,
        getTableFqn(table),
        'table',
        adminUser.responseData?.name ?? ''
      );

      let user1ApiContext;
      let user1AfterAction;
      try {
        const { commentId } = await addCommentViaAPI(
          adminApiContext,
          task.id,
          'Comment by admin'
        );

        // Authenticate user1 via browser-based login
        const user1Auth = await performUserLogin(browser, regularUser1);
        user1ApiContext = user1Auth.apiContext;
        user1AfterAction = user1Auth.afterAction;

        const deleteResponse = await user1ApiContext.delete(
          `/api/v1/tasks/${task.id}/comments/${commentId}`
        );

        expect(deleteResponse.status()).toBe(403);
      } finally {
        await deleteTaskViaAPI(adminApiContext, task.id);
        await afterAction();
        if (user1AfterAction) await user1AfterAction();
        await adminPage.close();
        await adminContext.close();
      }
    }
  );
});

test.describe('Task Comments - UI Tests', () => {
  const adminUser = new UserClass();
  let table: TableClass;

  test.beforeAll(async ({ browser }) => {
    const context = await browser.newContext({ storageState: adminFile });
    const page = await context.newPage();
    await page.goto('/', { waitUntil: 'domcontentloaded' });
    await page.waitForURL(
      (url) => url.pathname === '/' || url.pathname === '/my-data',
      { waitUntil: 'domcontentloaded' }
    );
    const { apiContext, afterAction } = await getApiContext(page);

    await adminUser.create(apiContext);
    table = new TableClass();
    await table.create(apiContext);

    await afterAction();
    await page.close();
    await context.close();
  });

  test.afterAll(async ({ browser }) => {
    const context = await browser.newContext({ storageState: adminFile });
    const page = await context.newPage();
    await page.goto('/', { waitUntil: 'domcontentloaded' });
    await page.waitForURL(
      (url) => url.pathname === '/' || url.pathname === '/my-data',
      { waitUntil: 'domcontentloaded' }
    );
    const { apiContext, afterAction } = await getApiContext(page);

    await table.delete(apiContext);
    await adminUser.delete(apiContext);

    await afterAction();
    await page.close();
    await context.close();
  });

  test.beforeEach(async ({ page }) => {
    await redirectToHomePage(page);
  });

  test(
    'View comments on task in activity feed',
    migratedTo.browser('src/test/browser/tasks/TaskComments.browser.test.tsx'),
    async ({ page, browser }) => {
      const context = await browser.newContext({ storageState: adminFile });
      const apiPage = await context.newPage();
      await apiPage.goto('/', { waitUntil: 'domcontentloaded' });
      await apiPage.waitForURL(
        (url) => url.pathname === '/' || url.pathname === '/my-data',
        { waitUntil: 'domcontentloaded' }
      );
      const { apiContext, afterAction } = await getApiContext(apiPage);

      const task = await createTaskViaAPI(
        apiContext,
        getTableFqn(table),
        'table',
        adminUser.responseData?.name ?? ''
      );

      try {
        await addCommentViaAPI(
          apiContext,
          task.id,
          'Test comment for UI display'
        );

        await table.visitEntityPage(page);
        await waitForPageLoaded(page);

        await page.click('[data-testid="activity_feed"]');

        const taskFeeds = page.waitForResponse('**/api/v1/tasks**');
        await page
          .getByTestId('global-setting-left-panel')
          .getByText('Tasks')
          .click();
        await taskFeeds;

        await getTaskCard(page, task.taskId).click();
        // #33178 deleted TaskCommentCard from the entity task tab -- that testid
        // now exists only on the Inbox page's TaskDetailPanel, so this assertion
        // was waiting 15s for an element that is never rendered here. Assert the
        // comment text inside the panel, which is how main's rewritten
        // Features/Tasks/TaskComments.spec.ts reads a comment back.
        await expect(
          page.locator('#task-panel').getByText('Test comment for UI display')
        ).toBeVisible();
      } finally {
        await deleteTaskViaAPI(apiContext, task.id);
        await afterAction();
        await apiPage.close();
        await context.close();
      }
    }
  );
});
