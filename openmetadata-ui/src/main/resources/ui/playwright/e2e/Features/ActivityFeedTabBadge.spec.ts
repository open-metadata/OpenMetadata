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

import { APIRequestContext } from '@playwright/test';
import { ACTION_TIMEOUT } from '../../constant/common';
import { migratedTo } from '../../constant/migration';
import { TableClass } from '../../support/entity/TableClass';
import { expect, test } from '../../support/fixtures/base';
import { UserClass } from '../../support/user/UserClass';
import { createConversationThread } from '../../utils/activityAPI';
import { performAdminLogin } from '../../utils/admin';
import { dismissHoverPopovers } from '../../utils/common';
import { waitForPageLoaded } from '../../utils/polling';
import { waitForTaskListResponse } from '../../utils/task';

async function createOpenTask(
  apiContext: APIRequestContext,
  tableFqn: string,
  assigneeName: string
): Promise<{ id: string }> {
  const res = await apiContext.post('/api/v1/tasks', {
    data: {
      name: `badge-test-${Date.now()}`,
      about: `<#E::table::${tableFqn}>`,
      type: 'DescriptionUpdate',
      category: 'MetadataUpdate',
      assignees: [assigneeName],
    },
  });
  expect(res.ok()).toBe(true);

  return res.json();
}

async function resolveTask(apiContext: APIRequestContext, taskId: string) {
  const res = await apiContext.post(`/api/v1/tasks/${taskId}/resolve`, {
    data: { resolutionType: 'Approved' },
  });
  expect([200, 201]).toContain(res.status());
}

async function navigateToTasksPanel(page: import('@playwright/test').Page) {
  await page.getByTestId('activity_feed').click();
  await waitForPageLoaded(page);

  const tasksMenuItem = page
    .getByTestId('global-setting-left-panel')
    .getByText('Tasks');

  await expect(tasksMenuItem).toBeVisible();

  await tasksMenuItem.click();
  await waitForPageLoaded(page);
}

function badge(page: import('@playwright/test').Page) {
  return page.getByTestId('left-panel-task-count').getByTestId('filter-count');
}

async function switchTaskFilter(
  page: import('@playwright/test').Page,
  optionTestId: 'open-tasks' | 'closed-tasks'
) {
  const filter = page.getByTestId('user-profile-page-task-filter-icon');
  await dismissHoverPopovers(page);
  await filter.click();
  const option = page.getByTestId(optionTestId);
  await expect(option).toBeVisible();
  const tasksListResponse = waitForTaskListResponse(page);
  await option.click();
  await tasksListResponse;
}
const waitForMentionedConversationResponse = (
  page: import('@playwright/test').Page
) =>
  page.waitForResponse((response) => {
    if (
      response.request().method() !== 'GET' ||
      !response.url().includes('/api/v1/conversations')
    ) {
      return false;
    }

    return (
      new URL(response.url()).searchParams.get('filterType') === 'MENTIONS'
    );
  });

test.describe('ActivityFeedTab — task filter badge, placeholder and mentions', () => {
  const table = new TableClass();
  const assigneeUser = new UserClass();

  test.beforeAll(async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);
    await table.create(apiContext);
    await assigneeUser.create(apiContext);
    await afterAction();
  });

  test.afterAll(async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);
    await table.delete(apiContext);
    await assigneeUser.delete(apiContext);
    await afterAction();
  });

  test(
    'badge reflects openTaskCount in Open filter and closedTaskCount in Closed filter',
    migratedTo.split(
      'src/test/browser/activity-feed/ActivityFeedTabCounts.browser.test.tsx',
      'TaskResourceIT#testGetCountByAboutEntityWithResolvedTasks'
    ),
    async ({ browser }) => {
      const { page, apiContext, afterAction } = await performAdminLogin(
        browser,
        {
          navigate: true,
        }
      );

      try {
        const fqn = table.entityResponseData?.fullyQualifiedName as string;
        const task = await createOpenTask(
          apiContext,
          fqn,
          assigneeUser.responseData.name
        );

        await table.visitEntityPage(page);
        await navigateToTasksPanel(page);

        await expect(badge(page)).toHaveText('1');

        await switchTaskFilter(page, 'closed-tasks');
        await expect(badge(page)).toHaveText('0');

        await resolveTask(apiContext, task.id);

        await page.reload({ waitUntil: 'domcontentloaded' });
        await waitForPageLoaded(page);
        await navigateToTasksPanel(page);

        await expect(badge(page)).toHaveText('0');

        await switchTaskFilter(page, 'closed-tasks');
        await expect(badge(page)).toHaveText('1');
      } finally {
        await afterAction();
      }
    }
  );

  test(
    'placeholder shows the correct message per filter state',
    migratedTo.browser(
      'src/test/browser/activity-feed/ActivityFeedTabCounts.browser.test.tsx'
    ),
    async ({ browser }) => {
      const { page, apiContext, afterAction } = await performAdminLogin(
        browser,
        {
          navigate: true,
        }
      );

      const emptyTable = new TableClass();

      try {
        await emptyTable.create(apiContext);
        await emptyTable.visitEntityPage(page);
        await navigateToTasksPanel(page);

        await expect(page.getByText(/Great News/i)).toBeVisible();
        await switchTaskFilter(page, 'closed-tasks');

        await expect(page.getByText(/Nothing Closed Yet/i)).toBeVisible();
        await expect(page.getByText(/Great News/i)).not.toBeVisible();

        await switchTaskFilter(page, 'open-tasks');
        await expect(page.getByText(/Great News/i)).toBeVisible();
        await expect(page.getByText(/Nothing Closed Yet/i)).not.toBeVisible();
      } finally {
        await emptyTable.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'entity tab count equals the sum of the All and Tasks badges',
    migratedTo.browser(
      'src/test/browser/activity-feed/ActivityFeedTabCounts.browser.test.tsx'
    ),
    async ({ browser }) => {
      const { page, apiContext, afterAction } = await performAdminLogin(
        browser,
        {
          navigate: true,
        }
      );

      // Own table: the sibling tests resolve tasks on the shared one and chromium
      // runs fullyParallel, so sharing it would make these exact counts depend on
      // test order.
      const countedTable = new TableClass();

      try {
        await countedTable.create(apiContext);

        const fqn = countedTable.entityResponseData
          ?.fullyQualifiedName as string;
        const assignee = assigneeUser.responseData.name;

        // One open task and one resolved task. The resolved one is the whole
        // point: the header counted every task while the Tasks badge counts only
        // the open ones, so with no closed task the two agree by accident.
        await createOpenTask(apiContext, fqn, assignee);
        const resolvedTask = await createOpenTask(apiContext, fqn, assignee);
        await resolveTask(apiContext, resolvedTask.id);

        await countedTable.visitEntityPage(page);

        const headerCount = page
          .getByRole('tab', { name: /activity feeds & tasks/i })
          .getByTestId('count');

        await expect(headerCount).toBeVisible();

        await navigateToTasksPanel(page);

        const allBadge = page
          .getByTestId('left-panel-all-count')
          .getByTestId('filter-count');

        await expect(allBadge).toBeVisible();
        // Open filter is the default, and exactly one task is still open.
        await expect(badge(page)).toHaveText('1', { timeout: ACTION_TIMEOUT });

        // Poll the difference: all three numbers land after first paint, so a
        // single read races the count request and compares stale values. A
        // non-zero delta is the defect — the header counting the resolved task
        // that neither sub-tab badge includes.
        await expect
          .poll(
            async () => {
              const [header, all, tasks] = await Promise.all([
                headerCount.innerText(),
                allBadge.innerText(),
                badge(page).innerText(),
              ]);

              return (
                Number(header.trim()) -
                (Number(all.trim()) + Number(tasks.trim()))
              );
            },
            { timeout: ACTION_TIMEOUT }
          )
          .toBe(0);
      } finally {
        await countedTable.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'Mentions sub-tab lists only the conversations that mention the user',
    migratedTo.split(
      'src/test/browser/activity-feed/ActivityFeedTabCounts.browser.test.tsx',
      'ConversationResourceIT#testOwnerFollowsAndMentionsFilters'
    ),
    async ({ browser }) => {
      const { page, apiContext, afterAction } = await performAdminLogin(
        browser,
        {
          navigate: true,
        }
      );

      // Own table: the assertions below are exact card counts and chromium runs
      // fullyParallel, so sharing the describe-level table would make them depend
      // on test order.
      const mentionTable = new TableClass();

      try {
        await mentionTable.create(apiContext);

        const fqn = mentionTable.entityResponseData
          ?.fullyQualifiedName as string;
        const assignee = assigneeUser.responseData.name;

        // A task about the entity: it must stay out of the Mentions list, which
        // reads conversations, not tasks.
        await createOpenTask(apiContext, fqn, assignee);
        await createConversationThread(
          apiContext,
          mentionTable,
          'A conversation nobody is mentioned in'
        );
        await createConversationThread(
          apiContext,
          mentionTable,
          'Please take a look <#E::user::admin>'
        );

        await mentionTable.visitEntityPage(page);
        await navigateToTasksPanel(page);

        // My Tasks lists the tasks about the entity.
        await expect(page.getByTestId('task-feed-card')).toHaveCount(1);

        const mentionsResponse = waitForMentionedConversationResponse(page);
        await page.getByTestId('mentions-toggle').click();
        await mentionsResponse;

        // The list has to actually switch — only the conversation that mentions
        // the logged-in user renders, and no task card survives the switch.
        const mentionCards = page
          .locator('#center-container')
          .getByTestId('feed-card-v2-sidebar');

        await expect(mentionCards).toHaveCount(1);
        await expect(page.getByTestId('task-feed-card')).toHaveCount(0);
        await expect(
          page.getByTestId('no-data-placeholder-container')
        ).toHaveCount(0);

        // Switching back restores the task list — guards the paging-cursor reset.
        const myTasksResponse = waitForTaskListResponse(page);
        await page.getByTestId('my-tasks-toggle').click();
        await myTasksResponse;

        await expect(page.getByTestId('task-feed-card')).toHaveCount(1);

        // Landing on the mentions URL directly used to show the empty placeholder.
        const mentionsAgain = waitForMentionedConversationResponse(page);
        await page.getByTestId('mentions-toggle').click();
        await mentionsAgain;

        await page.reload({ waitUntil: 'domcontentloaded' });
        await waitForPageLoaded(page);

        await expect(mentionCards).toHaveCount(1);
      } finally {
        await mentionTable.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'right panel drops the All selection on the Tasks and Mentions sub-tabs',
    migratedTo.browser(
      'src/test/browser/activity-feed/ActivityFeedTabCounts.browser.test.tsx'
    ),
    async ({ browser }) => {
      const { page, apiContext, afterAction } = await performAdminLogin(
        browser,
        {
          navigate: true,
        }
      );
      const selectionTable = new TableClass();
      const message = `Selected on All ${Date.now()}`;

      try {
        await selectionTable.create(apiContext);
        await createConversationThread(apiContext, selectionTable, message);

        await selectionTable.visitEntityPage(page);
        await page.getByTestId('activity_feed').click();
        await waitForPageLoaded(page);

        const rightPanelCard = page.locator('#feed-panel, #activity-panel');

        await expect(rightPanelCard).toContainText(message);

        const tasksResponse = waitForTaskListResponse(page);
        await page.getByTestId('activity-feed-left-panel-tasks').click();
        await tasksResponse;

        const centerList = page.locator('#center-container');

        await expect(centerList.getByText('Great News')).toBeVisible();
        await expect(rightPanelCard).toHaveCount(0);

        const mentionsResponse = waitForMentionedConversationResponse(page);
        await page.getByTestId('mentions-toggle').click();
        await mentionsResponse;

        await expect(
          centerList.getByText(/no mentions in any activities just yet/)
        ).toBeVisible();
        await expect(rightPanelCard).toHaveCount(0);
      } finally {
        await selectionTable.delete(apiContext);
        await afterAction();
      }
    }
  );
});
